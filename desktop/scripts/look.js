// Pictures of every section and state of the page, wide and 360 px, for looking at. Nothing is shown on the screen.
//   npx electron scripts/look.js <folder> [name…]
"use strict";
const { app, BrowserWindow } = require("electron");
const fs = require("node:fs");
const path = require("node:path");

const [folder, ...only] = process.argv.slice(2);
const sections = ["overview", "graphs", "disks", "temperatures", "services", "vpn", "backups", "alerts", "apps"];
const shots = [
  ...sections.map((section) => [section, "fixture", section]),
  ...["fine", "many", "unknown", "empty", "signed-out", "not-home", "broken", "offline", "loading"].map((state) => [state, state, "overview"]),
  ["more-broken", "more-broken", "alerts"], ["many-services", "many", "services"], ["unknown-graphs", "unknown", "graphs"], ["no-vpn", "no-vpn", "vpn"],
  ["was-reached", "fixture", "overview", (fake, run) => { fake.state = "offline"; return run("dispatchEvent(new Event('visibilitychange')), document.dispatchEvent(new Event('visibilitychange'))"); }],
  ["menu", "many", "overview", (_fake, run) => run("document.querySelector('.menu').click()")],
  ["ask", "fixture", "apps", (_fake, run) => run("document.querySelector('[data-do=remove-device]').click()")],
  ["reading", "fixture", "graphs", (_fake, run) => run("(() => { const p = document.querySelector('[data-plot]'); p.focus(); for (let i = 0; i < 9; i++) p.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true })); })()")],
];
const wait = (ms) => new Promise((done) => setTimeout(done, ms));

app.commandLine.appendSwitch("use-mock-keychain");
app.commandLine.appendSwitch("force-device-scale-factor", "1");
app.on("window-all-closed", () => {});
app.whenReady().then(look).catch((error) => { console.error(error); app.exit(1); });

async function look() {
  app.dock?.hide();
  fs.mkdirSync(folder, { recursive: true });
  const { fakeServer } = await import("../../web/dev-server.mjs");
  const fake = fakeServer();
  await new Promise((done) => fake.server.listen(0, "127.0.0.1", done));
  const home = `http://127.0.0.1:${fake.server.address().port}/`;
  for (const [size, width, height, zoom] of [["wide", 1180, 800, 1], ["360", 360, 740, 1], ["360-200%", 360, 740, 2], ["wide-200%", 1180, 800, 2]]) {
    for (const [name, state, section, then] of shots) {
      if (only.length && !only.includes(name)) continue;
      if (zoom === 2 && !["overview", "temperatures", "signed-out", "was-reached"].includes(name)) continue;
      const win = new BrowserWindow({ show: false, width, height, useContentSize: true, webPreferences: { offscreen: true, sandbox: true, contextIsolation: true } });
      win.webContents.on("console-message", ({ level, message }) => { if (level !== "info" && !/status of [45]|ERR_EMPTY/.test(message)) console.log(`${size} ${name}: ${message}`); });
      await win.loadURL(`${home}?state=${state}#${section}`);
      win.webContents.setZoomFactor(zoom);
      const run = (code) => win.webContents.executeJavaScript(`${code}; 0`, true);
      await wait(450);
      if (then) { await then(fake, run); await wait(450); }
      const [content, inner, wideOnes] = await win.webContents.executeJavaScript("[document.documentElement.scrollHeight, innerWidth, [...document.querySelectorAll('body *')].filter((e) => e.getBoundingClientRect().right > innerWidth + 1 && !e.closest('.card, .skip, .only-heard, svg')).map((e) => e.tagName + '.' + e.className).slice(0, 4)]");
      if (await win.webContents.executeJavaScript("document.documentElement.scrollWidth > innerWidth")) console.log(`${size} ${name}: wider than the window (${inner}): ${wideOnes}`);
      win.setContentSize(width, Math.min(4000, Math.max(height, Math.ceil(content * zoom))));
      await wait(250);
      fs.writeFileSync(path.join(folder, `${size}-${name}.png`), (await win.webContents.capturePage()).toPNG());
      win.destroy();
    }
  }
  fake.server.close();
  app.quit();
}
