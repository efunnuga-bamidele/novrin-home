// The page: asks for the numbers, decides which state to show, draws the sections.
import { api } from './api.js';
import { fill, h, morph } from './dom.js';
import { emblem, sign, sprite } from './emblems.js';
import * as f from './format.js';
import { graph, pointAt } from './graph.js';

const EVERY = 10_000;
const SECTIONS = {
  overview: ['Overview', 'home'], graphs: ['Graphs', 'graphs'], disks: ['Disks', 'disks'], temperatures: ['Temperatures', 'temperatures'],
  services: ['Services', 'services'], vpn: ['VPN devices', 'vpn'], backups: ['Backups', 'backups'], alerts: ['Alerts', 'alerts'], apps: ['Paired apps', 'apps'],
};
const $ = (id) => document.getElementById(id);
const remember = {
  get: (key) => { try { return localStorage.getItem(key); } catch { return null; } },
  set: (key, value) => { try { if (value == null) localStorage.removeItem(key); else localStorage.setItem(key, value); } catch { /* the page works without it */ } },
};

const state = {
  section: 'overview', menu: false, servers: null, id: null, settings: null,
  /** Of the chosen server. `at`: when the last good answer came, in seconds. */
  status: null, at: null, problem: null, more: {},
  /** The form for pairing or signing in: null, or what was wrong with it last time. */
  adding: false, form: { how: 'address', busy: false, problem: null, address: '' },
  reading: {}, trying: false,
};
const server = () => state.servers?.find(({ id }) => id === state.id) ?? null;
const now = () => Math.floor(Date.now() / 1000);

/* ---------------- asking ---------------- */

function choose(id) {
  const found = state.servers.find((one) => one.id === id) ?? state.servers[0] ?? null;
  Object.assign(state, { id: found?.id ?? null, status: found?.last?.status ?? null, at: found?.last?.at ?? null, problem: null, more: {}, reading: {} });
  if (api.desktop) remember.set('server', state.id);
}

async function loadServers(choice) {
  state.servers = await api.servers();
  if (api.desktop) state.settings = await api.settings();
  if (choice || !server()) choose(choice ?? remember.get('server'));
}

/** Lists that only one section needs. Each keeps its last good answer and its own problem. */
const MORE = {
  graphs: { name: 'history', ask: (id) => api.history(id, 24), fresh: 60 },
  temperatures: { name: 'history', ask: (id) => api.history(id, 24), fresh: 60 },
  alerts: { name: 'alerts', ask: (id) => api.alerts(id), fresh: 0 },
  apps: { name: 'devices', ask: (id) => api.devices(id), fresh: 0 },
};

let round = 0, asking = 0;
async function refresh({ again = false } = {}) {
  asking++;
  try { await askServer(again); } finally { asking--; }
}
async function askServer(again) {
  const id = state.id, mine = ++round;
  const current = () => mine === round && id === state.id;
  if (!id) return draw();
  if (again) { state.trying = true; draw(); }
  try {
    const status = await api.status(id);
    if (!current()) return;
    Object.assign(state, { status, at: now(), problem: null, trying: false });
    if (!api.desktop) remember.set('signed-in', '1');
    draw();
    const more = MORE[state.section], had = more && state.more[more.name];
    if (!more || (had?.data && now() - had.at < more.fresh)) return;
    try {
      const data = await more.ask(id);
      if (current()) state.more[more.name] = { data, at: now() };
    } catch (problem) {
      if (!current()) return;
      if (['unauthorized', 'certificate'].includes(problem.kind)) throw problem;
      state.more[more.name] = { ...had, problem };
    }
  } catch (problem) {
    if (!current()) return;
    Object.assign(state, { problem: { kind: problem.kind ?? 'server', message: problem.message }, trying: false });
  }
  draw();
}

let timer;
function poll() {
  clearInterval(timer);
  if (document.hidden) return;
  refresh();
  // A slow answer is waited for: asking again would throw it away.
  timer = setInterval(() => { if (!asking) refresh(); }, EVERY);
}

/* ---------------- pieces ---------------- */

