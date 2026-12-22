// The program behind the page: window, tray, links, notifications. The page is web/, shown under app://home/.
"use strict";
const { app, BrowserWindow, dialog, ipcMain, Menu, nativeImage, Notification, powerMonitor, protocol, safeStorage, session, Tray } = require("electron");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const alerts = require("./alerts");
const { createBridge } = require("./bridge");
const client = require("./client");
const { addressOf, parseLink } = require("./pairing");
const { WEB, standing } = require("./shared");
const { createStart, BACKGROUND } = require("./start");
const { openStore } = require("./store");

const HOME = "app://home/", EVERY = 30_000, OLD_AFTER = 90; // the tray's numbers are old after three looks without an answer
const ICON = path.join(__dirname, "../assets/icon.png");
const TYPES = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml" };
const HEADERS = {
  "Content-Security-Policy": "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
  "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer",
};
const isLink = (text) => typeof text === "string" && /^novrinhome:/i.test(text);

/** Only the files of the page, by name. */
function servePage(request) {
  const url = new URL(request.url), name = url.pathname === "/" ? "index.html" : url.pathname.slice(1);
  if (request.method !== "GET" || url.host !== "home" || !/^[a-z]+\.(html|js|css|svg)$/.test(name)) return new Response(null, { status: 404 });
  try {
    return new Response(fs.readFileSync(path.join(WEB, name)), { headers: { ...HEADERS, "Content-Type": `${TYPES[path.extname(name)]}; charset=utf-8` } });
  } catch { return new Response(null, { status: 404 }); }
}

const systemNotify = ({ title, body }, clicked) => {
  if (!Notification.isSupported()) return;
  const note = new Notification({ title, body, icon: ICON });
  shown.add(note); // or it is collected before the click
  note.on("click", clicked);
  for (const over of ["click", "close", "failed"]) note.on(over, () => shown.delete(note));
  note.show();
};
const shown = new Set();
const systemAsk = async (win, options) => (await (win ? dialog.showMessageBox(win, options) : dialog.showMessageBox(options))).response === 1;

