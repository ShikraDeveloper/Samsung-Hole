package com.shikra.ring;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private Prefs() {}

    static final String SIDES = "sides", PULSE = "pulse", LEFT = "left", RIGHT = "right", EXTRA = "extra";
    /** True while the user has the accessibility service on; false once they turn it off. */
    static final String WANTED = "a11yWanted";
    /** Space kept free for the clock (left) and the system icons (right), in dp. */
    static final int LEFT_DEF = 64, RIGHT_DEF = 96, EXTRA_DEF = 1;

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("ring", Context.MODE_PRIVATE);
    }
}
