package com.shikra.ring;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds a one-time code in a message. Plain Java (no Android), so CI runs its self-check: main(). */
final class Otp {
    private Otp() {}

    // the message must say it is a code; a lone number (a price, an order) is not one
    private static final Pattern WORD = Pattern.compile(
            "(?i)\\b(code|otp|verification|verify|passcode|password|pin|one[- ]time|log ?in|sign[- ]?in)\\b|کوڈ|رمز");
    // 3+3 with a dash or space (WhatsApp's 123-456), else 4 to 8 digits not part of a longer number
    // a full stop or comma right after the code ends the sentence; only "4829.13" or "4,829" makes it another number
    private static final Pattern SPLIT = Pattern.compile("(?<![\\d/+])(?<!\\d[.,])(\\d{3})[- ](\\d{3})(?!\\d|[.,]\\d|[/%])");
    private static final Pattern NUM = Pattern.compile("(?<![\\d/+\\-:])(?<!\\d[.,])(\\d{4,8})(?!\\d|[.,]\\d|[/:%])");
    private static final Pattern PRICE = Pattern.compile("(?i)(rs\\.?|pkr|usd|aed|\\$)\\s?$");

    static String find(String s) {
        if (s == null || !WORD.matcher(s).find()) return null;
        Matcher m = SPLIT.matcher(s);
        if (m.find()) return m.group(1) + m.group(2);
        m = NUM.matcher(s);
        while (m.find()) {
            if (PRICE.matcher(s.substring(Math.max(0, m.start() - 5), m.start())).find()) continue;
            return m.group(1);
        }
        return null;
    }

    /** Self-check, run by CI: javac Otp.java && java com.shikra.ring.Otp */
    public static void main(String[] args) {
        check("Your verification code is 482913", "482913");
        check("123456 is your OTP. Do not share it.", "123456");
        check("WhatsApp code 482-913", "482913");
        check("Your verification code is 482913. Do not share it.", "482913");
        check("Code 5521, valid for 5 minutes", "5521");
        check("Your code balance is 4829.13", null);
        check("Use code 7781 to pay Rs 2500", "7781");
        check("Login code: 0392", "0392");
        check("آپ کا کوڈ 5521 ہے", "5521");
        check("Pay Rs. 5000 now", null);
        check("Meeting 5 baje, room 1204", null);
        check("Call 03001234567 for your code", null);
        check("Your code: Rs 4500 balance", null);
        check(null, null);
        System.out.println("Otp: all checks passed");
    }

    private static void check(String in, String want) {
        String got = find(in);
        if (want == null ? got != null : !want.equals(got))
            throw new AssertionError("Otp.find(\"" + in + "\") = " + got + ", want " + want);
    }
}
