package com.neohub.remote;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import org.json.JSONObject;

/** Share > NeoHub: the link goes to the TV (Octave song, YouTube, a video page, any page). */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Intent in = getIntent();
        String text = in.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) {
            Uri u = in.getData();
            text = u == null ? "" : u.toString();
        }
        finish();                                    // no screen: the TV is the screen
        if (Neo.address(this).isEmpty() || Neo.key(this).isEmpty()) {
            Neo.toast(this, "Open NeoHub once and pair it with the TV first");
            return;
        }
        if (text.trim().isEmpty()) {
            Neo.toast(this, "There's no link in what you shared");
            return;
        }
        final String shared = text;
        final android.content.Context app = getApplicationContext();
        Neo.toast(this, "Sending it to the TV…");
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("url", shared);
                JSONObject r = Neo.post(app, "cast", body, 80000);
                Neo.toast(app, (r.optBoolean("ok") ? "On the TV: " : "Couldn't: ") + r.optString("message", ""));
            } catch (Exception e) {
                Neo.toast(app, "Couldn't reach NeonMo: " + e.getMessage());
            }
        }, "neo-share").start();
    }
}
