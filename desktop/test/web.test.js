"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
process.env.TZ = "UTC";
const f = require("../../web/format.js");
const { roundUp } = (() => { globalThis.document = undefined; return require("../../web/graph.js"); })();
const fixture = (name) => JSON.parse(fs.readFileSync(path.join(__dirname, "../../fixtures", `${name}.json`), "utf8"));
const plain = (text) => text.replace(/\u00a0/g, " ");
const status = fixture("status"), history = fixture("history");

test("a typed code becomes the code of the server", () => {
  const { typed_code, code } = fixture("pairing");
  assert.equal(f.normaliseCode(typed_code), code);
  assert.equal(f.normaliseCode(" oil23–456 7a "), "011234567A");
  for (const wrong of ["", null, "7K3QMX9T2", "7K3QMX9T2BB", "7K3QMX9T2U", "7K3QMX9T2é"]) assert.equal(f.normaliseCode(wrong), null);
});

test("null is Not known everywhere, never 0", () => {
  for (const show of [f.bytes, f.rate, f.percent, f.celsius, f.duration, f.clock]) assert.equal(show(null), "Not known");
  assert.equal(f.moment(null, 1), "Not known");
  assert.equal(f.ago(null, 1), "Not known");
  assert.equal(f.space({ percent: null, free: null }), "Not known");
  assert.equal(f.levelWord(null), "Not known");
  assert.equal(f.levelWord("something new"), "Not known");
  assert.equal(f.serviceWord({ kind: "app", running: null }), "Not known");
  assert.equal(plain(f.percent(0)), "0 %");
});

test("sizes, times and lengths read like in the fixtures", () => {
  assert.equal(plain(f.bytes(480e9)), "480 GB");
  assert.equal(plain(f.bytes(3.52e12)), "3.5 TB");
  assert.equal(plain(f.bytes(999_950)), "1 MB");
  assert.equal(plain(f.duration(status.uptime_seconds)), "12 days 4 hours");
  assert.equal(plain(f.duration(172800)), "2 days");
  assert.equal(f.moment(status.time, status.time), "14:00");
  assert.equal(f.moment(status.time - 86400, status.time), "yesterday, 14:00");
  assert.equal(f.moment(1765540800, status.time), "12 December, 12:00");
});

test("the sentence follows the server's level", () => {
  assert.equal(f.sentence(status), "1 thing needs attention");
  assert.equal(f.sentence({ ...status, services: [{ name: "Immich", kind: "app", running: false, level: "critical" }] }), "2 things need attention");
  assert.equal(f.sentence({ ...status, level: "ok" }), "Everything is fine");
  assert.equal(f.sentence({ level: "warning" }), "Something needs attention");
  assert.equal(f.sentence({ level: null }), "It is not known how the server is doing");
  assert.equal(f.pageTitle(status), "(1) novrin-server · Novrin Home");
});

test("open alerts come first, then the newest", () => {
  const all = [{ id: 1, ended: null }, { id: 3, ended: 5 }, { id: 2, ended: 5 }];
  assert.deepEqual(f.sortAlerts(all).map((a) => a.id), [1, 3, 2]);
});

test("a graph has a gap where nothing was measured", () => {
  const parts = f.runs(history.points, "temperature", history.step_seconds);
  assert.equal(parts.length, 2);
  assert.equal(parts[0].length + parts[1].length, history.points.filter((p) => p.temperature !== null).length);
  assert.equal(f.runs([{ time: 0, cpu: 1 }, { time: 300, cpu: 1 }, { time: 3000, cpu: 1 }], "cpu", 300).length, 2);
  assert.equal(f.spread([{ cpu: null }], "cpu"), null);
  assert.equal(roundUp(2_450_000), 2_500_000);
});

test("error answers become the right state", () => {
  const kind = (...answer) => f.problemOf(...answer).kind;
  assert.equal(kind(401, {}), "unauthorized");
  assert.equal(kind(403, { error: { code: "not_home_network" } }), "forbidden");
  assert.equal(kind(403, { error: { code: "code_expired" } }), "code_expired");
  assert.equal(kind(429, null), "too_many_tries");
  assert.equal(kind(502, null), "strange");
  assert.equal(f.problemOf(500, { error: { code: "x", message: "Plain words." } }).message, "Plain words.");
});

test("the page asks nobody but its own server and has nothing inline", () => {
  const web = path.join(__dirname, "../../web");
  for (const file of fs.readdirSync(web).filter((name) => /\.(html|css|js|svg)$/.test(name))) {
    const text = fs.readFileSync(path.join(web, file), "utf8").replaceAll("http://www.w3.org/2000/svg", "");
    assert.doesNotMatch(text, /https?:|\/\/[a-z]+\.[a-z]|@import|innerHTML|insertAdjacentHTML|eval\(/, file);
    if (file.endsWith(".html")) assert.doesNotMatch(text, /<style|\sstyle=|\son[a-z]+=|<script(?![^>]*src=)/);
  }
});
