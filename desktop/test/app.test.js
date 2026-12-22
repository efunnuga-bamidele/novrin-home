"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const alerts = require("../src/alerts");
const { createBridge } = require("../src/bridge");
const p = require("../src/pairing");
const { createStart } = require("../src/start");
const { openStore } = require("../src/store");
const { temporary, fakeSafe } = require("./helpers");

const fixture = JSON.parse(fs.readFileSync(path.join(__dirname, "../../fixtures/pairing.json"), "utf8"));
const TOKEN = fixture.token, server = { host: "10.66.0.1", port: 8686, fingerprint: fixture.fingerprint, name: "Box", token: TOKEN };
const folder = (t) => { const it = temporary(); t.after(() => fs.rmSync(it, { recursive: true })); return it; };
const kind = (work) => { try { work(); return "good"; } catch (error) { return error.problem?.kind ?? String(error); } };

test("the shared pairing file comes out exactly", () => {
  assert.equal(p.appProof(fixture), fixture.app_proof);
  assert.equal(p.serverProof(fixture), fixture.server_proof);
  assert.deepEqual(p.parseLink(fixture.link), { host: "10.66.0.1", port: 8686, fingerprint: fixture.fingerprint, code: fixture.code });
  assert.equal(p.parseLink(fixture.link.replace("pair?", "pair/?").replace(fixture.code, "7k3qm-x9t2b")).code, fixture.code);
  assert.equal(p.parseLink(fixture.link.replace("10.66.0.1", "fd00::1")).host, "fd00::1");
});

test("hostile links are refused", () => {
  const l = fixture.link, f = fixture.fingerprint;
  const bad = [undefined, null, 7, {}, [l], "", "novrinhome:", "novrinhome://pair", l.replace("novrinhome", "https"), l.replace("//pair", "//else"), l.replace("//pair", "//me@pair"), l.replace("//pair", "//pair:1"),
    l.replace("pair?", "pair/../x?"), `${l}#x`, `${l}&h=evil.example`, `${l}&f=${f}`, l.replace(f, f.toUpperCase()), l.replace(f, f.slice(1)), l.replace(f, `${f}0`), l.replace(/&f=[^&]+/, ""),
    l.replace("8686", "0"), l.replace("8686", "65536"), l.replace("8686", "-1"), l.replace("8686", "86e2"), l.replace("7K3QMX9T2B", "7K3QMX9T2U"), l.replace("7K3QMX9T2B", "7K3QMX9T2"),
    ...["", "a/b", "a%00b", "a%0d%0ab", "me@evil", "[::1]", "evil:80", "a b", "-x", "a..b", "x".repeat(254), "%3Cscript%3E"].map((host) => l.replace("10.66.0.1", host)), `${l}&x=${"y".repeat(600)}`];
  for (const link of bad) assert.equal(kind(() => p.parseLink(link)), "link", String(link));
});

test("addresses as people type them", () => {
  const good = { "10.66.0.1": ["10.66.0.1", 8686], " my-server ": ["my-server", 8686], "my-server:9000": ["my-server", 9000], "https://box.lan:8686/": ["box.lan", 8686], "fd00::1": ["fd00::1", 8686], "[fd00::1]:9000": ["fd00::1", 9000] };
  for (const [typed, [host, port]] of Object.entries(good)) {
    assert.deepEqual(p.parseAddress(typed), { host, port });
    assert.deepEqual(p.parseAddress(p.addressOf({ host, port })), { host, port });
  }
  for (const typed of ["", undefined, 5, "http://box", "box/path", "box:0", "box:99999", "box:", "a b", "me@box", "[box]:1", "[fd00::1", "https://"]) assert.equal(kind(() => p.parseAddress(typed)), "address", String(typed));
});

