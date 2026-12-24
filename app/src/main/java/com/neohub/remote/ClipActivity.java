package com.neohub.remote;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;

import org.json.JSONObject;

/**
 * "+ Copied link" on the Up next widget: the link you copied goes to the TV's Up next. (Android only
 * lets an app read what you copied while it's on screen, so this opens for a blink and closes.)
 */
public class ClipActivity extends Activity {
    private boolean done;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus || done) return;
        done = true;
        String text = "";
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        ClipData clip = cm == null ? null : cm.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null)
            text = clip.getItemAt(0).getText().toString();
        finish();
        if (!Neo.ready(this)) {
            Neo.toast(this, "Open NeoHub once and pair it with the TV first");
            return;
        }
        String link = Share.link(text);
        if (link.isEmpty()) {
            Neo.toast(this, "Copy a video link first");
            return;
        }
        Share.queue(getApplicationContext(), link, "");
    }
}