/** `hidden` never shows a window or tray, `notify` and `ask` replace the system's: for scripts/try.js. */
function start({ hidden = false, notify = systemNotify, ask = systemAsk } = {}) {
  let win = null, tray = null, store, answer, starter, drawn = null, loaded = null, quitting = false, asking = false, looking = false;

  app.setName("Novrin Home");
  app.setAppUserModelId("org.novrin.home.desktop");
  if (!app.requestSingleInstanceLock()) { app.quit(); return null; }
  protocol.registerSchemesAsPrivileged([{ scheme: "app", privileges: { standard: true, secure: true } }]);

  /* ---------------- window ---------------- */

  function createWindow() {
    win = new BrowserWindow({
      show: false, width: 1180, height: 800, minWidth: 340, minHeight: 420, title: "Novrin Home", icon: ICON, backgroundColor: "#072a35", autoHideMenuBar: true,
      webPreferences: { preload: path.join(__dirname, "preload.js"), contextIsolation: true, sandbox: true, nodeIntegration: false, webviewTag: false, spellcheck: false, devTools: !app.isPackaged, offscreen: hidden },
    });
    win.on("close", (event) => { if (!quitting) { event.preventDefault(); win.hide(); } });
    win.on("session-end", () => { quitting = true; });
    win.on("closed", () => { win = null; loaded = null; });
    win.webContents.on("context-menu", (_event, { isEditable, selectionText }) => {
      if (isEditable || selectionText) Menu.buildFromTemplate((isEditable ? ["cut", "copy", "paste", "selectAll"] : ["copy"]).map((role) => ({ role }))).popup({ window: win });
    });
    loaded = win.loadURL(HOME);
  }
  async function show(event) {
    if (!win) createWindow();
    if (!hidden) { if (win.isMinimized()) win.restore(); win.show(); win.focus(); }
    if (event) { await loaded; win?.webContents.send("home-event", event); }
  }
  function lockDown() {
    protocol.handle("app", servePage);
    const ses = session.defaultSession;
    ses.setPermissionRequestHandler((_contents, _what, done) => done(false));
    ses.setPermissionCheckHandler(() => false);
    ses.setDevicePermissionHandler(() => false);
    ses.webRequest.onBeforeRequest(({ url }, done) => done({ cancel: !url.startsWith(HOME) && !url.startsWith("devtools:") }));
    ses.on("will-download", (event) => event.preventDefault());
  }
  app.on("web-contents-created", (_event, contents) => {
    for (const what of ["will-navigate", "will-frame-navigate", "will-redirect", "will-attach-webview"]) contents.on(what, (event) => event.preventDefault());
    contents.setWindowOpenHandler(() => ({ action: "deny" }));
  });
  ipcMain.handle("home", (event, name, args) => {
    const frame = event.senderFrame;
    if (!win || !frame || frame !== win.webContents.mainFrame || !frame.url.startsWith(HOME) || typeof name !== "string" || !Array.isArray(args) || args.length > 3) throw new Error("Refused");
    if (name === "quit") return void quit();
    return answer(name, args);
  });

  /* ---------------- links from outside ---------------- */

  async function openLink(link) {
    await show();
    if (asking) return; // one question at a time, however often a page sends the link
    asking = true;
    try {
      let target;
      try { target = parseLink(link); } catch (error) { return await ask(win, { type: "warning", message: "This link does not work", detail: error.message, buttons: ["Close"] }); }
      const yes = await ask(win, {
        type: "question", message: `Pair this computer with ${addressOf(target)}?`, buttons: ["Cancel", "Pair"], defaultId: 0, cancelId: 0, noLink: true,
        detail: "A link asks for this. Go on only if you made the link yourself, just now, on your own server.",
      });
      if (!yes) return;
      const { data, problem } = await answer("pair", [{ link, name: computerName() }]);
      if (problem) return await ask(win, { type: "warning", message: "Not paired", detail: problem.message, buttons: ["Close"] });
      await show({ show: "overview", server: data.id, changed: true });
    } finally { asking = false; }
  }
  const linkIn = (args) => args.find(isLink);

  /* ---------------- tray and alerts ---------------- */

  function trayMenu() {
    const all = store.all(), now = Math.floor(Date.now() / 1000);
    return [
      ...all.map((one) => ({ label: `${one.name}: ${standing(one.last ?? {}, now, OLD_AFTER).text}`.replaceAll("&", "&&"), click: () => show({ show: "overview", server: one.id }) })),
      ...(all.length ? [{ type: "separator" }] : []),
      { label: "Open Novrin Home", click: () => show() },
      { label: "Quit", click: () => quit() },
    ];
  }
  /** Only when it says something else: a new menu closes the one that is open. */
  function drawTray() {
    if (!tray) return;
    const items = trayMenu(), says = JSON.stringify([items, store.all().map(({ id }) => id)]);
    if (says === drawn) return;
    drawn = says;
    tray.setContextMenu(Menu.buildFromTemplate(items));
  }

  async function look() {
    if (looking) return;
    looking = true;
    try {
      await Promise.allSettled(store.all().map(({ id }) => alerts.look(store, id, client.call, (note) => notify(note, () => show({ show: "alerts", server: note.server })))));
      drawTray();
    } finally { looking = false; }
  }
  function quit() { quitting = true; app.quit(); }

  /* ---------------- life ---------------- */

  const computerName = () => [...os.hostname().split(".")[0]].slice(0, 60).join("") || "Computer";
  app.on("second-instance", (_event, argv) => ready.then(() => { const link = linkIn(argv); if (link) openLink(link); else show(); }));
  app.on("open-url", (event, link) => { event.preventDefault(); ready.then(() => openLink(link)); });
  app.on("before-quit", () => { quitting = true; });
  app.on("will-quit", () => { try { store?.keepLast(); } catch { /* only the old numbers are lost */ } });
  app.on("window-all-closed", () => {});
  app.on("activate", () => ready.then(() => show()));

  const ready = app.whenReady().then(async () => {
    if (process.platform !== "darwin") Menu.setApplicationMenu(null);
    lockDown();
    store = openStore(app.getPath("userData"), safeStorage);
    starter = createStart({ app });
    starter.prepare();
    answer = createBridge({ store, start: starter, name: computerName(), paired: () => look(), asked: () => drawTray() });
    if (!hidden) {
      tray = new Tray(nativeImage.createFromPath(path.join(__dirname, "../assets/tray.png")));
      tray.setToolTip("Novrin Home");
      tray.on("click", () => show());
      drawTray();
    }
    setInterval(look, EVERY);
    powerMonitor.on("resume", () => { drawTray(); look(); });
    look();
    const link = linkIn(process.argv);
    if (link) openLink(link); else if (!process.argv.includes(BACKGROUND)) await show();
  });
  return { ready, look, openLink, trayMenu, show, window: () => win, store: () => store };
}
module.exports = { start };
