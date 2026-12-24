// Turns the MathML that MathJax writes into an equation of Word (OMML).

const M = 'http://schemas.openxmlformats.org/officeDocument/2006/math';
const W = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main';
const NARY = /^[∏-∑∫-∳⋀-⋃⨀-⨆⨌]$/;
const RELATION = /^[=≠<>≤≥⩽⩾≪≫≈∼≃≅≡≢∝≔≐≜→←⇒⇐⇔↦,;]$/;
const ACCENTS = {
  '→': '\u20D7', '←': '\u20D6', '↔': '\u20E1', '^': '\u0302', 'ˆ': '\u0302', '~': '\u0303', '˜': '\u0303', '˙': '\u0307', '¨': '\u0308', '\u20DB': '\u20DB', '…': '\u20DB',
  '\u20DC': '\u20DC', '´': '\u0301', '`': '\u0300', '˘': '\u0306', 'ˇ': '\u030C', '˚': '\u030A',
};
const BARS = /^[¯‾―_\u0332\u0305\u00AF]$/;
const BRACES = /^[⏞⏟⎴⎵⏜⏝]$/;
const FUNCTIONS = /^((arc|ar)?(sin|cos|tan|cot|sec|csc)h?|ln|log|lg|exp|lim|max|min|det)$/;
const HIDDEN = /[\u2061-\u2064]/g;
const OWN_LETTERS = { // The letters Unicode had before it got whole alphabets.
  'double-struck': { C: 'ℂ', H: 'ℍ', N: 'ℕ', P: 'ℙ', Q: 'ℚ', R: 'ℝ', Z: 'ℤ' },
  script: { B: 'ℬ', E: 'ℰ', F: 'ℱ', H: 'ℋ', I: 'ℐ', L: 'ℒ', M: 'ℳ', R: 'ℛ', e: 'ℯ', g: 'ℊ', o: 'ℴ' },
  fraktur: { C: 'ℭ', H: 'ℌ', I: 'ℑ', R: 'ℜ', Z: 'ℨ' },
};
const ALPHABETS = { 'double-struck': [0x1D538, 0x1D7D8], script: [0x1D49C], fraktur: [0x1D504], 'bold-fraktur': [0x1D56C], 'bold-script': [0x1D4D0], 'sans-serif': [0x1D5A0, 0x1D7E2], 'bold-sans-serif': [0x1D5D4, 0x1D7EC], 'sans-serif-italic': [0x1D608], monospace: [0x1D670, 0x1D7F6] };

const escape = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const value = (name, v) => `<m:${name} m:val="${escape(String(v))}"/>`;
const box = (name, inside) => `<m:${name}>${inside}</m:${name}>`;
const kids = (e) => [...e.children];
const text = (e) => e.textContent.replace(HIDDEN, '').trim();
const kind = (e) => e?.getAttribute('data-mjx-texclass');

function letters(s, variant) {
  const [upper, digits] = ALPHABETS[variant] ?? [];
  if (!upper) return s;
  return [...s].map((c) => {
    const own = OWN_LETTERS[variant]?.[c];
    if (own) return own;
    if (/[A-Z]/.test(c)) return String.fromCodePoint(upper + c.charCodeAt(0) - 65);
    if (/[a-z]/.test(c)) return String.fromCodePoint(upper + 26 + c.charCodeAt(0) - 97);
    return digits && /\d/.test(c) ? String.fromCodePoint(digits + Number(c)) : c;
  }).join('');
}

/** look: p upright, i italic, b bold, bi both, nor words that are not mathematics. */
function run(s, look) {
  if (!s) return '';
  const own = look === 'nor' ? '<m:nor/>' : value('sty', look);
  return `<m:r><m:rPr>${own}</m:rPr><w:rPr><w:rFonts w:ascii="Cambria Math" w:hAnsi="Cambria Math"/></w:rPr><m:t xml:space="preserve">${escape(s)}</m:t></m:r>`;
}

function token(e) {
  const variant = e.getAttribute('mathvariant');
  const s = letters(e.localName === 'mtext' ? e.textContent : text(e), variant);
  if (e.localName === 'mtext') return run(s.replace(/\u00A0/g, ' '), 'nor');
  if (variant?.startsWith('bold')) return run(s, variant === 'bold-italic' ? 'bi' : 'b');
  if (variant === 'italic') return run(s, 'i');
  // Words that are not functions Word knows are kept from being read as signs, such as "div".
  if (e.localName === 'mi' && !ALPHABETS[variant] && /^\p{L}{2,}/u.test(s) && !FUNCTIONS.test(s)) return run(s.replace(/\u2006|\u2009|\u00A0/g, ' '), 'nor');
  const upright = variant || e.localName !== 'mi' || [...s].length > 1;
  return run(s, upright ? 'p' : 'i');
}

