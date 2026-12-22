// The page in web/ and the words it shares with this program. Packed, web/ lies next to src/; in the source it is next to desktop/.
"use strict";
const fs = require("node:fs");
const path = require("node:path");

const WEB = [path.join(__dirname, "../web"), path.join(__dirname, "../../web")].find((folder) => fs.existsSync(path.join(folder, "format.js")));
const { problem, problemOf, normaliseCode, sentence } = require(path.join(WEB, "format.js"));

/** An error the page can explain: `problem` is { kind, message } as in web/format.js. */
class Trouble extends Error {
  constructor(kind, message) {
    const what = typeof kind === "string" ? problem(kind, message) : kind;
    super(what.message);
    this.problem = what;
  }
}
module.exports = { WEB, Trouble, problemOf, normaliseCode, sentence };
