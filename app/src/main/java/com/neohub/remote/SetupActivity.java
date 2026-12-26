package com.neohub.remote;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** First run (or long-press the icon > Setup): find NeonMo, and turn on Send to TV. */
public class SetupActivity extends Activity {
    private static final int LIME = Color.parseColor("#66FF00");
    private static final int GREY = Color.parseColor("#9FBF8F");
    private TextView status;
    private EditText address;
    private Button access;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(24), dp(48), dp(24), dp(24));
        col.setBackgroundColor(Color.BLACK);

        TextView title = text("NEOHUB", 34, LIME);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setLetterSpacing(0.12f);
        col.addView(title);
        col.addView(text("Your phone needs to be on the same Wi-Fi as NeonMo, or on Tailscale away from home.", 15, GREY), lp(dp(8)));

        status = text(getIntent().getStringExtra("problem") == null ? "" : getIntent().getStringExtra("problem"), 15,
                Color.parseColor("#FF8A00"));
        col.addView(status, lp(dp(20)));

        col.addView(text("NeonMo's address", 13, GREY), lp(dp(20)));
        address = new EditText(this);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setTextColor(Color.WHITE);
        address.setHint("192.168.1.224:8780 or neonmo (Tailscale)");
        address.setHintTextColor(Color.parseColor("#4A6A3A"));
        address.setText(Neo.address(this));
        col.addView(address, lp(dp(4)));

        Button find = button("Find NeonMo", true);
        find.setOnClickListener(v -> findMo());
        col.addView(find, lp(dp(16)));
        Button connect = button("Connect to this address", false);
        connect.setOnClickListener(v -> connect(address.getText().toString().trim()));
        col.addView(connect, lp(dp(10)));

        col.addView(text("Send to TV", 20, LIME), lp(dp(36)));
        col.addView(text("To send what's playing on your phone to the TV - and stop it here - Android needs "
                + "Notification access for NeoHub. NeoHub only looks at what's playing.", 14, GREY), lp(dp(6)));
        access = button("", false);
        access.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        col.addView(access, lp(dp(12)));

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.BLACK);
        sv.addView(col);
        setContentView(sv);
        if (Neo.address(this).isEmpty()) findMo();
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean on = Neo.hasAccess(this);
        access.setText(on ? "Notification access: on" : "Turn on notification access");
    }

    private void findMo() {
        status.setTextColor(GREY);
        status.setText("Looking for NeonMo on this Wi-Fi…");
        new Thread(() -> {
            String hit = Neo.find(this);
            runOnUiThread(() -> {
                if (hit.isEmpty()) {
                    status.setTextColor(Color.parseColor("#FF8A00"));
                    status.setText("Couldn't find NeonMo. Same Wi-Fi, or Tailscale on? You can type its address "
                            + "(on the TV: Settings > Network & devices > Phones), or its Tailscale name.");
                } else {
                    address.setText(hit);
                    connect(hit);
                }
            });
        }, "neo-find").start();
    }

    private void connect(String a) {
        if (a.isEmpty()) return;
        final String addr = a.contains(":") ? a.replaceFirst("^https?://", "").replaceAll("/.*$", "")
                                            : a.replaceFirst("^https?://", "").replaceAll("/.*$", "") + ":" + Neo.PORT;
        status.setTextColor(GREY);
        status.setText("Checking " + addr + "…");
        new Thread(() -> {
            String host = Neo.helloHost(addr, 4000);
            runOnUiThread(() -> {
                if (host == null) {
                    status.setTextColor(Color.parseColor("#FF8A00"));
                    status.setText("No NeoHub at " + addr);
                    return;
                }
                // the same NeonMo at another address (home Wi-Fi or Tailscale) keeps its pairing
                String mine = Neo.moHost(this);
                boolean same = !mine.isEmpty() ? mine.equals(host) : addr.equals(Neo.address(this));
                if (!same) Neo.setKey(this, "");                                   // another NeonMo: pair again
                Neo.setMoHost(this, host);
                Neo.setAddress(this, addr);
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                finish();
            });
        }, "neo-connect").start();
    }

    // ------------------------------------------------------------ plain Neon Hub styling
    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String s, boolean filled) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(true);
        b.setTypeface(Typeface.MONOSPACE);
        b.setTextColor(filled ? Color.BLACK : LIME);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(filled ? LIME : Color.BLACK);
        bg.setStroke(dp(2), LIME);
        b.setBackground(bg);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(52));
        return b;
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = top;
        return p;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
