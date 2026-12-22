// The servers this computer is paired with. Tokens are written down only as safeStorage encrypts them, or not at all.
"use strict";
const { randomUUID } = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");

const KEEP_LAST_EVERY = 60_000;

/** On Linux without a keyring Electron "encrypts" with a key everybody knows. That is not a safe place. */
const isSafe = (safeStorage, platform = process.platform) => safeStorage.isEncryptionAvailable()
  && (platform !== "linux" || !["basic_text", "unknown"].includes(safeStorage.getSelectedStorageBackend()));

function openStore(folder, safeStorage, platform) {
  const files = { servers: path.join(folder, "servers.json"), last: path.join(folder, "last.json") };
  const safe = isSafe(safeStorage, platform), tokens = new Map();
  const read = (file) => {
    try { return JSON.parse(fs.readFileSync(file, "utf8")); } catch (error) {
      if (error.code !== "ENOENT") fs.renameSync(file, `${file}.broken`);
      return null;
    }
  };
  const write = (file, data) => {
    fs.mkdirSync(folder, { recursive: true, mode: 0o700 });
    fs.writeFileSync(`${file}.new`, JSON.stringify(data), { mode: 0o600 });
    fs.renameSync(`${file}.new`, file);
  };
  const saved = read(files.servers)?.servers;
  const servers = (Array.isArray(saved) ? saved : []).filter((one) => typeof one?.id === "string" && typeof one.host === "string");
  const last = new Map(Object.entries(read(files.last) ?? {}));
  let lastWritten = 0;
  for (const one of servers) {
    // A keyring that is locked today may be open tomorrow, so a token that cannot be read stays in the file.
    if (one.secret && safe) try { tokens.set(one.id, safeStorage.decryptString(Buffer.from(one.secret, "base64"))); } catch { /* the page says "Pair again" */ }
  }
  const save = () => write(files.servers, { version: 1, servers });
  const keepLast = () => { lastWritten = Date.now(); write(files.last, Object.fromEntries(last)); };
  const find = (id) => servers.find((one) => one.id === id) ?? null;

  return {
    safe,
    all: () => servers.map((one) => ({ ...one, kept: safe, last: last.get(one.id) ?? null })),
    get: (id) => { const one = find(id); return one && { ...one, token: tokens.get(id) ?? null }; },
    /** The same certificate is the same server: it keeps its id, and its old token is given back so that it can be signed out. */
    add({ host, port, fingerprint, name, token }) {
      const old = servers.find((one) => one.fingerprint === fingerprint), one = old ?? { id: randomUUID(), highest: null };
      const before = old ? { ...old, token: tokens.get(old.id) ?? null } : null;
      Object.assign(one, { host, port, fingerprint, name, secret: safe ? safeStorage.encryptString(token).toString("base64") : null });
      if (!old) servers.push(one);
      tokens.set(one.id, token);
      save();
      return { id: one.id, before };
    },
    remove(id) {
      servers.splice(0, servers.length, ...servers.filter((one) => one.id !== id));
      tokens.delete(id);
      last.delete(id);
      save();
      keepLast();
    },
    setHighest(id, highest) { const one = find(id); if (one && one.highest !== highest) { one.highest = highest; save(); } },
    /** The last good numbers, for "Not reached since". Written now and then, and when the app quits. */
    setLast(id, status) {
      if (!find(id)) return;
      last.set(id, { at: Math.floor(Date.now() / 1000), status });
      if (Date.now() - lastWritten > KEEP_LAST_EVERY) keepLast();
    },
    keepLast,
  };
}
module.exports = { openStore, isSafe };