const badge = (level, word) => h('span', { class: `badge ${f.levelOf(level)}` }, sign(f.levelOf(level)), h('span', null, word ?? f.levelWord(level)));
const meter = (percent, level) => (typeof percent === 'number' ? h('progress', { class: f.levelOf(level), max: 100, value: Math.min(100, Math.max(0, percent)), 'aria-hidden': 'true' }) : h('div', { class: 'no-meter', 'aria-hidden': 'true' }));
const value = (text, more) => h('p', { class: text === f.UNKNOWN ? 'value unknown' : 'value' }, text, more && h('small', null, ' ', more));
const card = (title, look, ...inside) => h('section', { class: 'card' }, look && emblem(look, 'corner'), h('h2', null, title), ...inside);
const fact = (name, text) => h('div', null, h('dt', null, name), h('dd', null, text));
const chip = (label, does, more) => h('button', { class: 'chip', type: 'button', 'data-do': does, ...more }, label);
const go = (label, more) => h('div', { class: 'go' }, h('button', { type: 'submit', ...more }, label));
const page = (title, note, ...inside) => [h('div', { class: 'head' }, h('h1', { tabindex: -1 }, title), note && h('p', null, note)), ...inside];
const empty = (text) => h('p', { class: 'card empty' }, text);
const list = (items, one, none) => (items?.length ? h('ul', { class: 'cards' }, items.map((item) => h('li', { class: 'card' }, one(item)))) : empty(items ? none : f.UNKNOWN));
/** Name on the left, how it is on the right. */
const title = (name, level, word) => h('div', { class: 'row' }, h('h2', { class: 'name' }, name), badge(level, word));

/** A big sentence with an emblem: for every state in which there are no numbers. */
const notice = (look, head, texts, ...actions) => h('div', { class: 'notice' }, emblem(look, 'large'),
  h('div', null, h('h1', { tabindex: -1 }, head), texts.map((text) => h('p', null, text)), actions.length > 0 && h('div', { class: 'row' }, actions)));

/* ---------------- sections ---------------- */

const at = (time) => f.moment(time, state.status.time);

function overview(s) {
  const hot = f.mainTemperature(s.temperatures), needs = f.attention(s), net = s.network ?? {};
  const devices = s.vpn?.devices ?? [], here = devices.filter((d) => d.online === true).length, guess = devices.some((d) => d.online == null);
  const link = (section, label) => h('a', { class: 'more', href: `#${section}` }, label);
  const small = (items, one, none) => (items?.length ? h('ul', { class: 'lines' }, items.slice(0, 4).map((item) => h('li', null, one(item)))) : h('p', { class: 'small' }, items ? none : f.UNKNOWN));
  return [
    h('div', { class: 'hello' }, emblem('home', 'large'),
      h('div', null, h('h1', { tabindex: -1 }, s.server_name ?? f.UNKNOWN),
        h('p', { class: `sentence ${f.levelOf(s.level)}` }, sign(f.levelOf(s.level)), h('span', null, f.sentence(s))),
        h('p', { class: 'small' }, [s.os, s.version && `Novrin Home ${s.version}`].filter(Boolean).join(' · ')))),
    needs.length > 0 && h('section', { class: 'card needs' }, h('h2', null, 'Look at this'),
      h('ul', { class: 'lines' }, needs.map((n) => h('li', null, h('a', { href: `#${n.section}` }, badge(n.level), h('strong', null, n.title), h('span', null, n.text)))))),
    h('div', { class: 'grid' },
      card('Running for', null, value(f.duration(s.uptime_seconds)), s.booted != null && h('p', { class: 'small' }, `Since ${at(s.booted)}`)),
      card('Processor', null, value(f.percent(s.cpu?.percent)), meter(s.cpu?.percent, s.cpu?.level),
        h('p', { class: 'small' }, [s.cpu?.model, s.cpu?.cores && `${s.cpu.cores} cores`].filter(Boolean).join(', ') || f.UNKNOWN)),
      card('Memory', null, value(f.percent(s.memory?.percent)), meter(s.memory?.percent, s.memory?.level),
        h('p', { class: 'small' }, f.share(s.memory?.used, s.memory?.total))),
      card('Temperature', null, s.temperatures?.length !== 0 && value(f.celsius(hot?.celsius)), h('p', { class: 'small' }, hot ? `${hot.name}, the ${s.temperatures.length > 1 ? 'warmest' : 'only'} sensor` : s.temperatures?.length === 0 ? 'No sensor was found.' : null)),
      card('Network', null, h('dl', { class: 'pair' }, fact('Received', f.rate(net.received_per_second)), fact('Sent', f.rate(net.sent_per_second))),
        h('p', { class: 'small' }, net.interface ?? f.UNKNOWN))),
    h('div', { class: 'grid wide' },
      card('Disks', 'disks', small(s.disks, (d) => [h('div', { class: 'row' }, h('span', null, d.name), badge(d.level)), meter(d.percent, d.level), h('span', { class: 'small' }, f.space(d))], 'No disks found.'), link('disks', 'All disks')),
      card('Backups', 'backups', small(s.backups, (b) => [h('div', { class: 'row' }, h('span', null, b.name), badge(b.level)), h('span', { class: 'small' }, `Last good one: ${at(b.last_ok)}`)], 'No backups are set up.'), link('backups', 'All backups')),
      card('VPN devices', 'vpn', s.vpn?.available === true
        ? [devices.length > 0 && (guess ? value(f.UNKNOWN) : h('p', { class: 'value' }, `${here} of ${devices.length}`, h('small', null, ' connected'))), s.vpn.enabled !== true && badge(s.vpn.level, s.vpn.enabled === false ? 'The VPN is off' : f.UNKNOWN),
          h('p', { class: 'small' }, devices.filter((d) => d.online === true).map((d) => d.name).join(', ') || (!devices.length ? 'No device has been added yet.' : guess ? null : 'No device is connected.'))]
        : h('p', { class: 'small' }, s.vpn?.available === false ? 'There is no VPN on this server.' : f.UNKNOWN), link('vpn', 'All VPN devices'))),
    s.updates && h('p', { class: 'small foot' }, `Next automatic update: ${s.updates.next_run ?? f.UNKNOWN}`),
  ];
}

