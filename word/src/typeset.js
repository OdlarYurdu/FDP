// Turns a formula into lines and curves for a PDF page and into MathML for Word. MathJax does the work, with a
// font that goes with Times and has every letter built in, because nothing can be loaded later.
import { mathjax } from '@mathjax/src/mjs/mathjax.js';
import { TeX } from '@mathjax/src/mjs/input/tex.js';
import { SVG } from '@mathjax/src/mjs/output/svg.js';
import { liteAdaptor } from '@mathjax/src/mjs/adaptors/liteAdaptor.js';
import { RegisterHTMLHandler } from '@mathjax/src/mjs/handlers/html.js';
import { SerializedMmlVisitor } from '@mathjax/src/mjs/core/MmlTree/SerializedMmlVisitor.js';
import { RANGES } from '@mathjax/src/mjs/core/MmlTree/OperatorDictionary.js';
import { TEXCLASS } from '@mathjax/src/mjs/core/MmlTree/MmlNode.js';
import { STATE } from '@mathjax/src/mjs/core/MathItem.js';
import '@mathjax/src/mjs/input/tex/base/BaseConfiguration.js';
import '@mathjax/src/mjs/input/tex/ams/AmsConfiguration.js';
import '@mathjax/src/mjs/input/tex/newcommand/NewcommandConfiguration.js';
import '@mathjax/src/mjs/input/tex/cancel/CancelConfiguration.js';
import '@mathjax/src/mjs/input/tex/mathtools/MathtoolsConfiguration.js';
import '@mathjax/src/mjs/input/tex/boldsymbol/BoldsymbolConfiguration.js';
import '@mathjax/src/mjs/input/tex/configmacros/ConfigMacrosConfiguration.js';
import { MathJaxStix2Font } from '@mathjax/mathjax-stix2-font/mjs/svg.js';
import 'fonts-of-mathjax';

/** Signs that the editor writes with names of its own. */
const SIGNS = {
  pounds: '£', Coppa: 'Ϙ', coppa: 'ϙ', Sampi: 'Ϡ', sampi: 'ϡ', textbullet: '•', backdoubleprime: '‶', euro: '€', Yup: '⅄', mapsfrom: '↤',
  lightning: '↯', nvrightarrow: '⇸', leftarrowtriangle: '⇽', rightarrowtriangle: '⇾', leftrightarrowtriangle: '⇿', differencedelta: '∆', Colon: '∷',
  measeq: '≝', eqdef: '≞', questeq: '≟', nsubset: '⊄', nsupset: '⊅', originalof: '⊶', imageof: '⊷', parallelogram: '▱', boxbar: '◫', Lbag: '⟅',
  Rbag: '⟆', llbracket: '⟦', rrbracket: '⟧', biconditional: '⟷', longmapsfrom: '⟻', Longmapsfrom: '⟽', Longmapsto: '⟾', nvtwoheadrightarrow: '⤀',
  Mapsfrom: '⤆', MapsTo: '⤇', nvrightarrowtail: '⤔', twoheadrightarrowtail: '⤖', nvtwoheadrightarrowtail: '⤗', roundimplies: '⥰', boxslash: '⧄',
  boxbslash: '⧅', boxast: '⧆', boxcircle: '⧇', boxbox: '⧈', fatsemi: '⨟', leftslice: '⪦', rightslice: '⪧', interleave: '⫴', biginterleave: '⫼',
  sslash: '⫽', talloblong: '⫾',
};

