package dev.chekium.app;

/**
 * Runs the app's own search for a code in a text message on a computer, for
 * mobile/test/smscode.test.mjs. The same ChekiumSmsCode the Android app uses.
 * Prints the code, or "-" when the message has none.
 */
public final class SmsCodeCheck {
    public static void main(String[] args) {
        String code = ChekiumSmsCode.extract(args.length > 0 ? args[0] : null);
        System.out.println(code == null ? "-" : code);
    }
}
