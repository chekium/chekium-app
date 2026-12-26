package dev.chekium.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.HKDFParameters;
import org.bouncycastle.math.ec.rfc7748.X25519;

/**
 * The same sealing as app/src/userkey.ts on the server and the bridge on a computer:
 * X25519, HKDF-SHA256 and AES-256-GCM. Sealed bytes are the sender's one-time public key
 * (32), the nonce (12), the tag (16) and the ciphertext, in base64. Plain Java, so that it
 * runs in a test on a computer as well as on the phone.
 */
final class ChekiumCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();

    private ChekiumCrypto() {}

    static byte[] newPrivateKey() {
        byte[] key = new byte[32];
        X25519.generatePrivateKey(RANDOM, key);
        return key;
    }

    static byte[] publicKey(byte[] privateKey) {
        byte[] pub = new byte[32];
        X25519.generatePublicKey(privateKey, 0, pub, 0);
        return pub;
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    private static byte[] derive(byte[] privateKey, byte[] peer, byte[] ephemeral, byte[] recipient, String aad) throws Exception {
        byte[] shared = new byte[32];
        if (!X25519.calculateAgreement(privateKey, 0, peer, 0, shared, 0)) throw new Exception("bad key");
        HKDFBytesGenerator hkdf = new HKDFBytesGenerator(new SHA256Digest());
        hkdf.init(new HKDFParameters(shared, concat(ephemeral, recipient), ("chekium:v1:ecies:" + aad).getBytes(StandardCharsets.UTF_8)));
        byte[] key = new byte[32];
        hkdf.generateBytes(key, 0, 32);
        Arrays.fill(shared, (byte) 0);
        return key;
    }

    /** Seals to a public key: only the holder of the private half can open. */
    static String seal(byte[] recipient, String aad, byte[] plaintext) throws Exception {
        byte[] eph = newPrivateKey();
        byte[] ephPub = publicKey(eph);
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derive(eph, recipient, ephPub, recipient, aad), "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        byte[] out = cipher.doFinal(plaintext);
        // Java puts the tag after the ciphertext; the format has it before.
        byte[] ct = Arrays.copyOfRange(out, 0, out.length - 16);
        byte[] tag = Arrays.copyOfRange(out, out.length - 16, out.length);
        return Base64.getEncoder().encodeToString(concat(ephPub, iv, tag, ct));
    }

    static byte[] open(byte[] privateKey, String aad, String sealed) throws Exception {
        byte[] raw = Base64.getDecoder().decode(sealed);
        if (raw.length < 60) throw new Exception("too short");
        byte[] ephPub = Arrays.copyOfRange(raw, 0, 32);
        byte[] iv = Arrays.copyOfRange(raw, 32, 44);
        byte[] tag = Arrays.copyOfRange(raw, 44, 60);
        byte[] ct = Arrays.copyOfRange(raw, 60, raw.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(derive(privateKey, ephPub, ephPub, publicKey(privateKey), aad), "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(concat(ct, tag));
    }

    /** What a person compares between the dashboard and the phone: sixteen hex digits in groups. */
    static String fingerprint(byte[] publicKey) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(publicKey);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i > 0 && i % 2 == 0) out.append(' ');
            out.append(String.format("%02x", hash[i]));
        }
        return out.toString();
    }

    /**
     * The answer to a key request: the record's data key, opened with the user's key and
     * sealed to the key the server made for this one request. `bound` is what the answer is
     * bound to: the request and the term the person agreed to (ChekiumRequest.answerAad).
     */
    static String answer(byte[] privateKey, String bound, String aad, String wrapped, String serverKey) throws Exception {
        byte[] server = Base64.getDecoder().decode(serverKey);
        if (server.length != 32) throw new Exception("bad server key");
        byte[] dataKey = open(privateKey, aad, wrapped);
        if (dataKey.length != 32) throw new Exception("bad data key");
        try {
            return seal(server, bound, dataKey);
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    // --- bringing the key from a computer (app/src/keytransfer.ts on the server, the bridge's "transfer")

    static byte[] random32() {
        byte[] out = new byte[32];
        RANDOM.nextBytes(out);
        return out;
    }

    /** What this phone is bound to before the computer picks its random value. */
    static byte[] transferCommitment(byte[] publicKey, byte[] nonce) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(concat("chekium:v1:transfer-commit".getBytes(StandardCharsets.UTF_8), publicKey, nonce));
    }

    /** The code both sides show: six digits from this phone's one-time key and both random values. */
    static String transferCode(byte[] publicKey, byte[] nonce, byte[] computerNonce) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(concat("chekium:v1:transfer-code".getBytes(StandardCharsets.UTF_8), publicKey, nonce, computerNonce));
        long n = ((hash[0] & 0xffL) << 24 | (hash[1] & 0xffL) << 16 | (hash[2] & 0xffL) << 8 | (hash[3] & 0xffL)) % 1000000L;
        String digits = String.format("%06d", n);
        return digits.substring(0, 3) + " " + digits.substring(3);
    }

    /**
     * The key a computer sealed to this phone's one-time key. Only the key with the
     * fingerprint the account uses is accepted; anything else throws.
     */
    static byte[] openTransfer(byte[] oneTimePrivate, String id, String accountFingerprint, String sealed) throws Exception {
        byte[] key = open(oneTimePrivate, "transfer:" + id + ":" + accountFingerprint, sealed);
        if (key.length != 32 || !fingerprint(publicKey(key)).equals(accountFingerprint)) {
            Arrays.fill(key, (byte) 0);
            throw new Exception("another key");
        }
        return key;
    }

    /** A recovery code is the private key in base64url, as the bridge prints it. */
    static byte[] privateKeyFromRecoveryCode(String code) {
        try {
            byte[] raw = Base64.getUrlDecoder().decode(code.trim());
            return raw.length == 32 ? raw : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String recoveryCode(byte[] privateKey) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(privateKey);
    }
}