mathjax.asyncLoad = () => ({});
mathjax.asyncIsSynchronous = true;
const adaptor = liteAdaptor();
RegisterHTMLHandler(adaptor);
const output = new SVG({ fontData: MathJaxStix2Font, fontCache: 'none', linebreaks: { inline: false }, displayOverflow: 'overflow' });
const input = new TeX({
  packages: ['base', 'ams', 'newcommand', 'cancel', 'mathtools', 'boldsymbol', 'configmacros'],
  macros: {
    // Names the editor uses that TeX does not know.
    ...SIGNS, bm: ['\\boldsymbol{#1}', 1], doubleprime: '{\\prime\\prime}',
    // As signs only, or they would get more room around them each time.
    implies: '\\Longrightarrow', impliedby: '\\Longleftarrow', iff: '\\Longleftrightarrow',
    differentialD: 'd', exponentialE: 'e', imaginaryI: 'i', imaginaryJ: 'j', capitalDifferentialD: 'D', degree: '°', mathbfit: ['\\boldsymbol{#1}', 1],
    R: '\\mathbb{R}', N: '\\mathbb{N}', Z: '\\mathbb{Z}', Q: '\\mathbb{Q}', C: '\\mathbb{C}',
  },
  formatError(_, error) { throw error; },
});
const page = mathjax.document('', { InputJax: input, OutputJax: output });
output.font.loadDynamicFilesSync();
// Letters of Azerbaijani: ə counted as a sign for something done to its neighbours, and the font has no capital one.
RANGES.splice(RANGES.findIndex(([, to]) => to > 0x250), 0, [0x250, 0x2AF, TEXCLASS.ORD, 'mi']);
for (const name of ['normal', 'bold', 'italic', 'bold-italic', '-tex-mathit']) {
  const chars = output.font.getVariant(name)?.chars;
  const small = chars?.[0x259];
  if (!small || chars[0x18F]) continue;
  const k = 1.42;
  chars[0x18F] = [small[0] * k, small[1] * k, small[2] * k, { ...small[3], p: small[3]?.p?.replace(/-?\d+(\.\d+)?/g, (n) => Math.round(n * k)) }];
}
const mml = new SerializedMmlVisitor();

/** Signs in words, as the editor writes them. */
const IN_WORDS = {
  i: 'ı', textasciitilde: '~', textasciicircum: '^', textbackslash: '\\\\', backslash: '\\\\', textbraceleft: '\\{', textbraceright: '\\}', lbrack: '[', rbrack: ']', textasteriskcentered: '*',
  degree: '°', textdegree: '°', euro: '€', texteuro: '€', textsterling: '£', pounds: '£', ss: 'ß', AA: 'Å', aa: 'å', textbullet: '•', textquotesingle: "'",
};

/** Where the brace ends that begins at [i]. */
function closing(s, i) {
  let depth = 0;
  for (let k = i; k < s.length; k++) {
    if (s[k] === '\\') k++;
    else if (s[k] === '{') depth++;
    else if (s[k] === '}' && !--depth) return k;
  }
  return s.length;
}

