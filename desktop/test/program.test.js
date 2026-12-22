// src/app.js with a pretended Electron: what the tray says, and that the app opens.
"use strict";
process.env.TZ = "UTC";
const test = require("node:test");
const assert = require("node:assert/strict");
const { EventEmitter } = require("node:events");
const fs = require("node:fs");
const Module = require("node:module");
const path = require("node:path");
const client = require("../src/client");
const { Trouble } = require("../src/shared");
const { temporary, fakeSafe } = require("./helpers");

const status = require("../../fixtures/status.json"), FINE = { ...status, level: "ok" }, NOW = 1766412000;
const server = { host: "10.66.0.1", port: 8686, fingerprint: "a".repeat(64), name: "Box", token: "T".repeat(43) };

/** Starts the program in `data`. `safe` is its safe storage, `answer` what the servers say. */
async function open(t, { data = temporary(), safe = fakeSafe(), answer, env = {} }) {
  const app = Object.assign(new EventEmitter(), { isPackaged: true, setName() {}, setAppUserModelId() {}, requestSingleInstanceLock: () => true, whenReady: async () => {}, getPath: () => data, quit() {}, setAsDefaultProtocolClient() {} });
  const power = new EventEmitter(), nothing = () => {}, windows = [];
  class BrowserWindow extends EventEmitter { constructor() { super(); windows.push(this); } webContents = Object.assign(new EventEmitter(), { send() {} }); loadURL = async () => {}; }
  const electron = { app, BrowserWindow, powerMonitor: power, safeStorage: safe, protocol: { registerSchemesAsPrivileged() {}, handle() {} }, ipcMain: { handle() {} }, Menu: { setApplicationMenu() {} },
    session: { defaultSession: { setPermissionRequestHandler: nothing, setPermissionCheckHandler: nothing, setDevicePermissionHandler: nothing, webRequest: { onBeforeRequest: nothing }, on: nothing } } };
  const load = Module._load, call = client.call, platform = Object.getOwnPropertyDescriptor(process, "platform"), before = { ...process.env }, every = globalThis.setInterval;
  Module._load = (name, ...more) => (name === "electron" ? electron : load(name, ...more));
  client.call = async (...args) => answer(...args);
  Object.defineProperty(process, "platform", { ...platform, value: "linux" });
  Object.assign(process.env, { XDG_CONFIG_HOME: path.join(data, "config"), XDG_DATA_HOME: path.join(data, "share"), APPIMAGE: "", ...env });
  globalThis.setInterval = nothing;
  try {
    delete require.cache[require.resolve("../src/app")];
    const home = require("../src/app").start({ hidden: true, notify: nothing });
    await home.ready;
    await new Promise((done) => setImmediate(done));
    return { home, windows, data, tray: () => home.trayMenu()[0].label };
  } finally {
    Module._load = load; globalThis.setInterval = every;
    Object.defineProperty(process, "platform", platform);
    for (const name of ["XDG_CONFIG_HOME", "XDG_DATA_HOME", "APPIMAGE"]) if (name in before) process.env[name] = before[name]; else delete process.env[name];
    t.after(() => { client.call = call; fs.rmSync(data, { recursive: true, force: true }); });
  }
}

/** A new start in the same folder, looked at before any server answered. */
async function restarted(t, data) {
  const before = client.call, { tray } = await open(t, { data, answer: () => new Promise(() => {}) });
  client.call = before;
  return tray();
}

test("the tray never says fine about a server that is off, refuses the key or is another one, also after a new start", async (t) => {
  t.mock.method(Date, "now", () => NOW * 1000);
  let answer = async () => FINE;
  const first = await open(t, { answer: (...args) => answer(...args) }), { home, tray, data } = first;
  home.store().add(server);
  assert.equal(tray(), "Box: Loading…");
  await home.look();
  assert.equal(tray(), "Box: Everything is fine");
  for (const [kind, says] of [["unreachable", "Not reached since 14:00"], ["server", "No new numbers since 14:00"], ["unauthorized", "Pair again"], ["certificate", "This is not the server you paired with"]]) {
    answer = async () => { throw new Trouble(kind); };
    await home.look();
    assert.equal(tray(), `Box: ${says}`);
    assert.equal(await restarted(t, data), `Box: ${says}`, "after a new start, before the first answer");
  }
  answer = async () => FINE;
  await home.look();
  assert.equal(tray(), "Box: Everything is fine");
  home.store().keepLast();
  assert.equal(await restarted(t, data), "Box: Numbers from 14:00");
  Date.now.mock.mockImplementation(() => (NOW + 600) * 1000);
  assert.equal(tray(), "Box: Numbers from 14:00", "after sleep");
  await home.look();
  assert.equal(tray(), "Box: The server has not measured since 14:00");
});

test("the tray says pair again when the key cannot be read", async (t) => {
  const data = temporary(), first = await open(t, { data, answer: async () => FINE });
  first.home.store().add(server);
  await first.home.look();
  first.home.store().keepLast();
  const { home, tray } = await open(t, { data, safe: { ...fakeSafe(), decryptString() { throw new Error("locked"); } }, answer: async () => FINE });
  await home.look();
  assert.equal(tray(), "Box: Pair again");
});

test("the app opens when its start and link settings cannot be written", async (t) => {
  const data = temporary(), wall = path.join(data, "wall");
  fs.writeFileSync(wall, ""); // a file where a folder should be
  const { windows } = await open(t, { data, answer: async () => FINE, env: { XDG_DATA_HOME: wall, APPIMAGE: "/apps/Home.AppImage" } });
  assert.equal(windows.length, 1);
});
