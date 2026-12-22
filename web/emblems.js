// The glass emblems of the Novrin family (novrin-kit, Emblem.swift): a thick tinted body with a floating white glyph, on 240 × 240.
import { s } from './dom.js';

const circle = 'M120 22C174 22 214 62 214 116S174 210 120 210 26 170 26 116 66 22 120 22Z';
const square = 'M72 24h96a48 48 0 0 1 48 48v96a48 48 0 0 1-48 48H72a48 48 0 0 1-48-48V72a48 48 0 0 1 48-48Z';
const diamond = 'M100 30a28 28 0 0 1 40 0l70 70a28 28 0 0 1 0 40l-70 70a28 28 0 0 1-40 0l-70-70a28 28 0 0 1 0-40Z';
const drop = 'M120 18C136 52 204 92 204 142c0 42-36 72-84 72s-84-30-84-72C36 92 104 52 120 18Z';
const folded = 'M62 36h96l48 46v92a30 30 0 0 1-30 30H62a30 30 0 0 1-30-30V66a30 30 0 0 1 30-30Z';
const dome = 'M34 150C34 88 72 40 120 40s86 48 86 110c0 28-14 46-36 46H70c-22 0-36-18-36-46Z';
const house = 'M101 31a29 29 0 0 1 38 0l66 57a31 31 0 0 1 11 24v68a34 34 0 0 1-34 34H58a34 34 0 0 1-34-34v-68a31 31 0 0 1 11-24Z';

// light, middle, dark, body, marks: [path, stroke width or 0 for filled]
export const EMBLEMS = {
  home: ['#9FFFF0', '#2AA195', '#0B4650', house, [['M58 140h28l16-36 26 66 18-42 8 12h28', 13]]],
  graphs: ['#9FFFF0', '#2AA195', '#0B4650', square, [['M74 158v-34M105 158V96M136 158v-48M167 158V80', 15]]],
  disks: ['#9FDCFF', '#2A7FDC', '#122C7A', square, [['M74 86a46 18 0 1 0 92 0a46 18 0 1 0-92 0M74 86v68c0 10 20 18 46 18s46-8 46-18V86M74 120c0 10 20 18 46 18s46-8 46-18', 10]]],
  temperatures: ['#FFD67A', '#D26A1D', '#6E260C', drop, [['M107 136V94a13 13 0 0 1 26 0v42a25 25 0 1 1-26 0Z', 9], ['M120 145a12 12 0 1 0 .1 0ZM116 110h8v40h-8Z', 0]]],
  services: ['#C9B6FF', '#6A3FE6', '#28107A', diamond, [['M92 82h16a10 10 0 0 1 10 10v16a6 6 0 0 1-6 6H88a6 6 0 0 1-6-6V92a10 10 0 0 1 10-10ZM132 82h16a10 10 0 0 1 10 10v16a6 6 0 0 1-6 6h-24a6 6 0 0 1-6-6V92a10 10 0 0 1 10-10ZM88 124h24a6 6 0 0 1 6 6v16a10 10 0 0 1-10 10H92a10 10 0 0 1-10-10v-16a6 6 0 0 1 6-6ZM128 124h24a6 6 0 0 1 6 6v16a10 10 0 0 1-10 10h-16a10 10 0 0 1-10-10v-16a6 6 0 0 1 6-6Z', 0]]],
  vpn: ['#A5BDFF', '#3554D1', '#16206B', dome, [['M94 118V98a26 26 0 0 1 52 0v20', 11], ['M88 114h64a10 10 0 0 1 10 10v36a12 12 0 0 1-12 12H90a12 12 0 0 1-12-12v-36a10 10 0 0 1 10-10Z', 0]]],
  backups: ['#B6FF9A', '#3F9A4A', '#0F4022', folded, [['M119 82v56M95 116l24 24 24-24M80 168h78', 12]]],
  alerts: ['#FF9CCB', '#C0286F', '#560A36', circle, [['M120 62c-25 0-40 17-40 41v23l-13 20h106l-13-20v-23c0-24-15-41-40-41ZM104 156a16 16 0 0 0 32 0Z', 0]]],
  apps: ['#A5BDFF', '#3554D1', '#16206B', circle, [['M72 92h96M72 140h96', 11], ['M104 76a16 16 0 1 0 .1 0ZM140 124a16 16 0 1 0 .1 0Z', 0]]],
};

