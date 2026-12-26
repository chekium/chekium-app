package dev.chekium.app;

import java.util.Base64;

/**
 * Runs the phone's side of a key transfer on a computer, for mobile/test/transfer.test.mjs:
 * the same ChekiumCrypto the Android app uses. Only throwaway keys pass through here.
 */
public final class TransferCheck {
    private static byte[] b64(String value) {
        return Base64.getDecoder().decode(value);
    }

    private static String b64(byte[] value) {
        return Base64.getEncoder().encodeToString(value);
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "vector":
                System.out.println(b64(ChekiumCrypto.transferCommitment(b64(args[1]), b64(args[2]))));
                System.out.println(ChekiumCrypto.transferCode(b64(args[1]), b64(args[2]), b64(args[3])));
                break;
            case "begin": {
                byte[] oneTime = ChekiumCrypto.newPrivateKey();
                byte[] nonce = ChekiumCrypto.random32();
                byte[] pub = ChekiumCrypto.publicKey(oneTime);
                System.out.println(b64(oneTime));
                System.out.println(b64(pub));
                System.out.println(b64(nonce));
                System.out.println(b64(ChekiumCrypto.transferCommitment(pub, nonce)));
                break;
            }
            case "finish":
                try {
                    byte[] key = ChekiumCrypto.openTransfer(b64(args[1]), args[2], args[3], args[4]);
                    System.out.println("ok " + ChekiumCrypto.fingerprint(ChekiumCrypto.publicKey(key)));
                } catch (Exception e) {
                    System.out.println("refused");
                }
                break;
            default:
                System.exit(2);
        }
    }
}
