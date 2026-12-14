package com.shikra.ring;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/** Setup and settings. Built in code to keep the APK tiny. */
public class MainActivity extends Activity {

    private float d;
    private SharedPreferences sp;
    private static final int BG = 0xFF0B0D10, CARD = 0xFF17191D, LINE = 0xFF23262B,
            FG = 0xFFE8EAED, SUB = 0xFF8A9199;
    private TextView status, setupHeader;
    private LinearLayout setup, notifRow, a11yRow, permsRow;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        d = getResources().getDisplayMetrics().density;
        sp = Prefs.get(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFitsSystemWindows(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(20), dp(16), dp(32));
        scroll.addView(col);

        // header: a small ring, the name, and whether it runs
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(6), 0, 0, dp(8));
        android.view.View ring = new android.view.View(this);
        GradientDrawable rg = new GradientDrawable();
        rg.setShape(GradientDrawable.OVAL);
        rg.setStroke(dp(3), 0xFF25D366);
        ring.setBackground(rg);
        android.widget.FrameLayout logo = new android.widget.FrameLayout(this);
        logo.setBackground(round(0xFF000000, 16));
        logo.setPadding(dp(14), dp(14), dp(14), dp(14));
        logo.addView(ring, dp(28), dp(28));
        head.addView(logo, dp(56), dp(56));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(dp(14), 0, 0, 0);
        names.addView(text("Punch Light", 24, FG, true));
        status = text("", 13, 0xFF4ADE80, false);
        names.addView(status);
        head.addView(names);
        col.addView(head);