const disks = (s) => page('Disks', null, list(s.disks, (d) => [
  title(d.name, d.level), value(f.percent(d.percent), typeof d.percent === 'number' && 'used'), meter(d.percent, d.level),
  h('dl', { class: 'facts' }, fact('Free', f.bytes(d.free)), fact('Used', f.bytes(d.used)), fact('Size', f.bytes(d.total)), fact('Place', d.path ?? f.UNKNOWN), fact('Format', d.filesystem ?? f.UNKNOWN)),
], 'No disks were found on this server.'));

const temperatures = (s) => page('Temperatures', null, list(s.temperatures, (t) => [
  title(t.name, t.level), value(f.celsius(t.celsius)),
  h('dl', { class: 'facts' }, fact('Its own warning mark', f.celsius(t.high)), fact('Its own danger mark', f.celsius(t.critical))),
], 'No temperature sensor was found on this server.'), s.temperatures?.length !== 0 && graphs(['temperature']));

const services = (s) => page('Services', null, list(s.services, (one) => [
  title(one.name, one.level, one.level === 'ok' ? f.serviceWord(one) : undefined),
  h('p', { class: 'small' }, [{ app: 'App', website: 'Website', container: 'App', system: 'Part of the system' }[one.kind], f.levelOf(one.level) !== 'ok' && f.serviceWord(one), one.detail !== f.UNKNOWN && one.detail]
    .filter((text, i, all) => text && all.indexOf(text) === i && text !== (f.levelOf(one.level) === 'unknown' && f.UNKNOWN)).join(' · ')),
], 'No apps or websites are being watched.'));

function vpn(s) {
  const v = s.vpn;
  if (v?.available !== true) return page('VPN devices', null, empty(v?.available === false ? 'There is no VPN on this server.' : f.UNKNOWN));
  return page('VPN devices', null,
    h('p', { class: 'card row' }, h('span', null, v.enabled === true ? 'The VPN is on.' : v.enabled === false ? 'The VPN is switched off.' : 'It is not known whether the VPN is on.'), badge(v.level)),
    list(v.devices, (d) => [
      h('div', { class: 'row' }, h('h2', { class: 'name' }, d.name), d.online === true ? badge('ok', 'Connected') : h('span', { class: 'badge quiet' }, d.online === false ? 'Not connected' : f.UNKNOWN)),
      h('p', { class: 'small' }, d.last_seen == null ? `Last seen: ${f.UNKNOWN}` : `Last seen ${f.ago(d.last_seen, s.time)} (${at(d.last_seen)})`),
    ], 'No device has been added to the VPN yet.'));
}