test("new alerts: silent at first, once each, also after a restart", async (t) => {
  const where = folder(t), said = [];
  let list = [{ id: 18, ended: null, title: "Old" }], store = openStore(where, fakeSafe());
  const { id } = store.add(server);
  const call = async (_server, what) => (what === "status" ? { alerts: { latest_id: list[0]?.id ?? null } } : { alerts: list });
  const look = async (notify = (note) => said.push(note.title)) => { said.length = 0; await alerts.look(store, id, call, notify); return [...said]; };
  assert.deepEqual(await look(), []);
  list = [{ id: 20, ended: 5, title: "Over already" }, { id: 19, ended: null, title: "Disk full", message: "88 %" }, ...list];
  await look(({ title, body, server: from }) => {
    assert.deepEqual([title, body, from], ["Disk full", "Box: 88 %", id]);
    assert.equal(openStore(where, fakeSafe()).get(id).highest, 20, "written down before it is shown");
    said.push(title);
  });
  store = openStore(where, fakeSafe());
  assert.deepEqual(await look(), [], "a restart does not repeat");
  list = [21, 22, 23].map((n) => ({ id: n, ended: null, title: `N${n}` })).reverse().concat(list);
  assert.deepEqual(await look(), ["N21", "N22", "N23"]);
  list = [24, 25, 26, 27].map((n) => ({ id: n, ended: null, title: `N${n}` })).reverse().concat(list);
  assert.deepEqual(await look(), ["4 new alerts"]);
  list = [{ id: 2, ended: null, seen: false, title: "After a restored state" }, { id: 1, ended: null, seen: true, title: "Seen" }];
  assert.deepEqual(await look(), ["After a restored state"], "ids that go backwards: what the server calls unseen");
  assert.equal(store.get(id).highest, 2);
  assert.deepEqual(await look(), [], "and only once");
  list = [{ id: 3, ended: null, title: "Next" }, ...list];
  assert.deepEqual(await look(), ["Next"]);
  list = [];
  assert.deepEqual(await look(), []);
  assert.equal(store.get(id).highest, 0);
  assert.deepEqual(alerts.news(1, "nonsense"), { highest: 0, fresh: [], passed: [] });
});

test("an alert that was over before anybody was told is told when it opens again, once", async (t) => {
  const where = folder(t), said = [];
  let list = [{ id: 17, ended: 9000, title: "Before pairing" }], time = 10000, store = openStore(where, fakeSafe());
  const { id } = store.add(server);
  const call = async (_server, what) => (what === "status" ? { time, alerts: { latest_id: list[0].id } } : { alerts: list });
  const look = async () => { said.length = 0; await alerts.look(store, id, call, (note) => said.push(note.title)); return [...said]; };
  assert.deepEqual(await look(), []);
  list = [{ id: 18, ended: 9900, title: "Disk full" }, ...list];
  assert.deepEqual(await look(), []);
  store = openStore(where, fakeSafe());
  list = [{ id: 18, ended: null, title: "Disk full" }, { id: 17, ended: null, title: "Before pairing" }];
  assert.deepEqual(await look(), ["Before pairing", "Disk full"]);
  assert.deepEqual(await look(), []);
  list = list.map((one) => ({ ...one, ended: 9950 }));
  assert.deepEqual(await look(), []);
  list = list.map((one) => ({ ...one, ended: null }));
  assert.deepEqual(await look(), [], "told before: opening and closing all day is not news");
  assert.deepEqual(alerts.news(18, [{ id: 18, ended: 100 }], [18], 10000).passed, [], "long over: it gets a new number");
});

test("tokens are written only encrypted, and not at all without a safe place", (t) => {
  for (const [backend, platform, kept] of [["gnome_libsecret", "linux", true], ["basic_text", "linux", false], ["unknown", "linux", false], ["basic_text", "win32", true]]) {
    const where = folder(t), store = openStore(where, fakeSafe(backend), platform), { id } = store.add(server);
    assert.equal(store.get(id).token, TOKEN);
    const text = fs.readFileSync(path.join(where, "servers.json"), "utf8"), again = openStore(where, fakeSafe(backend), platform);
    assert.ok(!text.includes(TOKEN) && text.includes(server.fingerprint) && text.includes(server.host));
    assert.equal(JSON.parse(text).servers[0].secret !== null, kept);
    assert.equal(again.get(id).token, kept ? TOKEN : null);
    assert.equal(again.all()[0].kept, kept);
    if (process.platform !== "win32") assert.equal(fs.statSync(path.join(where, "servers.json")).mode & 0o777, 0o600);
  }
});

test("the same certificate stays one server, forgetting leaves nothing, a broken file is put aside", (t) => {
  const where = folder(t), store = openStore(where, fakeSafe());
  const { id } = store.add(server), again = store.add({ ...server, host: "box", token: "B".repeat(43) });
  assert.deepEqual([again.id, again.before.token, store.all().length], [id, TOKEN, 1]);
  assert.notEqual(store.add({ ...server, fingerprint: "0".repeat(64) }).id, id, "another certificate never takes the place of a server");
  store.setLast(id, { level: "ok" });
  store.keepLast();
  assert.equal(openStore(where, fakeSafe()).all()[0].last.status.level, "ok");
  store.remove(id);
  assert.ok(!fs.readdirSync(where).some((file) => fs.readFileSync(path.join(where, file), "utf8").includes(id)));
  fs.writeFileSync(path.join(where, "servers.json"), "{");
  assert.deepEqual(openStore(where, fakeSafe()).all(), []);
  assert.ok(fs.existsSync(path.join(where, "servers.json.broken")));
});

