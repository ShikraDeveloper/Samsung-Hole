package com.shikra.ring;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.pm.PackageManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads notifications (only while the system has it bound) and publishes them to Hub. */
public class NotifService extends NotificationListenerService {

    private final Runnable rebuild = this::rebuild;
    private final Runnable heal = this::healA11y;
    private final Map<String, String> labels = new HashMap<>();

    @Override
    public void onListenerConnected() {
        Hub.listener = this;
        schedule();
        // the listener is rebound after every boot; check once, after AppOps has settled
        Hub.main.postDelayed(heal, 10_000);
    }

    @Override
    public void onListenerDisconnected() {
        if (Hub.listener == this) Hub.listener = null;
        Hub.main.removeCallbacks(rebuild);
        Hub.main.removeCallbacks(heal);
        Hub.publish(new ArrayList<>(), null);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) { schedule(); }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) { schedule(); }

    /** Coalesce bursts of updates (media/progress apps post often). */
    private void schedule() {
        Hub.main.removeCallbacks(rebuild);
        Hub.main.postDelayed(rebuild, 250);
    }

    /**
     * Android sometimes drops the accessibility service at boot ("disallowed by AppOps" before its
     * state is loaded). Put it back, but only if the user had it on and granted, once, via adb:
     * pm grant com.shikra.ring android.permission.WRITE_SECURE_SETTINGS
     */
    private void healA11y() {
        if (checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return;
        if (!Prefs.get(this).getBoolean(Prefs.WANTED, false)) return;
        ContentResolver cr = getContentResolver();
        String me = new ComponentName(this, OverlayService.class).flattenToString();
        String s = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (s != null) for (String part : s.split(":")) if (me.equals(part)) return;
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                s == null || s.isEmpty() ? me : s + ":" + me);
        Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        Log.i("ShikraRing", "accessibility service was dropped by Android; turned it back on");
    }

    void dismiss(String key) {
        try { cancelNotification(key); } catch (Exception ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void rebuild() {
        StatusBarNotification[] arr;
        try { arr = getActiveNotifications(); } catch (Exception e) { return; }
        if (arr == null) arr = new StatusBarNotification[0];

        RankingMap rankings = null;
        try { rankings = getCurrentRanking(); } catch (Exception ignored) {}
        Ranking ranking = new Ranking();

        List<Hub.Item> items = new ArrayList<>();
        Hub.Live best = null;

        for (StatusBarNotification sbn : arr) {
            String pkg = sbn.getPackageName();
            if ("android".equals(pkg) || "com.android.systemui".equals(pkg)) continue;
            Notification n = sbn.getNotification();
            if (n == null) continue;
            Bundle ex = n.extras;
            boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0 || !sbn.isClearable();
            CharSequence titleCs = ex.getCharSequence(Notification.EXTRA_TITLE);
            String title = titleCs == null ? "" : titleCs.toString();

            // ---- live activities ----
            Hub.Live lv = null;
            Object tok = ex.getParcelable(Notification.EXTRA_MEDIA_SESSION);
            if (tok instanceof MediaSession.Token) {
                try {
                    MediaController mc = new MediaController(this, (MediaSession.Token) tok);
                    if (Hub.mediaPlaying(mc)) {
                        lv = new Hub.Live();
                        lv.type = Hub.MEDIA;
                        lv.mc = mc;
                        MediaMetadata md = mc.getMetadata();
                        String t = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_TITLE);
                        lv.label = (t == null || t.isEmpty()) ? title : t;
                    }
                } catch (Exception ignored) {}
                if (lv == null) continue; // paused media: not a light
            } else if (Notification.CATEGORY_CALL.equals(n.category) && ongoing) {
                lv = new Hub.Live();
                lv.type = Hub.CALL;
                lv.label = title;
                lv.chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER); // when>0 is always true, so it timed ringing calls
                lv.when = n.when;
            } else if (ongoing && ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) {
                lv = new Hub.Live();
                lv.type = Hub.TIMER;
                lv.label = title;
                lv.chrono = true;
                lv.countDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN);
                lv.when = n.when;
            } else if (ongoing && ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0
                    && !ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) {
                lv = new Hub.Live();
                lv.type = Hub.PROGRESS;
                lv.label = title.isEmpty() ? label(pkg) : title;
                lv.progress = Math.min(1f, ex.getInt(Notification.EXTRA_PROGRESS, 0)
                        / (float) ex.getInt(Notification.EXTRA_PROGRESS_MAX, 1));
            }

            if (lv != null) {
                lv.key = sbn.getKey();
                lv.pkg = pkg;
                lv.app = label(pkg);
                lv.color = colorFor(this, pkg, n, lv.type);
                lv.content = n.contentIntent;
                if (n.actions != null) Collections.addAll(lv.actions, n.actions);
                if (best == null || lv.type > best.type) best = lv;
                continue;
            }

            // ---- normal notifications ----
            if (ongoing) continue;
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            boolean ranked = rankings != null && rankings.getRanking(sbn.getKey(), ranking);
            if (ranked && ranking.getImportance() < NotificationManager.IMPORTANCE_DEFAULT) continue;

            CharSequence txt = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (txt == null) txt = ex.getCharSequence(Notification.EXTRA_TEXT);
            String text = txt == null ? "" : txt.toString();
            if (title.isEmpty() && text.isEmpty()) continue;

            Hub.Item it = new Hub.Item();
            it.key = sbn.getKey();
            it.pkg = pkg;
            it.app = label(pkg);
            it.title = title.isEmpty() ? it.app : title;
            it.text = text;
            it.otp = Otp.find(text);
            if (it.otp == null) it.otp = Otp.find(title);
            it.color = colorFor(this, pkg, n, -1);
            it.postTime = sbn.getPostTime();
            it.when = n.when > 0 ? n.when : it.postTime;
            // Do Not Disturb (or the user's "hide pop-ups") silenced it: light the ring, but no island or pulse
            it.quiet = ranked && (!ranking.matchesInterruptionFilter()
                    || (ranking.getSuppressedVisualEffects() & NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK) != 0);
            it.content = n.contentIntent;
            // chats (MessagingStyle: WhatsApp, Telegram, Messages…): picture, last messages, group senders
            android.os.Parcelable[] ms = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (ms != null || Notification.CATEGORY_MESSAGE.equals(n.category) || Notification.CATEGORY_EMAIL.equals(n.category))
                it.photo = n.getLargeIcon();
            if (ms != null) {
                List<Notification.MessagingStyle.Message> list = Notification.MessagingStyle.Message.getMessagesFromBundleArray(ms);
                for (Notification.MessagingStyle.Message m : list) if (m.getSenderPerson() != null) it.msgCount++; // not the user's own replies
                java.util.Set<String> senders = new java.util.HashSet<>();
                for (int k = Math.max(0, list.size() - 3); k < list.size(); k++) {
                    Notification.MessagingStyle.Message m = list.get(k);
                    if (m.getText() == null) continue;
                    android.app.Person p = m.getSenderPerson();
                    String who = p == null ? null : (p.getName() == null ? "" : p.getName().toString());
                    if (who != null && !who.isEmpty()) senders.add(who);
                    android.net.Uri data = m.getDataUri();
                    it.msgs.add(new String[]{who, m.getText().toString(),
                            data == null ? null : data.toString(), m.getDataMimeType()});
                }
                // a group, or (apps that do not say so) messages from more than one person: name each sender
                it.group = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) || senders.size() > 1;
            }
            if (n.actions != null) {
                for (Notification.Action a : n.actions) {
                    RemoteInput[] ri = a.getRemoteInputs();
                    boolean isReply = false;
                    if (ri != null) for (RemoteInput r : ri) if (r.getAllowFreeFormInput()) isReply = true;
                    if (isReply && it.reply == null) it.reply = a;
                    else if (!isReply) it.actions.add(a);
                }
            }
            items.add(it);
        }

        Collections.sort(items, (a, b) -> Long.compare(a.postTime, b.postTime));
        Hub.publish(items, best);
    }

    private String label(String pkg) {
        String l = labels.get(pkg);
        if (l != null) return l;
        try {
            PackageManager pm = getPackageManager();
            l = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            l = pkg;
        }
        labels.put(pkg, l);
        return l;
    }

    static int colorFor(android.content.Context ctx, String pkg, Notification n, int liveType) {
        switch (pkg) {
            case "com.whatsapp":
            case "com.whatsapp.w4b": return 0xFF25D366;
            case "org.telegram.messenger":
            case "org.telegram.messenger.web":
            case "org.thunderdog.challegram": return 0xFF2AABEE;
            case "com.google.android.gm": return 0xFFEA4335;
            case "com.instagram.android": return 0xFFE1306C;
            case "com.facebook.orca": return 0xFF0084FF;
            case "com.google.android.apps.messaging":
            case "com.samsung.android.messaging": return 0xFF3B82F6;
            case "com.samsung.android.dialer":
            case "com.google.android.dialer": return liveType == Hub.CALL ? 0xFF4ADE80 : 0xFFF59E0B;
            case "io.heckel.ntfy": return 0xFFEA4B71;
            default: break;
        }
        if (liveType == Hub.CALL) return 0xFF4ADE80;
        if (liveType == Hub.MEDIA) return 0xFFF0A36F;
        if (liveType == Hub.TIMER) return 0xFFFB923C;
        int c = n.color;
        if (c != 0 && c != Notification.COLOR_DEFAULT) {
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
            if (max - min > 40 && max > 70) return c | 0xFF000000; // skip greys/black
        }
        // no colour of its own: the main colour of its icon, else the default blue
        int ic = iconColor(ctx, pkg);
        return ic != 0 ? ic : 0xFF4FC3F7;
    }

    // shortcut: kept until the app restarts, so an app that changes its icon keeps the old colour till then
    private static final java.util.Map<String, Integer> iconColors = new java.util.HashMap<>();

    private static int iconColor(android.content.Context c, String pkg) {
        Integer known = iconColors.get(pkg);
        if (known != null) return known;
        int col = 0;
        try {
            android.graphics.drawable.Drawable d = c.getPackageManager().getApplicationIcon(pkg);
            android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, 24, 24);
            d.draw(new android.graphics.Canvas(bm));
            int[] px = new int[24 * 24];
            bm.getPixels(px, 0, 24, 0, 0, 24, 24);
            bm.recycle();
            col = Tint.dominant(px);
        } catch (Exception ignored) {}
        iconColors.put(pkg, col);
        return col;
    }
}
