package com.shikra.ring;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.animation.PathInterpolator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Owns the overlay windows. Subscribes to no accessibility events and reads no screen content:
 * the accessibility binding is used only because it is the one overlay type allowed above the status bar.
 */
public class OverlayService extends AccessibilityService
        implements Hub.Obs, SharedPreferences.OnSharedPreferenceChangeListener {

    private WindowManager wm;
    private SharedPreferences sp;
    private RingView ring;
    private View tap;
    private PopupView popup;
    private PillView pill;
    private boolean pillAdded;
    private String pillKey; // the notification the open island shows
    private boolean ringAdded, tapAdded, popupAdded;
    private boolean screenOn = true, landscape;
    private float density;
    private int screenW, barH;
    private float cx, cy, holeR;
    private long popupClosedAt;
    private boolean batteryRegistered;

    /** Replies sent from the popup, per notification key, so the chat bubbles stay. */
    final Map<String, List<String>> sent = new HashMap<>();

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!needsTick()) return;
            ring.invalidate();
            if (popupAdded) popup.tick();
            Hub.main.postDelayed(this, 1000);
        }
    };

    private final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                screenOn = false;
                hidePill();
                hidePopup();
                ring.stopAnim();
                ring.clearIcons();
                Hub.main.removeCallbacks(tick);
            } else if (Intent.ACTION_SCREEN_ON.equals(a) || Intent.ACTION_USER_PRESENT.equals(a)) {
                screenOn = true;
                refresh(false); // unlocking rebinds an open card with the hidden text
            } else if (Intent.ACTION_POWER_CONNECTED.equals(a)) {
                Hub.charging = true;
                startBattery();
                Hub.notifyObs(false);
            } else if (Intent.ACTION_POWER_DISCONNECTED.equals(a)) {
                Hub.charging = false;
                stopBattery();
                Hub.notifyObs(false);
            }
        }
    };

    private final BroadcastReceiver batteryRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            readBattery(i);
            ring.invalidate();
            if (popupAdded) popup.tick();
        }
    };

    @Override
    protected void onServiceConnected() {
        Log.i("ShikraRing", "accessibility service connected");
        density = getResources().getDisplayMetrics().density;
        wm = getSystemService(WindowManager.class);
        sp = Prefs.get(this);
        sp.registerOnSharedPreferenceChangeListener(this);
        sp.edit().putBoolean(Prefs.WANTED, true).apply();

        ring = new RingView(this);
        ring.onBoxChanged = () -> { if (tapAdded) wm.updateViewLayout(tap, tapParams()); };
        tap = new View(this);
        tap.setContentDescription("Shikra Ring");
        tap.setHapticFeedbackEnabled(false); // buzz() instead: View haptics obey the often-off "touch interactions" switch
        tap.setOnClickListener(v -> {
            buzz();
            togglePopup();
        });
        tap.setOnLongClickListener(v -> openTop());
        pill = new PillView(this);
        pill.setOnClickListener(v -> { hidePill(); togglePopup(); });

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        register(screenRx, f);

        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b != null) {
            readBattery(b);
            int plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            Hub.charging = plugged != 0;
            if (Hub.charging) startBattery();
        }

        Hub.observer = this;
        layout();
        refresh(false);
    }

    private void register(BroadcastReceiver r, IntentFilter f) {
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(r, f);
    }

    /** Battery level updates are only listened to while charging. */
    private void startBattery() {
        if (batteryRegistered) return;
        register(batteryRx, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        batteryRegistered = true;
    }

    private void stopBattery() {
        if (!batteryRegistered) return;
        try { unregisterReceiver(batteryRx); } catch (Exception ignored) {}
        batteryRegistered = false;
    }

    private static void readBattery(Intent i) {
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level >= 0 && scale > 0) Hub.battery = Math.round(level * 100f / scale);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {}

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (ring == null) return; // not connected yet: wm is null
        hidePill();
        hidePopup();
        layout();
        refresh(false);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // a running service is unbound when the user turns it off; Android's boot-time drop never binds it
        if (sp != null) sp.edit().putBoolean(Prefs.WANTED, false).apply();
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        if (Hub.observer == this) Hub.observer = null;
        Hub.main.removeCallbacks(tick);
        try { unregisterReceiver(screenRx); } catch (Exception ignored) {}
        stopBattery();
        if (sp != null) sp.unregisterOnSharedPreferenceChangeListener(this);
        hidePill();
        hidePopup();
        if (ring != null) ring.stopAnim();
        removeView(ring, ringAdded); ringAdded = false;
        removeView(tap, tapAdded); tapAdded = false;
    }

    // ---------------- geometry ----------------

    private void layout() {
        WindowMetrics m = wm.getCurrentWindowMetrics();
        Rect b = m.getBounds();
        WindowInsets in = m.getWindowInsets();
        screenW = b.width();
        landscape = b.width() > b.height();
        barH = in.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
        if (barH <= 0) barH = (int) (28 * density);

        cx = screenW / 2f;
        cy = barH / 2f;
        holeR = 5.5f * density;
        DisplayCutout dc = in.getDisplayCutout();
        if (dc != null) {
            for (Rect r : dc.getBoundingRects()) {
                if (r.top < barH && r.width() < screenW / 3) {
                    cx = r.exactCenterX() - b.left;
                    cy = r.exactCenterY() - b.top;
                    holeR = Math.max(r.width(), r.height()) / 2f;
                    break;
                }
            }
        }
        ring.setGeometry(screenW, cx, cy, holeR);

        if (landscape) {
            removeView(ring, ringAdded); ringAdded = false;
            removeView(tap, tapAdded); tapAdded = false;
            return;
        }
        WindowManager.LayoutParams rp = base(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        rp.width = WindowManager.LayoutParams.MATCH_PARENT;
        // ring + glow + capsule reach below the status bar (holeR + 1.3dp + up to 8dp gap + 10dp glow); window is not touchable
        rp.height = Math.max(barH, (int) (cy + holeR + 24 * density));
        rp.gravity = Gravity.TOP | Gravity.START;
        if (ringAdded) wm.updateViewLayout(ring, rp);
        else ringAdded = addView(ring, rp);

        if (tapAdded) wm.updateViewLayout(tap, tapParams());
    }

    private WindowManager.LayoutParams base(int flags) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setTitle("ShikraRing");
        return p;
    }

    private WindowManager.LayoutParams tapParams() {
        int size = (int) (48 * density);
        WindowManager.LayoutParams p = base(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        // the whole capsule is tappable, like the island; at least 48dp tall for a finger
        RectF b = ring.box;
        boolean cap = !b.isEmpty();
        p.width = cap ? Math.max(size, (int) b.width()) : size;
        p.height = size;
        p.gravity = Gravity.TOP | Gravity.START;
        p.x = cap ? (int) b.left : (int) (cx - size / 2f);
        p.y = Math.max(0, (int) (cy - size / 2f));
        return p;
    }

    private boolean addView(View v, WindowManager.LayoutParams p) {
        try { wm.addView(v, p); return true; } catch (Exception e) { Log.w("ShikraRing", "addView failed", e); return false; }
    }

    private void removeView(View v, boolean added) {
        if (v == null || !added) return;
        try { wm.removeViewImmediate(v); } catch (Exception ignored) {}
    }

    // ---------------- state ----------------

    @Override
    public void onHubChanged(boolean fresh) { refresh(fresh); }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences s, String key) { refresh(false); }

    private void refresh(boolean fresh) {
        if (ring == null) return;
        Hub.Live lv = Hub.currentLive();
        Hub.Item top = Hub.top();
        int count = Hub.items.size();

        // status-bar icons to the left of the hole: one per app, plus the live activity's own icon
        Set<String> pk = new HashSet<>(), keys = new HashSet<>();
        for (Hub.Item i : Hub.items) { pk.add(i.pkg); keys.add(i.key); }
        // replies belong to the notification they answered; once it is gone, forget them
        if (Hub.listener != null) sent.keySet().retainAll(keys);
        // its notification was removed while the island showed it
        if (pillKey != null && !keys.contains(pillKey)) { pillKey = null; pill.collapse(); }
        int icons = pk.size() + (Hub.live != null ? 1 : 0);
        icons = Math.min(icons, 4);

        ring.setModel(lv, top, count, icons,
                sp.getBoolean(Prefs.SIDES, true), locked(),
                sp.getInt(Prefs.LEFT, Prefs.LEFT_DEF),
                sp.getInt(Prefs.RIGHT, Prefs.RIGHT_DEF),
                sp.getInt(Prefs.EXTRA, Prefs.EXTRA_DEF));

        boolean active = lv != null || top != null;
        if (active && !landscape && !tapAdded) tapAdded = addView(tap, tapParams());
        if (!active && tapAdded) { removeView(tap, true); tapAdded = false; }

        if (popupAdded) {
            if (!active) hidePopup();
            else popup.bind(false);
        }

        if (fresh && screenOn && sp.getBoolean(Prefs.PULSE, true)) {
            ring.pulse();
            if (!landscape && top != null && !popupAdded) showPill(top);
        }

        Hub.main.removeCallbacks(tick);
        if (needsTick()) Hub.main.postDelayed(tick, 1000);
    }

    private boolean needsTick() {
        Hub.Live lv = Hub.live;
        if (!screenOn || landscape || lv == null) return false;
        if (lv.type == Hub.MEDIA) return Hub.mediaPlaying(lv.mc);
        return lv.type == Hub.CALL || lv.type == Hub.TIMER;
    }

    // ---------------- island pill ----------------

    /** A new notification opens the black island out of the hole, like an iPhone; the ring hides meanwhile. */
    private void showPill(Hub.Item it) {
        boolean lk = locked();
        android.graphics.drawable.Drawable icon = ring.icon(it.pkg);
        pill.setGeometry(screenW, cx, cy, holeR);
        if (!pillAdded) {
            WindowManager.LayoutParams p = base(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            p.width = WindowManager.LayoutParams.MATCH_PARENT;
            p.height = pill.windowHeight();
            p.gravity = Gravity.TOP | Gravity.START;
            pillAdded = addView(pill, p);
            if (!pillAdded) return;
        }
        ring.setAlpha(0f);
        pillKey = it.key;
        pill.show(icon, it.app, lk ? it.app : it.title,
                lk ? "New message" : it.text,
                this::hidePill);
    }

    private void hidePill() {
        pillKey = null;
        if (pill != null) pill.cancel();
        if (ring != null) ring.setAlpha(1f);
        if (!pillAdded) return;
        removeView(pill, true);
        pillAdded = false;
    }

    // ---------------- popup ----------------

    private void togglePopup() {
        if (popupAdded) { hidePopup(); return; }
        // the outside-touch that closed it was this same tap
        if (SystemClock.uptimeMillis() - popupClosedAt < 350) return;
        if (Hub.currentLive() == null && Hub.top() == null) return;
        if (popup == null) popup = new PopupView(this);
        popup.bind(true);
        WindowManager.LayoutParams p = base(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
        p.width = screenW - (int) (24 * density);
        p.height = WindowManager.LayoutParams.WRAP_CONTENT;
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        p.y = barH + (int) (6 * density);
        p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;
        p.windowAnimations = 0;
        popupAdded = addView(popup, p);
        if (!popupAdded) return;
        // grow out of the camera hole: pivot at the hole's x, on the card's top edge
        popup.setPivotX(cx - (screenW - p.width) / 2f);
        popup.setPivotY(0);
        popup.setScaleX(0.2f);
        popup.setScaleY(0.2f);
        popup.setAlpha(0f);
        popup.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(280)
                .setInterpolator(new PathInterpolator(0.2f, 0.9f, 0.25f, 1f)).start();
        if (needsTick()) popup.tick();
    }

    /** Long-press opens the app straight away, like a tap on the Dynamic Island; nothing to open: the card. */
    private boolean openTop() {
        buzz();
        Hub.Item it = Hub.top();
        Hub.Live lv = Hub.currentLive();
        boolean opened = it != null ? open(it.content, it.pkg)
                : lv != null && lv.type != Hub.CHARGING && open(lv.content, lv.pkg);
        if (!opened) togglePopup();
        return true;
    }

    private void buzz() {
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
    }

    /** Message text, replies and actions stay hidden until the phone is unlocked. */
    boolean locked() {
        KeyguardManager km = getSystemService(KeyguardManager.class);
        return km != null && km.isKeyguardLocked();
    }

    void hidePopup() {
        if (!popupAdded) return;
        removeView(popup, true);
        popupAdded = false;
        popupClosedAt = SystemClock.uptimeMillis();
    }

    // ---------------- actions from the popup ----------------

    private Bundle bgStart() {
        if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions o = ActivityOptions.makeBasic();
            o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            return o.toBundle();
        }
        return null;
    }

    /** @return false when there was nothing to open */
    boolean open(PendingIntent pi, String pkg) {
        hidePopup();
        if (pi != null) {
            try {
                pi.send(this, 0, null, null, null, null, bgStart());
                return true;
            } catch (Exception ignored) {}
        }
        if (pkg == null) return false;
        Intent li = getPackageManager().getLaunchIntentForPackage(pkg);
        if (li == null) return false;
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(li); return true; } catch (Exception e) { return false; }
    }

    void runAction(Notification.Action a) {
        if (a == null || a.actionIntent == null) return;
        try { a.actionIntent.send(this, 0, null, null, null, null, bgStart()); } catch (Exception ignored) {}
    }

    boolean reply(Hub.Item it, String text) {
        if (it.reply == null || it.reply.actionIntent == null) return false;
        RemoteInput[] inputs = it.reply.getRemoteInputs();
        if (inputs == null || inputs.length == 0) return false;
        Intent fill = new Intent();
        Bundle res = new Bundle();
        for (RemoteInput ri : inputs) res.putCharSequence(ri.getResultKey(), text);
        RemoteInput.addResultsToIntent(inputs, fill, res);
        RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
        try {
            it.reply.actionIntent.send(this, 0, fill);
        } catch (Exception e) {
            return false;
        }
        List<String> l = sent.get(it.key);
        if (l == null) { l = new ArrayList<>(); sent.put(it.key, l); }
        l.add(text);
        return true;
    }

    void dismiss(Hub.Item it) {
        if (Hub.listener != null) Hub.listener.dismiss(it.key);
        sent.remove(it.key);
    }
}
