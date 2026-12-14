package com.shikra.ring;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private Prefs() {}

    static final String SIDES = "sides", PULSE = "pulse", LEFT = "left", RIGHT = "right", EXTRA = "extra";
    /** Samsung shows notifications in the status bar as one dot, not an icon per app (the user's choice there). */
    static final String DOTS = "dots";
    /** After notifications are read: a small island with their app icons and count (true), or just the ring. */
    static final String KEEP = "keepSeen";
    /** True while the user has the accessibility service on; false once they turn it off. */
    static final String WANTED = "a11yWanted";
    /** How the ring blinks when the phone wakes with unseen notifications: 0 breathe, 1 blink, 2 chase, 3 dot, 4 shine. */
    static final String LED = "led";
    static final int LED_DEF = 2;
    /** While a notification is unread and the screen is on: one sweep of the light every this many seconds; 0 off. */
    static final String REMIND = "remind";
    static final int REMIND_DEF = 30;
    /** Screen off: light the screen for a moment for new notifications, and again at the reminder interval. */
    static final String WAKE = "wake";
    /** ... but not from 11 PM to 7 AM. */
    static final String NIGHT = "nightQuiet";
    /** Ring thickness in tenths of a dp, and the light's speed in ms per sweep. */
    static final String RING = "ringW", SPEED = "sweepMs";
    static final int RING_DEF = 18, SPEED_DEF = 1500;
    /** Space kept free for the clock (left) and the system icons (right), in dp. */
    static final int LEFT_DEF = 64, RIGHT_DEF = 96, EXTRA_DEF = 1;

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("ring", Context.MODE_PRIVATE);
    }
}
