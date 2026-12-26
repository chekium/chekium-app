package dev.chekium.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/**
 * Payment cards, kept on this phone only (docs/17-mobile-app.md). A page inside the app can
 * list them by name and last four digits, ask for the app's own form to add one, remove one,
 * and ask for one to be sealed for a single approved payment. The card itself never reaches a
 * page: it is typed into the app's own screen (ChekiumCardForm), stored encrypted by a key of the Android Keystore
 * that works only for a few seconds after the person has been checked (fingerprint, face or
 * the screen lock), and leaves only sealed to the key the server made for one approval.
 */
@CapacitorPlugin(name = "ChekiumCards")
public class ChekiumCardsPlugin extends Plugin {
    private static final String PREFS = "chekium_cards";
    private static final String WRAP_ALIAS = "chekium-cards-wrap";
    /** Seconds the Keystore key stays usable after the person is checked. */
    private static final int AUTH_WINDOW_SEC = 15;
    private static final int MAX_CARDS = 10;
    private static final OAEPParameterSpec OAEP = new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT);
    private static final SecureRandom RANDOM = new SecureRandom();

    private interface Checked {
        void run() throws Exception;
    }

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private int authenticators() {
        // "Strong biometric or screen lock" is offered from Android 11 on; before it, any biometric.
        return (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? BiometricManager.Authenticators.BIOMETRIC_STRONG : BiometricManager.Authenticators.BIOMETRIC_WEAK)
            | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
    }

    private boolean canCheck() {
        return BiometricManager.from(getContext()).canAuthenticate(authenticators()) == BiometricManager.BIOMETRIC_SUCCESS;
    }

    /** The Keystore pair every card's own key is wrapped with: anyone may encrypt, decrypting needs the person. Made once. */
    private synchronized PublicKey wrapKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(WRAP_ALIAS)) return store.getCertificate(WRAP_ALIAS).getPublicKey();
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

    private JSONArray index() throws Exception {
        return new JSONArray(prefs().getString("index", "[]"));
    }

    private JSONObject entry(String id) throws Exception {
        JSONArray all = index();
        for (int i = 0; i < all.length(); i++) if (id.equals(all.getJSONObject(i).getString("id"))) return all.getJSONObject(i);
        return null;
    }

    /**
     * Stores a card: its JSON under a key of its own (AES-256-GCM), that key wrapped by the
     * Keystore pair. Beside it, in the clear, only the label and the last four digits.
     */
    private JSObject save(ChekiumCardCheck.Card card, String label) throws Exception {
        String id = UUID.randomUUID().toString();
        String last4 = card.last4();
        byte[] dataKey = new byte[32];
        RANDOM.nextBytes(dataKey);
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        byte[] plain = card.json();
        try {
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(dataKey, "AES"), new GCMParameterSpec(128, iv));
            aes.updateAAD(id.getBytes(StandardCharsets.UTF_8));
            byte[] blob = aes.doFinal(plain);
            // A copy of the public half outside the Keystore: its own object refuses OAEP with SHA-256 for encryption.
            PublicKey wrap = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(wrapKey().getEncoded()));
            Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
            rsa.init(Cipher.ENCRYPT_MODE, wrap, OAEP);
            JSONObject meta = new JSONObject();
            meta.put("id", id);
            meta.put("label", label);
            meta.put("last4", last4);
            JSONArray all = index();
            all.put(meta);
            prefs().edit()
                .putString("key:" + id, Base64.encodeToString(rsa.doFinal(dataKey), Base64.NO_WRAP))
                .putString("iv:" + id, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString("card:" + id, Base64.encodeToString(blob, Base64.NO_WRAP))
                .putString("index", all.toString())
                .apply();
            return view(meta);
        } finally {
            Arrays.fill(dataKey, (byte) 0);
            Arrays.fill(plain, (byte) 0);
        }
    }

    /** The card's JSON; works only within a few seconds of the person being checked. */
    private byte[] load(String id) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        PrivateKey wrap = (PrivateKey) store.getKey(WRAP_ALIAS, null);
        String key = prefs().getString("key:" + id, null), iv = prefs().getString("iv:" + id, null), blob = prefs().getString("card:" + id, null);
        if (wrap == null || key == null || iv == null || blob == null) throw new Exception("no card");
        Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
        rsa.init(Cipher.DECRYPT_MODE, wrap, OAEP);
        byte[] dataKey = rsa.doFinal(Base64.decode(key, Base64.NO_WRAP));
        try {
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(dataKey, "AES"), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            aes.updateAAD(id.getBytes(StandardCharsets.UTF_8));
            return aes.doFinal(Base64.decode(blob, Base64.NO_WRAP));
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    private void forget(String id) throws Exception {
        JSONArray all = index(), kept = new JSONArray();
        for (int i = 0; i < all.length(); i++) if (!id.equals(all.getJSONObject(i).getString("id"))) kept.put(all.getJSONObject(i));
        prefs().edit().remove("key:" + id).remove("iv:" + id).remove("card:" + id).putString("index", kept.toString()).apply();
    }

    private static JSObject view(JSONObject meta) throws Exception {
        JSObject out = new JSObject();
        out.put("id", meta.getString("id"));
        out.put("label", meta.getString("label"));
        out.put("last4", meta.getString("last4"));
        return out;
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
                        call.reject("The card on this phone could not be used. If the screen lock or fingerprints of this phone changed, remove the card and add it again.");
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

    /** Names and last digits of the cards on this phone. Nothing secret. */
    @PluginMethod
    public void list(PluginCall call) {
        try {
            JSArray cards = new JSArray();
            JSONArray all = index();
            for (int i = 0; i < all.length(); i++) cards.put(view(all.getJSONObject(i)));
            JSObject out = new JSObject();
            out.put("cards", cards);
            call.resolve(out);
        } catch (Exception e) {
            call.reject("The cards on this phone could not be read.");
        }
    }

    /** Shows the app's own screen for a new card, checks it, stores the card and answers with its name and last digits. */
    @PluginMethod
    public void add(PluginCall call) {
        if (!canCheck()) { call.reject("Set a screen lock on this phone first: cards are kept behind it."); return; }
        try {
            if (index().length() >= MAX_CARDS) { call.reject("This phone keeps up to " + MAX_CARDS + " cards. Remove one first."); return; }
        } catch (Exception e) {
            call.reject("The cards on this phone could not be read.");
            return;
        }
        // The first card makes the Keystore pair, which can take seconds: started now, while the person types.
        new Thread(() -> {
            try {
                wrapKey();
            } catch (Exception e) {
                // Saving tries again and answers.
            }
        }, "chekium-card-key").start();
        getActivity().runOnUiThread(() -> ChekiumCardForm.show(getActivity(), this::save, new ChekiumCardForm.Done() {
            @Override
            public void saved(JSObject card) {
                call.resolve(card);
            }

            @Override
            public void cancelled() {
                call.reject("Cancelled.");
            }

            @Override
            public void failed() {
                call.reject("The card could not be saved on this phone.");
            }
        }));
    }

    /** Removes a card from this phone, after the person agrees in the app's own dialog: a page cannot do it alone. */
    @PluginMethod
    public void remove(PluginCall call) {
        String id = call.getString("id");
        if (id == null) { call.reject("Not a card."); return; }
        String name;
        try {
            JSONObject meta = entry(id);
            if (meta == null) { call.resolve(); return; }
            name = meta.getString("label") + " \u2022\u2022 " + meta.getString("last4");
        } catch (Exception e) {
            name = "this card";
        }
        final String shown = name;
        getActivity().runOnUiThread(() -> new AlertDialog.Builder(getActivity())
            .setTitle("Remove the card?")
            .setMessage("Remove " + shown + " from this phone? To pay with it again you will have to add it again.")
            .setPositiveButton("Remove", (d, w) -> {
                try {
                    forget(id);
                    call.resolve();
                } catch (Exception e) {
                    call.reject("The card could not be removed from this phone.");
                }
            })
            .setNegativeButton("Cancel", (d, w) -> call.reject("Cancelled."))
            .setOnCancelListener(d -> call.reject("Cancelled."))
            .show());
    }

    /**
     * Hands one card over for one approved payment. The request comes signed by the server
     * (ChekiumRequest): this code checks it, tells the person in its own words what they
     * agree to, and after they agree seals the card to the key that request names
     * (app/src/phonecards.ts). Only the sealed bytes go back to the page.
     */
    @PluginMethod
    public void seal(PluginCall call) {
        final ChekiumRequest request;
        final String card, words;
        try {
            request = ChekiumRequest.open(call.getString("request"), call.getString("signature"), System.currentTimeMillis() / 1000);
            if (!request.isCard()) throw new ChekiumRequest.Refused("Not a payment request.");
            if (ChekiumRequest.answered(request.id)) throw new ChekiumRequest.Refused("This request was answered already.");
            card = request.text("card");
            JSONObject meta = entry(card);
            if (meta == null || !request.text("last4").equals(meta.getString("last4"))) throw new ChekiumRequest.Refused("This card is not on this phone.");
            words = request.cardWords(meta.getString("label"));
        } catch (ChekiumRequest.Refused e) {
            call.reject(e.getMessage());
            return;
        } catch (Exception e) {
            call.reject("Not a payment request.");
            return;
        }
        check(call, request.kind.equals("card") ? "Confirm the payment" : "Confirm the card", words, () -> {
            byte[] plain = load(card);
            try {
                JSObject out = new JSObject();
                out.put("sealed", ChekiumCrypto.seal(request.server(), request.cardAad(), plain));
                ChekiumRequest.markAnswered(request.id);
                call.resolve(out);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        });
    }
}
