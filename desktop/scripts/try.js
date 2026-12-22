// The whole app against a pretended server with real certificates and proofs. Nothing is shown on the screen: no window,
// no tray, no notification, no Keychain, and its own folder that is deleted at the end.
//   npm run try -- [folder for pictures]        PACKED=<app.asar> tries the packed program instead of src/
"use strict";
const assert = require("node:assert/strict");
const { app, safeStorage } = require("electron");
const fs = require("node:fs");
const path = require("node:path");
const { temporary, certificate, listen, close } = require("../test/helpers");

const pictures = process.argv[2], data = temporary();
const wait = (ms) => new Promise((done) => setTimeout(done, ms));
const notes = [], questions = [];
let yes = true;

app.setPath("userData", data);
app.commandLine.appendSwitch("use-mock-keychain");
app.commandLine.appendSwitch("force-device-scale-factor", "1");
const home = require(path.resolve(process.env.PACKED ?? path.join(__dirname, ".."), "src/app.js")).start({
  hidden: true, notify: (note, clicked) => notes.push({ ...note, clicked }), ask: async (_win, options) => { questions.push(options); return yes; },
});
app.whenReady().then(() => app.dock?.hide());
const over = (code) => { fs.rmSync(data, { recursive: true, force: true }); app.exit(code); };
setTimeout(() => { console.error("Took too long"); over(1); }, 65_000).unref();
home.ready.then(run).then(() => { console.log("Everything worked."); over(0); }, (error) => { console.error(error); over(1); });

const page = (code) => home.window().webContents.executeJavaScript(code, true);
const text = () => page("document.body.innerText");
async function until(what, find = text) {
  for (let i = 0; i < 80; i++) { if ((await find()).includes(what)) return; await wait(50); }
  assert.fail(`Never saw “${what}” but: ${(await find()).slice(0, 600)}`);
}
const press = (what) => page(`(() => { const all = [...(document.querySelector('dialog[open]') ?? document).querySelectorAll('button')].filter((e) => e.checkVisibility() && e.textContent.trim() === ${JSON.stringify(what)}); if (!all.length) throw new Error('No button'); all[0].click(); })()`);
const type = (field, value) => page(`document.getElementById('f-${field}').value = ${JSON.stringify(value)}; 0`);
const go = (section) => page(`location.hash = '${section}'; 0`);
async function picture(name, width = 1180, height = 800) {
  if (!pictures) return;
  fs.mkdirSync(pictures, { recursive: true });
  const win = home.window();
  win.setContentSize(width, height);
  await wait(500);
  const tall = await page("document.documentElement.scrollHeight");
  if (await page("document.documentElement.scrollWidth > innerWidth")) console.log(`${name}: wider than the window`);
  win.setContentSize(width, Math.min(3000, Math.max(height, tall)));
  await wait(300);
  fs.writeFileSync(path.join(pictures, `${name}.png`), (await win.webContents.capturePage()).toPNG());
  win.setContentSize(1180, 800);
}
const both = async (name) => { await picture(name); await picture(`${name}-360`, 360, 740); };