test("the page gets only what it may ask for", async (t) => {
  const store = openStore(folder(t), fakeSafe()), { id } = store.add(server), called = [], off = { can: false, isOn: () => false };
  const answer = createBridge({ store, start: off, name: "PC", call: async (_server, what, { body } = {}) => { called.push([what, body]); return { fine: true }; }, pair: async () => { throw new Error(`secret ${TOKEN}`); } });
  const refused = [["constructor", []], ["__proto__", []], ["get", []], ["get", [id, "../devices"]], ["get", [id, "constructor"]], ["get", [id, ["status"]]], ["get", ["nobody", "status"]], ["get", [{ id }, "status"]],
    ["get", [id, "status", "x"]], ["get", [id, "history", "24"]], ["get", [id, "history", 0]], ["get", [id, "history", 721]], ["get", [id, "history", 1.5]], ["get", [id, "seen", -1]], ["get", [id, "seen", NaN]],
    ["get", [id, "removeDevice", {}]], ["get", [id, "removeDevice", ""]], ["pair", []], ["pair", ["x"]], ["forget", []], ["forget", ["nobody"]], ["setStart", [true]], ["setStart", ["yes"]]];
  for (const [name, args] of refused) assert.equal((await answer(name, args)).problem?.kind, "server", JSON.stringify([name, args]));
  assert.deepEqual(called, []);
  const pairs = [[{ name: "" }, "name"], [{ name: "x".repeat(61) }, "name"], [{ name: "a\nb" }, "name"], [{ name: "PC", address: "a b", code: fixture.code }, "address"], [{ name: "PC", address: "box", code: "x" }, "code"], [{ name: "PC", link: "https://x" }, "link"], [{ name: "PC", link: null }, "link"]];
  for (const [how, kind] of pairs) assert.equal((await answer("pair", [how])).problem.kind, kind, JSON.stringify(how));
  assert.ok(!JSON.stringify(await answer("pair", [{ name: "PC", address: "box", code: fixture.code }])).includes(TOKEN), "an unexpected error says nothing");
  assert.deepEqual((await answer("get", [id, "history", 24])).data, { fine: true });
  await answer("get", [id, "seen", 18]);
  await answer("get", [id, "removeDevice", "d1"]);
  assert.deepEqual(called, [["history?hours=24", undefined], ["alerts/seen", { up_to: 18 }], ["devices/remove", { id: "d1" }]]);
  const shown = await answer("servers", []);
  assert.deepEqual(Object.keys(shown.data[0]), ["id", "name", "address", "kept", "last"]);
  assert.ok(!JSON.stringify(shown).includes(TOKEN));
});

test("forgetting deletes the token even when the server is gone; a lost token says pair again", async (t) => {
  const where = folder(t), start = { can: true, isOn: () => true };
  let store = openStore(where, fakeSafe("basic_text"), "linux");
  const { id } = store.add(server);
  store = openStore(where, fakeSafe("basic_text"), "linux");
  const answer = createBridge({ store, start, name: "PC", call: async () => { throw new Error("gone"); } });
  const { problem } = await answer("get", [id, "status"]);
  assert.equal(problem.kind, "unauthorized");
  assert.match(problem.message, /no safe place/);
  assert.deepEqual((await answer("settings", [])).data, { name: "PC", safe: false, start: true, canStart: true });
  assert.deepEqual((await answer("forget", [id])).data, {});
  assert.deepEqual(store.all(), []);
});

test("starting with the computer: a file on Linux, nothing on this Mac or from the source", (t) => {
  const home = folder(t), ran = [], app = { isPackaged: true }, make = (env) => createStart({ app, platform: "linux", home, env, run: (...args) => ran.push(args.slice(0, 2)) });
  const start = make({ APPIMAGE: '/apps/My "50%" $HOME.AppImage' }), file = path.join(home, ".config/autostart/novrin-home.desktop");
  assert.equal(start.isOn(), false);
  start.set(true);
  assert.ok(start.isOn());
  assert.match(fs.readFileSync(file, "utf8"), /^Exec="\/apps\/My \\\\"50%%\\\\" \\\\\$HOME\.AppImage" --background$/m);
  make({ APPIMAGE: "/new/Home.AppImage" }).prepare();
  assert.match(fs.readFileSync(file, "utf8"), /^Exec="\/new\/Home\.AppImage" --background$/m);
  assert.match(fs.readFileSync(path.join(home, ".local/share/applications/novrin-home-link.desktop"), "utf8"), /^Exec="\/new\/Home\.AppImage" %u$[^]*^MimeType=x-scheme-handler\/novrinhome;$/m);
  assert.deepEqual(ran, [["xdg-mime", ["default", "novrin-home-link.desktop", "x-scheme-handler/novrinhome"]]]);
  start.set(false);
  assert.equal(start.isOn(), false);
  for (const [isPackaged, platform] of [[false, "linux"], [true, "darwin"]]) assert.equal(createStart({ app: { isPackaged }, platform, home }).can, false);
});

