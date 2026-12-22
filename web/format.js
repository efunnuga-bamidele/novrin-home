// Words and numbers. No page and no network in here, so it can be tested and is shared with the desktop app.

export const UNKNOWN = 'Not known';
const LOCALE = 'en-GB';
const NARROW = '\u00a0'; // keeps "88 %" on one line

const known = (n) => typeof n === 'number' && Number.isFinite(n);

/** Code as the server knows it, or null when it cannot be one. */
export function normaliseCode(typed) {
  const code = String(typed ?? '').toUpperCase().replace(/[\s\p{Pd}]/gu, '').replace(/O/g, '0').replace(/[IL]/g, '1');
  return /^[0-9A-HJKMNP-TV-Z]{10}$/.test(code) ? code : null;
}

function scaled(n, units) {
  let i = 0;
  while (Math.abs(n) >= 999.5 && i < units.length - 1) { n /= 1000; i++; }
  const digits = i > 0 && Math.abs(n) < 9.95 ? 1 : 0;
  return `${Number(n.toFixed(digits))}${NARROW}${units[i]}`;
}
export const bytes = (n) => (known(n) ? scaled(n, ['B', 'kB', 'MB', 'GB', 'TB', 'PB']) : UNKNOWN);
export const rate = (n) => (known(n) ? scaled(n, ['B/s', 'kB/s', 'MB/s', 'GB/s']) : UNKNOWN);
export const percent = (n) => (known(n) ? `${Math.round(n)}${NARROW}%` : UNKNOWN);
/** "11 GB of 32 GB" and "88 % used, 480 GB free"; one plain "Not known" when neither number is there. */
export const share = (used, total) => (known(used) || known(total) ? `${bytes(used)} of ${bytes(total)}` : UNKNOWN);
export const space = (disk) => (known(disk.percent) || known(disk.free) ? `${percent(disk.percent)} used, ${bytes(disk.free)} free` : UNKNOWN);
export const celsius = (n) => (known(n) ? `${Math.round(n)}${NARROW}°C` : UNKNOWN);

const some = (n, one, many = `${one}s`) => `${n}${NARROW}${n === 1 ? one : many}`;

/** The two largest parts: "12 days 4 hours". */
export function duration(seconds) {
  if (!known(seconds)) return UNKNOWN;
  const s = Math.max(0, Math.floor(seconds));
  if (s < 60) return some(s, 'second');
  const parts = [[Math.floor(s / 86400), 'day'], [Math.floor(s / 3600) % 24, 'hour'], [Math.floor(s / 60) % 60, 'minute']];
  const first = parts.findIndex(([n]) => n > 0);
  return parts.slice(first, first + 2).filter(([n]) => n > 0).map(([n, word]) => some(n, word)).join(' ');
}

const part = (time, options) => new Intl.DateTimeFormat(LOCALE, options).format(new Date(time * 1000));
export const clock = (time) => (known(time) ? part(time, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }) : UNKNOWN);

/** "14:02" today, "yesterday, 14:02", "12 December, 14:02", with the year when it is another one. */
export function moment(time, now) {
  if (!known(time)) return UNKNOWN;
  const day = (t) => part(t, { year: 'numeric', month: 'numeric', day: 'numeric' });
  if (day(time) === day(now)) return clock(time);
  if (day(time) === day(now - 86400)) return `yesterday, ${clock(time)}`;
  const year = part(time, { year: 'numeric' }) === part(now, { year: 'numeric' }) ? {} : { year: 'numeric' };
  return `${part(time, { day: 'numeric', month: 'long', ...year })}, ${clock(time)}`;
}

export function ago(time, now) {
  if (!known(time) || !known(now)) return UNKNOWN;
  const s = now - time;
  if (s < 60) return 'just now';
  const [n, word] = s < 3600 ? [s / 60, 'minute'] : s < 86400 ? [s / 3600, 'hour'] : [s / 86400, 'day'];
  return `${some(Math.floor(n), word)} ago`;
}

