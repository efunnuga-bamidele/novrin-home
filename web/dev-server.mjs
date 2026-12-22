// Only for looking at the page and for tests; not part of what is shipped.
// Serves web/ and plays the server with the files in fixtures/.
//   node web/dev-server.mjs [port]     then open http://127.0.0.1:8690/?state=many
import { createHash, createHmac, randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import { fileURLToPath } from 'node:url';

const WEB = new URL('./', import.meta.url), FIXTURES = new URL('../fixtures/', import.meta.url);
const fixture = (name) => JSON.parse(readFileSync(new URL(`${name}.json`, FIXTURES), 'utf8'));
const TYPES = { html: 'text/html; charset=utf-8', css: 'text/css; charset=utf-8', js: 'text/javascript; charset=utf-8', svg: 'image/svg+xml' };
const FILES = /^\/(index\.html|[a-z]+\.(?:js|css|svg))$/;

/** Every value the server may not know, as null; names and ids stay. */
const forget = (value, key) => (Array.isArray(value) ? value.map((one) => forget(one)) : value && typeof value === 'object'
  ? Object.fromEntries(Object.entries(value).map(([k, v]) => [k, forget(v, k)]))
  : key === 'level' ? 'unknown' : ['id', 'name', 'time', 'api', 'server_name', 'kind', 'available'].includes(key) ? value : null);

/** What can be looked at. Each changes a fresh copy of the fixture, or answers in its own way. */
export const STATES = {
  fixture: {},
  fine: { status: (s) => { s.level = 'ok'; s.disks[1] = { ...s.disks[1], used: 2.1e12, free: 1.9e12, percent: 52.5, level: 'ok' }; s.alerts = { open: 0, unseen: 0, latest_id: 18 }; } },
  many: { status: (s) => {
    s.level = 'critical';
    s.services[1] = { ...s.services[1], running: false, detail: 'Did not answer twice', level: 'critical' };
    s.temperatures[0] = { ...s.temperatures[0], celsius: 97.5, level: 'critical' };
    s.backups.push({ id: 'photos', name: 'Photos and everything else that is very important to the family', targets: ['usb', 'garage'], last_ok: null, max_age: 86400, level: 'warning', detail: null });
    s.backups.push({ id: 'phone', name: 'Phones', targets: ['usb'], last_ok: null, max_age: 86400, level: 'unknown', detail: 'The backup disk is not connected' });
    s.cpu = { ...s.cpu, percent: 100 };
    s.server_name = 'the-server-with-a-rather-long-name';
    s.alerts = { open: 4, unseen: 3, latest_id: 21 };
  } },
  unknown: { status: (s) => Object.assign(s, forget(s)), history: (h) => h.points.forEach((p) => Object.keys(p).forEach((k) => { if (k !== 'time') p[k] = null; })) },
  empty: { status: (s) => { s.level = 'ok'; s.disks = []; s.temperatures = []; s.backups = []; s.services = []; s.vpn.devices = []; s.alerts = { open: 0, unseen: 0, latest_id: null }; }, history: (h) => { h.points = []; }, alerts: (a) => { a.alerts = []; } },
  'no-vpn': { status: (s) => { s.vpn = { available: false, enabled: null, level: 'unknown', devices: [] }; } },
  'signed-out': { error: [401, 'unauthorized', 'Pair again.'] },
  'not-home': { error: [403, 'not_home_network', 'Only from the home network.'] },
  broken: { error: [500, 'internal', 'The numbers could not be read.'] },
  offline: { cut: true },
  loading: { wait: true },
  'more-broken': { moreError: [500, 'internal', 'The database is locked.'] },
};

/**
 * tls: { key, cert } for HTTPS. open: true lets everybody in without a token.
 * The result has `server`, `state` (one of STATES), `requests` (all that came in) and `code` for pairing.
 */
export function fakeServer({ tls = null, open = true, state = 'fixture', code = fixture('pairing').code } = {}) {
  const fake = { state, code, requests: [], tokens: new Map(), seen: 0, extraAlerts: [] };
  const fingerprint = tls && createHash('sha256').update(Buffer.from(String(tls.cert).replace(/-----.*?-----|\s/g, ''), 'base64')).digest('hex');
  const hmac = (text) => createHmac('sha256', fake.code).update(text).digest('hex');
  const devices = [
    { id: 'd1', name: 'Phone', added: 1765400000, last_seen: 1766411000, this_one: false },
    { id: 'd2', name: 'Firefox on the living room computer', added: 1764000000, last_seen: null, this_one: false },
  ];

  function answer(request, response, body) {
    const url = new URL(request.url, 'http://x'), now = STATES[fake.state];
    const send = (status, data, headers = {}) => { response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...headers }); response.end(JSON.stringify(data)); };
    const fail = ([status, code, message]) => send(status, { error: { code, message } });
    const what = url.pathname.replace('/api/v1/', '');
    if (now.cut) return request.socket.destroy();
    if (now.wait) return;
    if (what === 'hello') return send(200, { app: 'novrin-home', api: 1 });
    if (what === 'login') {
      if (body.code !== fake.code) return fail([403, 'wrong_code', 'Wrong code.']);
      if (fake.state === 'signed-out') fake.state = 'fixture';
      return send(200, { device_id: 'me', server_name: 'novrin-server' });
    }
    if (what === 'pair') {
      if (body.proof !== hmac(`novrin-home-pair-v1|${fingerprint}|${body.name}`)) return fail([403, 'wrong_code', 'Wrong code.']);
      const token = randomBytes(32).toString('base64url');
      fake.tokens.set(token, body.name);
      return send(200, { token, device_id: 'me', server_name: fixture('status').server_name, proof: hmac(`novrin-home-server-v1|${fingerprint}|${token}`) });
    }
    const token = request.headers.authorization?.replace('Bearer ', '');
    if (now.error) return fail(now.error);
    if (!open && !fake.tokens.has(token)) return fail([401, 'unauthorized', 'Pair again.']);
    if (what !== 'status' && now.moreError) return fail(now.moreError);
    const changed = (name) => { const data = fixture(name); now[name]?.(data); return data; };
    if (what === 'status') {
      const s = changed('status');
      if (fake.extraAlerts.length) s.alerts = { open: 2, unseen: 2, latest_id: fake.extraAlerts.at(-1).id };
      if (fake.seen >= (s.alerts.latest_id ?? 0)) s.alerts.unseen = 0;
      return send(200, s);
    }
    if (what === 'history') return send(200, changed('history'));
    if (what === 'alerts') { const a = changed('alerts'); a.alerts.unshift(...[...fake.extraAlerts].reverse()); a.alerts.forEach((one) => { one.seen ||= one.id <= fake.seen; }); return send(200, a); }
    if (what === 'alerts/seen') { fake.seen = body.up_to; return send(200, {}); }
    if (what === 'devices') return send(200, { devices: [{ id: 'me', name: fake.tokens.get(token) ?? 'This browser', added: 1766400000, last_seen: 1766412000, this_one: true }, ...devices] });
    if (what === 'devices/remove') { devices.splice(devices.findIndex((d) => d.id === body.id), 1); return send(200, {}); }
    if (what === 'logout') { fake.tokens.delete(token); if (open) fake.state = 'signed-out'; return send(200, {}); }
    return fail([404, 'not_found', 'There is nothing here.']);
  }

  function handle(request, response) {
    const url = new URL(request.url, 'http://x');
    response.setHeader('Content-Security-Policy', "default-src 'self'");
    response.setHeader('X-Content-Type-Options', 'nosniff');
    if (url.pathname.startsWith('/api/')) {
      let text = '';
      request.on('data', (more) => { text += more; });
      request.on('end', () => {
        fake.requests.push({ method: request.method, url: request.url, headers: request.headers, body: text });
        answer(request, response, text ? JSON.parse(text) : {});
      });
      return;
    }
    if (Object.hasOwn(STATES, url.searchParams.get('state') ?? '')) fake.state = url.searchParams.get('state');
    const path = url.pathname === '/' ? '/index.html' : url.pathname;
    if (!FILES.test(path)) { response.writeHead(404); return response.end(); }
    try {
      const file = readFileSync(new URL(`.${path}`, WEB));
      response.writeHead(200, { 'Content-Type': TYPES[path.split('.').pop()], 'Cache-Control': 'no-store' });
      response.end(file);
    } catch { response.writeHead(404); response.end(); }
  }
  fake.fingerprint = fingerprint;
  fake.server = tls ? https.createServer(tls, handle) : http.createServer(handle);
  return fake;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.argv[2]) || 8690, { server, code } = fakeServer();
  server.listen(port, '127.0.0.1', () => {
    console.log(`Code for signing in: ${code}\n${Object.keys(STATES).map((one) => `http://127.0.0.1:${port}/?state=${one}`).join('\n')}`);
  });
}