const backups = (s) => page('Backups', null, list(s.backups, (b) => [
  title(b.name, b.level),
  h('p', { class: b.last_ok == null ? 'value unknown' : 'value' }, b.last_ok == null ? f.UNKNOWN : f.ago(b.last_ok, s.time)),
  h('dl', { class: 'facts' }, fact('Last good backup', at(b.last_ok)), fact('Goes to', b.targets?.join(', ') || f.UNKNOWN), fact('Expected at least every', f.duration(b.max_age))),
], 'No backups are set up on this server.'));

/** What a list from its own request looks like before it came, and when it did not come. */
function more(name, show) {
  const { data, problem } = state.more[name] ?? {};
  if (!data && !problem) return h('p', { class: 'card empty', 'aria-busy': 'true' }, state.problem ? 'Not loaded, because the server is not reached.' : 'Loading…');
  return [problem && h('p', { class: 'card banner', role: 'alert' }, sign('warning'), h('span', null, `This part could not be loaded. ${problem.message}`)), data && show(data)];
}

function alerts() {
  return page('Alerts', null, more('alerts', ({ alerts: all }) => {
    const sorted = f.sortAlerts(all), fresh = all.some((a) => a.seen === false);
    const group = (head, items) => items.length > 0 && h('section', { class: 'group' }, h('h2', null, head), h('ul', { class: 'cards one' }, items.map((a) => h('li', { class: 'card alert', 'data-key': a.id },
      h('div', { class: 'row' }, h('h3', { class: 'name' }, a.title), h('span', { class: 'row tight' }, a.seen === false && h('span', { class: 'badge new' }, 'New'), badge(a.level))),
      a.message && h('p', null, a.message),
      h('p', { class: 'small' }, a.ended == null ? `Since ${at(a.started)}` : `${at(a.started)} to ${at(a.ended)}, good again`)))));
    return [
      fresh && h('div', { class: 'row end' }, chip('Mark all as seen', 'seen', { 'data-up-to': Math.max(...all.map((a) => a.id)) })),
      group('Open', sorted.filter((a) => a.ended == null)), group('Earlier', sorted.filter((a) => a.ended != null)),
      !all.length && empty('No alerts yet. When something needs attention, it is listed here.'),
    ];
  }));
}

const GRAPHS = {
  cpu: { title: 'Processor', series: [{ key: 'cpu', label: 'Processor' }], show: f.percent, range: () => [0, 100] },
  memory: { title: 'Memory', series: [{ key: 'memory', label: 'Memory' }], show: f.percent, range: () => [0, 100] },
  temperature: { title: 'Temperature', series: [{ key: 'temperature', label: 'Temperature' }], show: f.celsius,
    range: (points) => { const t = f.spread(points, 'temperature'); return t ? [Math.min(20, Math.floor(t.low / 10) * 10), Math.max(80, Math.ceil(t.high / 10) * 10)] : [20, 80]; } },
  network: { title: 'Network', series: [{ key: 'received_per_second', label: 'Received' }, { key: 'sent_per_second', label: 'Sent' }], show: f.rate, range: () => null },
};
const widths = {};
const em = () => 0.8125 * parseFloat(getComputedStyle(document.documentElement).fontSize);
function oneGraph(id) {
  const { points, step_seconds: step } = state.more.history.data, g = GRAPHS[id];
  return graph({ ...g, id, points, step, range: g.range(points), width: widths[id] ?? 600, em: em(), at: state.reading[id] });
}
const graphs = (which) => h('div', { class: which.length > 1 ? 'graphs' : 'graphs one' }, more('history', () => which.map(oneGraph)));

const DRAW = { overview, graphs: () => page('Graphs', 'The last 24 hours', graphs(Object.keys(GRAPHS))), disks, temperatures, services, vpn, backups, alerts };

/* ---------------- pairing, signing in, paired apps ---------------- */

