"use strict";
const { execFileSync } = require("node:child_process");
const fs = require("node:fs");
const net = require("node:net");
const os = require("node:os");
const path = require("node:path");

const temporary = () => fs.mkdtempSync(path.join(os.tmpdir(), "novrin-home-test-"));

/** A fresh certificate like the server makes one. */
function certificate() {
  const folder = temporary(), key = path.join(folder, "key.pem"), cert = path.join(folder, "cert.pem");
  try {
    execFileSync("openssl", ["req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-keyout", key, "-out", cert, "-subj", "/CN=novrin-home", "-days", "2"], { stdio: "ignore" });
    return { key: fs.readFileSync(key, "utf8"), cert: fs.readFileSync(cert, "utf8") };
  } finally { fs.rmSync(folder, { recursive: true }); }
}
/** Listens on this computer only and gives the port. */
const listen = (server, port = 0) => new Promise((done, failed) => { server.once("error", failed); server.listen(port, "127.0.0.1", () => done(server.address().port)); });
const close = (server) => new Promise((done) => { server.closeAllConnections?.(); server.close(done); });

const fakeSafe = (backend = "gnome_libsecret") => ({
  isEncryptionAvailable: () => true, getSelectedStorageBackend: () => backend,
  encryptString: (text) => Buffer.from(`locked:${[...text].reverse().join("")}`), decryptString: (data) => [...data.toString().slice(7)].reverse().join(""),
});
module.exports = { temporary, certificate, listen, close, fakeSafe, net };
