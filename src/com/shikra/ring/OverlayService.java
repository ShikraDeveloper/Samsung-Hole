package com.shikra.ring;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.accessibility.AccessibilityEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Owns the overlay windows. The accessibility binding is used because it is the one overlay type allowed
 * above the status bar. It listens only for "a new window is in front" to learn that window's package name,
 * and reads no screen content.
 */
public class OverlayService extends AccessibilityService
        implements Hub.Obs, SharedPreferences.OnSharedPreferenceChangeListener {

    private WindowManager wm;
    private SharedPreferences sp;
    RingView ring;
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
    private boolean popupClosing;
    /** Notifications already looked at (card opened, phone unlocked, swiped aside): the capsule stays small for them. */
    private Set<String> seen = new HashSet<>();
    /** The app in front; its own notifications do not open the island while you are in it. */
    private String fgPkg;
    private CameraManager.TorchCallback torchCb;
    private long dndAt; // DND also switches the ringer; that echo must not cover "DND on"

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

    private final Runnable endFlash = () -> { Hub.flash = null; Hub.notifyObs(false); };

    private final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (isInitialStickyBroadcast()) return; // the state at registration, not a change
            if (AudioManager.RINGER_MODE_CHANGED_ACTION.equals(a)) {
                if (SystemClock.uptimeMillis() - dndAt > 1500) flashRinger(i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1));
            } else if (NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED.equals(a)) {
                boolean on = getSystemService(NotificationManager.class).getCurrentInterruptionFilter()
                        > NotificationManager.INTERRUPTION_FILTER_ALL;
                dndAt = SystemClock.uptimeMillis();
                flashSys(on ? "DND on" : "DND off", R.drawable.sys_moon, on ? 0xFFA78BFA : 0xFF9AA3AE);
            } else if (Intent.ACTION_AIRPLANE_MODE_CHANGED.equals(a)) {
                boolean on = i.getBooleanExtra("state", false);
                flashSys(on ? "Airplane on" : "Airplane off", R.drawable.sys_airplane, on ? 0xFFFB923C : 0xFF9AA3AE);
            } else if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(a)) {
                boolean on = getSystemService(PowerManager.class).isPowerSaveMode();
                flashSys(on ? "Saver on" : "Saver off", R.drawable.sys_battery, on ? 0xFFFBBF24 : 0xFF9AA3AE);
            } else if (Intent.ACTION_BATTERY_LOW.equals(a)) {
                Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (b != null) readBattery(b);
                flashSys("Battery " + Hub.battery + "%", R.drawable.sys_battery_low, 0xFFF87171);
            } else if (WAKE_ACTION.equals(a)) {
                if (!screenOn && wakeWanted()) wakeForLight();
            } else if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                screenOn = false;
                Hub.main.removeCallbacks(sleepAgain);
                woke = false;
                hideCover();
                scheduleWake();
                hidePill();
                hidePopup();
                ring.stopAnim();
                stopRemind();
                ring.clearIcons();
                if (popup != null) popup.clearIcons(); // with the ring's: an updated app shows its new icon
                Hub.main.removeCallbacks(tick);
            } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                screenOn = true;
                cancelWake();
                refresh(false);
                // waking the phone shows missed notifications the way an LED did; only while the screen is on
                if (!landscape && sp.getBoolean(Prefs.PULSE, true) && hasUnseen()) ring.blink(sp.getInt(Prefs.LED, Prefs.LED_DEF), woke);
            } else if (Intent.ACTION_USER_PRESENT.equals(a)) {
                screenOn = true;
                Hub.main.removeCallbacks(sleepAgain); // you unlocked it: the screen stays yours
                woke = false;
                hideCover();
                markSeen(); // the lock screen already showed them; also rebinds an open card with the hidden text
            } else if (Intent.ACTION_POWER_CONNECTED.equals(a)) {
                Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (b != null) readBattery(b);
                Hub.Live l = new Hub.Live();
                l.type = Hub.CHARGING;
                l.label = "Charging";
                l.icon = R.drawable.sys_bolt;
                l.color = 0xFF4ADE80;
                l.progress = Hub.battery / 100f;
                flash(l, 3000);
            } else if (Intent.ACTION_POWER_DISCONNECTED.equals(a)) {
                if (Hub.flash != null && Hub.flash.type == Hub.CHARGING) { Hub.main.removeCallbacks(endFlash); endFlash.run(); }
            }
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
        // a photo that loaded after the island opened: add it, unless the lock screen is up
        ring.onPhotoLoaded = () -> {
            if (!pillAdded || pillKey == null || locked()) return;
            for (Hub.Item i : Hub.items) if (i.key.equals(pillKey) && i.photo != null) pill.setPhoto(ring.photo(i));
        };
        tap = new View(this);
        tap.setContentDescription("Punch Light");
        tap.setHapticFeedbackEnabled(false); // buzz() instead: View haptics obey the often-off "touch interactions" switch
        tap.setOnClickListener(v -> {
            buzz();
            togglePopup();
        });
        tap.setOnLongClickListener(v -> openTop());
        // like the island: pull down opens the card, a sideways swipe puts the capsule away (nothing is deleted)
        onSwipe(tap, dir -> {
            buzz();
            if (dir == 'D' && !popupAdded) togglePopup();
            else if (dir == 'L' || dir == 'R') markSeen();
        });
        pill = new PillView(this);
        pill.setOnClickListener(v -> { hidePill(); togglePopup(); });
        onSwipe(pill, dir -> {
            if (dir == 'D') { hidePill(); togglePopup(); }
            else { pillKey = null; pill.collapse(); markSeen(); }
        });

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        f.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
        f.addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
        f.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
        f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        f.addAction(Intent.ACTION_BATTERY_LOW);
        f.addAction(WAKE_ACTION);
        register(screenRx, f);

        // flashlight: a callback, no polling; the first report per camera is its state at registration
        torchCb = new CameraManager.TorchCallback() {
            final Set<String> known = new HashSet<>();
            @Override public void onTorchModeChanged(String id, boolean on) {
                if (!known.add(id)) flashSys(on ? "Torch on" : "Torch off", R.drawable.sys_torch, on ? 0xFFFDE68A : 0xFF9AA3AE);
            }
        };
        try { getSystemService(CameraManager.class).registerTorchCallback(torchCb, Hub.main); } catch (Exception ignored) {}

        Hub.observer = this;
        layout();
        refresh(false);
    }

    private void register(BroadcastReceiver r, IntentFilter f) {
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(r, f);
    }

    /** Shows a system event in the capsule for a moment, then the capsule goes back to what it was. */
    private void flash(Hub.Live l, long ms) {
        Hub.flash = l;
        Hub.main.removeCallbacks(endFlash);
        Hub.main.postDelayed(endFlash, ms);
        Hub.notifyObs(false);
    }

    private void flashRinger(int mode) {
        if (mode == AudioManager.RINGER_MODE_SILENT) flashSys("Silent", R.drawable.sys_bell_off, 0xFFF87171);
        else if (mode == AudioManager.RINGER_MODE_VIBRATE) flashSys("Vibrate", R.drawable.sys_vibrate, 0xFFFBBF24);
        else if (mode == AudioManager.RINGER_MODE_NORMAL) flashSys("Ring", R.drawable.sys_bell, 0xFFE5E7EB);
    }

    /** A system switch changed (sound, DND, airplane, saver, torch, low battery): show it for a moment. */
    private void flashSys(String label, int icon, int color) {
        Hub.Live l = new Hub.Live();
        l.type = Hub.SYSTEM;
        l.label = label;
        l.icon = icon;
        l.color = color;
        flash(l, 1800);
    }

    /** Copies a verification code; marked sensitive so Android hides it in the clipboard preview. */
    void copyCode(String code) {
        ClipData clip = ClipData.newPlainText("Code", code);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        getSystemService(ClipboardManager.class).setPrimaryClip(clip);
    }

    private boolean hasUnseen() {
        for (Hub.Item i : Hub.items) if (!i.quiet && !seen.contains(i.sig())) return true;
        return false;
    }

    private boolean remindPosted;
    private final Runnable remind = () -> {
        remindPosted = false;
        // not over the island or the card, and not on top of another effect still playing
        if (!pillAdded && !popupAdded && !ring.animating()) ring.pulse(1, false);
        refresh(false); // schedules the next one if it is still unread
    };

    // screen off: a new or still-unread notification lights the screen for a moment, plays the LED style,
    // and turns it off again. An alarm, not a timer, as the phone sleeps; Android may space them out in deep sleep.
    private static final String WAKE_ACTION = "com.shikra.ring.WAKE";
    private boolean woke;
    private String fgAtWake;
    // each wait twice the last (30 s, 1, 2, 4, 8, then 15 min): 7 lights over about half an hour
    private static final int MAX_WAKES = 7;
    private int wakes;
    private long lastWake = -30_000;
    private PendingIntent wakePi;

    private boolean wakeWanted() {
        Hub.Item top = Hub.top();
        return top != null && !top.quiet && !seen.contains(top.sig())
                && sp.getBoolean(Prefs.WAKE, true) && sp.getBoolean(Prefs.PULSE, true) && !nightQuiet() && !batteryLow();
    }

    /** Under 15% and not charging: the screen stays off, to save what is left. */
    private boolean batteryLow() {
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return false;
        int level = b.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 100) * 100 / Math.max(1, b.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100));
        return b.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) == 0 && level < 15;
    }

    /** 11 PM to 7 AM the screen stays off, if asked; the ring still lights when you wake the phone. */
    private boolean nightQuiet() {
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        return (h >= 23 || h < 7) && sp.getBoolean(Prefs.NIGHT, true);
    }

    private PendingIntent wakePi() {
        if (wakePi == null) wakePi = PendingIntent.getBroadcast(this, 0,
                new Intent(WAKE_ACTION).setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE);
        return wakePi;
    }

    private void scheduleWake() {
        int every = sp.getInt(Prefs.REMIND, Prefs.REMIND_DEF);
        if (every <= 0 || wakes >= MAX_WAKES || !wakeWanted()) return;
        AlarmManager am = getSystemService(AlarmManager.class);
        long wait = Math.min(every * 1000L << Math.max(0, wakes - 1), 15 * 60_000L);
        // time since boot, not the wall clock, so a clock or time zone change does not move it
        long at = android.os.SystemClock.elapsedRealtime() + wait;
        if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, wakePi());
        else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, wakePi());
    }

    private void cancelWake() {
        if (wakePi != null) getSystemService(AlarmManager.class).cancel(wakePi);
    }

    /** Lights the screen unless the phone is in a pocket or face down (proximity sensor covered). */
    private void wakeForLight() {
        // counts tries, not only lights: in a pocket the waits still grow and stop after 7
        if (++wakes > MAX_WAKES) return; // the rest waits for the next new notification
        SensorManager sm = getSystemService(SensorManager.class);
        Sensor prox = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        if (prox == null) { wakeNow(); return; }
        SensorEventListener l = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent e) {
                sm.unregisterListener(this);
                Hub.main.removeCallbacksAndMessages(this);
                if (e.values[0] < prox.getMaximumRange()) scheduleWake(); // covered: try again next time
                else wakeNow();
            }
            @Override public void onAccuracyChanged(Sensor s, int a) {}
        };
        sm.registerListener(l, prox, SensorManager.SENSOR_DELAY_NORMAL, Hub.main);
        // no reading within a second: leave the screen off, try next time
        Hub.main.postAtTime(() -> { sm.unregisterListener(l); scheduleWake(); }, l, android.os.SystemClock.uptimeMillis() + 1000);
    }

    @SuppressWarnings("deprecation") // the one way for a service to turn the screen on; released after 1 s
    private void wakeNow() {
        if (screenOn) return;
        lastWake = android.os.SystemClock.elapsedRealtime();
        PowerManager.WakeLock w = getSystemService(PowerManager.class).newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "shikra:light");
        w.acquire(1000);
        woke = true;
        fgAtWake = fgPkg;
        showCover();
        Hub.main.postDelayed(sleepAgain, 4000); // the short LED style runs 3.5 s
    }

    // we turned the screen on: turn it off again, unless you unlocked it meanwhile
    private final Runnable sleepAgain = () -> {
        if (!woke || !screenOn) return;
        // ringing or on a call: never turn that screen off
        if (getSystemService(AudioManager.class).getMode() != AudioManager.MODE_NORMAL) { woke = false; hideCover(); return; }
        performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    };

    // while we light the screen it stays black (OLED pixels off), only the ring above shows; a touch lifts it
    private View cover;
    private boolean coverAdded;

    private void showCover() {
        if (coverAdded) return;
        if (cover == null) {
            cover = new View(this);
            cover.setBackgroundColor(0xFF000000);
            cover.setOnTouchListener((v, e) -> { woke = false; Hub.main.removeCallbacks(sleepAgain); hideCover(); return true; });
        }
        WindowManager.LayoutParams p = base(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        p.width = p.height = WindowManager.LayoutParams.MATCH_PARENT;
        coverAdded = addView(cover, p);
        // the ring's window goes back on top of the cover
        removeView(ring, ringAdded); ringAdded = false;
        layout();
    }

    private boolean isActivity(String pkg, CharSequence cls) {
        if (cls == null) return false;
        try { getPackageManager().getActivityInfo(new android.content.ComponentName(pkg, cls.toString()), 0); return true; }
        catch (Exception notOne) { return false; }
    }

    private void hideCover() {
        removeView(cover, coverAdded);
        coverAdded = false;
    }

    private void stopRemind() {
        Hub.main.removeCallbacks(remind);
        remindPosted = false;
    }

    private void markSeen() {
        seen = new HashSet<>();
        for (Hub.Item i : Hub.items) seen.add(i.sig());
        refresh(false);
    }

    /** Reports one swipe (D, U, L or R) once the finger has moved 32dp; that touch then is no tap or long-press. */
    private void onSwipe(View v, java.util.function.Consumer<Character> dir) {
        v.setOnTouchListener(new View.OnTouchListener() {
            float x0, y0;
            boolean done;
            @Override public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        x0 = e.getRawX(); y0 = e.getRawY(); done = false;
                        return false;
                    case MotionEvent.ACTION_MOVE: {
                        if (done) return true;
                        float dx = e.getRawX() - x0, dy = e.getRawY() - y0;
                        if (Math.max(Math.abs(dx), Math.abs(dy)) < 32 * density) return false;
                        done = true;
                        view.cancelLongPress();
                        view.setPressed(false);
                        dir.accept(Math.abs(dy) > Math.abs(dx) ? (dy > 0 ? 'D' : 'U') : (dx > 0 ? 'R' : 'L'));
                        return true;
                    }
                    default:
                        return done;
                }
            }
        });
    }

    private static void readBattery(Intent i) {
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level >= 0 && scale > 0) Hub.battery = Math.round(level * 100f / scale);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null) return;
        String p = e.getPackageName().toString();
        // the shade, the keyboard and this app's own windows are not "the app you are in"
        String ime = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        if (p.equals("com.android.systemui") || p.equals(getPackageName()) || (ime != null && ime.startsWith(p + "/"))) return;
        // a call or an alarm took the screen we lit: it is theirs now, lift the black and do not lock it
        // (only a real app screen: the always-on display also reports a window as the screen wakes)
        if (woke && !p.equals(fgAtWake) && isActivity(p, e.getClassName())) {
            woke = false; Hub.main.removeCallbacks(sleepAgain); hideCover();
        }
        fgPkg = p;
    }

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
        Hub.main.removeCallbacks(endFlash);
        Hub.main.removeCallbacks(seenAfterOpen);
        stopRemind();
        cancelWake();
        Hub.main.removeCallbacks(sleepAgain);
        hideCover();
        Hub.flash = null;
        try { unregisterReceiver(screenRx); } catch (Exception ignored) {}
        if (torchCb != null) {
            try { getSystemService(CameraManager.class).unregisterTorchCallback(torchCb); } catch (Exception ignored) {}
            torchCb = null;
        }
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
    public void onSharedPreferenceChanged(SharedPreferences s, String key) {
        if (Prefs.REMIND.equals(key)) stopRemind(); // the next reminder uses the new interval
        refresh(false);
        if (Prefs.LED.equals(key)) ring.blink(s.getInt(key, Prefs.LED_DEF)); // preview the style just picked
        if (Prefs.SPEED.equals(key)) ring.pulse(); // and the speed
    }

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
        // Samsung's dot style: one dot for all apps, so the space of one icon is enough
        int apps = sp.getBoolean(Prefs.DOTS, false) ? Math.min(pk.size(), 1) : pk.size();
        int icons = Math.min(apps + (Hub.live != null ? 1 : 0), 4);

        // you are in that app already: its notifications count as seen (not on the lock screen)
        if (fgPkg != null && screenOn && !locked())
            for (Hub.Item i : Hub.items) if (i.pkg.equals(fgPkg)) seen.add(i.sig());
        // Do Not Disturb: a silenced notification only colours the ring, it never opens the capsule
        boolean notifNew = top != null && !top.quiet && !seen.contains(top.sig());
        ring.keepSeen = sp.getBoolean(Prefs.KEEP, true);
        ring.setStyle(sp.getInt(Prefs.RING, Prefs.RING_DEF) / 10f, sp.getInt(Prefs.SPEED, Prefs.SPEED_DEF));
        ring.setModel(lv, top, notifNew, count, icons,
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

        // reminder: while the newest notification is unread and the screen is on, a sweep every few seconds;
        // a timer only while the screen is on, so it never wakes the phone
        int every = sp.getInt(Prefs.REMIND, Prefs.REMIND_DEF);
        if (notifNew && screenOn && !landscape && every > 0 && sp.getBoolean(Prefs.PULSE, true)) {
            if (!remindPosted) { remindPosted = true; Hub.main.postDelayed(remind, every * 1000L); }
        } else stopRemind();

        // a new message restarts the count, unless the screen lit in the last 5 min (a long chat)
        if (fresh && notifNew && android.os.SystemClock.elapsedRealtime() - lastWake > 5 * 60_000) wakes = 0;
        // a busy chat lights the screen at most every 30 s; the messages between wait for the next alarm
        if (fresh && notifNew && !screenOn && wakeWanted()) {
            if (android.os.SystemClock.elapsedRealtime() - lastWake >= 30_000) { cancelWake(); wakeForLight(); }
            else scheduleWake();
        }
        if (fresh && notifNew && screenOn && sp.getBoolean(Prefs.PULSE, true)) {
            // the ripple runs where it can be seen: now, or once the island has gone and the ring is back
            if (!landscape && !popupAdded) { rippleAfterPill = true; showPill(top); }
            else ring.pulse();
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
        ring.animate().alpha(0f).setDuration(120).start();
        pillKey = it.key;
        // the sender's photo, never on the lock screen (it tells who wrote)
        android.graphics.drawable.Drawable photo = lk || it.photo == null ? null : ring.photo(it);
        pill.show(icon, photo, it.app, lk ? it.app : it.title,
                lk ? "New message" : it.text,
                this::hidePill);
    }

    private boolean rippleAfterPill;

    private void hidePill() {
        pillKey = null;
        if (pill != null) pill.cancel();
        if (ring != null) ring.animate().alpha(1f).setDuration(220).start();
        if (rippleAfterPill && screenOn && ring != null) ring.pulse();
        rippleAfterPill = false;
        if (!pillAdded) return;
        removeView(pill, true);
        pillAdded = false;
    }

    // ---------------- popup ----------------

    private void togglePopup() {
        if (popupAdded) { closePopup(); return; }
        // the outside-touch that closed it was this same tap
        if (SystemClock.uptimeMillis() - popupClosedAt < 350) return;
        if (Hub.currentLive() == null && Hub.top() == null) return;
        if (popup == null) popup = new PopupView(this);
        popup.bind(true);
        // not focusable for its first frame: focus is asked for after it (popupReady), so the two stalls do not add up
        WindowManager.LayoutParams p = popupLp = base(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        p.width = screenW - (int) (24 * density);
        p.height = WindowManager.LayoutParams.WRAP_CONTENT;
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        p.y = barH + (int) (6 * density);
        p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;
        p.windowAnimations = 0;
        popupAdded = addView(popup, p);
        if (!popupAdded) return;
        // grow out of the capsule: start at its size, under the hole
        RectF b = ring.box;
        float capH = b.isEmpty() ? 2 * holeR + 10 * density : b.height();
        popup.reveal(cx - (screenW - p.width) / 2f, b.isEmpty() ? capH : b.width(), capH);
        if (needsTick()) popup.tick();
        // after the card has grown: marking seen shrinks the capsule and moves the tap window,
        // and that window move waits on the system while it is still adding the card's window
        Hub.main.removeCallbacks(seenAfterOpen);
        Hub.main.postDelayed(seenAfterOpen, 600);
    }

    private final Runnable seenAfterOpen = this::markSeen;
    private WindowManager.LayoutParams popupLp;

    /** The card's first frame is drawn: now it takes focus, for the reply box and the back key. */
    void popupReady() {
        if (!popupAdded || popupClosing || popupLp == null) return;
        popupLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        try { wm.updateViewLayout(popup, popupLp); } catch (Exception ignored) {}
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

    /** Closed by the user (tap, ✕, back, swipe, outside): it shrinks into the capsule first. */
    void closePopup() {
        if (!popupAdded || popupClosing) return;
        popupClosing = true;
        popupClosedAt = SystemClock.uptimeMillis(); // the outside tap that closed it must not reopen it
        popup.collapse(this::hidePopup);
    }

    // ---------------- voice messages ----------------

    private android.media.MediaPlayer voice;
    private String voiceUri;
    private java.util.function.Consumer<Boolean> voiceUi;
    private android.media.AudioFocusRequest voiceFocus;

    /**
     * Plays a chat's voice message from the address the app put in its notification; a second tap stops it.
     * If Android does not let us read it, the chat opens in its app instead.
     */
    void playVoice(String uri, Hub.Item it, java.util.function.Consumer<Boolean> ui) {
        boolean same = uri.equals(voiceUri);
        stopVoice();
        if (same) return;
        voiceUri = uri;
        voiceUi = ui;
        try {
            android.media.AudioAttributes aa = new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build();
            // music pauses while the voice message plays and resumes after it
            voiceFocus = new android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(aa).setOnAudioFocusChangeListener(ch -> {
                        // a call's ringtone or navigation takes it for a moment (transient): stop too
                        if (ch == android.media.AudioManager.AUDIOFOCUS_LOSS
                                || ch == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stopVoice();
                    }).build();
            getSystemService(android.media.AudioManager.class).requestAudioFocus(voiceFocus);
            android.media.MediaPlayer p = voice = new android.media.MediaPlayer();
            p.setAudioAttributes(aa);
            p.setDataSource(this, android.net.Uri.parse(uri));
            p.setOnPreparedListener(android.media.MediaPlayer::start);
            p.setOnCompletionListener(x -> stopVoice());
            p.setOnErrorListener((x, w, e) -> { stopVoice(); open(it.content, it.pkg); return true; });
            p.prepareAsync();
            ui.accept(true);
        } catch (Exception e) {
            Log.w("ShikraRing", "voice message not readable, opening the chat", e);
            stopVoice();
            open(it.content, it.pkg);
        }
    }

    private void stopVoice() {
        if (voice != null) { try { voice.release(); } catch (Exception ignored) {} voice = null; }
        if (voiceFocus != null) { getSystemService(android.media.AudioManager.class).abandonAudioFocusRequest(voiceFocus); voiceFocus = null; }
        if (voiceUi != null) voiceUi.accept(false);
        voiceUi = null;
        voiceUri = null;
    }

    /** Closed at once: screen off, rotation, an app opening. */
    void hidePopup() {
        stopVoice();
        popupClosing = false;
        if (popup != null) popup.stopAnim();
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