/** MathJax takes words as they stand, also what the editor has to write in another way. */
function words(latex) {
  // It would make a name with letters such as ı or ş fall apart.
  const s = latex.replace(/\\operatorname\{(?:\\mathrm\{((?:[^\\{}]|\\[ij]math ?)+)\}|((?:[^\\{}]|\\[ij]math ?)+))\}/g, (all, a, b) => {
    const name = (a ?? b).replace(/\\imath ?/g, 'ı').replace(/\\jmath ?/g, 'ȷ');
    return /[^\x00-\x7F]/.test(name) ? `\\mathop{\\text{${name}}}\\nolimits ` : all;
  });
  let out = '';
  for (let i = 0; ;) {
    const at = s.indexOf('\\text{', i);
    if (at < 0) return out + s.slice(i);
    const end = closing(s, at + 5);
    out += s.slice(i, at + 6) + s.slice(at + 6, end).replace(/\\([a-zA-Z]+)(?: |\{\})?/g, (all, name) => IN_WORDS[name] ?? all).replace(/\\([%_#&!])/g, '$1');
    i = end;
  }
}

/** When the letter between two indices is deleted, the second one has nothing to stand at. TeX would refuse that. */
export function apart(latex) {
  const s = latex.replace(/(?:\^\{(?:\\prime ?)+\}){2,}/g, (m) => `^{${m.replace(/[\^{}]/g, '')}}`);
  /** What stands at [i], a sign, a command or something in braces, and where it ends. */
  const one = (i) => {
    if (s[i] === '{') { const end = closing(s, i); return [`{${apart(s.slice(i + 1, end))}}`, end + 1]; }
    if (s[i] === '\\') { const m = /^\\(text\{|[a-zA-Z]+\*? ?|[^])/.exec(s.slice(i)); if (!m) return ['', i + 1]; if (m[1] !== 'text{') return [m[0], i + m[0].length]; const end = closing(s, i + 5); return [s.slice(i, end + 1), end + 1]; }
    const c = String.fromCodePoint(s.codePointAt(i));
    return [c, i + c.length];
  };
  let out = '';
  let seen = '';
  for (let i = 0; i < s.length;) {
    if (s[i] === '_' || s[i] === '^') {
      if (seen.includes(s[i])) { out += '{}'; seen = ''; }
      seen += s[i];
      out += s[i++];
      if (i >= s.length) return `${out}{}`;
    } else if (!/^\\(no)?limits|^ /.test(s.slice(i, i + 10))) seen = '';
    const [text, end] = one(i);
    out += text;
    i = end;
  }
  return out;
}

const typeset = (latex, options) => page.convert(words(apart(latex)), options);

export const toMathml = (latex, display) => mml.visitTree(typeset(latex, { display, end: STATE.CONVERT }));

/** An equation as a picture; up and down are its reach from the line of writing, 1000 to the size of the letters. */
export function toPicture(latex, display) {
  const svg = adaptor.innerHTML(typeset(latex, { display, em: 16, ex: 8, containerWidth: 1e7 }));
  const [, y, width, height] = svg.match(/viewBox="([^"]*)"/)[1].split(/\s+/).map(Number);
  return { svg, width, up: -y, down: height + y };
}

/** Lines and curves as PDF operators, 1000 units to the size of the letters, y upwards from the line of writing. */
export function toDrawing(latex, display) {
  const text = adaptor.innerHTML(typeset(latex, { display, em: 16, ex: 8, containerWidth: 1e7 }));
  const svg = new DOMParser().parseFromString(text, 'text/html').querySelector('svg');
  const [x, y, width, height] = svg.getAttribute('viewBox').split(/\s+/).map(Number);
  const out = [];
  draw(svg, [1, 0, 0, -1, 0, 0], out, true);
  return { x: round(x), bottom: round(-y - height), width: round(width), height: round(height), ops: out.join(' ') };
}

const round = (v) => Math.round(v * 10) / 10;
const times = (m, n) => [m[0] * n[0] + m[2] * n[1], m[1] * n[0] + m[3] * n[1], m[0] * n[2] + m[2] * n[3], m[1] * n[2] + m[3] * n[3], m[0] * n[4] + m[2] * n[5] + m[4], m[1] * n[4] + m[3] * n[5] + m[5]];
const number = (e, name, or = 0) => { const v = parseFloat(e.getAttribute(name)); return Number.isFinite(v) ? v : or; };

function transform(text) {
  let m = [1, 0, 0, 1, 0, 0];
  for (const [, name, list] of (text ?? '').matchAll(/(\w+)\(([^)]*)\)/g)) {
    const v = list.split(/[\s,]+/).filter(Boolean).map(Number);
    if (name === 'translate') m = times(m, [1, 0, 0, 1, v[0], v[1] ?? 0]);
    else if (name === 'scale') m = times(m, [v[0], 0, 0, v[1] ?? v[0], 0, 0]);
    else if (name === 'matrix') m = times(m, v);
    else if (name === 'rotate') {
      const a = v[0] * Math.PI / 180;
      m = times(times(times(m, [1, 0, 0, 1, v[1] ?? 0, v[2] ?? 0]), [Math.cos(a), Math.sin(a), -Math.sin(a), Math.cos(a), 0, 0]), [1, 0, 0, 1, -(v[1] ?? 0), -(v[2] ?? 0)]);
    }
  }
  return m;
}

function draw(e, m, out, top = false) {
  const p = (x, y) => `${round(m[0] * x + m[2] * y + m[4])} ${round(m[1] * x + m[3] * y + m[5])}`;
  const quad = (x, y, w, h) => `${p(x, y)} m ${p(x + w, y)} l ${p(x + w, y + h)} l ${p(x, y + h)} l h`;
  const scale = Math.sqrt(Math.abs(m[0] * m[3] - m[1] * m[2]));
  const children = (n) => { for (const c of e.children) draw(c, n, out); };
  /** Frames are drawn as lines, letters as areas. */
  const paint = (path, closed) => {
    const style = (e.getAttribute('style') ?? '').replace(/\s/g, '');
    const width = parseFloat(style.match(/stroke-width:([\d.]+)/)?.[1] ?? e.getAttribute('stroke-width') ?? '0');
    const empty = e.getAttribute('fill') === 'none' || style.includes('fill:none');
    if (closed && !empty) out.push(path, 'f');
    else out.push(`${round((width || 60) * scale)} w`, path, 'S');
  };
  switch (e.localName) {
    case 'svg': {
      if (top) return children(m);
      const [vx, vy, vw, vh] = (e.getAttribute('viewBox') ?? '0 0 1 1').split(/[\s,]+/).map(Number);
      const x = number(e, 'x'); const y = number(e, 'y'); const w = number(e, 'width', vw); const h = number(e, 'height', vh);
      out.push('q', quad(x, y, w, h), 'W n');
      children(times(m, [w / vw, 0, 0, h / vh, x - vx * w / vw, y - vy * h / vh]));
      out.push('Q');
      return undefined;
    }
    case 'g': case 'a': return children(times(m, transform(e.getAttribute('transform'))));
    case 'path': case 'rect': case 'line': {
      const own = times(m, transform(e.getAttribute('transform')));
      if (own.some((v, i) => v !== m[i])) {
        const plain = e.cloneNode(false);
        plain.removeAttribute('transform');
        return draw(plain, own, out);
      }
      if (e.localName === 'path') { const d = e.getAttribute('d'); return d ? paint(outline(d, p), true) : undefined; }
      if (e.localName === 'rect') return paint(quad(number(e, 'x'), number(e, 'y'), number(e, 'width'), number(e, 'height')), true);
      return paint(`${p(number(e, 'x1'), number(e, 'y1'))} m ${p(number(e, 'x2'), number(e, 'y2'))} l`, false);
    }
    case 'text': throw new Error(`No letter for ${e.textContent}`);
    case 'ellipse': case 'circle': case 'polygon': case 'use': throw new Error(`Unknown shape ${e.localName}`);
    default: return undefined;
  }
}

/** Path data of SVG as operators; curves of the second degree become ones of the third. */
function outline(d, p) {
  const tokens = d.match(/[a-zA-Z]|-?(?:\d+\.?\d*|\.\d+)(?:e-?\d+)?/g) ?? [];
  const out = [];
  let i = 0; let x = 0; let y = 0; let sx = 0; let sy = 0; let cx = 0; let cy = 0; let command = ''; let before = '';
  const n = () => Number(tokens[i++]);
  const cubic = (a, b, c, e, tx, ty) => { out.push(`${p(a, b)} ${p(c, e)} ${p(tx, ty)} c`); x = tx; y = ty; };
  const quadratic = (a, b, tx, ty) => { cx = a; cy = b; cubic(x + 2 / 3 * (a - x), y + 2 / 3 * (b - y), tx + 2 / 3 * (a - tx), ty + 2 / 3 * (b - ty), tx, ty); };
  while (i < tokens.length) {
    if (/[a-zA-Z]/.test(tokens[i])) command = tokens[i++];
    const up = command.toUpperCase(); const ox = command === up ? 0 : x; const oy = command === up ? 0 : y;
    if (up === 'Z') { out.push('h'); x = sx; y = sy; before = up; continue; }
    if (up === 'M') { x = sx = ox + n(); y = sy = oy + n(); out.push(`${p(x, y)} m`); command = command === up ? 'L' : 'l'; }
    else if (up === 'L') { x = ox + n(); y = oy + n(); out.push(`${p(x, y)} l`); }
    else if (up === 'H') { x = ox + n(); out.push(`${p(x, y)} l`); }
    else if (up === 'V') { y = oy + n(); out.push(`${p(x, y)} l`); }
    else if (up === 'Q') quadratic(ox + n(), oy + n(), ox + n(), oy + n());
    else if (up === 'T') { const smooth = 'QT'.includes(before) && before; quadratic(smooth ? 2 * x - cx : x, smooth ? 2 * y - cy : y, ox + n(), oy + n()); }
    else if (up === 'C') { const a = ox + n(); const b = oy + n(); cx = ox + n(); cy = oy + n(); cubic(a, b, cx, cy, ox + n(), oy + n()); }
    else if (up === 'S') { const smooth = 'CS'.includes(before) && before; const a = smooth ? 2 * x - cx : x; const b = smooth ? 2 * y - cy : y; cx = ox + n(); cy = oy + n(); cubic(a, b, cx, cy, ox + n(), oy + n()); }
    else throw new Error(`Unknown path ${command}`);
    before = up;
  }
  return out.join(' ');
}