const field = (name, label, more, note) => h('p', { class: 'field', 'data-key': name }, h('label', { for: `f-${name}` }, label),
  h('input', { id: `f-${name}`, name, autocomplete: 'off', required: true, 'aria-describedby': note && `n-${name}`, 'aria-invalid': more.wrong && 'true', ...more, wrong: null }), note && h('span', { class: 'small', id: `n-${name}` }, note));
const codeField = () => field('code', 'Code', { autocapitalize: 'characters', spellcheck: 'false', placeholder: 'ABCDE-FGHJK', class: 'code', wrong: ['code', 'wrong_code', 'code_expired'].includes(state.form.problem?.kind) },
  'Type “novrin-home-server pair” on the server. It shows a code that works once, for 10 minutes.');

function ownName() {
  const ua = navigator.userAgent;
  const browser = /Firefox/.test(ua) ? 'Firefox' : /Edg/.test(ua) ? 'Edge' : /Chrome/.test(ua) ? 'Chrome' : /Safari/.test(ua) ? 'Safari' : 'Browser';
  const on = /Android/.test(ua) ? 'Android' : /iPhone/.test(ua) ? 'iPhone' : /iPad/.test(ua) ? 'iPad' : /Windows/.test(ua) ? 'Windows' : /Mac/.test(ua) ? 'Mac' : /Linux/.test(ua) ? 'Linux' : null;
  return on ? `${browser} on ${on}` : browser;
}

const form = (head, text, name, fields, button) => h('form', { class: 'entry', 'data-key': 'entry', 'data-do': 'enter', novalidate: true },
  emblem('home', 'large'), h('h1', { tabindex: -1 }, head), h('p', null, text),
  h('div', { class: 'card' }, fields, field('name', 'Name of this device', { value: name, maxlength: 60, wrong: state.form.problem?.kind === 'name' }, 'Shown in the list of paired apps.'),
    state.form.problem && h('p', { class: 'banner', role: 'alert' }, sign('critical'), h('span', null, state.form.problem.message))),
  go(state.form.busy ? 'Wait…' : button, { disabled: state.form.busy }));

const signIn = () => form('Novrin Home', remember.get('signed-in') ? 'This browser was signed out. Sign in again with a new code.' : 'See how your home server is doing. Sign in once with a code from the server.', ownName(), [codeField()], 'Sign in');

function pairing() {
  const link = state.form.how === 'link', way = (how, label) => h('label', null, h('input', { type: 'radio', name: 'how', value: how, checked: state.form.how === how, 'data-change': 'how' }), h('span', null, label));
  return [
    state.servers.length > 0 && h('div', { class: 'row' }, chip('Back', 'back')),
    form(state.servers.length ? 'Pair with a server' : 'Novrin Home', 'See how your home server is doing. Pair this computer once, at home or over the VPN.', state.settings?.name ?? '', [
      h('fieldset', { class: 'ways' }, h('legend', { class: 'only-heard' }, 'How to pair'), way('address', 'Address and code'), way('link', 'Link')),
      link ? field('link', 'Link', { placeholder: 'novrinhome://pair?…', spellcheck: 'false', wrong: state.form.problem?.kind === 'link' }, 'Type “novrin-home-server pair” on the server and copy the link it shows.')
        : [field('address', 'Address of the server', { value: state.form.address, placeholder: '10.66.0.1', spellcheck: 'false', inputmode: 'url', wrong: ['address', 'unreachable'].includes(state.form.problem?.kind) }), codeField()],
    ], 'Pair'),
  ];
}

