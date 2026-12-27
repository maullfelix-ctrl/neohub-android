package com.neohub.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.util.Collections;

/** The NeoHub remote (the same app NeonMo serves), plus the phone-only parts. */
public class MainActivity extends Activity {
    private volatile Boolean lookJc;   // the look the page is in (null until it says)

    private WebView web;
    private boolean checkedUpdate;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (Neo.address(this).isEmpty()) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "NeoAndroid");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (Neo.base(MainActivity.this).equals(u.getScheme() + "://" + u.getAuthority())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, u));        // other sites: the browser
                return true;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError err) {
                if (r.isForMainFrame()) {
                    // NeonMo isn't at that address: its other ones (home Wi-Fi, Tailscale) before Setup
                    String was = Neo.address(MainActivity.this);
                    new Thread(() -> {
                        String now = Neo.reach(MainActivity.this);
                        runOnUiThread(() -> {
                            if (!now.isEmpty() && !now.equals(was)) {
                                web.loadUrl(Neo.base(MainActivity.this) + "/");
                                return;
                            }
                            Intent i = new Intent(MainActivity.this, SetupActivity.class);
                            i.putExtra("problem", "Couldn't reach NeonMo at " + was);
                            startActivity(i);
                            finish();
                        });
                    }, "neo-reach").start();
                }
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                checkUpdate();
            }
        });
        // keep the page clear of the status bar / gesture bar
        web.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(web);
        // at home or away (Tailscale): the address that answers now, then the remote
        new Thread(() -> {
            if (!Neo.hello(Neo.address(this), 1200)) Neo.reach(this);
            runOnUiThread(() -> web.loadUrl(Neo.base(this) + "/"));
        }, "neo-start").start();
        addSetupShortcut();
        // the app's own music player tells the page what it's doing
        PlayerService.listener = st -> runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript("window.neoPhonePlayer && window.neoPhonePlayer(" + st + ")", null);
        });
        askNotifications();
    }

    /** Android 13+: music and TV controls in the notification bar need this, once. */
    private void askNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED
                && !Neo.prefs(this).getBoolean("askedNotif", false)) {
            Neo.prefs(this).edit().putBoolean("askedNotif", true).apply();
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
        }
    }

    @Override
    protected void onDestroy() {
        PlayerService.listener = null;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web == null) {
            super.onBackPressed();
            return;
        }
        // the remote goes back to its main screen first; from there Back leaves
        web.evaluateJavascript("window.neoBack ? window.neoBack() : false", r -> {
            if (!"true".equals(r)) MainActivity.super.onBackPressed();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.evaluateJavascript("window.neoResume && window.neoResume()", null);
        // look at the TV while NeoHub is open (and a while after): its controls go in the notification bar
        PlayerService.send(this, PlayerService.ACT_WATCH, null, 0, null);
        Widgets.soon(this);
    }

    @Override
    protected void onPause() {
        Widgets.soon(this);
        super.onPause();
    }

    /** Leaving NeoHub: the home-screen icon catches up with the look (changed here, not while it's in use). */
    @Override
    protected void onStop() {
        if (lookJc != null && Neo.applyIcon(this, lookJc)) addSetupShortcut();
        super.onStop();
    }

    /** Long-press the app icon: NeoHub setup (another NeonMo address, notification access). */
    private void addSetupShortcut() {
        ShortcutManager sm = getSystemService(ShortcutManager.class);
        if (sm == null) return;
        try {
            Intent i = new Intent(this, SetupActivity.class).setAction(Intent.ACTION_VIEW);
            ShortcutInfo si = new ShortcutInfo.Builder(this, "setup")
                    .setShortLabel("Setup")
                    .setLongLabel("NeoHub setup")
                    .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
                    .setIntent(i).build();
            sm.setDynamicShortcuts(Collections.singletonList(si));
        } catch (Exception ignored) {
        }
    }

    /** NeonMo keeps the newest app from GitHub: offer it once per start. */
    private void checkUpdate() {
        if (checkedUpdate) return;
        checkedUpdate = true;
        new Thread(() -> {
            Neo.learn(this);                                  // NeonMo's addresses, for away from home
            try {
                JSONObject r = Neo.get(this, "app", 5000);
                int newest = r.optInt("version", 0);
                if (newest > Neo.version(this) && newest != Neo.prefs(this).getInt("skipped", 0)) {
                    runOnUiThread(() -> new AlertDialog.Builder(this)
                            .setTitle("NeoHub update")
                            .setMessage("A newer NeoHub app is ready (version " + newest + "). Install it?\n\n"
                                    + "Your browser downloads it - then tap the download to install.")
                            .setPositiveButton("Update", (d, w) -> startActivity(new Intent(Intent.ACTION_VIEW,
                                    Uri.parse(Neo.base(this) + "/app/neohub.apk"))))
                            .setNegativeButton("Later", (d, w) -> Neo.prefs(this).edit().putInt("skipped", newest).apply())
                            .show());
                }
            } catch (Exception ignored) {
            }
        }, "neo-update").start();
    }

    /** What the remote's page can ask the phone for (window.NeoAndroid). */
    private class Bridge {
        @JavascriptInterface
        public void saveKey(String key) {
            Neo.setKey(MainActivity.this, key);
        }

        /** The key this phone was paired with (the page at a new address - Tailscale - starts without it). */
        @JavascriptInterface
        public String key() {
            return Neo.key(MainActivity.this);
        }

        @JavascriptInterface
        public void sendToTv() {
            runOnUiThread(() -> {
                if (!Handoff.send(MainActivity.this)) openAccess();
            });
        }

        @JavascriptInterface
        public boolean hasAccess() {
            return Neo.hasAccess(MainActivity.this);
        }

        @JavascriptInterface
        public void openAccess() {
            runOnUiThread(() -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        }

        @JavascriptInterface
        public void openSetup() {
            runOnUiThread(() -> startActivity(new Intent(MainActivity.this, SetupActivity.class)));
        }

        @JavascriptInterface
        public void setBar(String color) {
            runOnUiThread(() -> {
                try {
                    int c = Color.parseColor(color);
                    lookJc = c == Color.parseColor("#E9C3D8");   // the page's JaCenta colour = the JaCenta look
                    getWindow().setStatusBarColor(c);
                    getWindow().setNavigationBarColor(c);
                    boolean light = Color.luminance(c) > 0.5f;
                    View d = getWindow().getDecorView();
                    int f = d.getSystemUiVisibility();
                    f = light ? (f | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
                              : (f & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                    d.setSystemUiVisibility(f);
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public int version() {
            return Neo.version(MainActivity.this);
        }

        // ---- music on this phone: the app plays it (keeps going in the background, notification controls)
        @JavascriptInterface
        public void phonePlay(String json) {
            PlayerService.send(MainActivity.this, PlayerService.ACT_PLAY, null, 0, json);
        }

        /** play pause toggle next prev seek(n s) index(n) stop */
        @JavascriptInterface
        public void phoneCmd(String cmd, double n) {
            runOnUiThread(() -> {
                PlayerService p = PlayerService.self;
                if (p != null) p.cmd(cmd, n);
                else PlayerService.send(MainActivity.this, PlayerService.ACT_CMD, cmd, n, null);
            });
        }

        @JavascriptInterface
        public String phoneState() {
            return PlayerService.phoneState().toString();
        }
    }
}
