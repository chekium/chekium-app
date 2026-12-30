package dev.chekium.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the one-time code in a text message. The page that asked gets this code and nothing
 * else of the message. Plain Java, no Android: it is compiled and run on a computer by
 * mobile/test/smscode.test.mjs.
 */
public final class ChekiumSmsCode {
    private ChekiumSmsCode() {}

    // A run of 4 to 8 digits that is not part of a longer number; "123 456" and "123-456" count as one.
    private static final Pattern DIGITS = Pattern.compile("(?<![0-9A-Za-z])([0-9]{3}[ -][0-9]{3}|[0-9]{4,8})(?![0-9A-Za-z])");
    // Otherwise letters and digits together, 4 to 10 long, with at least one digit (e.g. "G-7K2P9Q").
    private static final Pattern MIXED = Pattern.compile("(?<![0-9A-Za-z])(?=[0-9A-Za-z]*[0-9])(?=[0-9A-Za-z]*[A-Z])([0-9A-Z]{4,10})(?![0-9A-Za-z])");
    // Words that say the number next to them is the code.
    private static final Pattern CUE = Pattern.compile("(?iu)(code|otp|pin|password|passcode|enter|код|пароль|κωδικ)");
    // Words that say the number after them is a card or an account, not a code: "card *4417", "ending in 4417".
    private static final Pattern NOT_A_CODE = Pattern.compile("(?iu)(card|ending|ends|account|acct|карт[аыеу]?|счет[ауе]?|счёт[ауе]?)\\W{0,3}(in\\W{0,2})?[*•x]{0,8}$|[*•]$");

    /** The code, or null when the message has none we can tell. */
    public static String extract(String message) {
        if (message == null) return null;
        String text = message.length() > 1000 ? message.substring(0, 1000) : message;
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        Matcher cue = CUE.matcher(text);
        java.util.List<int[]> cues = new java.util.ArrayList<>();
        while (cue.find()) cues.add(new int[] { cue.start(), cue.end() });
        Matcher m = DIGITS.matcher(text);
        while (m.find()) {
            String found = m.group(1).replaceAll("[ -]", "");
            // An amount or a date is not a code: "12.50", "1,200", "30/12/2026", "16:21".
            if (touches(text, m.start(), m.end(), ".,/:") || looksLikeYear(found)) continue;
            if (NOT_A_CODE.matcher(text.substring(Math.max(0, m.start() - 24), m.start())).find()) continue;
            int distance = cues.isEmpty() ? m.start() : nearest(cues, m.start(), m.end());
            if (distance < bestDistance) {
                bestDistance = distance;
                best = found;
            }
        }
        if (best != null) return best;
        Matcher mixed = MIXED.matcher(text);
        return mixed.find() ? mixed.group(1) : null;
    }

    private static boolean touches(String text, int start, int end, String marks) {
        boolean before = start >= 2 && marks.indexOf(text.charAt(start - 1)) >= 0 && Character.isDigit(text.charAt(start - 2));
        boolean after = end + 1 < text.length() && marks.indexOf(text.charAt(end)) >= 0 && Character.isDigit(text.charAt(end + 1));
        return before || after;
    }

    private static boolean looksLikeYear(String digits) {
        return digits.length() == 4 && (digits.startsWith("19") || digits.startsWith("20")) && Integer.parseInt(digits) >= 1990 && Integer.parseInt(digits) <= 2099;
    }

    private static int nearest(java.util.List<int[]> cues, int start, int end) {
        int best = Integer.MAX_VALUE;
        for (int[] c : cues) {
            int d = c[1] <= start ? start - c[1] : c[0] >= end ? c[0] - end : 0;
            if (d < best) best = d;
        }
        return best;
    }
}