function apps() {
  const mine = server(), set = state.settings;
  return page('Paired apps', mine && 'Apps and browsers that may see this server',
    mine && more('devices', ({ devices }) => h('ul', { class: 'cards one' }, devices.map((d) => h('li', { class: 'card row', 'data-key': d.id },
      h('div', null, h('h2', { class: 'name' }, d.name), h('p', { class: 'small' }, `Added ${f.moment(d.added, now())} · Last seen ${f.moment(d.last_seen, now())}`)),
      d.this_one ? h('span', { class: 'badge quiet' }, 'This one') : chip('Remove', 'remove-device', { 'data-id': d.id, 'data-name': d.name, 'aria-label': `Remove ${d.name}` }))))),
    !api.desktop && h('div', { class: 'row end' }, chip('Sign out this browser', 'sign-out')),
    api.desktop && h('section', { class: 'group' }, h('h2', null, 'Servers on this computer'),
      h('ul', { class: 'cards one' }, state.servers.map((one) => h('li', { class: 'card row', 'data-key': one.id },
        h('div', null, h('h3', { class: 'name' }, one.name), h('p', { class: 'small' }, one.address), !one.kept && h('p', { class: 'small' }, 'Only until you quit: this computer has no safe place for its key.')),
        chip('Forget', 'forget', { 'data-id': one.id, 'data-name': one.name, 'aria-label': `Forget ${one.name}` })))),
      h('div', { class: 'row end' }, chip('Add a server', 'add'))),
    api.desktop && set && h('section', { class: 'group' }, h('h2', null, 'This app'),
      h('div', { class: 'card' },
        !set.safe && h('p', { class: 'banner' }, sign('warning'), h('span', null, 'This computer has no safe place for keys, so Novrin Home pairs only until you quit it. Install and unlock GNOME Keyring or KWallet to stay paired.')),
        h('label', { class: 'row' }, h('span', null, 'Start with the computer', h('span', { class: 'small' }, 'Runs next to the clock and tells you about new alerts.')), h('input', { type: 'checkbox', class: 'switch', checked: set.start, disabled: !set.canStart, 'data-change': 'start' })),
        h('div', { class: 'row' }, h('span', null, 'Quit', h('span', { class: 'small' }, 'No more alerts until you open it again.')), chip('Quit Novrin Home', 'quit')))));
}

/* ---------------- which state to show ---------------- */

const retry = () => chip(state.trying ? 'Trying…' : 'Try again', 'retry', { disabled: state.trying });

function content() {
  if (!state.servers) return notice('home', 'Loading…', []);
  if (api.desktop && (state.adding || !state.servers.length)) return pairing();
  const { problem, status, section } = state;
  if (!api.desktop && problem?.kind === 'unauthorized') return signIn();
  if (section === 'apps' && (api.desktop || (status && !problem))) return apps();
  const name = server().name || 'the server';
  if (problem?.kind === 'certificate') return notice('alerts', 'This is not the server you paired with', [
    `Another computer answers at ${server().address}, or ${name} was set up again. Nothing was sent to it.`,
    'If you set the server up again yourself, forget it here and pair again.'], retry(), chip('Forget this server', 'forget', { 'data-id': state.id, 'data-name': name }));
  if (problem?.kind === 'unauthorized') return notice('apps', 'Pair again', [`${name} does not know this computer any more. It may have been removed from the paired apps.`],
    chip('Pair again', 'pair-again'), chip('Forget this server', 'forget', { 'data-id': state.id, 'data-name': name }));
  if (!status && !problem) return notice('home', 'Loading…', [`Asking ${name}.`]);
  if (!status) return notice('home', problem.kind === 'forbidden' ? 'Not from here' : problem.kind === 'unreachable' || problem.kind === 'slow' ? 'Not reached yet' : 'That did not work', [problem.message, ...(api.desktop ? [`Address: ${server().address}`] : [])], retry());
  return [
    problem && h('div', { class: 'card banner', role: 'alert' }, sign('warning'),
      h('div', null, h('strong', null, `${['unreachable', 'slow', 'forbidden'].includes(problem.kind) ? 'Not reached' : 'No new numbers'} since ${f.moment(state.at, now())}`), h('p', { class: 'small' }, `${problem.message} These are the old numbers.`)), retry()),
    h('div', { class: problem ? 'old' : 'live' }, DRAW[section](status)),
  ];
}

const plain = () => !state.servers || (api.desktop ? !state.servers.length : state.problem?.kind === 'unauthorized' || (!state.status && !state.problem));

