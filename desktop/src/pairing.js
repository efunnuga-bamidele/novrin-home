// Links, addresses, codes and the two proofs.
"use strict";
const { createHmac, timingSafeEqual } = require("node:crypto");
const net = require("node:net");
const client = require("./client");
const { Trouble, normaliseCode } = require("./shared");

const PORT = 8686;
const NAME = /^(?=.{1,253}$)[a-z0-9_](?:[a-z0-9_-]{0,61}[a-z0-9_])?(?:\.[a-z0-9_](?:[a-z0-9_-]{0,61}[a-z0-9_])?)*\.?$/i;
const isHost = (host) => net.isIP(host) !== 0 || NAME.test(host);
const portOf = (text) => (/^\d{1,5}$/.test(text) && Number(text) >= 1 && Number(text) <= 65535 ? Number(text) : null);

/** novrinhome://pair?h=…&p=…&f=…&c=… : each of the four exactly once, everything else is refused. */
function parseLink(text) {
  const link = typeof text === "string" && text.length <= 600 && URL.canParse(text.trim()) ? new URL(text.trim()) : null;
  const one = (key) => { const all = link.searchParams.getAll(key); return all.length === 1 ? all[0] : ""; };
  if (link?.protocol !== "novrinhome:" || link.host !== "pair" || !["", "/"].includes(link.pathname) || link.username || link.password || link.hash) throw new Trouble("link");
  const host = one("h"), port = portOf(one("p")), fingerprint = one("f"), code = normaliseCode(one("c"));
  if (!isHost(host) || !port || !/^[0-9a-f]{64}$/.test(fingerprint) || !code) throw new Trouble("link");
  return { host, port, fingerprint, code };
}

/** What people type: 10.66.0.1, my-server, my-server:8686, fd00::1, [fd00::1]:8686, https://my-server:8686/ */
function parseAddress(text) {
  const typed = typeof text === "string" && text.length <= 300 ? text.trim().replace(/^https:\/\//i, "").replace(/\/$/, "") : "";
  if (net.isIPv6(typed)) return { host: typed, port: PORT };
  const [, six, name, tail] = /^(?:\[([^\]]+)\]|([^:[\]]+))(?::(\d+))?$/.exec(typed) ?? [];
  const host = six ?? name ?? "", port = tail === undefined ? PORT : portOf(tail);
  if (!port || (six === undefined ? !isHost(host) : !net.isIPv6(host))) throw new Trouble("address");
  return { host, port };
}
/** The other way round; parseAddress reads it again. */
const addressOf = ({ host, port }) => (port === PORT ? host : `${net.isIPv6(host) ? `[${host}]` : host}:${port}`);

const hmac = (code, text) => createHmac("sha256", code).update(text, "utf8").digest("hex");
const appProof = ({ code, fingerprint, name }) => hmac(code, `novrin-home-pair-v1|${fingerprint}|${name}`);
const serverProof = ({ code, fingerprint, token }) => hmac(code, `novrin-home-server-v1|${fingerprint}|${token}`);
const same = (a, b) => typeof b === "string" && a.length === b.length && Buffer.byteLength(b) === a.length && timingSafeEqual(Buffer.from(a), Buffer.from(b));

/** Pairs and gives what is worth keeping. Throws, with nothing kept anywhere, when the server cannot prove that it knows the code. */
async function pair({ host, port, fingerprint, code, name }, options) {
  const server = { host, port, fingerprint: fingerprint ?? await client.look({ host, port }, options) };
  const hello = await client.call(server, "hello", options);
  if (hello.app !== "novrin-home") throw new Trouble("strange");
  const answer = await client.call(server, "pair", { ...options, body: { name, proof: appProof({ code, fingerprint: server.fingerprint, name }) } });
  const { token } = answer;
  if (typeof token !== "string" || !/^[A-Za-z0-9_-]{43}$/.test(token) || !same(serverProof({ code, fingerprint: server.fingerprint, token }), answer.proof)) throw new Trouble("proof");
  return { ...server, token, name: typeof answer.server_name === "string" && answer.server_name.trim() ? answer.server_name.trim().slice(0, 100) : host };
}
module.exports = { parseLink, parseAddress, addressOf, appProof, serverProof, pair };