async function run() {
  const { fakeServer } = await import("../../web/dev-server.mjs");
  const mine = certificate(), other = certificate(), make = (tls) => fakeServer({ tls, open: false });
  const first = make(mine), port = await listen(first.server), file = path.join(data, "servers.json");
  const step = (name) => console.log(`- ${name}`);

  step("pair with an address and a code");
  await until("Pair this computer once");
  await both("pairing-form");
  await type("address", `127.0.0.1:${port}`);
  await type("code", "00000-00000");
  await press("Pair");
  await until("That code is not right");
  await both("pairing-wrong-code");
  await type("code", "7k3qm-x9t2b");
  await press("Pair");
  await until("1 thing needs attention");
  await picture("overview");
  const id = home.store().all()[0].id, token = [...first.tokens.keys()][0];
  assert.equal(home.store().get(id).token, token);
  assert.ok(!fs.readFileSync(file, "utf8").includes(token));
  assert.equal(safeStorage.decryptString(Buffer.from(JSON.parse(fs.readFileSync(file, "utf8")).servers[0].secret, "base64")), token);

  step("the page is locked in");
  assert.deepEqual(await page("[typeof require, typeof process, Object.keys(novrinHome).sort().join()]"), ["undefined", "undefined", "forget,get,onEvent,pair,quit,servers,setStart,settings"]);
  assert.equal(await page("window.open('https://127.0.0.1:1/') === null"), true);
  await page("location.href = 'http://127.0.0.1:1/'; 0");
  await wait(200);
  assert.ok((await page("location.href")).startsWith("app://home/"));
  assert.equal(await page(`fetch('https://127.0.0.1:${port}/').then(() => 'open', () => 'closed')`), "closed");
  assert.equal(await page("fetch('./dev-server.mjs').then(() => 'open', () => 'closed')"), "closed");
  assert.equal(await page("Notification.requestPermission()"), "denied");
  assert.equal(await page("novrinHome.get('x', 'status').then((a) => a.problem.kind)"), "server");

  step("a new alert is told once, and a click opens it");
  await home.look();
  assert.equal(notes.length, 0);
  first.extraAlerts.push({ id: 19, part: "disk", source: "/", level: "critical", title: "System is full", message: "97 % is used.", started: 1766411000, ended: null, seen: false });
  await home.look();
  await home.look();
  assert.deepEqual(notes.map(({ title, body }) => [title, body]), [["System is full", "novrin-server: 97 % is used."]]);
  notes[0].clicked();
  await until("Mark all as seen");
  await until("System is full");
  await picture("alerts");
  await press("Mark all as seen");
  await wait(200);
  assert.equal(first.seen, 19);

  step("every section, with much in it");
  first.state = "many";
  for (const [section, sees] of [["disks", "Format"], ["services", "Does not answer"], ["vpn", "The VPN is on"], ["backups", "Goes to"], ["apps", "Servers on this computer"]]) {
    await go(section);
    await until(sees);
    await picture(`wide-${section}`);
  }
  first.state = "fixture";

  step("a second server, by a link from outside");
  const second = make(other), port2 = await listen(second.server);
  const link = `novrinhome://pair?h=127.0.0.1&p=${port2}&f=${second.fingerprint}&c=${second.code}`;
  yes = false;
  await home.openLink(link);
  assert.equal(home.store().all().length, 1);
  assert.equal(second.requests.length, 0, "nothing before a yes");
  yes = true;
  await home.openLink(link.replace(second.fingerprint, first.fingerprint));
  assert.match(questions.at(-1).detail, /not the server/);
  assert.equal(second.requests.length, 0);
  await home.openLink(link);
  assert.equal(home.store().all().length, 2);
  await until(`127.0.0.1:${port2} · novrin-server`);
  await both("server-switcher");
  await go("apps");
  await until("Added");
  await picture("two-servers");
  assert.ok(home.trayMenu().map(({ label }) => label).includes("Quit"));
  await page(`(() => { const s = document.getElementById('server'); s.value = ${JSON.stringify(id)}; s.dispatchEvent(new Event('change', { bubbles: true })); })()`);
  await go("overview");
  await until("1 thing needs attention");

  step("another certificate at the same address");
  await close(first.server);
  const stranger = make(other);
  await listen(stranger.server, port);
  await page("dispatchEvent(new Event('hashchange'))");
  await until("This is not the server you paired with");
  await both("other-certificate");
  assert.equal(stranger.requests.length, 0);
  await close(stranger.server);

  step("the server is gone");
  await press("Try again");
  await until("Not reached since");
  await both("not-reached");

  step("the server does not know this computer any more");
  const again = make(mine);
  await listen(again.server, port);
  await press("Try again");
  await until("Pair again");
  await both("pair-again");
  await press("Pair again");
  await until("Address of the server");
  assert.equal(await page("document.getElementById('f-address').value"), `127.0.0.1:${port}`);
  await type("code", again.code);
  await press("Pair");
  await until("1 thing needs attention");
  assert.equal(home.store().all().length, 2);
  assert.equal(home.store().get(id).token, [...again.tokens.keys()][0]);

  step("forget");
  await go("apps");
  await until("Added");
  await page(`document.querySelector('[data-do=forget][data-id="${id}"]').click()`);
  await picture("forget-question");
  await press("Forget");
  await until(id, async () => (home.store().get(id) ? "" : id));
  await until("logout", async () => again.requests.map(({ url }) => url).join());
  assert.equal(again.tokens.size, 0);
  assert.ok(!fs.readFileSync(file, "utf8").includes(id));
  await close(second.server);
  await page(`document.querySelector('[data-do=forget]').click()`);
  await press("Forget");
  await until("Pair this computer once");
  assert.deepEqual(JSON.parse(fs.readFileSync(file, "utf8")).servers, []);
  await close(again.server);
}
