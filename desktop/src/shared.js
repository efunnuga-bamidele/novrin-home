// The page in web/ and the words it shares with this program. Packed, web/ lies next to src/; in the source it is next to desktop/.
"use strict";
const fs = require("node:fs");
const path = require("node:path");

const WEB = [path.join(__dirname, "../web"), path.join(__dirname, "../../web")].find((folder) => fs.existsSync(path.join(folder, "format.js")));
const { problem, problemOf, normaliseCode, movedAt, standing } = require(path.join(WEB, "format.js"));

/** An error the page can explain: `problem` is { kind, message } as in web/format.js. */
class Trouble extends Error {
  constructor(kind, message) {
    const what = typeof kind === "string" ? problem(kind, message) : kind;
    super(what.message);
    this.problem = what;
  }
}
/** Asks for the numbers and writes down what came: the numbers, or why there are none. For the window and the tray alike. */
async function askStatus(store, id, call) {
  const server = store.get(id), at = Math.floor(Date.now() / 1000);
  try {
    const status = await call(server, "status", { token: tokenOf(store, server) });
    store.setLast(id, status, at);
    return status;
  } catch (error) {
    // Not about a server that was paired again in the meantime.
    if (store.get(id)?.token === server.token) store.setProblem(id, (error instanceof Trouble ? error : new Trouble("server")).problem);
    throw error;
  }
}
function tokenOf(store, { token, secret }) {
  if (token) return token;
  throw new Trouble("unauthorized", !secret ? "This computer has no safe place for keys, so it was paired only until you quit the app."
    : store.safe ? "This computer cannot read its key for this server any more." : "The safe place for keys on this computer is not open yet. Unlock it, or pair again.");
}
module.exports = { WEB, Trouble, askStatus, tokenOf, problemOf, normaliseCode, movedAt, standing };
