package dev.chekium.app;

import java.util.Base64;

/**
 * Runs what leaves the phone on a computer, for mobile/test/seal.test.mjs: sealing a card to
 * the key of one payment, and answering a request for a login's key. The same ChekiumCrypto
 * the Android app uses. Only throwaway keys and made-up values pass through here.
 */
public final class SealCheck {
    private static byte[] b64(String value) {
        return Base64.getDecoder().decode(value);
    }

    public static void main(String[] args) throws Exception {
        try {
            switch (args[0]) {
                case "seal":
                    System.out.println(ChekiumCrypto.seal(b64(args[1]), args[2], b64(args[3])));
                    break;
                case "answer":
                    System.out.println(ChekiumCrypto.answer(b64(args[1]), args[2], args[3], args[4], args[5]));
                    break;
                default:
                    System.exit(2);
            }
        } catch (Exception e) {
            System.out.println("refused");
        }
    }
}
