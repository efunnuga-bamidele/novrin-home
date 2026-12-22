// Starting with the computer, and `novrinhome:` links for the AppImage, which nobody installs.
"use strict";
const { execFile } = require("node:child_process");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");

const BACKGROUND = "--background";
/** A program for the Exec line of a .desktop file: quoted, and then escaped as every value there. */
const quoted = (program) => `"${program.replace(/["`$\\]/g, "\\$&").replaceAll("\\", "\\\\").replaceAll("%", "%%")}"`;
const entry = (program, argument, ...lines) => ["[Desktop Entry]", "Type=Application", "Name=Novrin Home", "Icon=novrin-home", "Terminal=false", `Exec=${quoted(program)} ${argument}`, ...lines, ""].join("\n");
const readOr = (file) => { try { return fs.readFileSync(file, "utf8"); } catch { return null; } };
const put = (file, text) => { if (readOr(file) !== text) { fs.mkdirSync(path.dirname(file), { recursive: true }); fs.writeFileSync(file, text); } };

function createStart({ app, platform = process.platform, env = process.env, home = os.homedir(), run = execFile }) {
  const program = env.APPIMAGE || process.execPath;
  if (!app.isPackaged || !["win32", "linux"].includes(platform)) return { can: false, isOn: () => false, set() {}, prepare() {} };
  if (platform === "win32") {
    const login = { name: "Novrin Home", path: process.execPath, args: [BACKGROUND] };
    return {
      can: true,
      isOn: () => app.getLoginItemSettings(login).openAtLogin,
      set: (on) => app.setLoginItemSettings({ ...login, openAtLogin: on }),
      prepare: () => app.setAsDefaultProtocolClient("novrinhome"),
    };
  }
  const file = path.join(env.XDG_CONFIG_HOME || path.join(home, ".config"), "autostart", "novrin-home.desktop");
  const autostart = entry(program, BACKGROUND, "X-GNOME-Autostart-enabled=true");
  return {
    can: true,
    isOn: () => fs.existsSync(file),
    set: (on) => { if (on) put(file, autostart); else fs.rmSync(file, { force: true }); },
    prepare() {
      if (fs.existsSync(file)) put(file, autostart); // the AppImage may lie somewhere else now
      if (!env.APPIMAGE) return; // the rpm brings its own entry
      const name = "novrin-home-link.desktop";
      put(path.join(env.XDG_DATA_HOME || path.join(home, ".local", "share"), "applications", name), entry(program, "%u", "NoDisplay=true", "MimeType=x-scheme-handler/novrinhome;"));
      run("xdg-mime", ["default", name, "x-scheme-handler/novrinhome"], () => {});
    },
  };
}
module.exports = { createStart, BACKGROUND };
