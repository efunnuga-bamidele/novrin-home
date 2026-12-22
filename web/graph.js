// One small line graph. Where nothing was measured the line stops.
import { h, s } from './dom.js';
import { UNKNOWN, clock, moment, runs, spread } from './format.js';

const STEPS = [1, 2, 2.5, 5, 10];
/** A round top for the scale that lies above `value`. */
export function roundUp(value) {
  if (!(value > 0)) return 1;
  const power = 10 ** Math.floor(Math.log10(value));
  return STEPS.find((n) => n * power >= value) * power;
}

/** The line for a reader who cannot see it, and the small print under it. */
export function describe({ points, series, show }) {
  return series.map(({ key, label }) => {
    const all = spread(points, key);
    const text = all ? `lowest ${show(all.low)}, average ${show(all.average)}, highest ${show(all.high)}` : UNKNOWN;
    return series.length > 1 ? `${label}: ${text}` : text;
  });
}

/**
 * id, title, points, step (seconds), series [{ key, label }], show (number to text), range [low, high] or null for "from 0 up".
 * width in pixels, em in pixels, at: index of the point being read or null.
 */
export function graph({ id, title, points, step, series, show, range, width, em, at }) {
  const height = 11 * em, left = 4.6 * em, right = 0.6 * em, top = 0.7 * em, bottom = 1.8 * em;
  const lines = describe({ points, series, show });
  const first = points[0]?.time, last = points.at(-1)?.time;
  const [low, high] = range ?? [0, roundUp(Math.max(0, ...series.map(({ key }) => spread(points, key)?.high ?? 0)))];
  const x = (time) => left + (width - left - right) * (last > first ? (time - first) / (last - first) : 0.5);
  const y = (value) => top + (height - top - bottom) * (1 - (Math.min(high, Math.max(low, value)) - low) / (high - low));

  const plot = [];
  for (const value of [low, (low + high) / 2, high]) {
    plot.push(s('line', { class: 'rule', x1: left, x2: width - right, y1: y(value), y2: y(value) }),
      s('text', { x: left - 0.6 * em, y: y(value), dy: '0.35em', 'text-anchor': 'end' }, show(value)));
  }
  if (last > first) {
    const hours = [1, 2, 3, 4, 6, 8, 12, 24].find((n) => (n * 3600 / (last - first)) * (width - left - right) > 4 * em) ?? 24;
    const start = new Date(first * 1000);
    start.setMinutes(0, 0, 0);
    for (let t = start; t.getTime() / 1000 <= last; t.setHours(t.getHours() + 1)) {
      const time = t.getTime() / 1000, px = x(time);
      if (time < first || t.getHours() % hours || px > width - 1.4 * em) continue;
      plot.push(s('text', { x: px, y: height - 0.3 * em, 'text-anchor': 'middle' }, clock(time)));
    }
  }
  series.forEach(({ key }, i) => {
    for (const run of runs(points, key, step)) {
      const path = run.map((p, n) => `${n ? 'L' : 'M'}${x(p.time).toFixed(1)} ${y(p[key]).toFixed(1)}`).join('');
      if (series.length === 1 && run.length > 1) plot.push(s('path', { class: 'area', d: `${path}V${y(low)}H${x(run[0].time).toFixed(1)}Z` }));
      plot.push(run.length > 1 ? s('path', { class: `line line-${i}`, d: path }) : s('circle', { class: `dot line-${i}`, cx: x(run[0].time), cy: y(run[0][key]), r: 2.5 }));
    }
  });
  const point = at == null ? null : points[at];
  if (point) {
    plot.push(s('line', { class: 'cross', x1: x(point.time), x2: x(point.time), y1: top, y2: height - bottom }));
    series.forEach(({ key }, i) => { if (point[key] != null) plot.push(s('circle', { class: `dot big line-${i}`, cx: x(point.time), cy: y(point[key]), r: 4.5 })); });
  }
  const reading = point && `${moment(point.time, last)}: ${series.map(({ key, label }) => `${series.length > 1 ? `${label.toLowerCase()} ` : ''}${show(point[key])}`).join(', ')}`;

  return h('figure', { class: 'card graph', 'data-key': id, 'data-graph': id },
    h('figcaption', null, h('h2', null, title),
      series.length > 1 && h('span', { class: 'legend' }, series.map(({ label }, i) => h('span', null, s('svg', { viewBox: '0 0 22 8', 'aria-hidden': 'true' }, s('line', { class: `line line-${i}`, x1: 1, x2: 21, y1: 4, y2: 4 })), label)))),
    points.length
      ? h('div', { class: 'plot', 'data-plot': id, tabindex: 0, role: 'group', 'aria-label': `${title}, last 24 hours. ${lines.join('. ')}. Left and right arrow keys read single times.` },
        s('svg', { width: '100%', height, 'aria-hidden': 'true' }, plot))
      : h('p', { class: 'empty' }, 'Nothing measured yet.'),
    h('p', { class: 'small reading', 'aria-live': 'polite' }, reading || lines.map((line) => h('span', null, `${line.charAt(0).toUpperCase()}${line.slice(1)}`))));
}

/** Which point lies under this place in the drawing. */
export function pointAt(points, px, width, em) {
  if (!points.length) return null;
  const left = 4.6 * em, right = 0.6 * em, first = points[0].time, last = points.at(-1).time;
  const time = first + (last - first) * (px - left) / (width - left - right);
  let best = 0;
  points.forEach((p, i) => { if (Math.abs(p.time - time) < Math.abs(points[best].time - time)) best = i; });
  return best;
}