/** The server's levels in plain words. Anything new or missing is "Not known", never "Fine". */
export const LEVELS = { ok: 'Fine', warning: 'Warning', critical: 'Problem', unknown: UNKNOWN };
export const levelOf = (level) => (Object.hasOwn(LEVELS, level) ? level : 'unknown');
export const levelWord = (level) => LEVELS[levelOf(level)];
const bad = (part) => part?.level === 'warning' || part?.level === 'critical';

export function serviceWord(service) {
  const site = service.kind === 'website';
  if (service.running === true) return site ? 'Answers' : 'Running';
  if (service.running === false) return site ? 'Does not answer' : 'Stopped';
  return UNKNOWN;
}

/** The hottest sensor among those with the worst level. It need not be the warmest of all: sensorWord says which it is. */
export function mainTemperature(list) {
  const order = ['unknown', 'ok', 'warning', 'critical'];
  return [...(list ?? [])].filter((t) => known(t.celsius))
    .sort((a, b) => order.indexOf(levelOf(b.level)) - order.indexOf(levelOf(a.level)) || b.celsius - a.celsius)[0] ?? null;
}

export function sensorWord(sensor, list) {
  if (list.length === 1) return `${sensor.name}, the only sensor`;
  if (list.every((t) => known(t.celsius) && t.celsius <= sensor.celsius)) return `${sensor.name}, the warmest sensor`;
  return bad(sensor) ? `${sensor.name}, the sensor that needs attention` : sensor.name;
}

/** When the last good backup was, as `show` writes times. Set up and never run is something else than not known. */
export const lastBackup = (b, show) => (known(b.last_ok) ? show(b.last_ok) : bad(b) ? 'No backup yet' : UNKNOWN);

/** Every part the server calls a warning or a problem, problems first. */
export function attention(status) {
  const found = [];
  const add = (section, item, title, text) => { if (bad(item)) found.push({ section, title, text, level: item.level }); };
  add('graphs', status.cpu, 'Processor', `${percent(status.cpu?.percent)} in use`);
  add('graphs', status.memory, 'Memory', `${percent(status.memory?.percent)} in use`);
  for (const d of status.disks ?? []) add('disks', d, d.name, space(d));
  for (const t of status.temperatures ?? []) add('temperatures', t, t.name, celsius(t.celsius));
  for (const s of status.services ?? []) add('services', s, s.name, s.detail || serviceWord(s));
  add('vpn', status.vpn, 'VPN', status.vpn?.enabled === false ? 'Switched off' : 'Not as it should be');
  for (const b of status.backups ?? []) add('backups', b, b.name, lastBackup(b, (time) => `Last good backup: ${moment(time, status.time)}`));
  add('overview', status.updates, 'Updates', `Next: ${status.updates?.next_run ?? UNKNOWN}`);
  return found.sort((a, b) => (b.level === 'critical') - (a.level === 'critical'));
}

/** The one sentence at the top. The server's level decides, the count only says how many. */
export function sentence(status) {
  const level = levelOf(status?.level);
  if (level === 'unknown') return 'It is not known how the server is doing';
  if (level === 'ok') return 'Everything is fine';
  const n = attention(status).length;
  return n === 0 ? 'Something needs attention' : n === 1 ? '1 thing needs attention' : `${n} things need attention`;
}

/* How old the numbers are. `at`: when they were asked for; `moved`: when an answer first had this `time`. Both by the clock of
   this computer, so the clock of the server is never compared with it. */
export const OLD_AFTER = 30;
const STILL_AFTER = 180;
export const movedAt = (before, status, asked) => (before?.status && before.status.time === status.time ? before.moved ?? before.at : asked);

/**
 * What can be said about a server now, for the window and the tray. `live`: it answered since the program started or the server was chosen.
 * `text` is the sentence, `old` says that the numbers are not those of now, `kind` why.
 */