function space(e) {
  const width = parseFloat(e.getAttribute('width')) || 0;
  if (width < 0.1) return '';
  return run(width < 0.2 ? '\u2009' : width < 0.26 ? '\u205F' : width < 0.4 ? '\u2005' : '\u2003'.repeat(Math.max(1, Math.round(width))), 'p');
}

/** Rows that only group are opened, so that neighbours see each other. */
const flat = (nodes) => nodes.flatMap((e) => (
  ['mstyle', 'mpadded', 'semantics'].includes(e.localName) || (['mrow', 'math'].includes(e.localName) && kind(e) !== 'INNER' && !fenced(e) && kids(e).length !== 0) ? flat(kids(e)) : [e]));

function fenced(e) {
  const list = kids(e);
  return e.localName === 'mrow' && list.length > 1 && list[0].localName === 'mo' && kind(list[0]) === 'OPEN' && list.at(-1).localName === 'mo' && kind(list.at(-1)) === 'CLOSE' && kind(e) === 'INNER';
}

const only = (e) => { const list = flat([e]); return list.length === 1 ? list[0] : null; };
const nary = (e) => {
  const base = /^m(sub|sup|subsup|under|over|underover)$/.test(e.localName) ? only(e.children[0]) : e;
  return base?.localName === 'mo' && NARY.test(text(base)) ? text(base) : null;
};
const relation = (e) => e.localName === 'mo' && RELATION.test(text(e));
const inside = (e) => (e ? row([e]) : '');

/** How many of the nodes from i on are what a function works on: one thing, or all up to the closing bracket. */
function argument(nodes, i) {
  let n = i;
  while (n < nodes.length && nodes[n].localName === 'mspace') n++;
  if (n >= nodes.length || relation(nodes[n])) return 0;
  if (nodes[n].localName !== 'mo' || text(nodes[n]) !== '(') return nodes[n].localName === 'mo' && kind(nodes[n]) !== 'INNER' && !nary(nodes[n]) ? 0 : n - i + 1;
  let depth = 0;
  for (let k = n; k < nodes.length; k++) {
    const s = nodes[k].localName === 'mo' ? text(nodes[k]) : ')'.repeat(Number(/^m(sup|sub)/.test(nodes[k].localName) && text(nodes[k].children[0]) === ')'));
    if (s === '(') depth++;
    if (s === ')' && --depth === 0) return k - i + 1;
  }
  return 0;
}

const applied = (e) => e?.localName === 'mo' && e.textContent.includes('\u2061');
const empty = (e) => { const list = flat([e]); return list.every((x) => (x.localName === 'mrow' || x.localName === 'mi') && !x.children.length && !text(x)); };

function row(list) {
  const nodes = flat(list);
  let out = '';
  for (let i = 0; i < nodes.length; i++) {
    const e = nodes[i];
    const sign = nary(e);
    if (sign) {
      const sum = !/[∫-∳⨌]/.test(sign);
      let to = i + 1;
      while (to < nodes.length && !relation(nodes[to]) && !(sum && nodes[to].localName === 'mo' && to > i + 1 && /^[+−-]$/.test(text(nodes[to])))) to++;
      out += operator(e, sign, row(nodes.slice(i + 1, to)));
      i = to - 1;
      continue;
    }
    if (applied(nodes[i + 1])) {
      const n = argument(nodes, i + 2);
      if (n) {
        out += box('func', box('fName', one(e)) + box('e', row(nodes.slice(i + 2, i + 2 + n))));
        i += 1 + n;
        continue;
      }
    }
    if (/^m(sub|sup|subsup)$/.test(e.localName) && empty(e.children[0]) && nodes[i + 1] && nodes[i + 1].localName !== 'mo') {
      const [, a, b] = kids(e);
      out += box('sPre', box('sub', e.localName === 'msup' ? '' : inside(a)) + box('sup', e.localName === 'msup' ? inside(a) : inside(b)) + box('e', one(nodes[++i])));
      continue;
    }
    out += one(e);
  }
  return out;
}

function operator(e, sign, works) {
  const [, a, b] = e.localName === 'mo' ? [] : kids(e);
  const over = e.localName === 'msup' || e.localName === 'mover';
  const low = over ? null : a;
  const high = over ? a : b;
  const place = /under|over/.test(e.localName) ? 'undOvr' : 'subSup';
  return box('nary', box('naryPr', value('chr', sign) + value('limLoc', place) + value('grow', 1) + (low ? '' : value('subHide', 1)) + (high ? '' : value('supHide', 1)))
    + box('sub', inside(low)) + box('sup', inside(high)) + box('e', works));
}

function brackets(e) {
  const list = kids(e);
  return box('d', box('dPr', value('begChr', text(list[0])) + value('endChr', text(list.at(-1))) + value('grow', 1)) + box('e', row(list.slice(1, -1))));
}

