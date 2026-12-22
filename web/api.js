// The one way to the data. The page does not know whether it runs in a browser (cookie, same origin)
// or inside the desktop app (which holds the tokens and does the network calls itself).
import { problem, problemOf } from './format.js';

/** An error the page can explain. `kind` says which state to show. */
export class Problem extends Error {
  constructor({ kind, message }) { super(message); this.kind = kind; }
}

const TIMEOUT = 10_000;

export function browserApi() {
  async function call(path, body) {
    let response, answer;
    try {
      response = await fetch(`/api/v1/${path}`, {
        method: body ? 'POST' : 'GET',
        headers: body ? { 'Content-Type': 'application/json' } : {},
        body: body && JSON.stringify(body),
        credentials: 'same-origin', cache: 'no-store', redirect: 'error',
        signal: AbortSignal.timeout(TIMEOUT),
      });
    } catch (error) {
      throw new Problem(problem(error.name === 'TimeoutError' ? 'slow' : 'unreachable'));
    }
    try { answer = await response.json(); } catch (error) {
      throw new Problem(problem(error.name === 'TimeoutError' ? 'slow' : 'strange'));
    }
    if (!response.ok) throw new Problem(problemOf(response.status, answer));
    return answer;
  }
  return {
    desktop: false,
    servers: async () => [{ id: 'here', name: '', address: location.host, last: null }],
    status: () => call('status'),
    history: (_id, hours) => call(`history?hours=${hours}`),
    alerts: () => call('alerts'),
    seen: (_id, upTo) => call('alerts/seen', { up_to: upTo }),
    devices: () => call('devices'),
    removeDevice: (_id, device) => call('devices/remove', { id: device }),
    signOut: () => call('logout', {}),
    signIn: ({ name, code }) => call('login', { name, code }),
  };
}

export function desktopApi(bridge) {
  const open = async (promise) => {
    const answer = await promise;
    if (answer.problem) throw new Problem(answer.problem);
    return answer.data;
  };
  const get = (id, what, value) => open(bridge.get(id, what, value));
  return {
    desktop: true,
    servers: () => open(bridge.servers()),
    status: (id) => get(id, 'status'),
    history: (id, hours) => get(id, 'history', hours),
    alerts: (id) => get(id, 'alerts'),
    seen: (id, upTo) => get(id, 'seen', upTo),
    devices: (id) => get(id, 'devices'),
    removeDevice: (id, device) => get(id, 'removeDevice', device),
    signOut: (id) => open(bridge.forget(id)),
    pair: (how) => open(bridge.pair(how)),
    settings: () => open(bridge.settings()),
    setStart: (on) => open(bridge.setStart(on)),
    quit: () => bridge.quit(),
    onEvent: (listener) => bridge.onEvent(listener),
  };
}

export const api = globalThis.novrinHome ? desktopApi(globalThis.novrinHome) : browserApi();
