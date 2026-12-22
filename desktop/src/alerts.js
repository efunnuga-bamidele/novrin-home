// Which alerts are new, and what the notifications say.
"use strict";
const { askStatus } = require("./shared");

/** `before` is the highest id that was seen in an earlier look, null when there was none. */
function news(before, alerts) {
  const all = (Array.isArray(alerts) ? alerts : []).filter((one) => Number.isSafeInteger(one?.id));
  const highest = Math.max(0, ...all.map(({ id }) => id));
  // The first look: remember, and say nothing about what is old.
  if (before == null) return { highest, fresh: [] };
  // A server that counts from an earlier number again, because its state was restored: only it knows what was seen.
  const isNew = highest < before ? (one) => one.seen === false : (one) => one.id > before;
  return { highest, fresh: all.filter((one) => isNew(one) && one.ended == null).sort((a, b) => a.id - b.id) };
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
  if (server.highest != null && (status.alerts?.latest_id ?? 0) === server.highest) return;
  const { alerts } = await call(server, "alerts", { token: server.token });
  if (!store.get(id)) return;
  const { highest, fresh } = news(store.get(id).highest, alerts);
  store.setHighest(id, highest);
  for (const one of notifications(server.name, fresh)) notify({ ...one, server: id });
}
module.exports = { news, notifications, look };
