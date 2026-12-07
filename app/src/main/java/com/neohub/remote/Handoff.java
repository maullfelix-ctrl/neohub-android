package com.neohub.remote;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;

import org.json.JSONObject;

import java.util.List;

/**
 * Send to TV: what's playing on the phone (any app) goes to NeonMo, which picks it up at the
 * same spot. The phone stops right away; if NeonMo can't play it, the phone carries on.
 */
final class Handoff {
    private static volatile boolean busy;

    private Handoff() {}

    /** Returns false when notification access is missing (the caller opens the setting). */
    static boolean send(Context c) {
        if (!Neo.hasAccess(c)) {
            Neo.toast(c, "Turn on NeoHub in Notification access first - that's how it sees what's playing");
            return false;
        }
        if (busy) {
            Neo.toast(c, "Already sending to the TV…");
            return true;
        }
        MediaController ctl = playing(c);
        if (ctl == null) {
            Neo.toast(c, "Nothing is playing on your phone");
            return true;
        }
        MediaMetadata md = ctl.getMetadata();
        PlaybackState ps = ctl.getPlaybackState();
        String title = text(md, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        String artist = text(md, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
                MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        String album = text(md, MediaMetadata.METADATA_KEY_ALBUM);
        String uri = text(md, MediaMetadata.METADATA_KEY_MEDIA_URI);
        long dur = md == null ? 0 : md.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long pos = 0;
        boolean wasPlaying = false;
        if (ps != null) {
            pos = ps.getPosition();
            wasPlaying = ps.getState() == PlaybackState.STATE_PLAYING;
            if (wasPlaying && ps.getLastPositionUpdateTime() > 0) {
                pos += (long) ((SystemClock.elapsedRealtime() - ps.getLastPositionUpdateTime()) * ps.getPlaybackSpeed());
            }
        }
        if (title.isEmpty()) {
            Neo.toast(c, "Your phone's player didn't say what's playing");
            return true;
        }
        final JSONObject body = new JSONObject();
        try {
            body.put("title", title);
            body.put("artist", artist);
            body.put("album", album);
            body.put("position_ms", Math.max(0, pos));
            body.put("duration_ms", dur);
            body.put("package", ctl.getPackageName());
            body.put("sent", System.currentTimeMillis() / 1000.0);
            if (uri.startsWith("http")) body.put("url", uri);
        } catch (Exception ignored) {
        }
        final boolean resume = wasPlaying;
        final Context app = c.getApplicationContext();
        if (resume) ctl.getTransportControls().pause();         // it stops on the phone right away
        Neo.toast(c, "Sending " + title + " to the TV…");
        busy = true;
        new Thread(() -> {
            String msg;
            boolean ok = false;
            try {
                JSONObject r = Neo.post(app, "handoff", body, 80000);
                ok = r.optBoolean("ok", false);
                msg = r.optString("message", ok ? "On the TV" : "It didn't work");
            } catch (Exception e) {
                msg = e.getMessage() == null ? "Couldn't reach NeonMo" : e.getMessage();
            }
            if (ok) {
                Neo.toast(app, "On the TV: " + msg);
            } else {
                if (resume) ctl.getTransportControls().play();  // carries on where it was
                Neo.toast(app, "Couldn't send it: " + msg + " - still on your phone");
            }
            busy = false;
        }, "neo-handoff").start();
        return true;
    }

    /** The session that's playing; else the most recent one with something loaded. */
    private static MediaController playing(Context c) {
        MediaSessionManager m = c.getSystemService(MediaSessionManager.class);
        if (m == null) return null;
        List<MediaController> list;
        try {
            list = m.getActiveSessions(new ComponentName(c, NeoListener.class));
        } catch (SecurityException e) {
            return null;
        }
        MediaController fallback = null;
        for (MediaController mc : list) {
            if (mc.getPackageName().equals(c.getPackageName())) continue;
            PlaybackState ps = mc.getPlaybackState();
            if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING && mc.getMetadata() != null) return mc;
            if (fallback == null && mc.getMetadata() != null) fallback = mc;
        }
        return fallback;
    }

    private static String text(MediaMetadata md, String... keys) {
        if (md == null) return "";
        for (String k : keys) {
            CharSequence v = md.getText(k);
            if (v != null && v.length() > 0) return v.toString().trim();
        }
        return "";
    }
}
