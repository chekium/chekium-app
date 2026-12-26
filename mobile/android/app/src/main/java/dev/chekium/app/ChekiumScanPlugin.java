package dev.chekium.app;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;

/**
 * Reads one QR code with the phone's camera and hands its text to the page that asked.
 * The scanner screen is Google's (Play services): the app itself holds no camera
 * permission and sees no picture, only the text of the code. What the text means is for
 * the page to decide (static/scan.js accepts a Chekium sign-in code and nothing else).
 */
@CapacitorPlugin(name = "ChekiumScan")
public class ChekiumScanPlugin extends Plugin {
    @PluginMethod
    public void scan(PluginCall call) {
        GmsBarcodeScannerOptions options = new GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build();
        GmsBarcodeScanner scanner = GmsBarcodeScanning.getClient(getActivity(), options);
        scanner
            .startScan()
            .addOnSuccessListener(code -> {
                String text = code.getRawValue();
                if (text == null) {
                    call.reject("The code could not be read.");
                    return;
                }
                JSObject out = new JSObject();
                out.put("text", text);
                call.resolve(out);
            })
            .addOnCanceledListener(() -> call.reject("Scanning was cancelled."))
            .addOnFailureListener(e -> call.reject("The scanner could not start. Check that Google Play services is up to date and try again."));
    }
}
