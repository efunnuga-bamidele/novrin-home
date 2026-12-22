"use strict";
process.env.TZ = "UTC";
const test = require("node:test");
const assert = require("node:assert/strict");
const { openPage } = require("./page");
const f = require("../../web/format.js");

const fixture = (name) => structuredClone(require(`../../fixtures/${name}.json`));
const NOW = 1766412000; // 14:00, as in the fixture
const states = import("../../web/dev-server.mjs");

/** A page in a browser. `server.status` is what it answers; "wait" never answers, "gone" is no server at all. */
async function browser(t, options = {}) {
  const server = { status: fixture("status"), history: fixture("history"), alerts: fixture("alerts"), asked: 0, ...options.server };
  const fetch = async (url) => {
    const what = /v1\/(\w+)/.exec(url)[1];
    if (what === "status") server.asked++;
    if (server[what] === "wait") return new Promise(() => {});
    if (server[what] === "gone") throw new Error("gone");
    return { ok: true, status: 200, json: async () => structuredClone(server[what] ?? { devices: [] }) };
  };
  return { server, page: await openPage(t, { now: NOW, ...options, fetch }) };
}
/** The page in the desktop app, with two servers that have numbers from before. */
async function desktop(t, get, extra = {}) {
  const last = (name) => ({ at: NOW - 3600, status: { ...fixture("status"), server_name: name, level: "ok" } });
  const servers = ["one", "two"].map((id) => ({ id, name: id, address: id, kept: true, last: last(id) })), good = (data) => Promise.resolve({ data });
  return openPage(t, { now: NOW, ...extra, bridge: { servers: () => good(servers), settings: () => good({ name: "PC", safe: true, start: false, canStart: true, ...extra.settings }), get, onEvent() {} } });
}

test("what is null in the numbers is drawn as Not known on every page, never as 0, off or fine", async (t) => {
  const { STATES } = await states, server = { status: fixture("status"), history: fixture("history") };
  STATES.unknown.status(server.status);
  STATES.unknown.history(server.history);
  const least = { overview: 9, graphs: 5, disks: 10, temperatures: 8, services: 3, vpn: 6, backups: 5 };
  for (const [section, times] of Object.entries(least)) await t.test(section, async (t) => {
    const { page } = await browser(t, { section, server }), text = page.text();
    assert.ok(text.split("Not known").length > times, `${times} times in: ${text}`);
    assert.doesNotMatch(text, /null|undefined|NaN|Fine|1970|No backup yet|Stopped|Not connected|switched off/);
    if (section !== "graphs") assert.doesNotMatch(text, /(^|\s)0 (%|B|°C|kB)/);
  });
  await t.test("the fixture's own nulls", async (t) => {
    assert.match((await browser(t, { section: "temperatures" })).page.text(), /System disk .*Its own warning mark Not known/);
    assert.match((await browser(t, { section: "vpn" })).page.text(), /Laptop Not connected Last seen: Not known/);
    assert.match((await browser(t, { section: "services" })).page.text(), /Jellyfin Not known/);
  });
});

test("a backup says why it is not known, and one that never ran says so", async (t) => {
  const status = fixture("status"), [one] = status.backups;
  status.backups = [{ ...one, name: "Phones", last_ok: null, level: "unknown", detail: "The disk is not connected" }, { ...one, name: "Photos", last_ok: null, level: "warning", detail: null }];
  for (const section of ["overview", "backups"]) await t.test(section, async (t) => {
    const text = (await browser(t, { section, server: { status } })).page.text();
    assert.match(text, /Phones Not known .*Not known.* The disk is not connected .*Photos Warning No backup yet/);
  });
  assert.deepEqual(f.attention(status).filter((n) => n.section === "backups").map((n) => n.text), ["No backup yet"]);
  assert.equal(f.lastBackup({ last_ok: null, level: "ok" }, String), "Not known");
});

test("the sensor with the trouble is not called the warmest when it is not", async (t) => {
  const status = fixture("status");
  status.temperatures[1] = { ...status.temperatures[1], celsius: 50, level: "warning" };
  assert.match((await browser(t, { server: { status } })).page.text(), /50 °C System disk, the sensor that needs attention/);
  const [a, b] = fixture("status").temperatures;
  assert.equal(f.sensorWord(a, [a, b]), "Processor, the warmest sensor");
  assert.equal(f.sensorWord(a, [a, { ...b, celsius: null }]), "Processor");
  assert.equal(f.sensorWord(a, [a]), "Processor, the only sensor");
});

test("numbers from the disk are grey until the first answer, also after a change of server", async (t) => {
  let answer = () => new Promise(() => {});
  const page = await desktop(t, (id, what) => answer(id, what));
  assert.ok(page.grey());
  assert.match(page.text(), /Numbers from 13:00 Asking one for new ones/);
  assert.equal(page.document.title, "one · Novrin Home");
  answer = async (id) => ({ data: { ...fixture("status"), time: NOW + 1, server_name: id } });
  await page.fire("visibilitychange");
  assert.ok(!page.grey());
  answer = () => new Promise(() => {});
  await page.fire("change", { target: { value: "two", dataset: { change: "server" } } });
  assert.ok(page.grey());
  assert.match(page.text(), /Numbers from 13:00 Asking two/);
});

test("a page in a tab behind others loads, and asks each minute", async (t) => {
  const { page, server } = await browser(t, { hidden: true });
  assert.equal(page.document.title, "(1) novrin-server · Novrin Home");
  server.status.alerts.unseen = 4;
  await page.pass(61);
  assert.equal(page.document.title, "(4) novrin-server · Novrin Home");
  await page.pass(240);
  assert.ok(server.asked >= 5 && server.asked <= 7, String(server.asked));
  const before = server.asked;
  page.document.hidden = false;
  await page.fire("visibilitychange");
  assert.equal(server.asked, before + 1, "asked at once when it is seen again");
});

test("the same time in every answer for more than 3 minutes: the server has stopped measuring", async (t) => {
  // The clock of this computer is a day off; that must not matter.
  const { page, server } = await browser(t, { now: NOW + 86400 });
  await page.pass(170);
  assert.ok(!page.grey());
  await page.pass(30);
  assert.ok(page.grey());
  assert.match(page.text(), /The server has not measured since yesterday, 14:00/);
  assert.equal(page.document.title, "novrin-server · Novrin Home");
  server.status.time += 15;
  await page.pass(10);
  assert.ok(!page.grey());
});

test("after sleep the numbers are grey until an answer comes", async (t) => {
  const { page, server } = await browser(t), numbers = server.status;
  server.status = "wait";
  await page.sleep(3600);
  assert.ok(page.grey());
  assert.match(page.text(), /Numbers from 14:00/);
  assert.doesNotMatch(page.side(), /new/);
  server.status = { ...numbers, time: NOW + 3600 };
  await page.fire("visibilitychange");
  assert.ok(!page.grey());
});

test("an old list is grey while only the numbers are new", async (t) => {
  const { page, server } = await browser(t, { section: "alerts" });
  assert.ok(!page.grey());
  server.alerts = "gone";
  await page.pass(10);
  assert.match(page.text(), /This part could not be loaded/);
  assert.ok(page.grey());
});

test("a setting that could not be saved is said in the app", async (t) => {
  const page = await desktop(t, async () => ({ data: { ...fixture("status"), devices: [] } }), { section: "apps", settings: { trouble: "The setting could not be saved." } });
  assert.match(page.text(), /This app The setting could not be saved\./);
});
