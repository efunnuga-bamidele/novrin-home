// Which alerts are new, and what the notifications say.
"use strict";
const { askStatus } = require("./shared");

/** The server opens an alert again, with its old id, when it comes back within half an hour. */
const COMES_BACK = 3600;

/** `before` is the highest id that was seen in an earlier look, null when there was none. `passed` are the ids that
 * were over before anybody was told, and `now` is the time of the server: such an alert is news when it opens again. */
function news(before, alerts, passed = [], now = 0) {
  const all = (Array.isArray(alerts) ? alerts : []).filter((one) => Number.isSafeInteger(one?.id));
  const highest = Math.max(0, ...all.map(({ id }) => id));
  // A server that counts from an earlier number again, because its state was restored: only it knows what was seen.
  // The first look: remember, and say nothing about what is old.
  const isNew = before == null ? (one) => one.ended != null
    : highest < before ? (one) => one.seen === false : (one) => one.id > before || passed.includes(one.id);
  const untold = all.filter(isNew).sort((a, b) => a.id - b.id);
  return { highest, fresh: untold.filter((one) => one.ended == null), passed: untold.filter((one) => one.ended != null && now - one.ended < COMES_BACK).map(({ id }) => id) };
}

const text = (value, longest) => (typeof value === "string" ? value.slice(0, longest) : "");
/** One notification each, or a single one for more than three. */
function notifications(server, fresh) {
  if (fresh.length > 3) return [{ title: `${fresh.length} new alerts`, body: `${server}: ${fresh.map((one) => text(one.title, 60)).filter(Boolean).join(", ").slice(0, 200)}` }];
  return fresh.map((one) => ({ title: text(one.title, 120) || "New alert", body: [server, text(one.message, 240)].filter(Boolean).join(": ") }));
}

/** Looks at one server. `highest` is written down before anything is shown, so a crash never shows an alert twice. */
async function look(store, id, call, notify) {
  const server = store.get(id);
  if (!server) return;
  const status = await askStatus(store, id, call);
  if (server.highest != null && !server.passed?.length && (status.alerts?.latest_id ?? 0) === server.highest) return;
  const { alerts } = await call(server, "alerts", { token: server.token });
  if (!store.get(id)) return;
  const before = store.get(id), { highest, fresh, passed } = news(before.highest, alerts, before.passed, status.time);
  store.setHighest(id, highest, passed);
  for (const one of notifications(server.name, fresh)) notify({ ...one, server: id });
}
module.exports = { news, notifications, look };