test("Linux: what the desktop switched off stays off, and folders that cannot be written stop nothing", (t) => {
  const home = folder(t), file = path.join(home, ".config/autostart/novrin-home.desktop"), make = (env) => createStart({ app: { isPackaged: true }, platform: "linux", home, env, run() {} });
  make({ APPIMAGE: "/old/Home.AppImage" }).set(true);
  const on = fs.readFileSync(file, "utf8");
  for (const off of [on.replace("enabled=true", "enabled=false"), `${on}Hidden=true\n`]) {
    fs.writeFileSync(file, off);
    const start = make({ APPIMAGE: "/new/Home.AppImage" });
    assert.equal(start.isOn(), false);
    start.prepare();
    assert.equal(fs.readFileSync(file, "utf8"), off, "the next start leaves it alone");
    start.set(true);
    assert.equal(start.isOn(), true);
  }
  const wall = path.join(home, "wall");
  fs.writeFileSync(wall, "");
  const start = make({ APPIMAGE: "/new/Home.AppImage", XDG_DATA_HOME: wall });
  start.prepare();
  assert.match(start.trouble, /pairing links could not be saved/);
  assert.doesNotMatch(start.trouble, /starting with/);
});

test("Windows: starting with the computer and the links are the system's own settings", () => {
  let login = { openAtLogin: false };
  const asked = [], app = { isPackaged: true, getLoginItemSettings: (how) => { asked.push(how); return login; }, setLoginItemSettings: (how) => { login = how; }, setAsDefaultProtocolClient: (scheme) => asked.push(scheme) };
  const start = createStart({ app, platform: "win32", env: {} }), how = { name: "Novrin Home", path: process.execPath, args: ["--background"] };
  assert.deepEqual([start.can, start.isOn()], [true, false]);
  start.set(true);
  assert.deepEqual(login, { ...how, openAtLogin: true });
  assert.equal(start.isOn(), true);
  start.prepare();
  assert.deepEqual(asked, [how, how, "novrinhome"]);
  start.set(false);
  assert.equal(start.isOn(), false);
});

test("a setting that cannot be saved is said in plain words", async (t) => {
  const start = { can: true, isOn: () => false, trouble: "Not saved.", set() { throw new Error("ENOSPC"); } };
  const answer = createBridge({ store: openStore(folder(t), fakeSafe()), start, name: "PC" });
  assert.match((await answer("setStart", [true])).problem.message, /could not be saved/);
  assert.equal((await answer("settings", [])).data.trouble, "Not saved.");
});

test("a keyring that opens after the app: the key is read then, and never overwritten with nothing", (t) => {
  const where = folder(t), saved = () => JSON.parse(fs.readFileSync(path.join(where, "servers.json"), "utf8")).servers[0].secret;
  const { id } = openStore(where, fakeSafe()).add(server), stored = saved(), NEW = "N".repeat(43);
  let ready = false, time = 0;
  const safe = { ...fakeSafe(), isEncryptionAvailable: () => ready }, open = () => openStore(where, safe, "linux", () => time);
  let store = open();
  assert.deepEqual([store.safe, store.get(id).token], [false, null]);
  ready = true; time += 31_000;
  assert.deepEqual([store.get(id).token, store.safe], [TOKEN, true]);
  ready = false;
  store = open();
  store.add({ ...server, token: NEW });
  assert.equal(saved(), stored, "the stored key stays");
  assert.deepEqual([store.get(id).token, store.all()[0].kept], [NEW, false]);
  ready = true; time += 31_000;
  assert.deepEqual([store.safe, store.all()[0].kept], [true, true]);
  assert.equal(openStore(where, fakeSafe()).get(id).token, NEW, "and the new one is written once it can be");
});

test("isEncryptionAvailable() === false: nothing is written, on every system", (t) => {
  for (const platform of ["win32", "linux", "darwin"]) {
    const where = folder(t), store = openStore(where, { ...fakeSafe(), isEncryptionAvailable: () => false, encryptString() { throw new Error("never"); } }, platform), { id } = store.add(server);
    assert.deepEqual([store.safe, store.get(id).token, store.all()[0].kept], [false, TOKEN, false]);
    assert.ok(!fs.readFileSync(path.join(where, "servers.json"), "utf8").includes(TOKEN));
  }
});
