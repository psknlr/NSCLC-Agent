package io.github.psknlr.nsclcagent;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JsResult;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The whole app: one WebView running the NSCLC-Agent web app from the APK.
 * The agent itself is the unchanged Python package under Pyodide in a Web
 * Worker (web/worker.js); this class only hosts it — assets, file picking
 * and saving, dialogs, the back gesture, system bars and recovery when the
 * WebView renderer dies.
 */
public final class MainActivity extends Activity {
    private static final int PICK_FILES = 1;
    private static final int SAVE_FILE = 2;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static long lastRendererLoss;

    private FrameLayout root;
    private WebView webView;
    private ValueCallback<Uri[]> pickCallback;
    private OnBackInvokedCallback backCallback;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        AssetServer server = new AssetServer(getApplicationContext().getAssets());
        ServiceWorkerController.getInstance().setServiceWorkerClient(new WorkerRequests(server));

        root = new FrameLayout(this);
        webView = new WebView(this);
        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        setUpWindow();
        applyTheme(isNightMode());
        setUpWebView(server);

        if (state == null || webView.restoreState(state) == null) {
            webView.loadUrl(AssetServer.START_URL);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback = this::goBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }
    }

    // ------------------------------------------------------------ window

    @SuppressWarnings("deprecation")
    private void setUpWindow() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;  // applyTheme() colours the bars
        // Edge to edge (enforced from Android 15): the page is padded by the
        // system bars, display cutout and keyboard; the root's colour (the
        // page background) shows behind the bars.
        Window window = getWindow();
        window.setDecorFitsSystemWindows(false);
        WindowManager.LayoutParams params = window.getAttributes();
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        window.setAttributes(params);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        }
        window.setStatusBarContrastEnforced(false);
        window.setNavigationBarContrastEnforced(false);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets pad = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(pad.left, pad.top, pad.right, pad.bottom);
            return WindowInsets.CONSUMED;
        });
    }

    private boolean isNightMode() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Match the system bars to the page's theme (NativeBridge.setTheme). */
    @SuppressWarnings("deprecation")
    void applyTheme(boolean dark) {
        if (isFinishing() || isDestroyed()) return;
        int background = getColor(dark ? R.color.page_bg_dark : R.color.page_bg_light);
        root.setBackgroundColor(background);
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (controller != null) controller.setSystemBarsAppearance(dark ? 0 : light, light);
        } else {
            window.setStatusBarColor(background);
            window.setNavigationBarColor(background);
            View decor = window.getDecorView();
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            int flags = decor.getSystemUiVisibility();
            decor.setSystemUiVisibility(dark ? flags & ~light : flags | light);
        }
    }

    // ------------------------------------------------------------ WebView

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void setUpWebView(AssetServer server) {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);     // localStorage: the consult history
        settings.setAllowFileAccess(false);
        settings.setSupportMultipleWindows(false);  // target=_blank → shouldOverrideUrlLoading
        WebView.setWebContentsDebuggingEnabled(
                (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        webView.addJavascriptInterface(new NativeBridge(this), NativeBridge.NAME);
        webView.setWebViewClient(new PageClient(server));
        webView.setWebChromeClient(new ChromeClient());
        webView.setDownloadListener((url, userAgent, disposition, mime, length) ->
                openExternally(Uri.parse(url)));
    }

    /** App pages stay in the WebView; links elsewhere open in the browser. */
    private final class PageClient extends WebViewClient {
        private final AssetServer server;

        PageClient(AssetServer server) {
            this.server = server;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return server.handle(request);
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (AssetServer.isAppUrl(request.getUrl())) return false;
            if (request.isForMainFrame()) openExternally(request.getUrl());
            return true;
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            // The renderer crashed or was killed to reclaim memory. Consults are
            // saved in localStorage, so start over with a fresh WebView — unless
            // it just happened, which would only loop.
            if (view != webView) return true;
            root.removeView(webView);
            webView.destroy();
            webView = null;
            long now = SystemClock.elapsedRealtime();
            boolean again = lastRendererLoss != 0 && now - lastRendererLoss < 15_000;
            lastRendererLoss = now;
            if (again) {
                toast(R.string.renderer_gone);
                finish();
            } else {
                recreate();
            }
            return true;
        }
    }

    /**
     * Requests made inside the Pyodide Web Worker (importScripts, fetch).
     * Current WebViews attribute them to the page, so PageClient serves them;
     * older ones route them to the service-worker client instead, and without
     * this the runtime could not load there. Static: outlives the activity.
     */
    private static final class WorkerRequests extends ServiceWorkerClient {
        private final AssetServer server;

        WorkerRequests(AssetServer server) {
            this.server = server;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
            return server.handle(request);
        }
    }

    /** File picking (<input type=file>) and the page's alert()/confirm(). */
    private final class ChromeClient extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (pickCallback != null) pickCallback.onReceiveValue(null);
            pickCallback = callback;
            String[] types = FileRules.pickerTypes(params.getAcceptTypes());
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(types.length == 1 ? types[0] : "image/*");
            if (types.length > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, types);
            if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            try {
                startActivityForResult(intent, PICK_FILES);
                return true;
            } catch (ActivityNotFoundException e) {
                pickCallback = null;
                toast(R.string.no_file_picker);
                return false;
            }
        }

        @Override
        public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
            showDialog(message, result, false);
            return true;
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
            showDialog(message, result, true);
            return true;
        }
    }

    private void showDialog(String message, JsResult result, boolean confirm) {
        if (isFinishing() || isDestroyed()) {
            result.cancel();
            return;
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, (d, which) -> result.confirm())
                .setOnCancelListener(d -> result.cancel());
        if (confirm) dialog.setNegativeButton(android.R.string.cancel, (d, which) -> result.cancel());
        dialog.show();
    }

    void openExternally(Uri url) {
        String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http") && !scheme.equals("mailto")) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            toast(R.string.no_app_for_link);
        }
    }

    // ------------------------------------------------------------ files

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_FILES) {
            if (pickCallback != null) {
                pickCallback.onReceiveValue(resultCode == RESULT_OK ? picked(data) : null);
                pickCallback = null;
            }
        } else if (requestCode == SAVE_FILE) {
            finishSave(resultCode == RESULT_OK && data != null ? data.getData() : null);
        }
    }

    private static Uri[] picked(Intent data) {
        if (data == null) return null;
        ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            Uri[] uris = new Uri[clip.getItemCount()];
            for (int i = 0; i < uris.length; i++) uris[i] = clip.getItemAt(i).getUri();
            return uris;
        }
        return data.getData() == null ? null : new Uri[] {data.getData()};
    }

    /** The export waits in the cache until the user has chosen where it goes. */
    private File stagedExport() {
        return new File(getCacheDir(), "export.pending");
    }

    void stageExport(String text) throws IOException {
        try (OutputStream out = new FileOutputStream(stagedExport())) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    void askWhereToSave(String name, String mime) {
        if (isFinishing() || isDestroyed()) return;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime)
                .putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(intent, SAVE_FILE);
        } catch (ActivityNotFoundException e) {
            toast(R.string.save_failed);
        }
    }

    private void finishSave(Uri target) {
        File staged = stagedExport();
        ContentResolver resolver = getContentResolver();
        Handler main = new Handler(Looper.getMainLooper());
        IO.execute(() -> {
            if (target == null) {
                staged.delete();
                return;
            }
            boolean ok = false;
            try (InputStream in = new FileInputStream(staged);
                 OutputStream out = resolver.openOutputStream(target, "wt")) {
                if (out != null) {
                    byte[] buffer = new byte[64 * 1024];
                    for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                    ok = true;
                }
            } catch (IOException | RuntimeException e) {
                ok = false;
            } finally {
                staged.delete();
            }
            boolean saved = ok;
            main.post(() -> toast(saved ? R.string.saved : R.string.save_failed));
        });
    }

    /** True when the text is on the clipboard. Any thread. */
    boolean copyText(String text) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) return false;
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    void toast(int message) {
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------ back

    /**
     * Back closes what the page has open (window.nsclcBack in app.js), then
     * goes back through its pages; from the first page the app moves to the
     * background, keeping the runtime and any running consult alive.
     */
    private void goBack() {
        if (webView == null) {
            moveTaskToBack(true);
            return;
        }
        webView.evaluateJavascript("typeof nsclcBack === 'function' && nsclcBack()", handled -> {
            if ("true".equals(handled)) return;
            if (webView != null && webView.canGoBack()) webView.goBack();
            else moveTaskToBack(true);
        });
    }

    /**
     * Android 12L and older only. From 13 the manifest opts in to
     * enableOnBackInvokedCallback, so back reaches backCallback instead and
     * this is not called (lint cannot see that split).
     */
    @Override
    @SuppressWarnings("deprecation")
    @SuppressLint("GestureBackNavigation")
    public void onBackPressed() {
        goBack();
    }

    // ------------------------------------------------------------ lifecycle

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (webView != null) webView.saveState(out);
    }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        }
        if (pickCallback != null) {
            pickCallback.onReceiveValue(null);
            pickCallback = null;
        }
        if (webView != null) {
            root.removeView(webView);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
