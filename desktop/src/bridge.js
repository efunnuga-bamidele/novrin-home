// What the page may ask for. Every argument is checked here; the page never gets a token, and never names a path or an address to call.
"use strict";
const client = require("./client");
const pairing = require("./pairing");
const { Trouble, askStatus, tokenOf, normaliseCode } = require("./shared");

const FORGET_TIMEOUT = 4000;
const whole = (n, low, high) => Number.isSafeInteger(n) && n >= low && n <= high;
const isText = (value, longest) => typeof value === "string" && value.length > 0 && value.length <= longest;
const none = (value) => value === undefined;
const WHAT = {
  status: { fits: none, path: () => "status" },
  history: { fits: (hours) => whole(hours, 1, 720), path: (hours) => `history?hours=${hours}` },
  alerts: { fits: none, path: () => "alerts" },
  seen: { fits: (id) => whole(id, 0, Number.MAX_SAFE_INTEGER), path: () => "alerts/seen", body: (id) => ({ up_to: id }) },
  devices: { fits: none, path: () => "devices" },
  removeDevice: { fits: (id) => isText(id, 200), path: () => "devices/remove", body: (id) => ({ id }) },
};
const refuse = () => { throw new Trouble("server", "The app did not understand this."); };

/** `store` from store.js, `start` from start.js, `name` of this computer, `call` and `pair` for tests. `asked` is called after every question for the numbers. */
function createBridge({ store, start, name, paired = () => {}, asked = () => {}, call = client.call, pair = pairing.pair }) {
  const known = (id) => (isText(id, 100) && store.get(id)) || refuse();
  const settings = () => ({ name, safe: store.safe, start: start.isOn(), canStart: start.can, ...(start.trouble && { trouble: start.trouble }) });

  const calls = {
    servers() {
      const all = store.all();
      return all.map((one) => {
        const address = pairing.addressOf(one), twice = all.filter((other) => other.name === one.name).length > 1;
        return { id: one.id, name: twice ? `${address} · ${one.name}` : one.name, address, kept: one.kept, last: one.last };
      });
    },
    async get(id, what, value) {
      const server = known(id), ask = typeof what === "string" && Object.hasOwn(WHAT, what) ? WHAT[what] : refuse();
      if (!ask.fits(value)) refuse();
      if (what === "status") try { return await askStatus(store, id, call); } finally { asked(); }
      return call(server, ask.path(value), { token: tokenOf(store, server), body: ask.body?.(value) });
    },
    async pair(how) {
      if (!how || typeof how !== "object") refuse();
      const given = typeof how.name === "string" ? how.name.trim() : "";
      if (!given || [...given].length > 60 || /\p{Cc}/u.test(given)) throw new Trouble("name");
      const target = none(how.link) ? { ...pairing.parseAddress(how.address), code: normaliseCode(how.code) } : pairing.parseLink(how.link);
      if (!target.code) throw new Trouble("code");
      const { id, before } = store.add(await pair({ ...target, name: given }));
      // The key from before still works on the server; it is not needed any more.
      if (before?.token) call({ ...before, ...store.get(id) }, "logout", { token: before.token, body: {}, timeout: FORGET_TIMEOUT }).catch(() => {});
      paired(id);
      return { id };
    },
    async forget(id) {
      const server = known(id);
      store.remove(id);
      if (server.token) await call(server, "logout", { token: server.token, body: {}, timeout: FORGET_TIMEOUT }).catch(() => {});
      return {};
    },
    settings,
    setStart(on) {
      if (typeof on !== "boolean" || !start.can) refuse();
      try { start.set(on); } catch { throw new Trouble("server", "The setting could not be saved. Is the disk full, or its folder locked?"); }
      return settings();
    },
  };
  /** { data } or { problem }; nothing is ever thrown to the page. */
  return async function answer(name, args) {
    try {
      return { data: await (Object.hasOwn(calls, name) ? calls[name](...args) : refuse()) };
    } catch (error) {
      return { problem: (error instanceof Trouble ? error : new Trouble("server", "Something went wrong in the app.")).problem };
    }
  };
}
module.exports = { createBridge };