        // setup: only shown while a permission is missing
        setup = card(col, "Setup");
        notifRow = row(setup, "🔔", 0xFF3A2A1F, "Notification access", "", v -> openNotifAccess());
        a11yRow = row(setup, "◯", 0xFF1F3A2A, "Accessibility (draws the ring)",
                "", v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        row(setup, "ⓘ", 0xFF26282C, "Switch greyed out?",
                "App info › ⋮ › Allow restricted settings, then come back", v -> openAppInfo());
        setupHeader = (TextView) col.getChildAt(col.indexOfChild(setup) - 1);

        LinearLayout c = card(col, "Ring");
        picker(c, "◯", 0xFF1F3A2A, "Thickness", Prefs.RING,
                new String[]{"Thin", "Normal", "Thick"}, new int[]{14, 18, 24}, Prefs.RING_DEF);
        picker(c, "⇄", 0xFF1F2E4A, "Light speed", Prefs.SPEED,
                new String[]{"Slow", "Normal", "Fast"}, new int[]{2200, 1500, 1000}, Prefs.SPEED_DEF);
        slider(c, "↔", 0xFF2A2440, "Gap around the hole", Prefs.EXTRA, Prefs.EXTRA_DEF, 0, 8);

        c = card(col, "New notifications");
        toggle(c, "✦", 0xFF3A2A1F, "Light and pop", "Ring, island and LED", Prefs.PULSE, true);
        picker(c, "◉", 0xFF1F3A2A, "LED when you wake the phone", Prefs.LED,
                new String[]{"Breathe", "Blink", "Chase", "Dot", "Shine"}, new int[]{0, 1, 2, 3, 4}, Prefs.LED_DEF);
        picker(c, "↻", 0xFF1F2E4A, "Remind while unread", Prefs.REMIND,
                new String[]{"Off", "30 sec", "1 min", "2 min"}, new int[]{0, 30, 60, 120}, Prefs.REMIND_DEF);

        c = card(col, "Screen off");
        toggle(c, "☾", 0xFF26282C, "Ring on a black screen",
                "7 times over half an hour · not under 15% battery", Prefs.WAKE, true);
        toggle(c, "☽", 0xFF26282C, "Quiet at night", "11 PM – 7 AM", Prefs.NIGHT, true);

        c = card(col, "Island");
        toggle(c, "▭", 0xFF2A2440, "Island beside the hole", null, Prefs.SIDES, true);
        toggle(c, "⋯", 0xFF2A2440, "Small island after reading", "Keeps the app icons", Prefs.KEEP, true);
        toggle(c, "•", 0xFF2A2440, "Status bar shows a dot", "Match Samsung's notification icon setting", Prefs.DOTS, false);

        c = card(col, "Advanced");
        slider(c, "⇤", 0xFF26282C, "Space for the clock", Prefs.LEFT, Prefs.LEFT_DEF, 40, 160);
        slider(c, "⇥", 0xFF26282C, "Space for status icons", Prefs.RIGHT, Prefs.RIGHT_DEF, 40, 180);
        permsRow = row(c, "🔒", 0xFF26282C, "Permissions", "", v -> openAppInfo());

        TextView test = text("Send a test notification", 15, FG, true);
        test.setGravity(Gravity.CENTER);
        test.setMinHeight(dp(50));
        test.setBackground(round(CARD, 25));
        test.setOnClickListener(v -> sendTest());
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50));
        tl.topMargin = dp(20);
        col.addView(test, tl);

        TextView foot = text("Battery: no background service of its own and no polling. It redraws only when a "
                + "notification changes, and once a second during a call, timer or song while the screen is on.",
                12, 0xFF6B727A, false);
        foot.setPadding(dp(10), dp(16), dp(10), 0);
        col.addView(foot);

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        NotificationManager nm = getSystemService(NotificationManager.class);
        boolean n = nm.isNotificationListenerAccessGranted(new ComponentName(this, NotifService.class));
        boolean a = a11yOn();
        boolean ok = n && a;
        status.setText(ok ? "● Running" : "● Needs setup");
        status.setTextColor(ok ? 0xFF4ADE80 : 0xFFF87171);
        setup.setVisibility(ok ? android.view.View.GONE : android.view.View.VISIBLE);
        setupHeader.setVisibility(setup.getVisibility());
        sub(notifRow, n ? "On" : "Off · tap to turn on", n ? 0xFF4ADE80 : 0xFFF87171);
        sub(a11yRow, a ? "On" : "Off · Installed apps › Punch Light › On", a ? 0xFF4ADE80 : 0xFFF87171);
        sub(permsRow, ok ? "Notification access and accessibility: on" : "Something is off · see Setup above", SUB);
    }

    private void openNotifAccess() {
        Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
        i.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                new ComponentName(this, NotifService.class).flattenToString());
        try { startActivity(i); } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    private void openAppInfo() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        i.setData(Uri.fromParts("package", getPackageName(), null));
        startActivity(i);
    }

    private boolean a11yOn() {
        String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (s == null) return false;
        ComponentName cn = new ComponentName(this, OverlayService.class);
        for (String part : s.split(":")) {
            ComponentName c = ComponentName.unflattenFromString(part);
            if (cn.equals(c)) return true;
        }
        return false;
    }

    private void sendTest() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            return;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("test", "Test", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "test")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Punch Light")
                .setContentText("Test notification. Tap the ring to read it.")
                .setColor(0xFF2DD4BF)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
        nm.notify((int) (System.currentTimeMillis() % 100000), n);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) sendTest();
    }

    // ---- tiny view helpers ----

    private int dp(float v) { return Math.round(v * d); }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.2f);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return t;
    }

    private GradientDrawable round(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r * d);
        return g;
    }

    /** A group: a small caps title and a rounded card that rows go into. */
    private LinearLayout card(LinearLayout col, String title) {
        TextView t = text(title, 12, SUB, true);
        t.setAllCaps(true);
        t.setLetterSpacing(0.06f);
        t.setPadding(dp(10), dp(20), 0, dp(8));
        col.addView(t);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(CARD, 20));
        c.setClipToOutline(true);
        col.addView(c);
        return c;
    }

    /** One line in a card: coloured icon, title, optional subtitle; a thin line above all but the first. */
    private LinearLayout row(LinearLayout card, String icon, int iconBg, String title, String subtitle,
                             android.view.View.OnClickListener tap) {
        if (card.getChildCount() > 0) {
            android.view.View line = new android.view.View(this);
            line.setBackgroundColor(LINE);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
            ll.leftMargin = dp(58);
            card.addView(line, ll);
        }
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(60));
        r.setPadding(dp(14), dp(10), dp(14), dp(10));
        TextView ic = text(icon, 15, FG, false);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(round(iconBg, 9));
        r.addView(ic, dp(32), dp(32));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(12), 0, dp(8), 0);
        words.addView(text(title, 15, FG, false));
        TextView st = text(subtitle == null ? "" : subtitle, 12, SUB, false);
        st.setVisibility(subtitle == null ? android.view.View.GONE : android.view.View.VISIBLE);
        words.addView(st);
        r.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (tap != null) r.setOnClickListener(tap);
        card.addView(r);
        return r;
    }

    private void sub(LinearLayout row, String text, int color) {
        TextView st = (TextView) ((LinearLayout) row.getChildAt(1)).getChildAt(1);
        st.setText(text);
        st.setTextColor(color);
        st.setVisibility(android.view.View.VISIBLE);
    }

    private void toggle(LinearLayout card, String icon, int iconBg, String title, String subtitle, String key, boolean def) {
        Switch s = new Switch(this);
        s.setChecked(sp.getBoolean(key, def));
        s.setOnCheckedChangeListener((v, on) -> sp.edit().putBoolean(key, on).apply());
        LinearLayout r = row(card, icon, iconBg, title, subtitle, v -> s.toggle());
        r.addView(s);
    }

    /** A setting with a few choices: a row, then a line of chips under it. */
    private void picker(LinearLayout card, String icon, int iconBg, String title, String key,
                        String[] names, int[] values, int def) {
        row(card, icon, iconBg, title, null, null);
        LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setPadding(dp(14), 0, dp(14), dp(14));
        TextView[] chips = new TextView[names.length];
        for (int k = 0; k < names.length; k++) {
            final int pick = k;
            TextView c = text(names[k], 13, FG, true);
            c.setGravity(Gravity.CENTER);
            c.setMinHeight(dp(40));
            c.setOnClickListener(v -> {
                sp.edit().putInt(key, values[pick]).apply();
                paintChips(chips, pick);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (k > 0) lp.leftMargin = dp(6);
            chipsRow.addView(c, lp);
            chips[k] = c;
        }
        int now = sp.getInt(key, def), on = 0;
        for (int k = 0; k < values.length; k++) if (values[k] == now) on = k;
        paintChips(chips, on);
        card.addView(chipsRow);
    }

    private void paintChips(TextView[] chips, int on) {
        for (int k = 0; k < chips.length; k++) {
            chips[k].setBackground(round(k == on ? FG : LINE, 14));
            chips[k].setTextColor(k == on ? 0xFF0E1116 : 0xFFB4BCC6);
        }
    }

    private void slider(LinearLayout card, String icon, int iconBg, String title, String key, int def, int min, int max) {
        int cur = sp.getInt(key, def);
        LinearLayout r = row(card, icon, iconBg, title, cur + " dp", null);
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(cur);
        bar.setMinimumHeight(dp(36));
        bar.setPadding(dp(30), 0, dp(30), dp(10));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                sub(r, v + " dp", SUB);
                if (user) sp.edit().putInt(key, v).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        card.addView(bar);
    }
}
