package dev.chekium.app;

/**
 * Runs what the app's card form does to typed text on a computer, for
 * mobile/test/cardform.test.mjs: the same ChekiumCardCheck the Android app uses.
 * Every answer starts with "=" so that an empty one is still a line.
 */
public final class CardFormCheck {
    public static void main(String[] args) {
        switch (args[0]) {
            case "groups":
                System.out.println("=" + ChekiumCardCheck.groups(args[1]));
                break;
            case "expiry":
                System.out.println("=" + ChekiumCardCheck.expiryText(args[1], false));
                break;
            case "type": {
                // Keys one by one, as the form sees them; "<" is backspace.
                String text = "";
                for (char key : args[1].toCharArray()) {
                    boolean deleting = key == '<';
                    text = deleting ? text.substring(0, Math.max(0, text.length() - 1)) : text + key;
                    text = ChekiumCardCheck.expiryText(text, deleting);
                }
                System.out.println("=" + text);
                break;
            }
            case "check":
                try {
                    ChekiumCardCheck.Card card = ChekiumCardCheck.check(args[1], args[2], args[3], args[4], 2026, 12);
                    System.out.println("=ok " + card.month + " " + card.year + " " + card.last4());
                } catch (ChekiumCardCheck.Invalid e) {
                    System.out.println("=" + e.field);
                }
                break;
            default:
                throw new IllegalArgumentException(args[0]);
        }
    }
}
