package com.neohub.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * NeoHub's player, in the background:
 *
 * 1. "On this phone": your Navidrome songs (through NeonMo) played by the phone itself, so they keep
 *    playing with the app closed or the screen off, with Android's media controls in the notification
 *    bar, on the lock screen and on headphone buttons.
 * 2. "On the TV": while something plays on NeonMo (a video or TV music), a second media player in the
 *    notification bar controls it: back 10 s / pause / ahead 10 s / stop for videos, previous / pause /
 *    next for music. It goes away when nothing plays. It starts watching when NeoHub is opened (or a
 *    widget / share is used) and follows the TV until nothing has played for a while.
 *
 * The page (Mo's remote, music.js) talks to (1) through MainActivity's bridge; widgets use both.
 */
public class PlayerService extends Service {
    static final String ACT_PLAY = "neo.play";        // extra "json": {songs, index, source, name, start}
    static final String ACT_CMD = "neo.cmd";          // extras "cmd" (play pause toggle next prev seek index stop), "n"
    static final String ACT_TV = "neo.tv";            // extra "cmd" (toggle back fwd stop next prev)
    static final String ACT_WATCH = "neo.watch";      // look at the TV for a while
    private static final String CHANNEL = "playing";
    private static final int ID_PHONE = 1, ID_TV = 2;

    /** The page's listener (MainActivity) and anyone else who wants to know. */
    interface Listener { void changed(JSONObject phoneState); }
    static volatile Listener listener;
    static volatile PlayerService self;
    private static volatile JSONObject lastPhone = new JSONObject();
    private static volatile JSONObject lastTv = new JSONObject();

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread netThread;
    private Handler net;
    private NotificationManager nm;
    private AudioManager am;
    private AudioFocusRequest focus;
    private WifiManager.WifiLock wifi;

    // ---- on this phone
    private MediaPlayer mp;
    private MediaSession phoneSession;
    private JSONArray songs = new JSONArray();
    private int index;
    private String source = "", name = "";
    private boolean prepared, wantPlay, noisyOn;
    private int seekTo;
    private Bitmap phoneArt;
    private String phoneArtFor = "";

    // ---- on the TV
    private MediaSession tvSession;
    private JSONObject tv = new JSONObject();       // {kind: video|music, title, sub, time, dur, playing, cover}
    private long tvAt, watchUntil;
    private Bitmap tvArt;
    private String tvArtFor = "";
    private boolean foreground;
    private int fgId;                                // which notification keeps the service running

    // ------------------------------------------------------------ static helpers for the rest of the app
    static JSONObject phoneState() {
        return lastPhone;
    }

    static JSONObject tvState() {
        return lastTv;
    }

    /** Start it from something the user just did (the app open, a widget, a share). */
    static void send(Context c, String action, String cmd, double n, String json) {
        Intent i = new Intent(c, PlayerService.class).setAction(action);
        if (cmd != null) i.putExtra("cmd", cmd);
        i.putExtra("n", n);
        if (json != null) i.putExtra("json", json);
        try {
            if (ACT_PLAY.equals(action)) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {     // (Android may refuse a start from the background: harmless)
        }
    }

    static PendingIntent pending(Context c, String action, String cmd, double n, int code) {
        Intent i = new Intent(c, PlayerService.class).setAction(action).putExtra("cmd", cmd).putExtra("n", n);
        return PendingIntent.getService(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ------------------------------------------------------------ the service
    @Override
    public void onCreate() {
        super.onCreate();
        self = this;
        nm = getSystemService(NotificationManager.class);
        am = getSystemService(AudioManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Playing", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Music on this phone, and what's playing on the TV");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        netThread = new HandlerThread("neo-player-net");
        netThread.start();
        net = new Handler(netThread.getLooper());

        phoneSession = new MediaSession(this, "NeoHub phone");
        phoneSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { cmd("play", 0); }
            @Override public void onPause() { cmd("pause", 0); }
            @Override public void onSkipToNext() { cmd("next", 0); }
            @Override public void onSkipToPrevious() { cmd("prev", 0); }
            @Override public void onSeekTo(long ms) { cmd("seek", ms / 1000.0); }
            @Override public void onStop() { cmd("stop", 0); }
        });
        tvSession = new MediaSession(this, "NeoHub TV");
        tvSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { tvCmd("toggle"); }
            @Override public void onPause() { tvCmd("toggle"); }
            @Override public void onSkipToNext() { tvCmd("music".equals(tv.optString("kind")) ? "next" : "fwd"); }
            @Override public void onSkipToPrevious() { tvCmd("music".equals(tv.optString("kind")) ? "prev" : "back"); }
            @Override public void onFastForward() { tvCmd("fwd"); }
            @Override public void onRewind() { tvCmd("back"); }
            @Override public void onStop() { tvCmd("stop"); }
        });
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        phoneSession.setSessionActivity(open);
        tvSession.setSessionActivity(open);
    }

    @Override
    public int onStartCommand(Intent in, int flags, int startId) {
        String a = in == null ? null : in.getAction();
        if (ACT_PLAY.equals(a)) {
            goForeground(ID_PHONE, phoneNotification());     // (straight away: Android asks for it)
            try {
                JSONObject j = new JSONObject(in.getStringExtra("json"));
                play(j.optJSONArray("songs"), j.optInt("index"), j.optString("source"), j.optString("name"),
                        j.optDouble("start", 0));
            } catch (Exception e) {
                Neo.toast(this, "Couldn't play that here");
            }
        } else if (ACT_CMD.equals(a)) {
            cmd(in.getStringExtra("cmd"), in.getDoubleExtra("n", 0));
        } else if (ACT_TV.equals(a)) {
            tvCmd(in.getStringExtra("cmd"));
        } else if (ACT_WATCH.equals(a)) {
            watch(10 * 60_000);
        }
        if (!phoneActive() && !tvActive() && !watching()) maybeStop();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onDestroy() {
        self = null;
        releasePlayer();
        phoneSession.release();
        tvSession.release();
        netThread.quitSafely();
        lastPhone = new JSONObject();
        lastTv = new JSONObject();
        tell();
        super.onDestroy();
    }

    private boolean phoneActive() {
        return mp != null && songs.length() > 0;
    }

    private boolean tvActive() {
        return tv.optBoolean("on");
    }

    private boolean watching() {
        return SystemClock.elapsedRealtime() < watchUntil;
    }

    private void goForeground(int id, Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(id, n);
            foreground = true;
            fgId = id;
        } catch (Exception e) {     // (Android 12+ won't let it start from the background: just a notification)
            nm.notify(id, n);
        }
    }

    /** One of the two players went away: its notification goes, and the other one (if any) carries on. */
    private void drop(int id) {
        if (foreground && fgId == id) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foreground = false;
            if (id == ID_PHONE && tvActive()) showTv();
            else if (id == ID_TV && phoneActive()) changed();
        }
        nm.cancel(id);
    }

    private void maybeStop() {
        if (phoneActive() || tvActive() || watching()) return;
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        nm.cancel(ID_PHONE);
        nm.cancel(ID_TV);
        stopSelf();
    }

    // ============================================================ on this phone
    private void play(JSONArray list, int i, String src, String nm_, double start) {
        if (list == null || list.length() == 0) return;
        songs = list;
        index = Math.max(0, Math.min(i, list.length() - 1));
        source = src == null ? "" : src;
        name = nm_ == null ? "" : nm_;
        load((int) (start * 1000));
    }

    private void load(int startMs) {
        releasePlayer();
        JSONObject s = songs.optJSONObject(index);
        if (s == null) return;
        String url = Neo.raw(this, "/api/mraw/stream?id=" + android.net.Uri.encode(s.optString("id")));
        mp = new MediaPlayer();
        mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        prepared = false;
        wantPlay = true;
        seekTo = startMs;
        mp.setOnPreparedListener(p -> {
            prepared = true;
            if (seekTo > 0) p.seekTo(seekTo);
            seekTo = 0;
            if (wantPlay && takeFocus()) p.start();
            changed();
        });
        mp.setOnCompletionListener(p -> {
            if (index < songs.length() - 1) {
                index++;
                load(0);
            } else {
                wantPlay = false;
                changed();
            }
        });
        mp.setOnErrorListener((p, what, extra) -> {
            Neo.toast(this, "This phone couldn't play that song");
            if (index < songs.length() - 1) {
                index++;
                main.post(() -> load(0));
            }
            return true;
        });
        try {
            mp.setDataSource(url);
            mp.prepareAsync();
        } catch (Exception e) {
            Neo.toast(this, "Couldn't reach NeonMo for that song");
        }
        if (wifi == null) {
            WifiManager w = getApplicationContext().getSystemService(WifiManager.class);
            if (w != null) wifi = w.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "neohub:music");
        }
        if (wifi != null && !wifi.isHeld()) wifi.acquire();
        noisy(true);
        phoneSession.setActive(true);
        changed();
    }

    private void releasePlayer() {
        if (mp != null) {
            try {
                mp.release();
            } catch (Exception ignored) {
            }
            mp = null;
        }
        prepared = false;
    }

    private boolean playing() {
        try {
            return mp != null && prepared && mp.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    private int position() {
        try {
            return mp != null && prepared ? mp.getCurrentPosition() : seekTo;
        } catch (Exception e) {
            return 0;
        }
    }

    private int duration() {
        try {
            if (mp != null && prepared && mp.getDuration() > 0) return mp.getDuration();
        } catch (Exception ignored) {
        }
        JSONObject s = songs.optJSONObject(index);
        return s == null ? 0 : (int) (s.optDouble("duration", 0) * 1000);
    }

    /** play pause toggle next prev seek(n s) index(n) stop */
    void cmd(String c, double n) {
        if (c == null) return;
        if (!phoneActive() && !"stop".equals(c)) return;
        switch (c) {
            case "play":
                wantPlay = true;
                if (prepared && takeFocus()) mp.start();
                break;
            case "pause":
                wantPlay = false;
                if (playing()) mp.pause();
                break;
            case "toggle":
                cmd(playing() || (wantPlay && !prepared) ? "pause" : "play", 0);
                return;
            case "next":
                if (index < songs.length() - 1) {
                    index++;
                    load(0);
                }
                return;
            case "prev":
                if (position() > 4000 || index == 0) {
                    if (prepared) mp.seekTo(0);
                } else {
                    index--;
                    load(0);
                    return;
                }
                break;
            case "seek":
                if (prepared) mp.seekTo((int) (n * 1000));
                else seekTo = (int) (n * 1000);
                break;
            case "index":
                if (n >= 0 && n < songs.length()) {
                    index = (int) n;
                    load(0);
                }
                return;
            case "stop":
                releasePlayer();
                songs = new JSONArray();
                noisy(false);
                if (focus != null) am.abandonAudioFocusRequest(focus);
                if (wifi != null && wifi.isHeld()) wifi.release();
                phoneSession.setActive(false);
                changed();
                drop(ID_PHONE);
                maybeStop();
                return;
            default:
                return;
        }
        changed();
    }

    private boolean takeFocus() {
        if (focus == null) {
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setOnAudioFocusChangeListener(f -> {
                        if (f == AudioManager.AUDIOFOCUS_LOSS || f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                            boolean was = playing();
                            cmd("pause", 0);
                            if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) wantPlay = was;
                        } else if (f == AudioManager.AUDIOFOCUS_GAIN && wantPlay && prepared && !playing()) {
                            mp.start();
                            changed();
                        }
                    }, main).build();
        }
        return am.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    // headphones out: pause, like every music app
    private final BroadcastReceiver noisyRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            cmd("pause", 0);
        }
    };

    private void noisy(boolean on) {
        if (on == noisyOn) return;
        noisyOn = on;
        if (on) registerReceiver(noisyRx, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        else unregisterReceiver(noisyRx);
    }

    /** Something changed on this phone: the session, the notification, the page and the widgets hear. */
    private void changed() {
        JSONObject s = songs.optJSONObject(index);
        JSONObject st = new JSONObject();
        try {
            st.put("active", phoneActive());
            st.put("paused", !playing() && !(wantPlay && !prepared));
            st.put("time", position() / 1000.0);
            st.put("duration", duration() / 1000.0);
            st.put("index", index);
            st.put("count", songs.length());
            st.put("source", source);
            st.put("name", name);
            st.put("song", s == null ? new JSONObject() : s);
            st.put("songs", songs);
        } catch (Exception ignored) {
        }
        lastPhone = st;
        if (s != null) {
            phoneSession.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, s.optString("title"))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, s.optString("artist"))
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, s.optString("album"))
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, duration())
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, phoneArt)
                    .build());
            fetchArt(s.optString("cover"), true);
        }
        boolean on = playing() || (wantPlay && !prepared);
        phoneSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .setState(!phoneActive() ? PlaybackState.STATE_STOPPED
                                : on ? (prepared ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_BUFFERING)
                                : PlaybackState.STATE_PAUSED,
                        position(), on ? 1f : 0f)
                .build());
        if (phoneActive()) {
            Notification n = phoneNotification();
            if (!foreground) goForeground(ID_PHONE, n);
            else nm.notify(ID_PHONE, n);
        }
        tell();
    }

    private Notification phoneNotification() {
        JSONObject s = songs.optJSONObject(index);
        boolean on = playing() || (wantPlay && !prepared);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(s == null ? "NeoHub" : s.optString("title"))
                .setContentText(s == null ? "" : s.optString("artist"))
                .setSubText("On this phone")
                .setLargeIcon(phoneArt)
                .setOngoing(on)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE))
                .setDeleteIntent(pending(this, ACT_CMD, "stop", 0, 19))
                .addAction(act(R.drawable.ic_prev, "Previous", ACT_CMD, "prev", 11))
                .addAction(act(on ? R.drawable.ic_pause : R.drawable.ic_play, on ? "Pause" : "Play", ACT_CMD, "toggle", 12))
                .addAction(act(R.drawable.ic_next, "Next", ACT_CMD, "next", 13))
                .setStyle(new Notification.MediaStyle().setMediaSession(phoneSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }

    private Notification.Action act(int icon, String title, String action, String cmd, int code) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), title,
                pending(this, action, cmd, 0, code)).build();
    }

    private void fetchArt(String cover, boolean phone) {
        String url = Neo.raw(this, cover);
        if (url.equals(phone ? phoneArtFor : tvArtFor)) return;
        if (phone) phoneArtFor = url;
        else tvArtFor = url;
        net.post(() -> {
            Bitmap b = Neo.bitmap(url, 512);
            main.post(() -> {
                if (phone && url.equals(phoneArtFor)) {
                    phoneArt = b;
                    changed();
                } else if (!phone && url.equals(tvArtFor)) {
                    tvArt = b;
                    showTv();
                }
            });
        });
    }

    private void tell() {
        Listener l = listener;
        if (l != null) l.changed(lastPhone);
        Widgets.soon(this);
    }

    // ============================================================ on the TV
    private void watch(long ms) {
        watchUntil = Math.max(watchUntil, SystemClock.elapsedRealtime() + ms);
        net.removeCallbacks(poll);
        net.post(poll);
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            JSONObject t = readTv();
            main.post(() -> {
                boolean was = tvActive();
                tv = t;
                tvAt = SystemClock.elapsedRealtime();
                lastTv = t;
                if (tvActive()) {
                    watchUntil = Math.max(watchUntil, SystemClock.elapsedRealtime() + 10 * 60_000);
                    fetchArt(t.optString("cover"), false);
                    showTv();
                } else if (was) {
                    tvSession.setActive(false);
                    drop(ID_TV);
                    Widgets.soon(PlayerService.this);
                }
                if (watching() || tvActive()) net.postDelayed(poll, tvActive() ? 3000 : 6000);
                else maybeStop();
            });
        }
    };

    /** What plays on NeonMo now: a video (/api/state media) or the TV's music (neo-media). */
    private JSONObject readTv() {
        JSONObject t = new JSONObject();
        try {
            JSONObject s = Neo.get(this, "state", 4000);
            JSONObject m = s.optJSONObject("media");
            if (m != null && m.has("title")) {
                t.put("on", true);
                t.put("kind", "video");
                t.put("title", m.optString("title"));
                t.put("sub", m.optString("where", m.optString("sub")));
                t.put("time", m.optDouble("time", 0));
                t.put("dur", m.optDouble("dur", 0));
                t.put("playing", m.optBoolean("playing", true));
                String path = m.optString("path");
                String yt = youtubeId(path);
                if (!yt.isEmpty()) t.put("cover", "https://i.ytimg.com/vi/" + yt + "/mqdefault.jpg");
                return t;
            }
            JSONObject mu = Neo.get(this, "m/music/state", 4000);
            if (mu.optBoolean("playing")) {
                JSONObject song = mu.optJSONObject("song");
                if (song == null) song = new JSONObject();
                t.put("on", true);
                t.put("kind", "music");
                t.put("title", song.optString("title"));
                t.put("sub", song.optString("artist"));
                t.put("time", mu.optDouble("time", 0));
                t.put("dur", song.optDouble("duration", 0));
                t.put("playing", !mu.optBoolean("paused"));
                t.put("cover", song.optString("cover"));
            }
        } catch (Exception ignored) {
        }
        return t;
    }

    static String youtubeId(String url) {
        if (url == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:youtu\\.be/|[?&]v=|/shorts/|/live/|/embed/)([A-Za-z0-9_-]{6,20})").matcher(url);
        return m.find() ? m.group(1) : "";
    }

    private void showTv() {
        if (!tvActive()) return;
        boolean music = "music".equals(tv.optString("kind"));
        boolean on = tv.optBoolean("playing");
        long dur = (long) (tv.optDouble("dur", 0) * 1000);
        long pos = (long) (tv.optDouble("time", 0) * 1000);
        tvSession.setActive(true);
        tvSession.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, tv.optString("title"))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, tv.optString("sub"))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, dur)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, tvArt)
                .build());
        tvSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | (music ? 0 : PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND))
                .setState(on ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos, on ? 1f : 0f,
                        SystemClock.elapsedRealtime())
                .build());
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_tv)
                .setContentTitle(tv.optString("title"))
                .setContentText(tv.optString("sub"))
                .setSubText("On the TV")
                .setLargeIcon(tvArt)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(PendingIntent.getActivity(this, 2, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE));
        if (music) {
            b.addAction(act(R.drawable.ic_prev, "Previous", ACT_TV, "prev", 21))
             .addAction(act(on ? R.drawable.ic_pause : R.drawable.ic_play, on ? "Pause" : "Play", ACT_TV, "toggle", 22))
             .addAction(act(R.drawable.ic_next, "Next", ACT_TV, "next", 23))
             .addAction(act(R.drawable.ic_stop, "Stop", ACT_TV, "stop", 24));
        } else {
            b.addAction(act(R.drawable.ic_back10, "Back 10 s", ACT_TV, "back", 21))
             .addAction(act(on ? R.drawable.ic_pause : R.drawable.ic_play, on ? "Pause" : "Play", ACT_TV, "toggle", 22))
             .addAction(act(R.drawable.ic_fwd10, "Ahead 10 s", ACT_TV, "fwd", 23))
             .addAction(act(R.drawable.ic_stop, "Stop", ACT_TV, "stop", 24));
        }
        b.setStyle(new Notification.MediaStyle().setMediaSession(tvSession.getSessionToken())
                .setShowActionsInCompactView(0, 1, 2));
        Notification n = b.build();
        if (!foreground) goForeground(ID_TV, n);
        else nm.notify(ID_TV, n);
        Widgets.soon(this);
    }

    /** A button for the TV: Mo's media buttons for a video, its music player's for TV music. */
    void tvCmd(String c) {
        if (c == null) return;
        boolean music = "music".equals(tv.optString("kind"));
        // straight away on screen, then the TV's own answer
        if ("toggle".equals(c)) {
            try {
                tv.put("playing", !tv.optBoolean("playing"));
            } catch (Exception ignored) {
            }
            showTv();
        }
        net.post(() -> {
            try {
                if (music) {
                    String m = "toggle".equals(c) ? "pause" : c;
                    if ("back".equals(c)) m = "seek&by=-10";
                    if ("fwd".equals(c)) m = "seek&by=10";
                    Neo.get(this, "m/music/cmd?cmd=" + m, 6000);
                } else {
                    JSONObject b = new JSONObject();
                    switch (c) {
                        case "back": b.put("cmd", "seek").put("n", -10); break;
                        case "fwd": b.put("cmd", "seek").put("n", 10); break;
                        case "next": b.put("cmd", "seek").put("n", 30); break;
                        case "prev": b.put("cmd", "seek").put("n", -30); break;
                        case "stop": b.put("cmd", "stop"); break;
                        default: b.put("cmd", "playpause");
                    }
                    Neo.post(this, "media", b, 6000);
                }
            } catch (Exception e) {
                Neo.toast(this, "The TV didn't answer");
            }
            net.removeCallbacks(poll);
            net.postDelayed(poll, 700);
        });
        watch(10 * 60_000);
    }
}
