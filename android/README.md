# NSCLC-Agent for Android

The web app in [`web/`](../web) as an Android app: the same interface and the
same `nsclc_agent` Python package, running on WebAssembly (Pyodide) in an
Android WebView. The Pyodide runtime ships inside the APK, so the app starts
without a network connection, the first time included. Like the website, it is
for research and teaching only and must not be used for real patients.

## Install

Android 8.0 or later, with an up-to-date WebView (Android System WebView or
Chrome, both updated through Google Play).

Open the signed APK on the phone and, when asked, allow your browser or file
manager to install apps. Or, from a computer with USB debugging on:

```bash
adb install app-release.apk
```

Starting Python takes a few seconds, longer on older phones. An installed copy
can only be updated by an APK signed with the same key (see [Signing](#signing)).

## What the app changes

- **Starts offline.** `prepare_web.py` bundles the Pyodide release that
  `web/worker.js` names (0.27.7; the npm tarball, checked against a pinned
  sha512) and sets `pyodide_base` in `build.json`, so the worker loads the
  runtime from the app instead of jsDelivr. The website keeps the CDN.
- **No web fonts.** The Google Fonts links are dropped from `index.html`; the
  page uses the system fonts, which cover Chinese on Android.
- **Native bridge** `window.NSCLCAndroid` (`NativeBridge.java`): an export opens
  the system "save to" dialog (a WebView cannot download `blob:` URLs), copy
  goes to the clipboard, and the status and navigation bars follow the page's
  light or dark theme.
- **Back gesture** closes the command palette, an open panel (a report, the
  case form) or the case list first, then goes back in the page, then leaves
  the app.
- Links to other sites open in the browser; image and case-file uploads use the
  system file picker.

## Privacy

- The only permission is internet access, used only for the model providers you
  connect (Poe, MiniMax, Azure OpenAI), exactly as in the browser: requests go
  from the phone straight to the provider.
- Cases, settings and API keys stay in the app's WebView storage on the phone.
  Android backup and device-to-device transfer are turned off for the app, so
  they do not leave the phone that way either: export cases before you
  uninstall or change phones.
- WebView usage metrics are opted out; there is no analytics or crash
  reporting.
- Azure OpenAI: allow the origin `https://appassets.androidplatform.net` in the
  resource's CORS settings, as the website needs for its own origin. Poe and
  MiniMax accept any origin.

## Build

Needs JDK 17 or later (21 recommended), the Android SDK with platform 36
(`ANDROID_HOME`, or `sdk.dir` in `android/local.properties`) and Python 3.10+
as `python3` (`python` on Windows; otherwise pass `-Pnsclc.python=/path/to/python`).
The first build downloads Gradle, the Android Gradle plugin and the Pyodide
tarball (cached in `android/.cache/`).

```bash
cd android
./gradlew assembleRelease bundleRelease
```

- `app/build/outputs/apk/release/app-release.apk`: to install directly
- `app/build/outputs/bundle/release/app-release.aab`: for Google Play

Without a signing key both come out unsigned (`app-release-unsigned.apk`).
`./gradlew installDebug` puts a debug build on a connected phone.

The build runs `prepare_web.py` whenever `web/` or `nsclc_agent/` changed, so
the app always carries the current web app and package. The version follows
the package: `versionName` is `nsclc_agent.__version__` and `versionCode` is
major·10⁶ + minor·10⁴ + patch·10² (1.5.0 → 1050000). For an app-only fix on
the same package version, add `-Pnsclc.build=1` (up to 99).

## Signing

A release build is signed when a key is configured, in either of two ways:

- `android/keystore.properties` (git-ignored; copy `keystore.properties.example`)
  with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`; `storeFile`
  is relative to `android/` or absolute;
- or the environment variables `NSCLC_KEYSTORE`, `NSCLC_KEYSTORE_PASSWORD`,
  `NSCLC_KEY_ALIAS` and `NSCLC_KEY_PASSWORD`.

To make a key:

```bash
keytool -genkeypair -v -storetype PKCS12 -keystore nsclc-agent-release.jks -alias nsclc-agent -keyalg RSA -keysize 4096 -validity 10000
```

Keep the keystore and its passwords private, and back them up in two places.
Never commit them (`*.jks`, `*.keystore` and `keystore.properties` are
git-ignored here). Without the key, installed copies can never be updated:
people would have to uninstall, which deletes their cases.

On Google Play, new apps use Play App Signing: this key becomes your upload key
and Google signs what Play delivers. Copies from Play and copies installed from
the APK then carry different signatures and cannot update each other, unless
you give Play this same key as the app signing key when you set the app up.

To check a signed APK:

```bash
apksigner verify --verbose --print-certs app-release.apk
```

## Continuous integration

[`.github/workflows/android.yml`](../.github/workflows/android.yml) runs on pushes
to `main` and `claude/**` and on pull requests that touch `android/`, `web/` or
`nsclc_agent/`, and on demand (Actions → Android app → Run workflow). It runs
the unit tests and lint, builds the APK and the bundle, checks the offline start
in Chromium, and uploads the APK and bundle as the run's `nsclc-agent-android`
artifact. To have them signed, add these repository secrets (Settings → Secrets
and variables → Actions):

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | the keystore file, base64-encoded: `base64 -w0 nsclc-agent-release.jks` (macOS: `base64 -i nsclc-agent-release.jks`) |
| `ANDROID_KEYSTORE_PASSWORD` | the keystore password |
| `ANDROID_KEY_ALIAS` | the key alias (`nsclc-agent`) |
| `ANDROID_KEY_PASSWORD` | the key password |

Without them, and on pull requests from forks, the outputs are unsigned.

## Tests

```bash
cd android && ./gradlew testDebugUnitTest lintRelease
```

```bash
python -m pytest tests/test_android_assets.py
```

```bash
python android/prepare_web.py --out /tmp/nsclc-app && node android/web_smoke.cjs /tmp/nsclc-app/www
```

The Gradle tests cover the asset server (paths, MIME types, the app origin)
and the export and file-picker rules; the Python test covers the bundling with
a stand-in runtime. `web_smoke.cjs` needs Playwright with Chromium, the engine
Android WebView is built from. It serves the bundle the way the app does, with
every other host blocked, on a phone-sized screen, and checks that the runtime
starts offline, a consult runs through the UI, and export, copy, theme and back
reach the native side.

Not covered yet: these checks do not run the app on a phone or an emulator.
Try a build on a real device before you hand it out.

## How it works

- `MainActivity` hosts one WebView. `AssetServer` answers
  `https://appassets.androidplatform.net/` from the APK's `assets/www/`
  (`shouldInterceptRequest`): a secure origin, which Web Workers, WebAssembly
  and storage need. WebViews that do not attribute a Web Worker's requests to
  its page send them through the service-worker client instead, so the same
  server is registered there as well.
- WebAssembly is served as plain `application/wasm`. With a charset parameter
  added, Pyodide hangs at start-up without an error (reproduced in Chromium).
- Keep the host and the application ID (`io.github.psknlr.nsclcagent`) once the
  app is in use: the host keys the stored cases, and the application ID cannot
  change on Google Play. Change the ID in `app/build.gradle.kts` before a first
  Play release if you want another one.
- Java on the Android framework only (no AndroidX, no Kotlin): about 30 KB of
  code next to the web bundle (Pyodide is 13.8 MB uncompressed).
- Pyodide (Mozilla Public License 2.0) is included unmodified; its notice is at
  `assets/www/pyodide/NOTICE.txt` in the APK.
