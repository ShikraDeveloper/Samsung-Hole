package com.shikra.ring;

import java.util.HashMap;
import java.util.Map;

/**
 * Is a notification new? Pulse, ripple, island and the capsule's colour all hang on this, so it is plain
 * Java with a self-check that CI runs (javac Fresh.java && java com.shikra.ring.Fresh).
 */
final class Fresh {
    private Fresh() {}

    /** Changes for a new message (new time or text), not for a silent re-post of the same one. */
    static String sig(String key, long when, String text) { return key + "|" + when + "|" + text; }

    /**
     * True if this notification is new against what was there before: an unknown key, or a known key with a
     * different signature (chat apps re-use one key per chat). A quiet one (Do Not Disturb) never is,
     * and nothing is new on the first load after a start (before == null).
     */
    static boolean isNew(Map<String, String> before, String key, String sig, boolean quiet) {
        return before != null && !quiet && !sig.equals(before.get(key));
    }

    public static void main(String[] args) {
        Map<String, String> before = new HashMap<>();
        before.put("wa|chat1", sig("wa|chat1", 100, "Hi"));
        check(!isNew(null, "wa|chat1", sig("wa|chat1", 100, "Hi"), false), "first load after a start");
        check(isNew(before, "gm|mail9", sig("gm|mail9", 200, "Invoice"), false), "a new key");
        check(isNew(before, "wa|chat1", sig("wa|chat1", 300, "Kal milte hain?"), false), "same chat, new message");
        check(isNew(before, "wa|chat1", sig("wa|chat1", 100, "Hi!"), false), "same time, changed text (a reaction)");
        check(!isNew(before, "wa|chat1", sig("wa|chat1", 100, "Hi"), false), "silent re-post");
        check(!isNew(before, "gm|mail9", sig("gm|mail9", 200, "Invoice"), true), "quiet (Do Not Disturb)");
        check(!isNew(new HashMap<>(before), "wa|chat1", sig("wa|chat1", 100, "Hi"), false), "same state again");
        System.out.println("Fresh: all checks passed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("Fresh: wrong for " + what);
    }
}
