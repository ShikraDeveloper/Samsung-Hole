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
    private TextView notifStatus, a11yStatus;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        d = getResources().getDisplayMetrics().density;
        sp = Prefs.get(this);
        getWindow().setStatusBarColor(0xFF0E1116);
        getWindow().setNavigationBarColor(0xFF0E1116);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF0E1116);
        scroll.setFitsSystemWindows(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(24), dp(20), dp(32));
        scroll.addView(col);

        col.addView(text("Shikra Ring", 30, 0xFFE8EAED, true));
        TextView intro = text("A light around your camera hole. Notifications glow in the app's colour, "
                + "live activities sit on both sides of the hole, and a tap opens the message.", 15, 0xFFB4BCC6, false);
        intro.setPadding(0, dp(8), 0, dp(12));
        col.addView(intro);

        col.addView(section("1 · Notification access"));
        notifStatus = text("", 14, 0xFFB4BCC6, false);
        col.addView(notifStatus);
        col.addView(button("Open notification access", v -> {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
            i.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    new ComponentName(this, NotifService.class).flattenToString());
            try { startActivity(i); } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            }
        }));

        col.addView(section("2 · Accessibility (draws the ring)"));
        a11yStatus = text("", 14, 0xFFB4BCC6, false);
        col.addView(a11yStatus);
        col.addView(text("If the switch is greyed out: App info › ⋮ menu › Allow restricted settings, "
                + "then come back. Android asks this for every app installed outside the Play Store.", 13, 0xFF8A9199, false));
        col.addView(button("Open accessibility settings", v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        col.addView(button("Open app info", v -> {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.fromParts("package", getPackageName(), null));
            startActivity(i);
        }));

        col.addView(section("Look"));
        col.addView(toggle("Show the island beside the hole", Prefs.SIDES, true));
        col.addView(toggle("Animate new notifications (pulse, island and LED)", Prefs.PULSE, true));
        col.addView(toggle("Screen off: light up for new and unread notifications", Prefs.WAKE, true));
        col.addView(toggle("Screen off: stay dark at night (11 PM - 7 AM)", Prefs.NIGHT, true));
        col.addView(toggle("Status bar shows notifications as a dot (Samsung setting)", Prefs.DOTS, false));
        col.addView(toggle("After reading, keep a small island with the app icons", Prefs.KEEP, true));
        col.addView(picker("LED style when you wake the phone", Prefs.LED,
                new String[]{"Breathe", "Blink", "Chase", "Dot", "Shine"}, new int[]{0, 1, 2, 3, 4}, Prefs.LED_DEF));
        col.addView(picker("Light again while a notification is unread", Prefs.REMIND,
                new String[]{"Off", "30 sec", "1 min", "2 min"}, new int[]{0, 30, 60, 120}, Prefs.REMIND_DEF));
        col.addView(picker("Ring thickness", Prefs.RING,
                new String[]{"Thin", "Normal", "Thick"}, new int[]{14, 18, 24}, Prefs.RING_DEF));
        col.addView(picker("Light speed", Prefs.SPEED,
                new String[]{"Slow", "Normal", "Fast"}, new int[]{2200, 1500, 1000}, Prefs.SPEED_DEF));
        col.addView(slider("Space kept for the clock (left)", Prefs.LEFT, Prefs.LEFT_DEF, 40, 160));
        col.addView(slider("Space kept for status icons (right)", Prefs.RIGHT, Prefs.RIGHT_DEF, 40, 180));
        col.addView(slider("Ring gap around the hole", Prefs.EXTRA, Prefs.EXTRA_DEF, 0, 8));

        col.addView(section("Test"));
        col.addView(button("Send a test notification", v -> sendTest()));

        TextView foot = text("Battery: no background service of its own and no polling. With the screen off it lights the screen "
                + "dimly for a few seconds for an unread notification, 7 times over half an hour, not under 15% battery (turn off above). "
                + "It only redraws when a notification changes, and once a second during a call, timer or song "
                + "while the screen is on.", 12, 0xFF8A9199, false);
        foot.setPadding(0, dp(20), 0, 0);
        col.addView(foot);

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        NotificationManager nm = getSystemService(NotificationManager.class);
        boolean n = nm.isNotificationListenerAccessGranted(new ComponentName(this, NotifService.class));
        notifStatus.setText(n ? "On ✓" : "Off · turn on Shikra Ring");
        notifStatus.setTextColor(n ? 0xFF4ADE80 : 0xFFF87171);
        boolean a = a11yOn();
        a11yStatus.setText(a ? "On ✓" : "Off · Installed apps › Shikra Ring › On");
        a11yStatus.setTextColor(a ? 0xFF4ADE80 : 0xFFF87171);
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
                .setContentTitle("Shikra Ring")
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

    private TextView section(String s) {
        TextView t = text(s, 13, 0xFF9AA3AE, true);
        t.setAllCaps(true);
        t.setLetterSpacing(0.06f);
        t.setPadding(0, dp(22), 0, dp(6));
        return t;
    }

    private TextView button(String s, android.view.View.OnClickListener l) {
        TextView b = text(s, 15, 0xFF0E1116, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFFE8EAED);
        g.setCornerRadius(24 * d);
        b.setBackground(g);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private Switch toggle(String label, String key, boolean def) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextColor(0xFFE8EAED);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        s.setMinHeight(dp(48));
        s.setChecked(sp.getBoolean(key, def));
        s.setOnCheckedChangeListener((v, on) -> sp.edit().putBoolean(key, on).apply());
        return s;
    }

    /** A row of choices for one setting; the LED style one plays the style on the ring when picked. */
    private LinearLayout picker(String label, String key, String[] names, int[] values, int def) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, 0);
        box.addView(text(label, 14, 0xFFE8EAED, false));
        LinearLayout row = new LinearLayout(this);
        TextView[] chips = new TextView[names.length];
        for (int k = 0; k < names.length; k++) {
            final int pick = k;
            TextView c = text(names[k], 13, 0xFFE8EAED, true);
            c.setGravity(Gravity.CENTER);
            c.setMinHeight(dp(40));
            c.setOnClickListener(v -> {
                sp.edit().putInt(key, values[pick]).apply();
                paintChips(chips, pick);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (k > 0) lp.leftMargin = dp(6);
            row.addView(c, lp);
            chips[k] = c;
        }
        int now = sp.getInt(key, def), on = 0;
        for (int k = 0; k < values.length; k++) if (values[k] == now) on = k;
        paintChips(chips, on);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rl.topMargin = dp(8);
        box.addView(row, rl);
        return box;
    }

    private void paintChips(TextView[] chips, int on) {
        for (int k = 0; k < chips.length; k++) {
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(20 * d);
            g.setColor(k == on ? 0xFFE8EAED : 0xFF23272E);
            chips[k].setBackground(g);
            chips[k].setTextColor(k == on ? 0xFF0E1116 : 0xFFE8EAED);
        }
    }

    private LinearLayout slider(String label, String key, int def, int min, int max) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, 0);
        final TextView t = text("", 14, 0xFFE8EAED, false);
        int cur = sp.getInt(key, def);
        t.setText(label + ": " + cur + " dp");
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(cur);
        bar.setMinimumHeight(dp(44));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                t.setText(label + ": " + v + " dp");
                if (user) sp.edit().putInt(key, v).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(t);
        box.addView(bar);
        return box;
    }
}
