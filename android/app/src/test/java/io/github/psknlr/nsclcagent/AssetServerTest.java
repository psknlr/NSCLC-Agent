package io.github.psknlr.nsclcagent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

public class AssetServerTest {
    @Test
    public void rootServesIndex() {
        assertEquals("www/index.html", AssetServer.assetPath(null));
        assertEquals("www/index.html", AssetServer.assetPath(""));
        assertEquals("www/index.html", AssetServer.assetPath("/"));
    }

    @Test
    public void pathsMapUnderWww() {
        assertEquals("www/worker.js", AssetServer.assetPath("/worker.js"));
        assertEquals("www/pyodide/pyodide.asm.wasm", AssetServer.assetPath("/pyodide/pyodide.asm.wasm"));
        assertEquals("www/assets/i18n-en.json", AssetServer.assetPath("/assets/i18n-en.json"));
    }

    @Test
    public void refusesAnythingOutsideWww() {
        String[] bad = {"/..", "/../x", "/a/../../x", "/./index.html", "/a/./b", "//index.html",
                "/a//b", "/pyodide/", "/a\\b", "relative.js", "/a\u0000b"};
        for (String path : bad) assertNull(path, AssetServer.assetPath(path));
    }

    @Test
    public void onlyTheAppOriginIsServed() {
        assertTrue(AssetServer.isAppUrl("https", "appassets.androidplatform.net"));
        assertTrue(AssetServer.isAppUrl("HTTPS", "AppAssets.AndroidPlatform.net"));
        assertFalse(AssetServer.isAppUrl("http", "appassets.androidplatform.net"));
        assertFalse(AssetServer.isAppUrl("https", "appassets.androidplatform.net.example.com"));
        assertFalse(AssetServer.isAppUrl("https", "api.poe.com"));
        assertFalse(AssetServer.isAppUrl(null, null));
    }

    @Test
    public void webAssemblyIsServedWithoutParameters() {
        // Streaming compilation refuses "application/wasm; charset=…": Pyodide hangs.
        assertEquals("application/wasm", AssetServer.mimeType("www/pyodide/pyodide.asm.wasm"));
        assertNull(AssetServer.charset("application/wasm"));
        assertNull(AssetServer.charset("application/zip"));
        assertNull(AssetServer.charset("image/png"));
    }

    @Test
    public void textIsUtf8AndScriptsAreJavaScript() {
        assertEquals("text/javascript", AssetServer.mimeType("www/worker.js"));
        assertEquals("text/javascript", AssetServer.mimeType("www/pyodide/pyodide.asm.js"));
        assertEquals("text/html", AssetServer.mimeType("www/index.html"));
        assertEquals("application/json", AssetServer.mimeType("www/pyodide/pyodide-lock.json"));
        assertEquals("application/zip", AssetServer.mimeType("www/nsclc_agent.zip"));
        assertEquals("image/svg+xml", AssetServer.mimeType("www/favicon.svg"));
        for (String mime : new String[] {"text/html", "text/javascript", "text/css", "application/json", "image/svg+xml"}) {
            assertEquals(mime, "utf-8", AssetServer.charset(mime));
        }
    }

    /** A new file type in web/ needs a MIME type here, or WebView may refuse it. */
    @Test
    public void everyWebFileHasAKnownType() throws IOException {
        Path web = Paths.get("../../web");
        assertTrue("run from android/app", Files.isDirectory(web));
        List<String> unknown = new ArrayList<>();
        try (Stream<Path> files = Files.walk(web)) {
            files.filter(Files::isRegularFile)
                    .filter(p -> !p.toString().contains("__pycache__"))
                    .map(p -> p.getFileName().toString())
                    .filter(name -> !name.endsWith(".py"))   // as web/build.py: not shipped
                    .filter(name -> AssetServer.mimeType(name).equals("application/octet-stream"))
                    .forEach(unknown::add);
        }
        assertEquals(new ArrayList<String>(), unknown);
        for (String runtime : new String[] {"pyodide.js", "pyodide.asm.js", "pyodide.asm.wasm",
                "python_stdlib.zip", "pyodide-lock.json", "nsclc_agent.zip", "build.json"}) {
            assertNotEquals(runtime, "application/octet-stream", AssetServer.mimeType(runtime));
        }
    }
}
