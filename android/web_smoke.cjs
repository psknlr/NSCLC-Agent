// Offline smoke test of the Android app's web bundle in headless Chromium
// (the engine Android System WebView is built from).
//
//   python android/prepare_web.py --out /tmp/app
//   node android/web_smoke.cjs /tmp/app/www [screenshot.png]
//
// Serves the bundle with the MIME table of the app's AssetServer, blocks
// every host but localhost (DNS and proxy both), emulates a phone and
// stands in for the native bridge (window.NSCLCAndroid) to record its calls.
// Then: the runtime boots from ./pyodide/, a consult runs through the UI, and
// export / copy / theme reach the bridge. Exits non-zero on the first failure.
// Needs Playwright (require("playwright")) with its Chromium.
"use strict";

const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");
const { chromium, devices } = require("playwright");

// Same table as app/src/main/java/.../AssetServer.java.
const MIME = {
  html: "text/html", js: "text/javascript", mjs: "text/javascript", css: "text/css",
  json: "application/json", map: "application/json", wasm: "application/wasm",
  zip: "application/zip", svg: "image/svg+xml", png: "image/png", jpg: "image/jpeg",
  jpeg: "image/jpeg", webp: "image/webp", ico: "image/x-icon", txt: "text/plain",
  woff2: "font/woff2", woff: "font/woff", ttf: "font/ttf",
};

const site = path.resolve(process.argv[2] || "");
const shot = process.argv[3];
if (!fs.existsSync(path.join(site, "index.html"))) {
  console.error("usage: node android/web_smoke.cjs <www dir> [screenshot.png]");
  process.exit(2);
}

const server = http.createServer((req, res) => {
  const rel = decodeURIComponent(new URL(req.url, "http://x").pathname).replace(/^\/+/, "") || "index.html";
  const file = path.join(site, rel);
  if (!file.startsWith(site + path.sep) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) {
    res.writeHead(404, { "Content-Type": "text/plain" }); res.end("not found"); return;
  }
  const mime = MIME[path.extname(file).slice(1).toLowerCase()] || "application/octet-stream";
  // As AssetServer.charset(): only text types carry an encoding.
  const text = mime.startsWith("text/") || mime === "application/json" || mime === "image/svg+xml";
  res.writeHead(200, { "Content-Type": text ? `${mime}; charset=utf-8` : mime,
    "Cache-Control": "no-cache", "X-Content-Type-Options": "nosniff" });
  fs.createReadStream(file).pipe(res);
});

let failures = 0;
function check(label, ok, detail = "") {
  console.log(`${ok ? "PASS" : "FAIL"} ${label}${detail ? ` — ${detail}` : ""}`);
  if (!ok) failures += 1;
}

(async () => {
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const origin = `http://localhost:${server.address().port}`;
  const browser = await chromium.launch({
    args: ["--no-proxy-server", "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost"],
  });
  const context = await browser.newContext({ ...devices["Pixel 7"] });
  const foreign = [];
  context.on("request", (r) => { if (!r.url().startsWith(origin) && !r.url().startsWith("data:") && !r.url().startsWith("blob:")) foreign.push(r.url()); });
  await context.addInitScript(() => {
    const calls = [];
    window.__bridgeCalls = calls;
    window.NSCLCAndroid = {
      saveFile(name, mime, text) { calls.push(["saveFile", name, mime, JSON.parse(text)]); },
      copyText(text) { calls.push(["copyText", text]); return false; },
      setTheme(theme) { calls.push(["setTheme", theme]); },
    };
  });
  const page = await context.newPage();
  const errors = [];
  page.on("console", (m) => { if (m.type() === "error") errors.push(m.text()); });
  page.on("pageerror", (e) => errors.push(String(e)));

  const t0 = Date.now();
  await page.goto(`${origin}/index.html`);
  const note = await page.textContent("#boot-note");
  check("boot note says the runtime is bundled", /运行时已内置于应用/.test(note), note.trim());
  await page.waitForSelector("#boot.hide", { state: "attached", timeout: 180000 });
  const bootNote = await page.textContent("#boot-note");
  check("runtime booted offline from ./pyodide/", !/运行时加载失败/.test(bootNote), `${Date.now() - t0} ms`);
  const version = await page.textContent("#side-version");
  check("agent package loaded", /^v\d/.test(version || ""), version);

  const calls = () => page.evaluate(() => window.__bridgeCalls);
  check("theme reported to the app on start", (await calls()).some((c) => c[0] === "setTheme" && c[1] === "light"));

  const ta = page.locator('textarea[aria-label="会诊输入"]');
  await ta.fill("68岁女性，肺腺癌 cT2bN2bM0，EGFR L858R，ALK阴性，不可切除，脑MRI阴性，无咯血。");
  await page.locator('button.send[aria-label="发送"]').click();
  await page.locator("#stage").getByText("IIIB").first().waitFor({ timeout: 120000 });
  check("governed consult through the UI stages IIIB", true);
  if (shot) {
    await page.waitForTimeout(500);
    await page.screenshot({ path: shot });
  }

  await page.locator('[aria-label="导出会诊"]').first().click();
  const saved = (await calls()).find((c) => c[0] === "saveFile");
  check("export goes to the native saveFile", Boolean(saved) && /^nsclc-case-.*\.json$/.test(saved[1])
    && saved[2] === "application/json" && Array.isArray((saved[3] || {}).messages), saved && saved[1]);

  await page.evaluate(() => copyText("T2bN2bM0"));
  check("copy goes to the native copyText", (await calls()).some((c) => c[0] === "copyText" && c[1] === "T2bN2bM0"));
  await page.evaluate(() => document.querySelector("#theme-btn").click());
  check("theme toggle reported to the app", (await calls()).filter((c) => c[0] === "setTheme").slice(-1)[0][1] === "dark");

  // MainActivity asks nsclcBack() first on the back gesture and only goes
  // back in history (or leaves) when it returns false.
  const back = () => page.evaluate(() => window.nsclcBack());
  await page.locator("button", { hasText: "完整报告" }).first().click();
  await page.waitForSelector("#drawer-host.open", { timeout: 5000 });
  const drawerClosed = await back();
  await page.waitForFunction(() => !document.querySelector("#drawer-host.open"), null, { timeout: 5000 });
  check("back closes an open report", drawerClosed === true);
  await page.locator('button[aria-label="打开会诊记录"]:visible').first().click();
  const railWasOpen = await page.evaluate(() => document.querySelector("#shell").classList.contains("rail-open"));
  const railClosed = await back();
  const railStillOpen = await page.evaluate(() => document.querySelector("#shell").classList.contains("rail-open"));
  check("back closes the case list", railWasOpen && railClosed === true && !railStillOpen);
  check("back with nothing open is left to the app", (await back()) === false);

  check("no request left the device", foreign.length === 0, foreign.slice(0, 3).join(", "));
  check("no console errors", errors.length === 0, errors.slice(0, 3).join(" | "));
  await browser.close();
  server.close();
  console.log(failures ? `\n${failures} FAILED` : "\nall checks passed");
  process.exit(failures ? 1 : 0);
})().catch((err) => { console.error(err); process.exit(1); });