export function standing({ status, at, moved, problem, live }, now, oldAfter = OLD_AFTER) {
  const old = (kind, text) => ({ kind, text, old: true });
  if (problem?.kind === 'certificate') return old('certificate', 'This is not the server you paired with');
  if (problem?.kind === 'unauthorized') return old('unauthorized', 'Pair again');
  const away = ['unreachable', 'slow'].includes(problem?.kind), forbidden = problem?.kind === 'forbidden';
  if (problem && !status) return old('problem', forbidden ? 'Not from here' : away ? 'Not reached yet' : 'That did not work');
  if (problem) return old('problem', `${away || forbidden ? 'Not reached' : 'No new numbers'} since ${moment(at, now)}`);
  if (!status) return old('loading', 'Loading…');
  if (at - (moved ?? at) > STILL_AFTER) return old('still', `The server has not measured since ${moment(known(status.time) ? status.time : moved, now)}`);
  if (!live || Math.abs(now - at) > oldAfter) return old('old', `Numbers from ${moment(at, now)}`);
  return { kind: 'live', text: sentence(status), old: false };
}

/** Open alerts first, then newest first. */
export const sortAlerts = (alerts) => [...alerts].sort((a, b) => (a.ended != null) - (b.ended != null) || b.id - a.id);

export function pageTitle(status) {
  const unseen = status?.alerts?.unseen;
  return `${unseen > 0 ? `(${unseen}) ` : ''}${status?.server_name ? `${status.server_name} · ` : ''}Novrin Home`;
}

/** Lowest, highest and average of what was measured; null when nothing was. */
export function spread(points, key) {
  const values = points.map((p) => p[key]).filter(known);
  if (!values.length) return null;
  return { low: Math.min(...values), high: Math.max(...values), average: values.reduce((a, b) => a + b, 0) / values.length };
}

/** Runs of points that belong together. A null, or a hole in the times, ends a run. */
export function runs(points, key, step) {
  const all = [];
  let run = null, last = null;
  for (const p of points) {
    if (!known(p[key])) { run = null; continue; }
    if (!run || (step && p.time - last > step * 1.9)) all.push(run = []);
    run.push(p);
    last = p.time;
  }
  return all;
}

const PROBLEMS = {
  unreachable: 'Nothing answers at this address. Is the server on, and are you at home or on the VPN?',
  slow: 'The server did not answer in time.',
  strange: 'Something answers at this address, but it is not Novrin Home.',
  certificate: 'This is not the server you paired with.',
  unauthorized: 'The server does not know this device any more.',
  forbidden: 'The server only answers at home or over your VPN.',
  wrong_code: 'That code is not right. Look at it once more.',
  code_expired: 'This code is too old or was already used. Ask the server for a new one.',
  too_many_tries: 'Too many tries. Ask the server for a new code in a few minutes.',
  proof: 'The server could not prove that it knows the code. Nothing was saved. Check the address, and ask the server for a new code.',
  link: 'This is not a pairing link of Novrin Home.',
  address: 'This is not an address. It looks like 10.66.0.1 or my-server.',
  code: 'A code has 10 letters and digits, like ABCDE-FGHJK.',
  name: 'Give this device a name of up to 60 characters.',
  server: 'The server answered with an error.',
};
export const problem = (kind, message) => ({ kind, message: message || PROBLEMS[kind] || PROBLEMS.server });

/** What an error answer of the server means. */
export function problemOf(httpStatus, body) {
  const error = body?.error;
  if (httpStatus === 401) return problem('unauthorized');
  if (error?.code === 'not_home_network') return problem('forbidden');
  if (['wrong_code', 'code_expired', 'too_many_tries'].includes(error?.code)) return problem(error.code);
  if (httpStatus === 429) return problem('too_many_tries');
  if (!error) return problem('strange');
  return problem('server', typeof error.message === 'string' ? error.message.slice(0, 300) : '');
}