function side() {
  const unseen = state.status?.alerts?.unseen;
  return [
    h('div', { class: 'top' }, h('a', { class: 'brand', href: '#overview' }, emblem('home'), h('span', null, state.status?.server_name || server()?.name || 'Novrin Home')),
      h('button', { class: 'chip menu', type: 'button', 'data-do': 'menu', 'aria-expanded': String(state.menu), 'aria-controls': 'sections' }, 'Menu', unseen > 0 && h('span', { class: 'count' }, unseen, h('span', { class: 'only-heard' }, ' new alerts')))),
    h('nav', { id: 'sections', 'aria-label': 'Sections', class: state.menu ? 'open' : null },
      state.servers.length > 1 && h('p', { class: 'field' }, h('label', { for: 'server' }, 'Server'), h('select', { id: 'server', 'data-change': 'server' }, state.servers.map((one) => h('option', { value: one.id, selected: one.id === state.id }, one.name)))),
      h('ul', null, Object.entries(SECTIONS).map(([id, [label, look]]) => h('li', { class: id === 'apps' ? 'last' : null }, h('a', { href: `#${id}`, 'aria-current': id === state.section && !state.adding ? 'page' : null }, emblem(look), h('span', null, label),
        id === 'alerts' && unseen > 0 && h('span', { class: 'count' }, unseen, h('span', { class: 'only-heard' }, ' new'))))))),
  ];
}

let said = '';
function draw() {
  document.body.classList.toggle('plain', Boolean(plain()));
  fill($('side'), plain() ? [] : side());
  fill($('main'), h('div', { class: 'page', 'data-key': state.adding ? 'adding' : state.section }, content()));
  if ($('server')) $('server').value = state.id;
  $('main').setAttribute('aria-busy', String(!state.servers || (!state.status && !state.problem)));
  document.title = f.pageTitle(state.problem?.kind === 'unauthorized' ? null : state.status);
  // Said aloud only when the state changes, not every ten seconds.
  const say = state.problem ? '' : state.status ? f.sentence(state.status) : '';
  if (say !== said) $('announce').textContent = said = say;
  measure();
}

/** Graphs are drawn in real pixels, so they are drawn again when their place is wider or narrower than thought. */
function measure() {
  for (const plot of document.querySelectorAll('[data-plot]')) {
    const id = plot.dataset.plot, width = Math.round(plot.clientWidth);
    if (width && widths[id] !== width) { widths[id] = width; redrawGraph(id); }
  }
}
function redrawGraph(id) {
  const old = document.querySelector(`[data-graph="${id}"]`);
  if (old && state.more.history?.data) morph(old, oneGraph(id));
}

/* ---------------- what people do ---------------- */

function ask(head, text, yes) {
  $('ask-title').textContent = head;
  $('ask-text').textContent = text;
  $('ask-yes').textContent = yes;
  const dialog = $('ask');
  dialog.returnValue = '';
  dialog.showModal();
  $('ask-no').focus();
  return new Promise((done) => dialog.addEventListener('close', () => done(dialog.returnValue === 'yes'), { once: true }));
}

/** Runs something that can fail; what went wrong is shown in a dialog of its own. */
async function attempt(work) {
  try { await work(); } catch (error) {
    if (error.kind === 'unauthorized') return refresh();
    $('ask-no').hidden = true;
    await ask('That did not work', error.message, 'Close');
    $('ask-no').hidden = false;
  }
}

function show(section) {
  state.adding = false;
  state.menu = false;
  if (location.hash === `#${section}`) { state.section = section; draw(); } else location.hash = section;
}

