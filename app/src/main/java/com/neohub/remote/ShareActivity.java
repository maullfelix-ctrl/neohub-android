package com.neohub.remote;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/**
 * Share > NeoHub. Two choices in Android's Share menu:
 *   "Play on TV"  the link plays on the TV now (YouTube, a video page, music, any page)
 *   "Up next"     it's lined up after what's playing (the ShareQueue alias in the manifest)
 */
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
        String subject = in.getStringExtra(Intent.EXTRA_SUBJECT);
        boolean queue = in.getComponent() != null && in.getComponent().getClassName().endsWith("ShareQueue");
        finish();                                    // no screen: the TV is the screen
        if (!Neo.ready(this)) {
            Neo.toast(this, "Open NeoHub once and pair it with the TV first");
            return;
        }
        if (text.trim().isEmpty()) {
            Neo.toast(this, "There's no link in what you shared");
            return;
        }
        if (queue) {
            String link = Share.link(text);
            if (link.isEmpty()) {
                Neo.toast(this, "There's no link in what you shared");
                return;
            }
            Share.queue(getApplicationContext(), link, subject);
        } else {
            Share.play(getApplicationContext(), text);
        }
    }
}
