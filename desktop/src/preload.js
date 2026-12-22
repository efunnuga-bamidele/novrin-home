"use strict";
const { contextBridge, ipcRenderer } = require("electron");

const ask = (name) => (...args) => ipcRenderer.invoke("home", name, args);
contextBridge.exposeInMainWorld("novrinHome", {
  ...Object.fromEntries(["servers", "get", "pair", "forget", "settings", "setStart"].map((name) => [name, ask(name)])),
  quit: () => { ipcRenderer.invoke("home", "quit", []); },
  onEvent: (listener) => { ipcRenderer.on("home-event", (_event, what) => listener(what)); },
});
