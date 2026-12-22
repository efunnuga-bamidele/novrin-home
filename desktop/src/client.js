// Every byte to a server goes through here. A server is { host, port, fingerprint }; only the computer with exactly that
// certificate gets anything: the handshake is done first, the certificate is compared, and only then the request is written.
"use strict";
const { createHash } = require("node:crypto");
const https = require("node:https");
const net = require("node:net");
const tls = require("node:tls");
const { Trouble, problemOf } = require("./shared");

const TIMEOUT = 10_000, LIMIT = 2 * 1024 * 1024;

const troubleOf = (error) => (error instanceof Trouble ? error : new Trouble(/SSL|TLS|^EPROTO$|^HPE_/.test(error?.code ?? "") ? "strange" : "unreachable"));

/** One connection with one deadline. `use(socket, fingerprint, end)` is called after the handshake. The socket never outlives the call. */
function connection({ host, port }, timeout, use) {
  return new Promise((resolve, reject) => {
    // Names, dates and authorities say nothing about a home server, so they are not looked at; `use` looks at the fingerprint.
    const socket = tls.connect({ host, port, servername: net.isIP(host) ? "" : host, rejectUnauthorized: false, minVersion: "TLSv1.2", ALPNProtocols: ["http/1.1"] });
    const end = (error, value) => { clearTimeout(timer); socket.destroy(); if (error) reject(troubleOf(error)); else resolve(value); };
    const timer = setTimeout(() => end(new Trouble("slow")), timeout);
    socket.on("error", end);
    socket.on("close", () => end(new Trouble("unreachable")));
    socket.once("secureConnect", () => {
      const der = socket.getPeerCertificate().raw;
      if (!der) return end(new Trouble("strange"));
      use(socket, createHash("sha256").update(der).digest("hex"), end);
    });
  });
}

/** The fingerprint of whoever answers. Nothing is sent. Only for pairing with an address and a code. */
const look = (server, { timeout = TIMEOUT } = {}) => connection(server, timeout, (_socket, fingerprint, end) => end(null, fingerprint));

/** One call, one connection. `body` makes it a POST. Gives the JSON object of a good answer, or throws a Trouble. */
function call(server, path, { body, token, timeout = TIMEOUT, limit = LIMIT } = {}) {
  return connection(server, timeout, (socket, fingerprint, end) => {
    if (fingerprint !== server.fingerprint) return end(new Trouble("certificate"));
    const text = body && JSON.stringify(body);
    const request = https.request({
      createConnection: () => socket, // and so no agent: nothing is kept or used again
      host: server.host, port: server.port, path: `/api/v1/${path}`, method: text ? "POST" : "GET",
      headers: { Accept: "application/json", ...(text && { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(text) }), ...(token && { Authorization: `Bearer ${token}` }) },
    });
    request.on("error", end);
    request.on("response", (response) => {
      const parts = [];
      let size = 0;
      response.on("error", end);
      response.on("data", (part) => { size += part.length; if (size > limit) end(new Trouble("strange")); else parts.push(part); });
      response.on("end", () => {
        let answer;
        try { answer = JSON.parse(Buffer.concat(parts).toString("utf8")); } catch { return end(new Trouble("strange")); }
        const { statusCode: status } = response;
        // Being sent somewhere else is not an answer of Novrin Home, and is never followed.
        if (status < 400 && (status !== 200 || !answer || typeof answer !== "object" || Array.isArray(answer))) return end(new Trouble("strange"));
        if (status >= 400) return end(new Trouble(problemOf(status, answer)));
        end(null, answer);
      });
    });
    request.end(text);
  });
}
module.exports = { look, call };
