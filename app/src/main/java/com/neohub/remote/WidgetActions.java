package com.neohub.remote;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Vibrator;
import android.os.VibrationEffect;

import org.json.JSONObject;

/** A widget's button for NeonMo: a remote key, volume, TV power, an app, Up next. */
public class WidgetActions extends BroadcastReceiver {
    @Override
    public void onReceive(Context c0, Intent in) {
        final Context c = c0.getApplicationContext();
        String a = in.getAction() == null ? "" : in.getAction().replace("neo.widget.", "");
        String arg = in.getStringExtra("arg") == null ? "" : in.getStringExtra("arg");
        try {
            Vibrator v = c.getSystemService(Vibrator.class);
            if (v != null) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
        } catch (Exception ignored) {
        }
        final PendingResult done = goAsync();
        new Thread(() -> {
            try {
                JSONObject b = new JSONObject();
                switch (a) {
                    case "press":
                        Neo.post(c, "press", b.put("button", arg), 5000);
                        break;
                    case "volume":
                        Neo.post(c, "volume", b.put("step", Integer.parseInt(arg)), 5000);
                        break;
                    case "tvpower":
                        Neo.post(c, "tvpower", b, 8000);
                        break;
                    case "launch":
                        Neo.post(c, "launch", b.put("name", arg), 8000);
                        Neo.toast(c, "Opening " + arg + " on the TV");
                        break;
                    case "queue": {
                        JSONObject r = Neo.post(c, "queue", b.put("op", arg), 20000);
                        if (r.optString("message").equals("unknown")) Neo.toast(c, "Pausing needs a newer NeoHub on NeonMo");
                        else if ("next".equals(arg) && !r.optBoolean("ok", true)) Neo.toast(c, r.optString("message"));
                        break;
                    }
                    default:
                }
            } catch (Exception e) {
                Neo.toast(c, "NeonMo didn't answer");
            }
            Widgets.refresh(c);
            done.finish();
        }, "neo-widget-action").start();
        if (!"press".equals(a)) PlayerService.send(c, PlayerService.ACT_WATCH, null, 0, null);
    }
}
