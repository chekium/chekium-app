package dev.chekium.app;

import android.content.Intent;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import android.net.Uri;
import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(ChekiumKeyPlugin.class);
        registerPlugin(ChekiumScanPlugin.class);
        registerPlugin(ChekiumCardsPlugin.class);
        registerPlugin(ChekiumPushPlugin.class);
        registerPlugin(ChekiumSmsPlugin.class);
        super.onCreate(savedInstanceState);
        openLink(getIntent());
        // Back (the button or the gesture) goes to the page before, as in a browser; from the
        // first page it leaves the app in the background instead of closing it.
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView view = getBridge() == null ? null : getBridge().getWebView();
                if (view != null && view.canGoBack()) view.goBack();
                else moveTaskToBack(true);
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openLink(intent);
    }

    /** A chekium.dev link the phone handed to the app (a sign-in link from the e-mail) opens in the app's own page. */
    private void openLink(Intent intent) {
        Uri link = intent == null ? null : intent.getData();
        if (link == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        if (!"https".equals(link.getScheme()) || !"chekium.dev".equals(link.getHost())) return;
        if (getBridge() == null) return;
        getBridge().getWebView().post(() -> getBridge().getWebView().loadUrl(link.toString()));
    }
}
