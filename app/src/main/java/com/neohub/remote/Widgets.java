package com.neohub.remote;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * NeoHub's home screen widgets. They take your phone's own colors (Material You, Android 12+) and
 * change with their size:
 *
 *   Music   one row (4x1): cover, song, previous / play / next. Smaller: cover + play.
 *   Now     now playing (4x2): big cover, song or video, time, controls. Smaller: the one row.
 *   Remote  D-pad, OK, Back, Home, TV power (2x2). Wider: + volume and Guide. Flatter: volume only.
 *   UpNext  what's lined up for the TV, + Copied link, Pause / Resume, Next (2x2). Smaller: + Copied link.
 *   Apps    the TV's first apps (4x1), and fewer as it gets narrower.
 *
 * "Now playing" is this phone's music if it plays, else a video on the TV, else the TV's music.
 */
final class Widgets {
    private Widgets() {}

    public static class Music extends Base {}
    public static class Now extends Base {}
    public static class Remote extends Base {}
    public static class UpNext extends Base {}
    public static class Apps extends Base {}

    public abstract static class Base extends AppWidgetProvider {
        @Override
        public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
            refresh(c);
        }

        @Override
        public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle o) {
            refresh(c);
        }

        @Override
        public void onEnabled(Context c) {
            PlayerService.send(c, PlayerService.ACT_WATCH, null, 0, null);
        }
    }

    // ------------------------------------------------------------ when to redraw
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context appCtx;
    private static final Runnable later = () -> refresh(appCtx);

    /** Redraw in a moment (many changes in a row become one). */
    static void soon(Context c) {
        appCtx = c.getApplicationContext();
        main.removeCallbacks(later);
        main.postDelayed(later, 400);
    }

    private static volatile boolean busy;
    private static JSONArray appsCache;
    private static long appsAt;
    private static final Map<String, Bitmap> art = new HashMap<>();

    static void refresh(Context c0) {
        if (c0 == null) return;
        final Context c = c0.getApplicationContext();
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        final int[] music = ids(c, m, Music.class), now = ids(c, m, Now.class), remote = ids(c, m, Remote.class),
                up = ids(c, m, UpNext.class), apps = ids(c, m, Apps.class);
        if (music.length + now.length + remote.length + up.length + apps.length == 0 || busy) return;
        busy = true;
        new Thread(() -> {
            try {
                Data d = read(c, apps.length > 0);
                for (int id : music) m.updateAppWidget(id, views(c, m, id, "music", d));
                for (int id : now) m.updateAppWidget(id, views(c, m, id, "now", d));
                for (int id : remote) m.updateAppWidget(id, views(c, m, id, "remote", d));
                for (int id : up) m.updateAppWidget(id, views(c, m, id, "upnext", d));
                for (int id : apps) m.updateAppWidget(id, views(c, m, id, "apps", d));
            } catch (Exception ignored) {
            } finally {
                busy = false;
            }
        }, "neo-widgets").start();
    }

    private static int[] ids(Context c, AppWidgetManager m, Class<?> k) {
        return m.getAppWidgetIds(new ComponentName(c, k));
    }

    // ------------------------------------------------------------ what they show
    static final class Data {
        boolean ready, on, paused, phone, music;
        String where = "", title = "", sub = "", cover = "";
        double time, dur;
        Bitmap art;
        int volume = -1;
        JSONArray queue = new JSONArray();
        int queueCount;
        boolean queuePaused;
        JSONArray apps = new JSONArray();
    }

    private static Data read(Context c, boolean wantApps) {
        Data d = new Data();
        d.ready = Neo.ready(c);
        JSONObject ph = PlayerService.phoneState();
        if (ph.optBoolean("active")) {
            JSONObject s = ph.optJSONObject("song");
            if (s == null) s = new JSONObject();
            d.on = true;
            d.phone = true;
            d.music = true;
            d.where = "On this phone";
            d.title = s.optString("title");
            d.sub = s.optString("artist");
            d.cover = Neo.raw(c, s.optString("cover"));
            d.paused = ph.optBoolean("paused");
            d.time = ph.optDouble("time", 0);
            d.dur = ph.optDouble("duration", 0);
        }
        if (!d.ready) return d;
        try {
            JSONObject s = Neo.get(c, "state", 4000);
            JSONObject v = s.optJSONObject("volume");
            if (v != null && v.has("level")) d.volume = v.optInt("level", -1);
            d.queue = s.optJSONArray("queue") == null ? new JSONArray() : s.optJSONArray("queue");
            d.queueCount = s.optInt("queue_count", d.queue.length());
            d.queuePaused = s.optBoolean("queue_paused");
            JSONObject m = s.optJSONObject("media");
            if (!d.on && m != null && m.has("title")) {
                d.on = true;
                d.where = "On the TV" + (m.optString("where").isEmpty() ? "" : " · " + m.optString("where"));
                d.title = m.optString("title");
                d.sub = m.optString("sub");
                d.paused = !m.optBoolean("playing", true);
                d.time = m.optDouble("time", 0);
                d.dur = m.optDouble("dur", 0);
                String yt = PlayerService.youtubeId(m.optString("path"));
                if (!yt.isEmpty()) d.cover = "https://i.ytimg.com/vi/" + yt + "/mqdefault.jpg";
            }
            if (!d.on) {
                JSONObject mu = Neo.get(c, "m/music/state", 4000);
                if (mu.optBoolean("playing")) {
                    JSONObject song = mu.optJSONObject("song");
                    if (song == null) song = new JSONObject();
                    d.on = true;
                    d.music = true;
                    d.where = "On the TV";
                    d.title = song.optString("title");
                    d.sub = song.optString("artist");
                    d.cover = Neo.raw(c, song.optString("cover"));
                    d.paused = mu.optBoolean("paused");
                    d.time = mu.optDouble("time", 0);
                    d.dur = song.optDouble("duration", 0);
                }
            }
            if (wantApps) {
                if (appsCache == null || System.currentTimeMillis() - appsAt > 15 * 60_000) {
                    JSONArray rows = Neo.get(c, "apps", 5000).optJSONArray("rows");
                    JSONArray list = new JSONArray();
                    for (int r = 0; rows != null && r < rows.length() && list.length() < 5; r++) {
                        JSONArray a = rows.getJSONObject(r).optJSONArray("apps");
                        for (int i = 0; a != null && i < a.length() && list.length() < 5; i++) list.put(a.get(i));
                    }
                    appsCache = list;
                    appsAt = System.currentTimeMillis();
                }
                d.apps = appsCache;
            }
        } catch (Exception ignored) {
        }
        if (!d.cover.isEmpty()) {
            Bitmap b = art.get(d.cover);
            if (b == null) {
                b = Neo.bitmap(d.cover, 400);
                if (b != null) {
                    if (art.size() > 6) art.clear();
                    art.put(d.cover, b);
                }
            }
            d.art = b;
        }
        return d;
    }

    // ------------------------------------------------------------ drawing, by size
    private static RemoteViews views(Context c, AppWidgetManager m, int id, String kind, Data d) {
        String[][] sizes;     // {min width dp, min height dp, layout}
        switch (kind) {
            case "music": sizes = new String[][]{{"110", "40", "music_small"}, {"230", "40", "music_row"}}; break;
            case "now": sizes = new String[][]{{"110", "40", "music_small"}, {"230", "40", "music_row"}, {"230", "100", "now"}}; break;
            case "remote": sizes = new String[][]{{"110", "40", "remote_vol"}, {"110", "100", "remote"}, {"230", "100", "remote_big"}}; break;
            case "upnext": sizes = new String[][]{{"110", "40", "upnext_small"}, {"110", "100", "upnext"}}; break;
            default: sizes = new String[][]{{"110", "40", "apps2"}, {"170", "40", "apps3"}, {"230", "40", "apps5"}};
        }
        if (Build.VERSION.SDK_INT >= 31) {
            Map<SizeF, RemoteViews> map = new HashMap<>();
            for (String[] s : sizes) map.put(new SizeF(Float.parseFloat(s[0]), Float.parseFloat(s[1])), build(c, s[2], d));
            return new RemoteViews(map);
        }
        Bundle o = m.getAppWidgetOptions(id);
        int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250);
        int h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110);
        String pick = sizes[0][2];
        for (String[] s : sizes) if (w >= Integer.parseInt(s[0]) && h >= Integer.parseInt(s[1])) pick = s[2];
        return build(c, pick, d);
    }

    private static RemoteViews build(Context c, String layout, Data d) {
        switch (layout) {
            case "music_small": return media(c, R.layout.w_music_small, d, false);
            case "music_row": return media(c, R.layout.w_music_row, d, true);
            case "now": return media(c, R.layout.w_now, d, true);
            case "remote_vol": return remote(c, R.layout.w_remote_vol, d);
            case "remote": return remote(c, R.layout.w_remote, d);
            case "remote_big": return remote(c, R.layout.w_remote_big, d);
            case "upnext_small": return upnext(c, R.layout.w_upnext_small, d, false);
            case "upnext": return upnext(c, R.layout.w_upnext, d, true);
            case "apps2": return apps(c, d, 2);
            case "apps3": return apps(c, d, 3);
            default: return apps(c, d, 5);
        }
    }

    private static PendingIntent openApp(Context c) {
        return PendingIntent.getActivity(c, 900, new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE);
    }

    /** A Mo button from a widget (WidgetActions does it). */
    private static PendingIntent mo(Context c, String what, String arg) {
        Intent i = new Intent(c, WidgetActions.class).setAction("neo.widget." + what).putExtra("arg", arg);
        return PendingIntent.getBroadcast(c, (what + "/" + arg).hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** A media button: this phone's player, or the TV's. */
    private static PendingIntent media(Context c, Data d, String cmd, int code) {
        if (d.phone) return PlayerService.pending(c, PlayerService.ACT_CMD, cmd, 0, 500 + code);
        String tv = cmd.equals("toggle") ? "toggle" : d.music ? cmd : (cmd.equals("next") ? "fwd" : "back");
        return PlayerService.pending(c, PlayerService.ACT_TV, tv, 0, 600 + code);
    }

    private static RemoteViews media(Context c, int layout, Data d, boolean full) {
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        v.setOnClickPendingIntent(R.id.root, openApp(c));
        v.setOnClickPendingIntent(R.id.art, openApp(c));
        if (d.art != null) v.setImageViewBitmap(R.id.art, d.art);
        else v.setImageViewResource(R.id.art, d.on && !d.music ? R.drawable.ic_tv : R.drawable.ic_note);
        v.setImageViewResource(R.id.play, d.on && !d.paused ? R.drawable.ic_pause : R.drawable.ic_play);
        if (d.on) v.setOnClickPendingIntent(R.id.play, media(c, d, "toggle", 1));
        else v.setOnClickPendingIntent(R.id.play, openApp(c));
        if (!full) return v;
        v.setTextViewText(R.id.where, !d.ready ? "NeoHub" : d.on ? d.where : "Nothing playing");
        v.setTextViewText(R.id.title, !d.ready ? "Open NeoHub to pair it" : d.on ? d.title : "Pick some music");
        v.setTextViewText(R.id.sub, d.on ? d.sub : "Tap to open NeoHub");
        // a video: back / ahead 10 s; music: previous / next
        boolean video = d.on && !d.music;
        v.setImageViewResource(R.id.prev, video ? R.drawable.ic_back10 : R.drawable.ic_prev);
        v.setImageViewResource(R.id.next, video ? R.drawable.ic_fwd10 : R.drawable.ic_next);
        v.setOnClickPendingIntent(R.id.prev, d.on ? media(c, d, "prev", 2) : openApp(c));
        v.setOnClickPendingIntent(R.id.next, d.on ? media(c, d, "next", 3) : openApp(c));
        if (layout == R.layout.w_now) {
            v.setProgressBar(R.id.progress, 1000, d.dur > 0 ? (int) (1000 * Math.min(1, d.time / d.dur)) : 0, false);
        }
        return v;
    }

    private static RemoteViews remote(Context c, int layout, Data d) {
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        if (layout == R.layout.w_remote_vol) {
            v.setTextViewText(R.id.vol, d.volume >= 0 ? String.valueOf(d.volume) : "–");
        } else {
            v.setOnClickPendingIntent(R.id.up, mo(c, "press", "up"));
            v.setOnClickPendingIntent(R.id.down, mo(c, "press", "down"));
            v.setOnClickPendingIntent(R.id.left, mo(c, "press", "left"));
            v.setOnClickPendingIntent(R.id.right, mo(c, "press", "right"));
            v.setOnClickPendingIntent(R.id.ok, mo(c, "press", "a"));
            v.setOnClickPendingIntent(R.id.back, mo(c, "press", "b"));
            v.setOnClickPendingIntent(R.id.home, mo(c, "press", "home"));
            v.setOnClickPendingIntent(R.id.power, mo(c, "tvpower", ""));
        }
        if (layout != R.layout.w_remote) {
            v.setOnClickPendingIntent(R.id.voldown, mo(c, "volume", "-5"));
            v.setOnClickPendingIntent(R.id.volup, mo(c, "volume", "5"));
        }
        if (layout == R.layout.w_remote_big) v.setOnClickPendingIntent(R.id.guide, mo(c, "press", "guide"));
        return v;
    }

    private static RemoteViews upnext(Context c, int layout, Data d, boolean full) {
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        int n = d.queueCount;
        v.setTextViewText(R.id.where, n == 0 ? "Up next" : "Up next · " + n + (d.queuePaused ? " · paused" : " waiting"));
        v.setOnClickPendingIntent(R.id.paste, PendingIntent.getActivity(c, 901,
                new Intent(c, ClipActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE));
        v.setOnClickPendingIntent(R.id.root, openApp(c));
        if (!full) return v;
        JSONObject first = d.queue.optJSONObject(0), second = d.queue.optJSONObject(1);
        v.setTextViewText(R.id.title, first == null ? "Nothing lined up" : title(first));
        v.setTextViewText(R.id.sub, second == null ? (first == null ? "Share a video to NeoHub, or copy a link" : "")
                : "then: " + title(second));
        v.setViewVisibility(R.id.row, n > 0 ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.pause, d.queuePaused ? "Resume" : "Pause");
        v.setOnClickPendingIntent(R.id.pause, mo(c, "queue", d.queuePaused ? "resume" : "pause"));
        v.setOnClickPendingIntent(R.id.next, mo(c, "queue", "next"));
        return v;
    }

    private static String title(JSONObject q) {
        String t = q.optString("title");
        return t.isEmpty() ? q.optString("url") : t;
    }

    private static final int[] SLOT = {R.id.app0, R.id.app1, R.id.app2, R.id.app3, R.id.app4};
    private static final int[] ICON = {R.id.icon0, R.id.icon1, R.id.icon2, R.id.icon3, R.id.icon4};
    private static final int[] NAME = {R.id.name0, R.id.name1, R.id.name2, R.id.name3, R.id.name4};

    /** The TV's first apps, and "TV off" in the last place. */
    private static RemoteViews apps(Context c, Data d, int slots) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.w_apps);
        for (int i = 0; i < 5; i++) {
            boolean last = i == slots - 1;
            if (i >= slots) {
                v.setViewVisibility(SLOT[i], View.GONE);
                continue;
            }
            v.setViewVisibility(SLOT[i], View.VISIBLE);
            if (last) {
                v.setTextViewText(ICON[i], "⏻");
                v.setTextViewText(NAME[i], "TV power");
                v.setOnClickPendingIntent(SLOT[i], mo(c, "tvpower", ""));
                continue;
            }
            JSONObject a = d.apps.optJSONObject(i);
            String name = a == null ? "" : a.optString("name");
            v.setTextViewText(ICON[i], initials(name));
            v.setTextViewText(NAME[i], name.isEmpty() ? "NeoHub" : name);
            v.setOnClickPendingIntent(SLOT[i], name.isEmpty() ? openApp(c) : mo(c, "launch", name));
        }
        return v;
    }

    private static String initials(String name) {
        if (name == null || name.trim().isEmpty()) return "•";
        String[] w = name.trim().split("[\\s+]+");
        if (w.length > 1 && !w[1].isEmpty() && Character.isLetterOrDigit(w[1].charAt(0)))
            return ("" + w[0].charAt(0) + w[1].charAt(0)).toUpperCase();
        return name.trim().substring(0, Math.min(2, name.trim().length())).toUpperCase();
    }
}
