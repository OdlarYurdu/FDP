// Everything about equations that the formula editor and the Word page share. Loaded only when there are any.
import './polyfills.js';
import { toLatex } from './latex.js';
import { toOmml } from './omml.js';
import { apart, toDrawing, toMathml, toPicture } from './typeset.js';

const find = (e, name) => {
  if (e?.name === name) return e;
  for (const c of e?.elements ?? []) { const f = find(c, name); if (f) return f; }
  return null;
};
/** The size of the letters in CSS pixels. */
const sizeOf = (omml, or) => { const half = parseFloat(find(omml, 'w:sz')?.attributes?.['w:val']); return half > 0 ? half / 1.5 : or || 16; };

const drawn = new Map();
function picture(omml, or) {
  const size = sizeOf(omml, or);
  const key = `${size} ${JSON.stringify(omml)}`;
  let p = drawn.get(key);
  if (!p) {
    try {
      p = { size, ...toPicture(toLatex(omml, toMathml), omml.name === 'm:oMathPara') };
    } catch (e) {
      console.warn(e);
      p = { size, failed: true };
    }
    if (drawn.size > 500) drawn.clear();
    drawn.set(key, p);
  }
  return p;
}

/** Text stands in the middle of its line with the line of writing this far below the middle. */
const SINK = 0.33;

window.fdpMath = {
  apart, toDrawing, toMathml, toOmml,
  toLatex: (omml) => toLatex(omml, toMathml),
  /** The room an equation takes in a line of text. */
  measure(omml, or, text) {
    const p = picture(omml, or);
    if (p.failed) return { width: Math.max(text.length * p.size * 0.6, 20), height: Math.round(p.size * 1.5), mathSize: p.size };
    const k = p.size / 1000;
    return { width: Math.ceil(p.width * k + p.size * 0.1), height: Math.ceil(2 * Math.max(p.up * k - SINK * p.size, p.down * k + SINK * p.size)), mathSize: p.size };
  },
  draw(wrapper, run) {
    const p = picture(run.ommlJson, run.mathSize);
    if (p.failed) { wrapper.textContent = run.textContent; return; }
    const k = p.size / 1000;
    // As high as the line, wherever SuperDoc puts it; the picture finds its height within.
    Object.assign(wrapper.style, { position: 'relative', verticalAlign: 'top', width: `${run.width}px`, height: '100%', minHeight: '0' });
    const svg = new DOMParser().parseFromString(p.svg, 'text/html').querySelector('svg');
    svg.setAttribute('aria-label', run.textContent);
    svg.setAttribute('style', `position: absolute; left: ${(p.size * 0.05).toFixed(2)}px; top: calc(50% + ${(SINK * p.size - p.up * k).toFixed(2)}px); width: ${(p.width * k).toFixed(2)}px; height: ${((p.up + p.down) * k).toFixed(2)}px; max-width: none; overflow: visible; pointer-events: none`);
    wrapper.append(svg);
  },
};