const DO = {
  menu() { state.menu = !state.menu; draw(); },
  retry: () => refresh({ again: true }),
  add() { state.adding = true; state.form = { how: 'address', busy: false, problem: null, address: '' }; draw(); toTop(); },
  back() { state.adding = false; draw(); toTop(); },
  'pair-again'() { DO.add(); state.form.address = server().address; draw(); },
  seen: ({ upTo }) => attempt(async () => { await api.seen(state.id, Number(upTo)); await refresh(); }),
  async 'remove-device'({ id, name }) {
    if (await ask(`Remove ${name}?`, 'It can no longer see this server until it is paired again.', 'Remove')) attempt(async () => { await api.removeDevice(state.id, id); await refresh(); });
  },
  async 'sign-out'() {
    if (await ask('Sign out?', 'To see the server in this browser again you need a new code from it.', 'Sign out')) attempt(async () => { await api.signOut(state.id); remember.set('signed-in', null); location.hash = ''; choose(state.id); await refresh(); });
  },
  async forget({ id, name }) {
    if (await ask(`Forget ${name}?`, 'Its key is deleted from this computer. To see the server again you need a new code from it.', 'Forget')) attempt(async () => { await api.signOut(id); await loadServers(state.id === id ? undefined : state.id); if (!server()) choose(); await refresh(); });
  },
  quit: () => api.quit(),
  async enter(_data, element) {
    if (state.form.busy) return;
    const { how, name, ...given } = Object.fromEntries(new FormData(element));
    const code = given.code === undefined ? undefined : f.normaliseCode(given.code);
    const wrong = !name.trim() ? 'name' : code === null ? 'code' : given.link === '' ? 'link' : given.address === '' ? 'address' : null;
    state.form = { ...state.form, how: how ?? state.form.how, busy: !wrong, problem: wrong && f.problem(wrong), address: given.address ?? state.form.address };
    draw();
    if (!wrong) {
      try {
        const id = api.desktop ? (await api.pair({ ...given, code, name: name.trim() })).id : void await api.signIn({ name: name.trim(), code });
        Object.assign(state, { adding: false, problem: null, form: { how: 'address', busy: false, problem: null, address: '' } });
        await loadServers(id);
        await refresh();
        return toTop();
      } catch (error) {
        state.form = { ...state.form, busy: false, problem: { kind: error.kind, message: error.message } };
        draw();
      }
    }
    document.querySelector('.entry [aria-invalid]')?.focus();
  },
};
const CHANGE = {
  how(element) { state.form = { ...state.form, how: element.value, problem: null }; draw(); },
  server(element) { choose(element.value); draw(); refresh(); },
  start: (element) => attempt(async () => { try { state.settings = await api.setStart(element.checked); } finally { element.checked = state.settings.start; } }),
};

/** After a change of page: to the top, and the reader starts at its heading. */
function toTop() {
  scrollTo(0, 0);
  document.querySelector('#main h1')?.focus({ preventScroll: true });
}

function route() {
  const wanted = location.hash.slice(1);
  if (wanted === 'main') return;
  Object.assign(state, { section: Object.hasOwn(SECTIONS, wanted) ? wanted : 'overview', menu: false, adding: false });
  draw();
  toTop();
  refresh();
}

document.addEventListener('click', (event) => {
  const element = event.target.closest('[data-do]');
  if (element && element.tagName !== 'FORM') return DO[element.dataset.do]?.(element.dataset, element);
  // The section that is open already: the address does not change, but the menu should close.
  if (event.target.closest('#side a')) { state.menu = false; state.adding = false; draw(); }
});
document.addEventListener('submit', (event) => {
  if (!event.target.dataset.do) return;
  event.preventDefault();
  DO[event.target.dataset.do](event.target.dataset, event.target);
});
document.addEventListener('change', (event) => CHANGE[event.target.dataset.change]?.(event.target));
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape' && state.menu) { state.menu = false; draw(); document.querySelector('.menu')?.focus(); }
  const id = event.target.dataset?.plot, by = { ArrowLeft: -1, ArrowRight: 1 }[event.key];
  if (!id || (!by && event.key !== 'Escape')) return;
  event.preventDefault();
  const last = state.more.history.data.points.length - 1;
  state.reading[id] = by ? Math.min(last, Math.max(0, (state.reading[id] ?? last + 1) + by)) : null;
  redrawGraph(id);
});
const read = (event) => {
  const plot = event.target.closest?.('[data-plot]');
  if (!plot || !state.more.history?.data) return;
  const box = plot.getBoundingClientRect(), id = plot.dataset.plot;
  const at = event.type === 'pointerout' ? (plot.contains(event.relatedTarget) ? state.reading[id] : null) : pointAt(state.more.history.data.points, event.clientX - box.left, box.width, em());
  if (at !== state.reading[id]) { state.reading[id] = at; redrawGraph(id); }
};
for (const kind of ['pointermove', 'pointerdown', 'pointerout']) document.addEventListener(kind, read);
addEventListener('hashchange', route);
addEventListener('resize', measure);
document.addEventListener('visibilitychange', poll);

document.body.prepend(sprite());
api.onEvent?.(async ({ show: section, server: id, changed }) => {
  if (changed || id) await loadServers(id);
  if (section) show(section);
  refresh();
});
state.section = Object.hasOwn(SECTIONS, location.hash.slice(1)) ? location.hash.slice(1) : 'overview';
draw();
loadServers().then(poll, (error) => { state.servers = []; draw(); attempt(() => { throw error; }); });
