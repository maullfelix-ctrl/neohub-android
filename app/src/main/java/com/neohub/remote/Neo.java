package com.neohub.remote;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Where NeonMo is, this phone's key, and talking to it (neo-remote on port 8780). */
final class Neo {
    static final int PORT = 8780;
    private static final String PREFS = "neo";

    private Neo() {}

    /** The home-screen icon follows this phone's look: icon A, or the JaCenta one. Only changes what's
     *  needed (some home screens briefly drop the icon when it changes). */
    static boolean applyIcon(Context c, boolean jacenta) {
        String want = jacenta ? "jacenta" : "neon";
        if (want.equals(prefs(c).getString("iconLook", "neon"))) return false;
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            ComponentName on = new ComponentName(c, "com.neohub.remote." + (jacenta ? "LaunchJc" : "LaunchNeon"));
            ComponentName off = new ComponentName(c, "com.neohub.remote." + (jacenta ? "LaunchNeon" : "LaunchJc"));
            pm.setComponentEnabledSetting(on, android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP);
            pm.setComponentEnabledSetting(off, android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP);
            prefs(c).edit().putString("iconLook", want).apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** "192.168.1.209:8780" or "" when not set up yet. */
    static String address(Context c) {
        return prefs(c).getString("address", "");
    }

    static void setAddress(Context c, String a) {
        prefs(c).edit().putString("address", a == null ? "" : a.trim()).apply();
    }

    static String key(Context c) {
        return prefs(c).getString("key", "");
    }

    static void setKey(Context c, String k) {
        prefs(c).edit().putString("key", k == null ? "" : k).apply();
    }

    static String base(Context c) {
        String a = address(c);
        return a.isEmpty() ? "" : "http://" + a;
    }

    // ------------------------------------------------------------ HTTP
    static JSONObject get(Context c, String path, int timeoutMs) throws Exception {
        return call(c, "GET", path, null, timeoutMs);
    }

    static JSONObject post(Context c, String path, JSONObject body, int timeoutMs) throws Exception {
        return call(c, "POST", path, body, timeoutMs);
    }

    private static long reachedAt;

    private static JSONObject call(Context c, String method, String path, JSONObject body, int timeoutMs)
            throws Exception {
        try {
            return call1(c, method, path, body, timeoutMs);
        } catch (java.io.IOException e) {
            // NeonMo didn't answer at its address: maybe the phone left home (Tailscale) or came back
            if (System.currentTimeMillis() - reachedAt < 30_000) throw e;
            String before = address(c);
            String now = reach(c);
            if (now.isEmpty() || now.equals(before)) throw e;
            return call1(c, method, path, body, timeoutMs);
        }
    }

    private static JSONObject call1(Context c, String method, String path, JSONObject body, int timeoutMs)
            throws Exception {
        String base = base(c);
        if (base.isEmpty()) throw new Exception("NeoHub isn't set up on this phone yet");
        HttpURLConnection h = (HttpURLConnection) new URL(base + "/api/" + path).openConnection();
        h.setRequestMethod(method);
        h.setConnectTimeout(Math.min(timeoutMs, 4000));
        h.setReadTimeout(timeoutMs);
        h.setRequestProperty("X-Neo-Phone", key(c));
        if (body != null) {
            byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = h.getOutputStream()) {
                o.write(data);
            }
        }
        int code = h.getResponseCode();
        if (code == 401) throw new Exception("This phone isn't paired - open NeoHub and pair it");
        InputStream in = code >= 400 ? h.getErrorStream() : h.getInputStream();
        String text = in == null ? "{}" : read(in);
        h.disconnect();
        return new JSONObject(text.isEmpty() ? "{}" : text);
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    /** True when http://addr/api/hello answers as NeoHub. */
    static boolean hello(String addr, int timeoutMs) {
        return helloHost(addr, timeoutMs) != null;
    }

    /** NeonMo's own name (its hostname) when http://addr/api/hello answers as NeoHub, else null. */
    static String helloHost(String addr, int timeoutMs) {
        try {
            HttpURLConnection h = (HttpURLConnection) new URL("http://" + addr + "/api/hello").openConnection();
            h.setConnectTimeout(timeoutMs);
            h.setReadTimeout(timeoutMs);
            if (h.getResponseCode() != 200) return null;
            JSONObject j = new JSONObject(read(h.getInputStream()));
            h.disconnect();
            return j.optBoolean("neohub", false) ? j.optString("host", "neonmo") : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------ home Wi-Fi or Tailscale
    /** The NeonMo this phone is paired with (its hostname): the same one at another address keeps its key. */
    static String moHost(Context c) {
        return prefs(c).getString("moHost", "");
    }

    static void setMoHost(Context c, String h) {
        prefs(c).edit().putString("moHost", h == null ? "" : h).apply();
    }

    /** Every address NeonMo told us it answers at (home Wi-Fi first, then Tailscale), from /api/where. */
    static List<String> alternates(Context c) {
        List<String> out = new ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(prefs(c).getString("alts", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Ask NeonMo for its addresses and keep them (call it off the main thread, once connected). */
    static void learn(Context c) {
        try {
            JSONObject w = get(c, "where", 6000);
            org.json.JSONArray a = w.optJSONArray("addresses");
            if (a != null && a.length() > 0) prefs(c).edit().putString("alts", a.toString()).apply();
            String host = helloHost(address(c), 3000);
            if (host != null) setMoHost(c, host);
        } catch (Exception ignored) {
        }
    }

    private static boolean homeAddress(String a) {
        return a.startsWith("192.168.") || a.startsWith("10.") || a.matches("^172\\.(1[6-9]|2\\d|3[01])\\..*")
                || a.contains(".local");
    }

    /**
     * The address NeonMo answers at right now: its home Wi-Fi ones first (quick), then Tailscale, and
     * the app switches to it (keeping its key: same NeonMo). "" if none answers. Off the main thread.
     */
    static String reach(Context c) {
        reachedAt = System.currentTimeMillis();
        List<String> order = new ArrayList<>();
        String saved = address(c);
        List<String> all = new ArrayList<>(alternates(c));
        if (!saved.isEmpty() && !all.contains(saved)) all.add(0, saved);
        for (String a : all) if (homeAddress(a)) order.add(a);        // home Wi-Fi first
        for (String a : all) if (!homeAddress(a)) order.add(a);       // then Tailscale
        String mine = moHost(c);
        for (String a : order) {
            String host = helloHost(a, homeAddress(a) ? 900 : 3000);
            if (host != null && (mine.isEmpty() || mine.equals(host))) {
                if (!a.equals(saved)) setAddress(c, a);
                return a;
            }
        }
        return "";
    }

    // ------------------------------------------------------------ finding NeonMo on the Wi-Fi
    /** The address that answers, or "" (slow: call it off the main thread). */
    static String find(Context c) {
        String saved = address(c);
        if (!saved.isEmpty() && hello(saved, 1500)) return saved;
        String known = reach(c);                                          // home Wi-Fi or Tailscale
        if (!known.isEmpty()) return known;
        if (hello("neonmo.local:" + PORT, 1500)) return "neonmo.local:" + PORT;
        String prefix = lanPrefix(c);
        if (prefix == null) return "";
        AtomicReference<String> hit = new AtomicReference<>("");
        ExecutorService pool = Executors.newFixedThreadPool(48);
        for (int i = 1; i < 255; i++) {
            final String addr = prefix + i + ":" + PORT;
            pool.execute(() -> {
                if (hit.get().isEmpty() && hello(addr, 600)) hit.compareAndSet("", addr);
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(15, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        pool.shutdownNow();
        return hit.get();
    }

    /** "192.168.1." for the phone's Wi-Fi, or null. */
    static String lanPrefix(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm == null) return null;
        Network n = cm.getActiveNetwork();
        LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
        if (lp == null) return null;
        List<LinkAddress> all = new ArrayList<>(lp.getLinkAddresses());
        for (LinkAddress la : all) {
            if (la.getAddress() instanceof Inet4Address) {
                String ip = la.getAddress().getHostAddress();
                return ip.substring(0, ip.lastIndexOf('.') + 1);
            }
        }
        return null;
    }

    /** A song or cover from NeonMo with this phone's key on it (Mo checks it): "" when there's no path. */
    static String raw(Context c, String path) {
        if (path == null || path.isEmpty()) return "";
        if (path.startsWith("http")) return path;
        try {
            return base(c) + path + (path.contains("?") ? "&" : "?") + "k=" + java.net.URLEncoder.encode(key(c), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** A picture from NeonMo (a cover), at most `size` px on its long side; null if it doesn't come. */
    static android.graphics.Bitmap bitmap(String url, int size) {
        if (url == null || url.isEmpty()) return null;
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(4000);
            h.setReadTimeout(8000);
            if (h.getResponseCode() != 200) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = h.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            byte[] b = out.toByteArray();
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, o);
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= size) sample *= 2;
            o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            return android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, o);
        } catch (Exception e) {
            return null;
        }
    }

    /** NeonMo answered (paired and set up): for things that should quietly do nothing otherwise. */
    static boolean ready(Context c) {
        return !address(c).isEmpty() && !key(c).isEmpty();
    }

    // ------------------------------------------------------------ small things
    /** Notification access: how Android lets NeoHub see (and pause) what other apps play. */
    static boolean hasAccess(Context c) {
        String on = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        String me = new ComponentName(c, NeoListener.class).flattenToString();
        return on != null && on.contains(me);
    }

    static void toast(Context c, String text) {
        final Context app = c.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app, text, Toast.LENGTH_LONG).show());
    }

    static int version(Context c) {
        try {
            return (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }
}
