package dev.chekium.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.InputType;
import android.util.Base64;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

/**
 * The user's key, kept on this phone. Pages inside the app can ask whether a key is here
 * and ask it to answer one key request; the private half never reaches them. It is stored
 * encrypted by a key of the Android Keystore that works only for a few seconds after the
 * person has been checked (fingerprint, face or the screen lock), and every use says what
 * it is for. A recovery code is typed into and shown by native dialogs only.
 */
@CapacitorPlugin(name = "ChekiumKey")
public class ChekiumKeyPlugin extends Plugin {
    private static final String PREFS = "chekium_userkey";
    private static final String WRAP_ALIAS = "chekium-userkey-wrap";
    /** Seconds the Keystore key stays usable after the person is checked. */
    private static final int AUTH_WINDOW_SEC = 15;
    private static final OAEPParameterSpec OAEP = new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT);

    private interface Checked {
        void run() throws Exception;
    }

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private byte[] storedPublic() {
        String value = prefs().getString("public", null);
        return value == null ? null : Base64.decode(value, Base64.NO_WRAP);
    }

    private int authenticators() {
        // "Strong biometric or screen lock" is offered from Android 11 on; before it, any biometric.
        return (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? BiometricManager.Authenticators.BIOMETRIC_STRONG : BiometricManager.Authenticators.BIOMETRIC_WEAK)
            | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
    }

    private boolean canCheck() {
        return BiometricManager.from(getContext()).canAuthenticate(authenticators()) == BiometricManager.BIOMETRIC_SUCCESS;
    }

    /** The Keystore pair that wraps the user's key: anyone may encrypt, decrypting needs the person. */
    private PublicKey wrapKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(WRAP_ALIAS)) store.deleteEntry(WRAP_ALIAS);
        KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_DECRYPT)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setKeySize(2048)
            .setUserAuthenticationRequired(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            spec.setUserAuthenticationParameters(AUTH_WINDOW_SEC, KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL);
        } else {
            spec.setUserAuthenticationValidityDurationSeconds(AUTH_WINDOW_SEC);
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
        generator.initialize(spec.build());
        return generator.generateKeyPair().getPublic();
    }

    private void save(byte[] privateKey) throws Exception {
        // A copy of the public half outside the Keystore: its own object refuses OAEP with SHA-256 for encryption.
        PublicKey wrap = java.security.KeyFactory.getInstance("RSA").generatePublic(new java.security.spec.X509EncodedKeySpec(wrapKey().getEncoded()));
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
        cipher.init(Cipher.ENCRYPT_MODE, wrap, OAEP);
        prefs().edit()
            .putString("private", Base64.encodeToString(cipher.doFinal(privateKey), Base64.NO_WRAP))
            .putString("public", Base64.encodeToString(ChekiumCrypto.publicKey(privateKey), Base64.NO_WRAP))
            .apply();
    }

    /** The private key; works only within a few seconds of the person being checked. */
    private byte[] loadKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        PrivateKey wrap = (PrivateKey) store.getKey(WRAP_ALIAS, null);
        String sealed = prefs().getString("private", null);
        if (wrap == null || sealed == null) throw new Exception("no key");
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
        cipher.init(Cipher.DECRYPT_MODE, wrap, OAEP);
        return cipher.doFinal(Base64.decode(sealed, Base64.NO_WRAP));
    }

    private void forget() throws Exception {
        prefs().edit().clear().apply();
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(WRAP_ALIAS)) store.deleteEntry(WRAP_ALIAS);
    }

    /** Asks for the fingerprint, face or screen lock with the reason shown, then runs `then`. */
    private void check(PluginCall call, String reason, Checked then) {
        check(call, reason, null, then);
    }

    /** `words`, when given, is the longer text under the title: it wraps, a subtitle may be cut. */
    private void check(PluginCall call, String reason, String words, Checked then) {
        getActivity().runOnUiThread(() -> {
            BiometricPrompt prompt = new BiometricPrompt(getActivity(), ContextCompat.getMainExecutor(getContext()), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                    try {
                        then.run();
                    } catch (Exception e) {
                        call.reject("The key on this phone could not be used.");
                    }
                }

                @Override
                public void onAuthenticationError(int code, @NonNull CharSequence message) {
                    call.reject("Not confirmed.");
                }
            });
            prompt.authenticate(new BiometricPrompt.PromptInfo.Builder().setTitle("Chekium").setSubtitle(reason).setDescription(words).setAllowedAuthenticators(authenticators()).build());
        });
    }

    private JSObject state() throws Exception {
        JSObject out = new JSObject();
        byte[] pub = storedPublic();
        out.put("exists", pub != null);
        out.put("protection", canCheck() ? "your fingerprint, face or screen lock" : "none");
        if (pub != null) {
            out.put("public_key", Base64.encodeToString(pub, Base64.NO_WRAP));
            out.put("fingerprint", ChekiumCrypto.fingerprint(pub));
        }
        return out;
    }

    private void showCode(String code, Runnable then) {
        getActivity().runOnUiThread(() ->
            new AlertDialog.Builder(getActivity())
                .setTitle("Recovery code")
                .setMessage(code + "\n\nWrite it down and keep it where you keep other recovery codes. It is the only way to put this key on another device or to get it back.")
                .setCancelable(false)
                .setPositiveButton("I have saved it", (d, w) -> then.run())
                .show());
    }

    private boolean ready(PluginCall call) {
        if (canCheck()) return true;
        call.reject("Set a screen lock on this phone first: the key is kept behind it.");
        return false;
    }

    @PluginMethod
    public void status(PluginCall call) {
        try {
            call.resolve(state());
        } catch (Exception e) {
            call.reject("The key state could not be read.");
        }
    }

    /** Makes a key on this phone and shows its recovery code once, in a native dialog. */
    @PluginMethod
    public void create(PluginCall call) {
        if (storedPublic() != null) { call.reject("This phone already has a key."); return; }
        if (!ready(call)) return;
        try {
            byte[] key = ChekiumCrypto.newPrivateKey();
            save(key);
            String code = ChekiumCrypto.recoveryCode(key);
            Arrays.fill(key, (byte) 0);
            showCode(code, () -> {
                try { call.resolve(state()); } catch (Exception e) { call.reject("The key state could not be read."); }
            });
        } catch (Exception e) {
            call.reject("The key could not be saved on this phone.");
        }
    }

    /** Puts an existing key on this phone: the person types its recovery code into a native dialog. */
    @PluginMethod
    public void recover(PluginCall call) {
        if (storedPublic() != null) { call.reject("This phone already has a key."); return; }
        if (!ready(call)) return;
        getActivity().runOnUiThread(() -> {
            EditText field = new EditText(getActivity());
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            new AlertDialog.Builder(getActivity())
                .setTitle("Recovery code")
                .setMessage("The code of the key your account already uses. On the computer that has it: npx -y @chekium/mcp recovery")
                .setView(field)
                .setNegativeButton("Cancel", (d, w) -> call.reject("Cancelled."))
                .setOnCancelListener(d -> call.reject("Cancelled."))
                .setPositiveButton("Use this key", (d, w) -> {
                    byte[] key = ChekiumCrypto.privateKeyFromRecoveryCode(field.getText().toString());
                    if (key == null) { call.reject("This is not a recovery code."); return; }
                    try {
                        save(key);
                        Arrays.fill(key, (byte) 0);
                        call.resolve(state());
                    } catch (Exception e) {
                        call.reject("The key could not be saved on this phone.");
                    }
                })
                .show();
        });
    }

    // --- bringing the key from the computer that holds it (app/src/keytransfer.ts).
    // The one-time pair lives in this object's memory only. A page can start a transfer and
    // pass public values along, but it never sees the pair's private half or the key that
    // arrives, and the code the person compares is worked out and shown here.

    private byte[] transferPrivate, transferNonce, transferComputerNonce;

    private synchronized void wipeTransfer() {
        if (transferPrivate != null) Arrays.fill(transferPrivate, (byte) 0);
        transferPrivate = null;
        transferNonce = null;
        transferComputerNonce = null;
    }

    private static byte[] decode32(String value) {
        try {
            byte[] raw = value == null ? null : Base64.decode(value, Base64.NO_WRAP);
            return raw != null && raw.length == 32 ? raw : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Makes the one-time pair and gives out a commitment to it; the public key itself goes out later. */
    @PluginMethod
    public synchronized void transferBegin(PluginCall call) {
        if (storedPublic() != null) { call.reject("This phone already has a key."); return; }
        if (!ready(call)) return;
        try {
            wipeTransfer();
            transferPrivate = ChekiumCrypto.newPrivateKey();
            transferNonce = ChekiumCrypto.random32();
            JSObject out = new JSObject();
            out.put("commitment", Base64.encodeToString(ChekiumCrypto.transferCommitment(ChekiumCrypto.publicKey(transferPrivate), transferNonce), Base64.NO_WRAP));
            call.resolve(out);
        } catch (Exception e) {
            wipeTransfer();
            call.reject("The transfer could not be started.");
        }
    }

    /** Whether a transfer begun on this phone is in progress, and its code once there is one. */
    @PluginMethod
    public synchronized void transferPending(PluginCall call) {
        JSObject out = new JSObject();
        out.put("pending", transferPrivate != null);
        try {
            if (transferPrivate != null) {
                byte[] pub = ChekiumCrypto.publicKey(transferPrivate);
                out.put("commitment", Base64.encodeToString(ChekiumCrypto.transferCommitment(pub, transferNonce), Base64.NO_WRAP));
                if (transferComputerNonce != null) out.put("code", ChekiumCrypto.transferCode(pub, transferNonce, transferComputerNonce));
            }
            call.resolve(out);
        } catch (Exception e) {
            call.reject("The transfer state could not be read.");
        }
    }

    /**
     * The computer's random value has arrived: shows the code and gives out this phone's
     * one-time public key. A transfer takes one such value; a second, different one ends it,
     * or whoever passes the values along could try values until the code suited them.
     */
    @PluginMethod
    public synchronized void transferCode(PluginCall call) {
        byte[] nonce = decode32(call.getString("nonce"));
        if (transferPrivate == null) { call.reject("No transfer in progress."); return; }
        if (nonce == null) { call.reject("Not a transfer."); return; }
        if (transferComputerNonce != null && !Arrays.equals(transferComputerNonce, nonce)) {
            wipeTransfer();
            call.reject("This transfer was interfered with. Start again.");
            return;
        }
        transferComputerNonce = nonce;
        try {
            byte[] pub = ChekiumCrypto.publicKey(transferPrivate);
            String code = ChekiumCrypto.transferCode(pub, transferNonce, nonce);
            JSObject out = new JSObject();
            out.put("public_key", Base64.encodeToString(pub, Base64.NO_WRAP));
            out.put("nonce", Base64.encodeToString(transferNonce, Base64.NO_WRAP));
            out.put("code", code);
            getActivity().runOnUiThread(() ->
                new AlertDialog.Builder(getActivity())
                    .setTitle("Code: " + code)
                    .setMessage("Your computer will show a code too. Type yes there only if it shows " + code + ". If it shows another code, answer no: your master secret would go to somebody else.")
                    .setCancelable(false)
                    .setNegativeButton("Cancel", (d, w) -> { wipeTransfer(); call.reject("Cancelled."); })
                    .setPositiveButton("Continue", (d, w) -> call.resolve(out))
                    .show());
        } catch (Exception e) {
            wipeTransfer();
            call.reject("The transfer could not go on.");
        }
    }

    /**
     * Takes the key the computer sealed to this phone's one-time key and stores it as
     * `recover` does. Only the key with the account's fingerprint is stored. The one-time
     * pair is gone afterwards, whatever the outcome.
     */
    @PluginMethod
    public synchronized void transferFinish(PluginCall call) {
        String id = call.getString("id"), sealed = call.getString("sealed"), wanted = call.getString("fingerprint");
        try {
            if (transferPrivate == null || transferComputerNonce == null) { call.reject("No transfer in progress."); return; }
            if (id == null || sealed == null || wanted == null) { call.reject("Not a transfer."); return; }
            if (storedPublic() != null) { call.reject("This phone already has a key."); return; }
            byte[] key;
            try {
                key = ChekiumCrypto.openTransfer(transferPrivate, id, wanted, sealed);
            } catch (Exception e) {
                call.reject("What arrived is not the master secret of your account. Nothing was stored.");
                return;
            }
            try {
                save(key);
                call.resolve(state());
            } catch (Exception e) {
                call.reject("The key could not be saved on this phone.");
            } finally {
                Arrays.fill(key, (byte) 0);
            }
        } finally {
            wipeTransfer();
        }
    }

    @PluginMethod
    public void transferCancel(PluginCall call) {
        wipeTransfer();
        call.resolve();
    }

    @PluginMethod
    public void showRecoveryCode(PluginCall call) {
        if (storedPublic() == null) { call.reject("This phone has no key."); return; }
        check(call, "Show the recovery code of your key", () -> {
            byte[] key = loadKey();
            String code = ChekiumCrypto.recoveryCode(key);
            Arrays.fill(key, (byte) 0);
            showCode(code, call::resolve);
        });
    }

    /**
     * Answers one key request (see app/src/userkey.ts). The request comes signed by the
     * server (ChekiumRequest): this code checks it, tells the person in its own words which
     * login, on which site and for how long, and after they agree seals the data key of that
     * one login to the one-time key the request names, bound to the term they agreed to.
     */
    @PluginMethod
    public void answer(PluginCall call) {
        byte[] pub = storedPublic();
        if (pub == null) { call.reject("This phone has no key."); return; }
        final ChekiumRequest request;
        final String grant = call.getString("grant"), words;
        try {
            request = ChekiumRequest.open(call.getString("request"), call.getString("signature"), System.currentTimeMillis() / 1000);
            if (!request.kind.equals("key")) throw new ChekiumRequest.Refused("Not a key request.");
            if (ChekiumRequest.answered(request.id)) throw new ChekiumRequest.Refused("This request was answered already.");
            String wanted = request.text("key");
            if (!wanted.equals(ChekiumCrypto.fingerprint(pub))) {
                throw new ChekiumRequest.Refused("This login is protected by another key (" + ChekiumRequest.line(wanted, 40) + ") than the one on this phone.");
            }
            words = request.keyWords(grant);
        } catch (ChekiumRequest.Refused e) {
            call.reject(e.getMessage());
            return;
        } catch (Exception e) {
            call.reject("The key state could not be read.");
            return;
        }
        check(call, "Confirm the login", words, () -> {
            byte[] key = loadKey();
            try {
                JSObject out = new JSObject();
                out.put("id", request.id);
                out.put("sealed", ChekiumCrypto.answer(key, request.answerAad(grant), request.text("aad"), request.text("wrapped"), request.serverKey));
                ChekiumRequest.markAnswered(request.id);
                call.resolve(out);
            } catch (Exception e) {
                call.reject("The key on this phone does not open this login.");
            } finally {
                Arrays.fill(key, (byte) 0);
            }
        });
    }

    @PluginMethod
    public void remove(PluginCall call) {
        check(call, "Remove the key from this phone", () -> {
            forget();
            call.resolve(state());
        });
    }
}
