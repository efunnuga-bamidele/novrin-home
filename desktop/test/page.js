// The real page in a small pretended browser: enough of a document to draw it, and a clock that the test moves.
"use strict";
const fs = require("node:fs");
const path = require("node:path");
const { pathToFileURL } = require("node:url");
const { temporary } = require("./helpers");

class Node {
  static TEXT_NODE = 3;
  childNodes = [];
  parent = null;
  get textContent() { return this.childNodes.map((one) => one.textContent).join(""); }
  set textContent(text) { this.childNodes = []; if (text) this.append(new Text(text)); }
  append(...all) { for (const one of all) { one.remove(); one.parent = this; this.childNodes.push(one); } }
  prepend(one) { this.append(one); this.childNodes.unshift(this.childNodes.pop()); }
  remove() { if (this.parent) this.parent.childNodes = this.parent.childNodes.filter((one) => one !== this); this.parent = null; }
  replaceWith(next) { const at = this.parent.childNodes.indexOf(this); next.remove(); next.parent = this.parent; this.parent.childNodes[at] = next; this.parent = null; }
}
class Text extends Node {
  nodeType = 3; nodeName = "#text";
  constructor(data) { super(); this.data = data; }
  get textContent() { return this.data; }
}
class Element extends Node {
  nodeType = 1; map = new Map(); clientWidth = 0;
  constructor(name) { super(); this.nodeName = this.tagName = name.toUpperCase(); }
  get attributes() { return [...this.map].map(([name, value]) => ({ name, value })); }
  get dataset() { return Object.fromEntries([...this.map].filter(([name]) => name.startsWith("data-")).map(([name, value]) => [name.slice(5).replace(/-(.)/g, (_all, letter) => letter.toUpperCase()), value])); }
  setAttribute(name, value) { this.map.set(name, String(value)); }
  getAttribute(name) { return this.map.get(name) ?? null; }
  hasAttribute(name) { return this.map.has(name); }
  removeAttribute(name) { this.map.delete(name); }
  cloneNode() { const one = new Element(this.nodeName); one.map = new Map(this.map); return one; }
  classList = { toggle() {} };
  focus() {}
}
const all = (node) => node.childNodes.flatMap((one) => [one, ...all(one)]);
/** One simple selector: #id, .class, tag, [name] or [name="value"]. */
function fits(one, selector) {
  const [, kind, name, value] = /^([#.[]?)([\w-]+)(?:="([^"]*)")?\]?$/.exec(selector);
  if (!one.map) return false;
  if (kind === "#") return one.getAttribute("id") === name;
  if (kind === ".") return (one.getAttribute("class") ?? "").split(" ").includes(name);
  return kind === "[" ? one.hasAttribute(name) && (value === undefined || one.getAttribute(name) === value) : one.nodeName === name.toUpperCase();
}
const find = (from, selector) => selector.split(" ").reduce((found, part) => found.flatMap((one) => all(one).filter((inner) => fits(inner, part))), [from]);
const settle = async () => { for (let i = 0; i < 8; i++) await new Promise((done) => setImmediate(done)); };

/** `bridge` makes it the page of the desktop app, `fetch` that of a browser. */
async function openPage(t, { bridge, fetch, section = "overview", hidden = false, now }) {
  const web = temporary(), listeners = {}, timers = [], body = new Element("body");
  t.after(() => fs.rmSync(web, { recursive: true }));
  for (const name of fs.readdirSync(path.join(__dirname, "../../web")).filter((one) => one.endsWith(".js"))) fs.copyFileSync(path.join(__dirname, "../../web", name), path.join(web, name));
  fs.writeFileSync(path.join(web, "package.json"), '{"type":"module"}');
  for (const id of ["side", "main", "announce"]) { const one = new Element("div"); one.setAttribute("id", id); body.append(one); }
  const listen = (name, does) => { (listeners[name] ??= []).push(does); };
  const document = { body, hidden, title: "", documentElement: new Element("html"), addEventListener: listen, createElement: (name) => new Element(name), createElementNS: (_space, name) => new Element(name), createTextNode: (text) => new Text(text),
    getElementById: (id) => find(body, `#${id}`)[0] ?? null, querySelectorAll: (selector) => find(body, selector), querySelector: (selector) => find(body, selector)[0] ?? null };
  const clock = { now }, put = { document, Node, novrinHome: bridge, fetch, addEventListener: listen, scrollTo() {}, getComputedStyle: () => ({ fontSize: "16px" }), location: { hash: `#${section}`, host: "box" },
    localStorage: { getItem: () => null, setItem() {}, removeItem() {} }, setInterval: (does, every) => { timers.push({ does, every, next: clock.now * 1000 + every }); } };
  const before = Object.keys(put).map((name) => [name, Object.getOwnPropertyDescriptor(globalThis, name)]), realNow = Date.now;
  for (const [name, value] of Object.entries(put)) Object.defineProperty(globalThis, name, { value, configurable: true, writable: true });
  Date.now = () => clock.now * 1000;
  t.after(() => { Date.now = realNow; for (const [name, was] of before) if (was) Object.defineProperty(globalThis, name, was); else delete globalThis[name]; });
  await import(pathToFileURL(path.join(web, "app.js")));
  await settle();
  const words = (from) => all(from).filter((one) => one.nodeType === 3).map((one) => one.data).join(" ").replaceAll("\u00a0", " ");
  return {
    document,
    text: () => words(document.getElementById("main")),
    side: () => words(document.getElementById("side")),
    /** The numbers are drawn grey. */
    grey: () => find(document.getElementById("main"), ".old").length > 0,
    async pass(seconds) { for (let i = 0; i < seconds; i++) { clock.now++; for (const one of timers) if (clock.now * 1000 >= one.next) { one.next += one.every; one.does(); } await settle(); } },
    /** Time goes by and no timer runs; then the timers go on. */
    async sleep(seconds) { clock.now += seconds; for (const one of timers) { one.next = clock.now * 1000 + one.every; one.does(); } await settle(); },
    async fire(name, event = {}) { for (const does of listeners[name] ?? []) does(event); await settle(); },
  };
}
module.exports = { openPage };
