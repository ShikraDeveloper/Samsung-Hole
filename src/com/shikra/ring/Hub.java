package com.shikra.ring;

import android.app.Notification;
import android.app.PendingIntent;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Shared in-process state between the notification listener and the overlay. Main thread only. */
final class Hub {
    private Hub() {}

    interface Obs { void onHubChanged(boolean freshNotification); }

    static final Handler main = new Handler(Looper.getMainLooper());

    static NotifService listener;
    static Obs observer;

    static List<Item> items = new ArrayList<>();
    static Live live;

    /** Message time + text per notification key, from the last non-empty publish; null until the first one. */
    private static Map<String, String> seen;

    /** A system event shown for a moment (charger plugged in, ringer mode), like the iPhone's; null most of the time. */
    static Live flash;
    static int battery = -1;

    /** A normal notification that should light the ring. */
    static final int NORMAL = 0, URGENT = 1, PROMO = 2;

    static final class Item {
        String key, pkg, app, title, text;
        int color;
        long postTime;
        /** The message's own time: changes for a new message, not for a silent re-post. */
        long when;
        /** Silenced by Do Not Disturb: never counts as a new message. */
        boolean quiet;
        /** How urgent the light is: NORMAL, URGENT (a code, a call, an alarm) or PROMO (offers, suggestions). */
        int kind;
        /** A one-time code found in the message, or null. */
        String otp;
        /** Chats and mail: the sender's or group's picture, loaded when drawn; null if none. */
        android.graphics.drawable.Icon photo;
        /** Chats: the last messages, oldest first, each {sender, text, data uri, data mime type}; sender null = the
         *  user; uri and mime null unless the message carries a file (a voice message: audio/ogg). Empty if not a chat. */
        List<String[]> msgs = new ArrayList<>();
        /** Chats: how many messages the notification holds (unread, for WhatsApp); 0 if not a chat. */
        int msgCount;
        /** Chats: a group, so each bubble names its sender. */
        boolean group;

        /** Changes for a new message, not for a silent re-post; used for "fresh" and for "seen". */
        String sig() { return Fresh.sig(key, when, text); }
        PendingIntent content;
        Notification.Action reply;
        List<Notification.Action> actions = new ArrayList<>();
    }

    static final int CHARGING = 0, PROGRESS = 1, TIMER = 2, MEDIA = 3, CALL = 4, SYSTEM = 5;

    /** An ongoing thing shown beside the hole. */
    static final class Live {
        int type;
        String key, pkg, app, label;
        /** A system symbol (res/drawable/sys_*) drawn in place of an app icon, tinted in the live colour; 0: the app's icon. */
        int icon;
        int color;
        long when;
        boolean chrono, countDown;
        float progress = -1f;
        MediaController mc;
        PendingIntent content;
        List<Notification.Action> actions = new ArrayList<>();
    }

    static void publish(List<Item> newItems, Live newLive) {
        // fresh = a new key, or a known key whose message time or text changed (chat apps re-use one key
        // per chat; a reaction keeps the old time but changes the text; a silent re-post changes neither).
        // The first load after a start is not fresh, and an empty list (listener gone) keeps what was seen.
        Map<String, String> now = new HashMap<>();
        boolean fresh = false;
        for (Item i : newItems) {
            String sig = i.sig();
            now.put(i.key, sig);
            if (Fresh.isNew(seen, i.key, sig, i.quiet)) fresh = true;
        }
        if (seen == null || !now.isEmpty()) seen = now;
        items = newItems;
        live = newLive;
        notifyObs(fresh);
    }

    static void notifyObs(boolean fresh) {
        if (observer != null) observer.onHubChanged(fresh);
    }

    /** The live activity to show: a real one, else a passing flash. */
    static Live currentLive() {
        return live != null ? live : flash;
    }

    static Item top() {
        return items.isEmpty() ? null : items.get(items.size() - 1);
    }

    // ---- formatting ----

    static String mmss(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s >= 3600) return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    static long mediaPos(MediaController mc) {
        if (mc == null) return -1;
        PlaybackState ps = mc.getPlaybackState();
        if (ps == null) return -1;
        long pos = ps.getPosition();
        if (ps.getState() == PlaybackState.STATE_PLAYING) {
            pos += (long) ((SystemClock.elapsedRealtime() - ps.getLastPositionUpdateTime()) * ps.getPlaybackSpeed());
        }
        return Math.max(0, pos);
    }

    static long mediaDur(MediaController mc) {
        if (mc == null) return -1;
        MediaMetadata md = mc.getMetadata();
        return md == null ? -1 : md.getLong(MediaMetadata.METADATA_KEY_DURATION);
    }

    static boolean mediaPlaying(MediaController mc) {
        if (mc == null) return false;
        PlaybackState ps = mc.getPlaybackState();
        return ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
    }

    /** Text on the right of the hole for a live activity. */
    static String rightText(Live lv) {
        long now = System.currentTimeMillis();
        switch (lv.type) {
            case CALL:
                return lv.chrono ? mmss(now - lv.when) : "";
            case TIMER:
                return lv.countDown ? mmss(lv.when - now) : mmss(now - lv.when);
            case MEDIA: {
                long p = mediaPos(lv.mc);
                return p < 0 ? "" : mmss(p);
            }
            case PROGRESS:
                return Math.round(lv.progress * 100) + "%";
            case CHARGING:
                return battery + "%";
            case SYSTEM:
                return lv.label;
            default:
                return "";
        }
    }

    /** 0..1 for the ring arc, or -1 for a full ring. */
    static float ringProgress(Live lv) {
        switch (lv.type) {
            case MEDIA: {
                long d = mediaDur(lv.mc), p = mediaPos(lv.mc);
                return (d > 0 && p >= 0) ? Math.min(1f, p / (float) d) : -1f;
            }
            case PROGRESS:
            case CHARGING:
                return lv.progress;
            default:
                return -1f;
        }
    }

    static String kindLabel(Live lv) {
        switch (lv.type) {
            case CALL: return "On a call";
            case SYSTEM: return "System";
            case MEDIA: return "Now playing";
            case TIMER: return lv.countDown ? "Timer" : "Running";
            case PROGRESS: return "In progress";
            default: return "Charging";
        }
    }
}
