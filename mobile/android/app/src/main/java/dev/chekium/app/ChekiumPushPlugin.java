package dev.chekium.app;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * Tells the page whether this build can take push messages at all. A build made without
 * google-services.json has no Firebase settings, and asking Firebase for a token in it
 * stops the app; the page (static/push.js) asks here first and leaves such a build alone.
 * The settings file, when present at build time, becomes the string resource read below.
 */
@CapacitorPlugin(name = "ChekiumPush")
public class ChekiumPushPlugin extends Plugin {
    @PluginMethod
    public void available(PluginCall call) {
        int id = getContext().getResources().getIdentifier("google_app_id", "string", getContext().getPackageName());
        JSObject out = new JSObject();
        out.put("available", id != 0);
        call.resolve(out);
    }
}
