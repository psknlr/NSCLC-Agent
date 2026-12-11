package io.github.psknlr.nsclcagent;

import android.content.res.AssetManager;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Serves the bundled web app (APK assets/www, built by android/prepare_web.py)
 * at https://appassets.androidplatform.net/ — a secure origin, so fetch, Web
 * Workers and WebAssembly behave as on the website. Requests to any other
 * host (the model provider the user configures) return null and go to the
 * network unchanged.
 *
 * The origin also keys the WebView's localStorage, where the consult history
 * lives: changing HOST would orphan every user's saved consults.
 */
final class AssetServer {
    static final String HOST = "appassets.androidplatform.net";
    static final String START_URL = "https://" + HOST + "/index.html";
    private static final String ROOT = "www/";

    private final AssetManager assets;

    AssetServer(AssetManager assets) {
        this.assets = assets;
    }

    static boolean isAppUrl(Uri url) {
        return url != null && isAppUrl(url.getScheme(), url.getHost());
    }

    static boolean isAppUrl(String scheme, String host) {
        return "https".equalsIgnoreCase(scheme) && HOST.equalsIgnoreCase(host);
    }

    /** The response for an app URL, or null to let WebView fetch it from the network. */
    WebResourceResponse handle(WebResourceRequest request) {
        Uri url = request.getUrl();
        if (!isAppUrl(url)) return null;
        String method = request.getMethod();
        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
            return error(405, "Method Not Allowed");
        }
        String asset = assetPath(url.getPath());
        if (asset == null) return error(404, "Not Found");
        InputStream body;
        try {
            body = assets.open(asset, AssetManager.ACCESS_STREAMING);
        } catch (IOException missing) {
            return error(404, "Not Found");
        }
        String mime = mimeType(asset);
        return new WebResourceResponse(mime, charset(mime), 200, "OK", headers(), body);
    }

    /**
     * The asset path for a decoded URL path, or null for one that does not
     * name a file under www/ ("..", empty or dot segments, backslashes).
     */
    static String assetPath(String urlPath) {
        if (urlPath == null || urlPath.isEmpty() || urlPath.equals("/")) return ROOT + "index.html";
        if (urlPath.charAt(0) != '/' || urlPath.indexOf('\\') >= 0 || urlPath.indexOf('\0') >= 0) return null;
        String path = urlPath.substring(1);
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return null;
        }
        return ROOT + path;
    }

    /** MIME type by extension; android/web_smoke.cjs serves with the same table. */
    static String mimeType(String path) {
        int dot = path.lastIndexOf('.');
        String ext = dot < 0 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
        switch (ext) {
            case "html": case "htm": return "text/html";
            case "js": case "mjs": return "text/javascript";
            case "css": return "text/css";
            case "json": case "map": return "application/json";
            case "wasm": return "application/wasm";
            case "zip": return "application/zip";
            case "svg": return "image/svg+xml";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "webp": return "image/webp";
            case "ico": return "image/x-icon";
            case "txt": return "text/plain";
            case "woff2": return "font/woff2";
            case "woff": return "font/woff";
            case "ttf": return "font/ttf";
            default: return "application/octet-stream";
        }
    }

    /**
     * Only text types carry an encoding. Older WebViews append it to the
     * Content-Type header ("; charset=…"), and WebAssembly streaming
     * compilation refuses application/wasm with any parameter: Pyodide then
     * hangs at start-up without an error (reproduced in Chromium).
     */
    static String charset(String mime) {
        boolean text = mime.startsWith("text/") || mime.equals("application/json")
                || mime.equals("image/svg+xml");
        return text ? "utf-8" : null;
    }

    private static Map<String, String> headers() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-cache");
        headers.put("X-Content-Type-Options", "nosniff");
        return headers;
    }

    private static WebResourceResponse error(int status, String reason) {
        return new WebResourceResponse("text/plain", "utf-8", status, reason, headers(),
                new ByteArrayInputStream(new byte[0]));
    }
}
