package dev.chekium.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import androidx.activity.result.ActivityResult;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.android.gms.auth.api.phone.SmsRetriever;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Status;

/**
 * Reads the one-time code out of ONE text message, and only after the person says yes.
 *
 * The app holds no permission to read messages. It asks Google Play services (the SMS User
 * Consent API) to watch for the next message that carries a code, for at most five minutes.
 * When one comes, Android itself shows the message and asks "Allow Chekium to read this
 * message?". Only on Allow does the app get that message, takes the code out of it
 * (ChekiumSmsCode) and hands the code alone to the page that asked (static/code.js), which
 * puts it in the field. A message from a number in the person's contacts is never offered.
 */
@CapacitorPlugin(name = "ChekiumSms")
public class ChekiumSmsPlugin extends Plugin {
    private static final String GMS = "com.google.android.gms";
    private static final String PROMPT = "com.google.android.gms.auth.api.phone.ui.UserConsentPromptActivity";

    private BroadcastReceiver receiver;
    private PluginCall waiting;

    /** Starts watching. Resolves with { code } once, or rejects: "timeout", "declined", "no_code", "unavailable". */
    @PluginMethod
    public void listen(PluginCall call) {
        stopWatching("replaced");
        waiting = call;
        call.setKeepAlive(true);
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!SmsRetriever.SMS_RETRIEVED_ACTION.equals(intent.getAction())) return;
                Bundle extras = intent.getExtras();
                Status status = extras == null ? null : (Status) extras.get(SmsRetriever.EXTRA_STATUS);
                if (status == null) return;
                if (status.getStatusCode() == CommonStatusCodes.TIMEOUT) {
                    stopWatching("timeout");
                    return;
                }
                if (status.getStatusCode() != CommonStatusCodes.SUCCESS) return;
                Intent consent = extras.getParcelable(SmsRetriever.EXTRA_CONSENT_INTENT);
                PluginCall call = waiting;
                if (consent == null || call == null) return;
                // Only Google's own consent screen is opened, whatever the broadcast carried.
                ComponentName target = consent.resolveActivity(context.getPackageManager());
                if (target == null || !GMS.equals(target.getPackageName()) || !PROMPT.equals(target.getClassName())) {
                    stopWatching("unavailable");
                    return;
                }
                consent.removeFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                unregister();
                try {
                    startActivityForResult(call, consent, "consentResult");
                } catch (Exception e) {
                    stopWatching("unavailable");
                }
            }
        };
        // Only Google Play services may send this broadcast: it needs the SEND permission.
        ContextCompat.registerReceiver(getContext(), receiver, new IntentFilter(SmsRetriever.SMS_RETRIEVED_ACTION),
            SmsRetriever.SEND_PERMISSION, null, ContextCompat.RECEIVER_EXPORTED);
        SmsRetriever.getClient(getActivity()).startSmsUserConsent(null).addOnFailureListener(e -> stopWatching("unavailable"));
    }

    /** Stops watching; the page calls it when the code was entered another way. */
    @PluginMethod
    public void stop(PluginCall call) {
        stopWatching("stopped");
        call.resolve();
    }

    @ActivityCallback
    private void consentResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        waiting = null;
        Intent data = result.getData();
        if (result.getResultCode() != Activity.RESULT_OK || data == null) {
            call.setKeepAlive(false);
            call.reject("declined");
            return;
        }
        String code = ChekiumSmsCode.extract(data.getStringExtra(SmsRetriever.EXTRA_SMS_MESSAGE));
        call.setKeepAlive(false);
        if (code == null) {
            call.reject("no_code");
            return;
        }
        JSObject out = new JSObject();
        out.put("code", code);
        call.resolve(out);
    }

    private void unregister() {
        if (receiver == null) return;
        try {
            getContext().unregisterReceiver(receiver);
        } catch (IllegalArgumentException ignored) {
            // Not registered any more.
        }
        receiver = null;
    }

    private void stopWatching(String why) {
        unregister();
        PluginCall call = waiting;
        waiting = null;
        if (call == null) return;
        call.setKeepAlive(false);
        call.reject(why);
    }

    @Override
    protected void handleOnDestroy() {
        stopWatching("stopped");
        super.handleOnDestroy();
    }
}
