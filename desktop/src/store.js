// The servers this computer is paired with. Tokens are written down only as safeStorage encrypts them, or not at all.
"use strict";
const { randomUUID } = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const { movedAt } = require("./shared");

const KEEP_LAST_EVERY = 60_000, JUDGE_EVERY = 30_000;

/** On Linux without a keyring Electron "encrypts" with a key everybody knows. That is not a safe place. */
const isSafe = (safeStorage, platform = process.platform) => safeStorage.isEncryptionAvailable()
  && (platform !== "linux" || !["basic_text", "unknown"].includes(safeStorage.getSelectedStorageBackend()));

function openStore(folder, safeStorage, platform, clock = Date.now) {
  const files = { servers: path.join(folder, "servers.json"), last: path.join(folder, "last.json") };
  /** `unsaved`: servers whose token is not in the file yet. */
  const tokens = new Map(), unsaved = new Set();
  let safe = false, judged = null;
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
  // What was known when the app was quit is not known now, so none of it is `live`.
  const last = new Map(Object.entries(read(files.last) ?? {}).filter(([, one]) => one && typeof one === "object").map(([id, one]) => [id, { ...one, live: false }]));
  let lastWritten = 0;
  const save = () => write(files.servers, { version: 1, servers });
  const keepLast = () => { lastWritten = Date.now(); write(files.last, Object.fromEntries(last)); };
  const tryKeepLast = () => { try { keepLast(); } catch { /* a full disk: only the old numbers are lost */ } };
  const find = (id) => servers.find((one) => one.id === id) ?? null;
  /** The keyring may open only after the app: looks again while something waits for it, but not all the time, as it may ask the person. */
  function judge(at_once = false) {
    if (!at_once && judged !== null && Math.abs(clock() - judged) < JUDGE_EVERY) return safe;
    judged = clock();
    safe ||= isSafe(safeStorage, platform);
    if (!safe) return false;
    // A token that cannot be read stays in the file, and one that cannot be encrypted never takes its place.
    for (const one of servers) if (one.secret && !tokens.has(one.id)) try { tokens.set(one.id, safeStorage.decryptString(Buffer.from(one.secret, "base64"))); } catch { /* the page says "Pair again" */ }
    for (const id of [...unsaved]) try { find(id).secret = safeStorage.encryptString(tokens.get(id)).toString("base64"); unsaved.delete(id); save(); } catch { /* until the app quits */ }
    return safe;
  }
  judge(true);
  const waits = () => !safe || unsaved.size > 0 || servers.some((one) => one.secret && !tokens.has(one.id));

  return {
    get safe() { return waits() ? judge() : safe; },
    all: () => servers.map((one) => ({ ...one, kept: Boolean(one.secret) && !unsaved.has(one.id), last: last.get(one.id) ?? null })),
    get(id) {
      const one = find(id);
      if (one?.secret && !tokens.has(id)) judge();
      return one && { ...one, token: tokens.get(id) ?? null };
    },
    /** The same certificate is the same server: it keeps its id, and its old token is given back so that it can be signed out. */
    add({ host, port, fingerprint, name, token }) {
      const old = servers.find((one) => one.fingerprint === fingerprint), one = old ?? { id: randomUUID(), highest: null };
      const before = old ? { ...old, token: tokens.get(old.id) ?? null } : null;
      Object.assign(one, { host, port, fingerprint, name, secret: one.secret ?? null });
      if (!old) servers.push(one);
      tokens.set(one.id, token);
      unsaved.add(one.id);
      if (last.has(one.id)) last.set(one.id, { ...last.get(one.id), problem: null });
      save();
      judge(true);
      return { id: one.id, before };
    },
    remove(id) {
      servers.splice(0, servers.length, ...servers.filter((one) => one.id !== id));
      tokens.delete(id);
      unsaved.delete(id);
      last.delete(id);
      save();
      keepLast();
    },
    setHighest(id, highest, passed = []) {
      const one = find(id);
      if (!one || (one.highest === highest && String(one.passed ?? []) === String(passed))) return;
      Object.assign(one, { highest, passed });
      save();
    },
    /** The last good numbers, for "Not reached since". Written now and then, and when the app quits. */
    setLast(id, status, at = Math.floor(Date.now() / 1000)) {
      if (!find(id)) return;
      const before = last.get(id);
      last.set(id, { at, status, moved: movedAt(before, status, at), problem: null, live: true });
      if (before?.problem || Date.now() - lastWritten > KEEP_LAST_EVERY) tryKeepLast();
    },
    /** Why there are no new numbers, until there are some again; also after a new start. */
    setProblem(id, problem) {
      if (!find(id)) return;
      const before = last.get(id);
      last.set(id, { at: null, status: null, moved: null, ...before, problem, live: false });
      if (before?.problem?.kind !== problem.kind) tryKeepLast();
    },
    keepLast,
  };
}
module.exports = { openStore, isSafe };
