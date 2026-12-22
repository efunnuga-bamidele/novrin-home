"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const https = require("node:https");
const net = require("node:net");
const client = require("../src/client");
const { pair } = require("../src/pairing");
const { certificate, listen, close } = require("./helpers");

const right = certificate(), wrong = certificate();
const kind = (promise) => promise.then(() => "good", (error) => error.problem?.kind ?? String(error));
async function fake(t, tls = right) {
  const { fakeServer } = await import("../../web/dev-server.mjs");
  const it = fakeServer({ tls, open: false });
  it.port = await listen(it.server);
  it.at = { host: "127.0.0.1", port: it.port, fingerprint: it.fingerprint };
  t.after(() => close(it.server));
  return it;
}
/** An HTTPS server with the right certificate and a handler of its own. */
async function odd(t, handler) {
  const server = https.createServer(right, handler), port = await listen(server);
  t.after(() => close(server));
  return { host: "127.0.0.1", port, fingerprint: await client.look({ host: "127.0.0.1", port }) };
}

test("pairs with an address or a link, then the token opens the numbers", async (t) => {
  const it = await fake(t);
  for (const fingerprint of [undefined, it.fingerprint]) {
    const got = await pair({ host: "127.0.0.1", port: it.port, fingerprint, code: it.code, name: "Test ☎" });
    assert.equal(got.fingerprint, it.fingerprint);
    assert.equal(got.name, "novrin-server");
    assert.equal((await client.call(it.at, "status", { token: got.token })).server_name, "novrin-server");
  }
  assert.equal(await kind(client.call(it.at, "status", { token: "x" })), "unauthorized");
  assert.ok(!JSON.stringify(it.requests.map(({ url, body }) => [url, body])).includes(it.code), "the code itself is never sent");
});

test("a wrong code is refused", async (t) => {
  const it = await fake(t);
  assert.equal(await kind(pair({ host: "127.0.0.1", port: it.port, code: "0000000000", name: "Test" })), "wrong_code");
});

test("a server that cannot prove the code gives nothing to keep", async (t) => {
  const token = "A".repeat(43);
  for (const proof of ["0".repeat(64), "☎".repeat(64), null, undefined]) {
    const at = await odd(t, (request, response) => response.end(JSON.stringify(request.url.endsWith("hello") ? { app: "novrin-home", api: 1 } : { token, device_id: "x", server_name: "x", proof })));
    assert.equal(await kind(pair({ ...at, code: "7K3QMX9T2B", name: "Test" })), "proof");
  }
});

test("another certificate gets nothing at all", async (t) => {
  const it = await fake(t, wrong), plain = [];
  it.server.on("secureConnection", (socket) => socket.on("data", (data) => plain.push(data)));
  const at = { ...it.at, fingerprint: (await fake(t)).fingerprint };
  assert.equal(await kind(client.call(at, "status", { token: "secret" })), "certificate");
  assert.equal(await kind(client.call(at, "alerts/seen", { token: "secret", body: { up_to: 1 } })), "certificate");
  assert.equal(await kind(pair({ ...at, code: it.code, name: "Test" })), "certificate");
  for (const fingerprint of [undefined, null, "", it.fingerprint.toUpperCase()]) assert.equal(await kind(client.call({ ...at, fingerprint }, "status", { token: "secret" })), "certificate");
  await new Promise((done) => setTimeout(done, 100));
  assert.equal(plain.length, 0, "not one byte inside the connection");
  assert.equal(it.requests.length, 0);
});

test("silence, half answers and a dead address end in time", async (t) => {
  const quick = { timeout: 200 };
  const silent = await odd(t, () => {}), slow = await odd(t, (_request, response) => response.write("{"));
  assert.equal(await kind(client.call(silent, "status", quick)), "slow");
  assert.equal(await kind(client.call(slow, "status", quick)), "slow");
  const cut = await odd(t, (_request, response) => { response.writeHead(200, { "Content-Length": 50 }); response.write("{"); setTimeout(() => response.destroy(), 20); });
  assert.equal(await kind(client.call(cut, "status")), "unreachable");
  const mute = net.createServer(() => {}), open = new Set(), port = await listen(mute);
  mute.on("connection", (socket) => open.add(socket));
  t.after(() => { for (const socket of open) socket.destroy(); return close(mute); });
  assert.equal(await kind(client.look({ host: "127.0.0.1", port }, quick)), "slow", "no handshake");
  const gone = net.createServer(), old = await listen(gone);
  await close(gone);
  assert.equal(await kind(client.look({ host: "127.0.0.1", port: old })), "unreachable");
});

test("answers that are too big, lead elsewhere or are not Novrin Home are refused", async (t) => {
  let followed = 0;
  const big = await odd(t, (_request, response) => { response.on("error", () => {}); for (let i = 0; i < 40; i++) response.write("x".repeat(65536)); response.end(); });
  assert.equal(await kind(client.call(big, "status")), "strange");
  const elsewhere = await odd(t, (request, response) => { if (request.url === "/else") followed++; response.writeHead(302, { Location: "/else" }); response.end('{"error":{"code":"x","message":"x"}}'); });
  assert.equal(await kind(client.call(elsewhere, "status", { token: "secret" })), "strange");
  assert.equal(followed, 0);
  for (const text of ["<html>", "[]", "null", "7", ""]) assert.equal(await kind(client.call(await odd(t, (_request, response) => response.end(text)), "status")), "strange", text);
  const plain = net.createServer((socket) => { socket.on("error", () => {}); socket.once("data", () => socket.end("HTTP/1.1 400 Bad Request\r\n\r\n")); });
  t.after(() => close(plain));
  assert.equal(await kind(client.look({ host: "127.0.0.1", port: await listen(plain) })), "strange", "no TLS there");
  const other = await odd(t, (_request, response) => response.end('{"app":"other"}'));
  assert.equal(await kind(pair({ ...other, code: "7K3QMX9T2B", name: "Test" })), "strange");
});

test("a connection is used once", async (t) => {
  const it = await fake(t);
  let connections = 0, resumed = 0;
  it.server.on("secureConnection", (socket) => { connections++; if (socket.isSessionReused()) resumed++; });
  for (let i = 0; i < 3; i++) await client.call(it.at, "hello");
  assert.deepEqual([connections, resumed], [3, 0]);
});
