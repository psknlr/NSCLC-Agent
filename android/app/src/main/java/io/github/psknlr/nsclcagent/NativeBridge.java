package io.github.psknlr.nsclcagent;

import android.os.Build;
import android.webkit.JavascriptInterface;

import java.io.IOException;

/**
 * window.NSCLCAndroid — what the page (web/assets/app.js, `Host`) asks of the
 * app. Called on WebView's JavaBridge thread. Every capability is harmless on
 * its own: a save always goes through the system's "Save as" picker.
 */
final class NativeBridge {
    static final String NAME = "NSCLCAndroid";

    private final MainActivity activity;

    NativeBridge(MainActivity activity) {
        this.activity = activity;
    }

    /** Save a text file (a consult or run export) where the user chooses. */
    @JavascriptInterface
    public void saveFile(String name, String mime, String text) {
        if (text == null) return;
        try {
            activity.stageExport(text);
        } catch (IOException e) {
            activity.runOnUiThread(() -> activity.toast(R.string.save_failed));
            return;
        }
        String type = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
        activity.runOnUiThread(() -> activity.askWhereToSave(FileRules.safeName(name), type));
    }

    /**
     * Copy text to the clipboard. Returns true when the user has already
     * been told the outcome (Android 13+ confirms copies itself; a failure
     * shows a message here), false when the page should confirm it.
     */
    @JavascriptInterface
    public boolean copyText(String text) {
        if (text == null) return false;
        if (activity.copyText(text)) return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
        activity.runOnUiThread(() -> activity.toast(R.string.copy_failed));
        return true;
    }

    /** The page's theme ("light" or "dark"), for the system bars around it. */
    @JavascriptInterface
    public void setTheme(String theme) {
        boolean dark = "dark".equals(theme);
        if (!dark && !"light".equals(theme)) return;
        activity.runOnUiThread(() -> activity.applyTheme(dark));
    }
}
