// Draws the icons from the emblem in web/emblems.js: assets/icon.png (1024), assets/tray.png (32) and web/icon.svg.
// Run with `npm run icon`. Nothing is shown on the screen.
"use strict";
const { app, BrowserWindow } = require("electron");
const fs = require("node:fs");
const path = require("node:path");
const { EMBLEMS } = require("../../web/emblems.js");

const assets = path.join(__dirname, "..", "assets");
const [light, middle, dark, body, marks] = EMBLEMS.home;
const stops = (...all) => all.map(([at, color, opacity = 1]) => `<stop offset="${at}" stop-color="${color}" stop-opacity="${opacity}"/>`).join("");
const line = (id, x1, y1, x2, y2, ...all) => `<linearGradient id="${id}" gradientUnits="userSpaceOnUse" x1="${x1}" y1="${y1}" x2="${x2}" y2="${y2}">${stops(...all)}</linearGradient>`;
const glyph = (paint) => marks.map(([d, width]) => `<path d="${d}" fill="none" stroke="${paint}" stroke-width="${width}" stroke-linecap="round" stroke-linejoin="round"/>`).join("");
const defs = `<defs>${line("b", 60, 20, 170, 215, [0, light, 0.92], [0.45, middle, 0.95], [1, dark])}${line("r", 30, 20, 210, 215, [0, "#fff", 0.95], [0.4, "#fff", 0.12], [1, light, 0.8])}${line("m", 120, 66, 120, 176, [0, "#fff"], [1, light])}
<radialGradient id="l" gradientUnits="userSpaceOnUse" cx="120" cy="-30" r="125">${stops([0, "#fff", 0.62], [1, "#fff", 0])}</radialGradient><clipPath id="c"><path d="${body}"/></clipPath></defs>`;
const emblem = `<path d="${body}" fill="${dark}" opacity=".85" transform="translate(0 11)"/><path d="${body}" fill="url(#b)"/><ellipse cx="120" cy="30" rx="112" ry="70" fill="url(#l)" clip-path="url(#c)"/>
<path d="${body}" fill="none" stroke="url(#r)" stroke-width="3"/><g opacity=".4" transform="translate(0 7)">${glyph(dark)}</g>${glyph("url(#m)")}`;
const svg = (box, size, inside) => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="${box}" width="${size}" height="${size}">${defs}${inside}</svg>`;
// The app icon is the emblem on a dark rounded square (novrin-kit, AppIconView).
const icon = svg("0 0 1024 1024", 1024, `<defs><linearGradient id="p" x1="0" y1="0" x2="1" y2="1">${stops([0, "#14616B"], [1, "#072A35"])}</linearGradient><radialGradient id="q" cx=".35" cy=".25" r=".7">${stops([0, "#2AA195"], [1, "#2AA195", 0])}</radialGradient></defs>
<rect x="40" y="40" width="944" height="944" rx="212" fill="url(#p)"/><rect x="42" y="42" width="940" height="940" rx="210" fill="url(#q)" stroke="#fff" stroke-opacity=".18" stroke-width="4"/>
<svg x="170" y="162" width="684" height="684" viewBox="0 0 240 240">${emblem}</svg>`);

app.commandLine.appendSwitch("use-mock-keychain");
app.commandLine.appendSwitch("force-device-scale-factor", "1");
app.whenReady().then(async () => {
  app.dock?.hide();
  const draw = async (text, size, file) => {
    const win = new BrowserWindow({ show: false, width: size, height: size, useContentSize: true, frame: false, transparent: true, webPreferences: { offscreen: true } });
    await win.loadURL(`data:text/html,${encodeURIComponent(`<body style="margin:0;overflow:hidden">${text}`)}`);
    await new Promise((done) => setTimeout(done, 300));
    const image = (await win.webContents.capturePage()).resize({ width: size, height: size, quality: "best" });
    fs.writeFileSync(path.join(assets, file), image.toPNG());
    win.destroy();
  };
  fs.writeFileSync(path.join(__dirname, "..", "..", "web", "icon.svg"), `${svg("0 0 240 240", 240, emblem)}\n`);
  await draw(icon, 1024, "icon.png");
  await draw(svg("8 8 224 224", 32, emblem), 32, "tray.png");
  app.quit();
});
app.on("window-all-closed", () => {});
