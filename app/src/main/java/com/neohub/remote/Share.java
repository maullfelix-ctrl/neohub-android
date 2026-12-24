package com.neohub.remote;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Links to the TV: play now (/api/cast) or line up (/api/queue), from Share or a copied link. */
final class Share {
    private Share() {}

    private static final Pattern URL_RE = Pattern.compile("https?://[^\\s<>\"']+");

    /** The first web address in some shared or copied text, or "". */
    static String link(String text) {
        if (text == null) return "";
        Matcher m = URL_RE.matcher(text);
        if (!m.find()) return "";
        return m.group().replaceAll("[.,);\\]]+$", "");
    }

    /** A YouTube video's own title and channel (YouTube's public oEmbed; no account): {"", ""} if not. */
    static String[] title(String url) {
        String id = PlayerService.youtubeId(url);
        if (id.isEmpty()) return new String[]{"", ""};
        try {
            HttpURLConnection h = (HttpURLConnection) new URL("https://www.youtube.com/oembed?format=json&url="
                    + URLEncoder.encode("https://www.youtube.com/watch?v=" + id, "UTF-8")).openConnection();
            h.setConnectTimeout(4000);
            h.setReadTimeout(5000);
            if (h.getResponseCode() != 200) return new String[]{"", ""};
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = h.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            JSONObject j = new JSONObject(out.toString("UTF-8"));
            return new String[]{j.optString("title"), j.optString("author_name")};
        } catch (Exception e) {
            return new String[]{"", ""};
        }
    }

    /** Up next: adds it (its YouTube title looked up first) and says where it is in the line. */
    static void queue(Context app, String link, String sharedTitle) {
        Neo.toast(app, "Adding it to Up next…");
        new Thread(() -> {
            try {
                String[] t = title(link);
                String name = !t[0].isEmpty() ? t[0] : sharedTitle == null ? "" : sharedTitle;
                JSONObject b = new JSONObject().put("op", "add").put("url", link).put("title", name).put("sub", t[1]);
                JSONObject r = Neo.post(app, "queue", b, 20000);
                if (r.optBoolean("ok")) {
                    JSONArray q = r.optJSONArray("queue");
                    String where = q == null ? "" : " · #" + q.length();
                    Neo.toast(app, "Added to Up next" + where + (name.isEmpty() ? "" : "\n" + name));
                } else {
                    Neo.toast(app, "Couldn't add it: " + r.optString("message", "NeonMo said no"));
                }
            } catch (Exception e) {
                Neo.toast(app, "Couldn't reach NeonMo: " + e.getMessage());
            }
            Widgets.refresh(app);
        }, "neo-queue").start();
    }

    /** Play now on the TV (YouTube, a video page, music, any page). */
    static void play(Context app, String text) {
        Neo.toast(app, "Sending it to the TV…");
        new Thread(() -> {
            try {
                JSONObject b = new JSONObject().put("url", text);
                String[] t = title(link(text));
                if (!t[0].isEmpty()) b.put("title", t[0]);
                JSONObject r = Neo.post(app, "cast", b, 80000);
                Neo.toast(app, (r.optBoolean("ok") ? "On the TV: " : "Couldn't: ") + r.optString("message", ""));
            } catch (Exception e) {
                Neo.toast(app, "Couldn't reach NeonMo: " + e.getMessage());
            }
            PlayerService.send(app, PlayerService.ACT_WATCH, null, 0, null);
        }, "neo-share").start();
    }
}