function stacked(e) {
  const [base, a, b] = kids(e);
  const mark = only(a);
  const s = mark?.localName === 'mo' ? text(mark) : '';
  const top = e.localName === 'mover';
  if (e.localName !== 'munderover') {
    if (BARS.test(s)) return box('bar', box('barPr', value('pos', top ? 'top' : 'bot')) + box('e', inside(base)));
    if (BRACES.test(s)) return box('groupChr', box('groupChrPr', value('chr', s) + value('pos', top ? 'top' : 'bot') + value('vertJc', top ? 'bot' : 'top')) + box('e', inside(base)));
    if (top && ACCENTS[s] && !/^(mo|munder|mover)$/.test(only(base)?.localName ?? '')) return box('acc', box('accPr', value('chr', ACCENTS[s])) + box('e', inside(base)));
    return top ? box('limUpp', box('e', inside(base)) + box('lim', inside(a))) : box('limLow', box('e', inside(base)) + box('lim', inside(a)));
  }
  return box('limUpp', box('e', box('limLow', box('e', inside(base)) + box('lim', inside(a)))) + box('lim', inside(b)));
}

/** Equations one below the other; the sign & is where they stand in line. */
function aligned(rows) {
  const lines = rows.map((r) => {
    const cells = r.map((c) => row(kids(c)));
    while (cells.length > 1 && !cells.at(-1)) cells.pop();
    return cells;
  });
  return box('eqArr', lines.map((cells) => box('e', cells.join(run('&', 'p')))).join(''));
}

function matrix(e) {
  const rows = kids(e).filter((r) => r.localName === 'mtr' || r.localName === 'mlabeledtr').map(kids);
  if (/^right left/.test(e.getAttribute('columnalign') ?? '') && e.getAttribute('displaystyle') === 'true') return aligned(rows);
  const count = Math.max(1, ...rows.map((r) => r.length));
  const align = (e.getAttribute('columnalign') ?? '').split(/\s+/).filter(Boolean);
  const columns = Array.from({ length: count }, (_, i) => box('mc', box('mcPr', value('count', 1) + value('mcJc', align[i] ?? align.at(-1) ?? 'center')))).join('');
  return box('m', box('mPr', value('plcHide', 1) + box('mcs', columns)) + rows.map((r) => box('mr', Array.from({ length: count }, (_, i) => box('e', r[i] ? row(kids(r[i])) : '')).join(''))).join(''));
}

function framed(e) {
  const has = e.getAttribute('notation') ?? 'box';
  if (has === 'top') return box('bar', box('barPr', value('pos', 'top')) + box('e', row(kids(e))));
  if (has === 'bottom') return box('bar', box('barPr', value('pos', 'bot')) + box('e', row(kids(e))));
  const frame = /box/.test(has) ? '' : ['hideTop', 'hideBot', 'hideLeft', 'hideRight'].map((n) => value(n, 1)).join('');
  const lines = (/horizontalstrike/.test(has) ? value('strikeH', 1) : '') + (/verticalstrike/.test(has) ? value('strikeV', 1) : '')
    + (/updiagonal/.test(has) ? value('strikeBLTR', 1) : '') + (/downdiagonal/.test(has) ? value('strikeTLBR', 1) : '');
  return box('borderBox', box('borderBoxPr', frame + lines) + box('e', row(kids(e))));
}

function one(e) {
  const c = kids(e);
  switch (e.localName) {
    case 'mi': case 'mn': case 'mo': case 'ms': case 'mtext': return nary(e) ? row([e]) : token(e);
    case 'mspace': return space(e);
    case 'mrow': return fenced(e) ? brackets(e) : row(c);
    case 'math': case 'mstyle': case 'mpadded': return row(c);
    case 'mfrac': {
      const flatLine = /^0(\D|$)/.test(e.getAttribute('linethickness') ?? '');
      return box('f', (flatLine ? box('fPr', value('type', 'noBar')) : '') + box('num', inside(c[0])) + box('den', inside(c[1])));
    }
    case 'msqrt': return box('rad', box('radPr', value('degHide', 1)) + '<m:deg/>' + box('e', row(c)));
    case 'mroot': return box('rad', box('deg', inside(c[1])) + box('e', inside(c[0])));
    case 'msub': return box('sSub', box('e', inside(c[0])) + box('sub', inside(c[1])));
    case 'msup': return box('sSup', box('e', inside(c[0])) + box('sup', inside(c[1])));
    case 'msubsup': return box('sSubSup', box('e', inside(c[0])) + box('sub', inside(c[1])) + box('sup', inside(c[2])));
    case 'munder': case 'mover': case 'munderover': return stacked(e);
    case 'mtable': return matrix(e);
    case 'menclose': return framed(e);
    case 'mphantom': return box('phant', box('phantPr', value('show', 0)) + box('e', row(c)));
    default: throw new Error(`Word has no ${e.localName}`);
  }
}

export function toOmml(mathml) {
  const doc = new DOMParser().parseFromString(mathml, 'application/xml');
  if (doc.querySelector('parsererror')) throw new Error('The equation could not be read');
  return `<m:oMath xmlns:m="${M}" xmlns:w="${W}">${row([doc.documentElement])}</m:oMath>`;
}