/** All the drawings, once per page; `emblem` then points at them. */
export function sprite() {
  const gradient = (id, x1, y1, x2, y2, ...stops) => s('linearGradient', { id, gradientUnits: 'userSpaceOnUse', x1, y1, x2, y2 },
    stops.map(([offset, color, opacity = 1]) => s('stop', { offset, 'stop-color': color, 'stop-opacity': opacity })));
  const defs = s('defs', null,
    s('radialGradient', { id: 'e-light', gradientUnits: 'userSpaceOnUse', cx: 120, cy: -30, r: 125 },
      s('stop', { offset: 0, 'stop-color': '#fff', 'stop-opacity': 0.62 }), s('stop', { offset: 1, 'stop-color': '#fff', 'stop-opacity': 0 })));
  const symbols = Object.entries(EMBLEMS).map(([name, [light, middle, dark, body, marks]]) => {
    defs.append(
      gradient(`e-${name}-b`, 60, 20, 170, 215, [0, light, 0.92], [0.45, middle, 0.95], [1, dark]),
      gradient(`e-${name}-r`, 30, 20, 210, 215, [0, '#fff', 0.95], [0.4, '#fff', 0.12], [1, light, 0.8]),
      gradient(`e-${name}-m`, 120, 66, 120, 176, [0, '#fff'], [1, light]),
      s('clipPath', { id: `e-${name}-c` }, s('path', { d: body })));
    const glyph = (paint, more) => s('g', more, marks.map(([d, width]) => s('path', width
      ? { d, fill: 'none', stroke: paint, 'stroke-width': width, 'stroke-linecap': 'round', 'stroke-linejoin': 'round' }
      : { d, fill: paint, 'fill-rule': 'evenodd' })));
    return s('symbol', { id: `e-${name}`, viewBox: '0 0 240 240' },
      s('path', { d: body, fill: dark, opacity: 0.85, transform: 'translate(0 11)' }),
      s('path', { d: body, fill: `url(#e-${name}-b)` }),
      s('ellipse', { cx: 120, cy: 30, rx: 112, ry: 70, fill: 'url(#e-light)', 'clip-path': `url(#e-${name}-c)` }),
      s('path', { d: body, fill: 'none', stroke: `url(#e-${name}-r)`, 'stroke-width': 3 }),
      glyph(dark, { opacity: 0.4, transform: 'translate(0 7)' }),
      glyph(`url(#e-${name}-m)`));
  });
  return s('svg', { class: 'sprite', 'aria-hidden': 'true', width: 0, height: 0 }, defs, symbols);
}
export const emblem = (name, className = '') => s('svg', { class: `emblem ${className}`, viewBox: '0 0 240 240', 'aria-hidden': 'true' }, s('use', { href: `#e-${name}` }));

const SIGNS = {
  ok: ['M10 1a9 9 0 1 0 .01 0Z', 'M5.8 10.4l2.9 2.9 5.5-6'],
  warning: ['M10 1.2L19.4 18H.6Z', 'M10 7v5M10 14.9v.1'],
  critical: ['M6.3 1h7.4L19 6.3v7.4L13.7 19H6.3L1 13.7V6.3Z', 'M6.8 6.8l6.4 6.4M13.2 6.8l-6.4 6.4'],
  unknown: ['M10 1a9 9 0 1 0 .01 0Z', 'M7.4 7.8a2.6 2.6 0 1 1 3.7 2.4c-.8.4-1.1.8-1.1 1.6M10 14.6v.1'],
};
/** A sign with its own shape for each level, so colour is never the only difference. */
export const sign = (level) => s('svg', { class: `sign ${level}`, viewBox: '0 0 20 20', 'aria-hidden': 'true' },
  s('path', { class: 'shape', d: SIGNS[level][0] }), s('path', { class: 'mark', d: SIGNS[level][1] }));
