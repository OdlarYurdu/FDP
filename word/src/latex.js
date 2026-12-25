// Turns an equation of Word (OMML, as SuperDoc keeps it: {name, attributes, elements}) into LaTeX.
import { GROUPS } from './elements.js';

const ACCENTS = {
  '\u20D7': ['\\vec', '\\overrightarrow'], '\u20D6': ['\\overleftarrow', '\\overleftarrow'], '\u20E1': ['\\overleftrightarrow', '\\overleftrightarrow'], '\u0302': ['\\hat', '\\widehat'], '\u0303': ['\\tilde', '\\widetilde'],
  '\u0307': ['\\dot'], '\u0308': ['\\ddot'], '\u20DB': ['\\dddot'], '\u20DC': ['\\ddddot'], '\u0332': ['\\underline'], '\u0331': ['\\underline'], '\u0301': ['\\acute'], '\u0300': ['\\grave'], '\u0306': ['\\breve'], '\u030C': ['\\check'], '\u030A': ['\\mathring'], '\u0304': ['\\bar'], '\u0305': ['\\overline'],
  '\u20D1': ['\\vec', '\\overrightarrow'],
};
const NARY = {
  '∫': '\\int', '∬': '\\iint', '∭': '\\iiint', '⨌': '\\iiiint', '∮': '\\oint', '∯': '\\oiint', '∰': '\\oiiint', '∑': '\\sum', '∏': '\\prod', '∐': '\\coprod', '⋃': '\\bigcup', '⋂': '\\bigcap', '⋁': '\\bigvee', '⋀': '\\bigwedge',
  '⨁': '\\bigoplus', '⨂': '\\bigotimes', '⨀': '\\bigodot', '⨄': '\\biguplus', '⨆': '\\bigsqcup',
};
const KNOWN = /^(arcsin|arccos|arctan|arg|cos|cosh|cot|coth|csc|deg|det|dim|exp|gcd|hom|inf|ker|lg|lim|ln|log|max|min|Pr|sec|sin|sinh|sup|tan|tanh)$/;
const SPACES = { '\u2009': '\\,', '\u2006': '\\,', '\u200A': '\\,', '\u205F': '\\:', '\u2005': '\\:', '\u2004': '\\;', ' ': '\\ ', '\u00A0': '\\ ', '\u2002': '\\enspace ', '\u2003': '\\quad ' };
const ESCAPED = { '#': '\\#', '$': '\\$', '%': '\\%', '&': '', _: '\\_', '{': '\\{', '}': '\\}', '\\': '\\backslash ', '~': '\\sim ', '^': '\\wedge ', '−': '-', '′': '\\prime ', '″': '\\prime\\prime ', '‖': '\\Vert ', '…': '\\dots ', '\u2061': '' };
const FENCES = { '{': '\\{', '}': '\\}', '‖': '\\Vert ', '∥': '\\Vert ', '⟨': '\\langle ', '⟩': '\\rangle ', '〈': '\\langle ', '〉': '\\rangle ', '⌊': '\\lfloor ', '⌋': '\\rfloor ', '⌈': '\\lceil ', '⌉': '\\rceil ', '': '.' };
/** Alphabets of Unicode for mathematics: first and last letter, command. */
const ALPHABETS = [
  [0x1D400, 0x1D433, '\\mathbf'], [0x1D434, 0x1D467, ''], [0x1D468, 0x1D49B, '\\boldsymbol'], [0x1D49C, 0x1D4CF, '\\mathcal'], [0x1D4D0, 0x1D503, '\\mathcal'], [0x1D504, 0x1D537, '\\mathfrak'], [0x1D538, 0x1D56B, '\\mathbb'],
  [0x1D56C, 0x1D59F, '\\mathfrak'], [0x1D5A0, 0x1D5D3, '\\mathsf'], [0x1D5D4, 0x1D607, '\\mathsf'], [0x1D608, 0x1D66F, '\\mathsf'], [0x1D670, 0x1D6A3, '\\mathtt'], [0x1D6A8, 0x1D6E1, '\\mathbf'], [0x1D6E2, 0x1D71B, ''],
  [0x1D71C, 0x1D7CB, '\\boldsymbol'], [0x1D7CE, 0x1D7D7, '\\mathbf'], [0x1D7D8, 0x1D7E1, '\\mathbb'], [0x1D7E2, 0x1D7F5, '\\mathsf'], [0x1D7F6, 0x1D7FF, '\\mathtt'],
];
const OWN = { ℂ: '\\mathbb', ℍ: '\\mathbb', ℕ: '\\mathbb', ℙ: '\\mathbb', ℚ: '\\mathbb', ℝ: '\\mathbb', ℤ: '\\mathbb', ℬ: '\\mathcal', ℰ: '\\mathcal', ℱ: '\\mathcal', ℋ: '\\mathcal', ℐ: '\\mathcal', ℒ: '\\mathcal', ℳ: '\\mathcal', ℛ: '\\mathcal', ℯ: '\\mathcal', ℊ: '\\mathcal', ℴ: '\\mathcal', ℭ: '\\mathfrak', ℌ: '\\mathfrak', ℨ: '\\mathfrak' };
const SCRIPTS = { 'double-struck': '\\mathbb', script: '\\mathcal', fraktur: '\\mathfrak', 'sans-serif': '\\mathsf', monospace: '\\mathtt' };

let signs = null;
/** The commands of the panels by the sign they write. */
function commands(toMathml) {
  if (signs) return signs;
  signs = new Map();
  for (const item of GROUPS.flatMap((g) => g.items)) {
    const tex = (Array.isArray(item) ? item[1] : item).trim();
    if (!/^\\[a-zA-Z]+$/.test(tex)) continue;
    const doc = new DOMParser().parseFromString(toMathml(tex, true), 'application/xml');
    const leaves = [...doc.querySelectorAll('mi, mo')];
    const c = leaves.length === 1 ? leaves[0].textContent : '';
    if ([...c].length === 1 && c > '\x7F' && !NARY[c] && !signs.has(c)) signs.set(c, `${tex} `);
  }
  return signs;
}

export function toLatex(omml, toMathml) {
  const table = commands(toMathml);
  const kids = (e) => (e?.elements ?? []).filter((c) => c.type !== 'text');
  const child = (e, name) => kids(e).find((c) => c.name === `m:${name}`);
  const pr = (e) => child(e, `${e.name.slice(2)}Pr`);
  const setting = (e, name, or) => { const c = child(pr(e), name); return c ? c.attributes?.['m:val'] ?? c.attributes?.val ?? '' : or; };
  const flag = (e, name) => { const v = setting(e, name, null); return v !== null && !/^(0|off|false)$/.test(v); };
  const all = (e) => kids(e).map(node).join('');
  const arg = (e, name) => (child(e, name) ? all(child(e, name)) : '').trim();
  const base = (s) => (/^(\\[a-zA-Z]+|[A-Za-z0-9])$/.test(s) ? s : `{${s}}`);
  // A document can hold anything here; what means something to LaTeX must not get into the formula.
  const fence = (c) => FENCES[c] ?? (/^[()[\]|]$/.test(c) ? c : null);

  function letters(s, style, cells = false) {
    if (/[₀-₉]/.test(s)) return s.split(/([₀-₉]+)/).map((part, i) => (i % 2 ? `_{${part.normalize('NFKC')}}` : letters(part, style, cells))).join('');
    let out = '';
    let group = null;
    const flush = () => { if (group) out += `${group.with}{${group.text}}`; group = null; };
    for (const c of s) {
      const code = c.codePointAt(0);
      const range = OWN[c] ? [0, 0, OWN[c]] : ALPHABETS.find(([from, to]) => code >= from && code <= to);
      const plain = range ? c.normalize('NFKC') : c;
      const letter = /[\p{L}\d]/u.test(plain);
      const look = range?.[2] || (letter && !(range && !range[2]) && !(/\d/.test(plain) && style === '\\mathrm') ? style : '');
      const tex = (cells && plain === '&' ? ' & ' : null) ?? SPACES[plain] ?? ESCAPED[plain] ?? table.get(plain) ?? (NARY[plain] ? `${NARY[plain]} ` : plain);
      if (group && group.with !== look) flush();
      if (look) group = { with: look, text: (group?.text ?? '') + tex };
      else out += tex;
    }
    flush();
    return out;
  }

  /** cells: the sign & parts the line, as in equations one below the other. */
  function run(e, cells = false) {
    const s = kids(e).filter((c) => c.name === 'm:t').flatMap((c) => c.elements ?? []).map((t) => t.text ?? '').join('').replace(/\u2061/g, '');
    if (!s) return '';
    const own = child(e, 'rPr');
    const get = (name) => { const c = child(own, name); return c?.attributes?.['m:val'] ?? c?.attributes?.val; };
    const upright = get('sty') === 'p' || child(own, 'nor');
    const word = s.trim();
    if (upright && [...word].every((c) => !OWN[c] && c.codePointAt(0) < 0x1D400) && /^\p{L}{2,}([ \u2006\u2009]\p{L}+)*$/u.test(word)) {
      if (KNOWN.test(word)) return `\\${word} `;
      if (/^lim.(sup|inf)$/u.test(word)) return `\\lim${word.slice(-3)} `;
      if (!child(own, 'nor') || !/[\s]/.test(s)) return `\\operatorname{${word}}`;
    }
    if (child(own, 'nor')) return `\\text{${[...s].map((c) => (/[#$%&_{}]/.test(c) ? `\\${c}` : c === '\\' ? '\\backslash ' : c)).join('')}}`;
    const scr = SCRIPTS[get('scr')];
    return letters(s, scr ?? { p: '\\mathrm', b: '\\mathbf', bi: '\\boldsymbol' }[get('sty')] ?? '', cells);
  }

  const table2 = (m, name) => `\\begin{${name}}${kids(m).filter((r) => r.name === 'm:mr').map((r) => kids(r).filter((c) => c.name === 'm:e').map(all).join(' & ')).join(' \\\\ ')}\\end{${name}}`;

  function brackets(e) {
    const open = setting(e, 'begChr', '(');
    const close = setting(e, 'endChr', ')');
    const parts = kids(e).filter((c) => c.name === 'm:e');
    const inner = parts.length === 1 ? kids(parts[0]).filter((c) => c.name !== 'm:ctrlPr') : [];
    if (inner.length === 1 && inner[0].name === 'm:m') {
      const name = { '()': 'pmatrix', '[]': 'bmatrix', '||': 'vmatrix', '‖‖': 'Vmatrix', '{}': 'Bmatrix', '{': 'cases' }[open + close];
      if (name) return table2(inner[0], name);
    }
    if (inner.length === 1 && inner[0].name === 'm:eqArr' && open === '{' && !close) return `\\begin{cases}${lines(inner[0], 1)}\\end{cases}`;
    if (inner.length === 1 && inner[0].name === 'm:f' && setting(inner[0], 'type') === 'noBar' && open === '(' && close === ')') return `\\binom{${arg(inner[0], 'num')}}{${arg(inner[0], 'den')}}`;
    const between = setting(e, 'sepChr', '|');
    const [left, right] = [fence(open), fence(close)];
    // Only some signs can grow with what is between them.
    if (left === null || right === null) return `${letters(open, '')}${parts.map(all).join(letters(between, ''))}${letters(close, '')}`;
    return `\\left${left}${parts.map(all).join(fence(between) === null ? letters(between, '') : between ? `\\middle${fence(between)}` : '')}\\right${right}`;
  }

  const lines = (e, most = Infinity) => kids(e).filter((c) => c.name === 'm:e').map((line) => {
    let n = 0;
    return kids(line).map((c) => (c.name === 'm:r' ? run(c, true).replace(/ & /g, (sign) => (++n > most ? '' : sign)) : node(c))).join('');
  }).join(' \\\\ ');

  /** Words and signs under which TeX would put an index. Beside them it is written only with this. */
  const LIMITS = /^\\(lim|limsup|liminf|max|min|sup|inf|det|gcd|Pr|sum|prod|coprod|big[a-z]+)$/;
  const beside = (s) => (LIMITS.test(s) ? `${s}\\nolimits` : base(s));

  function limit(e, low) {
    const inner = kids(child(e, 'e'));
    const on = arg(e, 'e');
    const lim = arg(e, 'lim');
    const brace = inner.length === 1 && inner[0].name === 'm:groupChr';
    if (brace || /^\\(lim|limsup|liminf|max|min|sup|inf|det|gcd|Pr)$/.test(on)) return `${on}${low ? '_' : '^'}{${lim}}`;
    if (/^\\(sum|prod|coprod|big[a-z]+|i*int|oi*int)(\\limits[_^]\{.*\})?$/.test(on)) return `${on}${on.includes('\\limits') ? '' : '\\limits'}${low ? '_' : '^'}{${lim}}`;
    return low ? `\\underset{${lim}}{${on}}` : `\\overset{${lim}}{${on}}`;
  }

  function node(e) {
    switch (e.name) {
      case 'm:r': return run(e);
      case 'm:acc': {
        const on = arg(e, 'e');
        const sign = setting(e, 'chr', '\u0302') || '\u0302';
        if (!ACCENTS[sign]) return sign === '\u033F' ? `\\overline{\\overline{${on}}}` : `\\overset{${letters(sign.replace(/\p{M}/gu, ''), '') || '\\cdot '}}{${on}}`;
        const [one, wide] = ACCENTS[sign];
        return `${wide && !/^(\\[a-zA-Z]+|\\[a-zA-Z]+\{([^{}]|\\[a-zA-Z]+ ?)\}|.)$/u.test(on) ? wide : one}{${on}}`;
      }
      case 'm:bar': return `\\${setting(e, 'pos', 'bot') === 'top' ? 'overline' : 'underline'}{${arg(e, 'e')}}`;
      case 'm:d': return brackets(e);
      case 'm:eqArr': return `\\begin{aligned}${lines(e)}\\end{aligned}`;
      case 'm:m': return table2(e, 'matrix');
      case 'm:f': {
        const type = setting(e, 'type');
        if (type === 'noBar') return `\\genfrac{}{}{0pt}{}{${arg(e, 'num')}}{${arg(e, 'den')}}`;
        if (type === 'lin') return `${arg(e, 'num')}/${arg(e, 'den')}`;
        return `\\frac{${arg(e, 'num')}}{${arg(e, 'den')}}`;
      }
      case 'm:func': return `${arg(e, 'fName')} ${arg(e, 'e')}`;
      case 'm:limLow': return limit(e, true);
      case 'm:limUpp': return limit(e, false);
      case 'm:nary': {
        const sign = setting(e, 'chr', '∫') || '∫';
        const low = flag(e, 'subHide') ? '' : arg(e, 'sub');
        const high = flag(e, 'supHide') ? '' : arg(e, 'sup');
        const integral = /[∫-∳⨌]/.test(sign);
        const place = setting(e, 'limLoc', integral ? 'subSup' : 'undOvr') === 'undOvr';
        return `${NARY[sign] ?? table.get(sign) ?? sign}${integral && place && (low || high) ? '\\limits' : ''}${low ? `_{${low}}` : ''}${high ? `^{${high}}` : ''}${low || high ? '' : ' '}${arg(e, 'e')}`;
      }
      case 'm:phant': return flag(e, 'show') || setting(e, 'show', null) === null ? all(child(e, 'e')) : `\\phantom{${arg(e, 'e')}}`;
      case 'm:rad': { const deg = flag(e, 'degHide') ? '' : arg(e, 'deg'); return `\\sqrt${deg ? `[${deg}]` : ''}{${arg(e, 'e')}}`; }
      case 'm:sSub': return `${beside(arg(e, 'e'))}_{${arg(e, 'sub')}}`;
      case 'm:sSup': return `${beside(arg(e, 'e'))}^{${arg(e, 'sup')}}`;
      case 'm:sSubSup': return `${beside(arg(e, 'e'))}_{${arg(e, 'sub')}}^{${arg(e, 'sup')}}`;
      case 'm:sPre': return `{}_{${arg(e, 'sub')}}^{${arg(e, 'sup')}}${arg(e, 'e')}`;
      case 'm:borderBox': {
        const up = flag(e, 'strikeBLTR'); const down = flag(e, 'strikeTLBR');
        const name = up && down ? 'xcancel' : up ? 'cancel' : down ? 'bcancel' : 'boxed';
        return `\\${name}{${arg(e, 'e')}}`;
      }
      case 'm:groupChr': {
        const c = setting(e, 'chr', '⏟');
        const top = setting(e, 'pos', 'bot') === 'top';
        if (c === '⏟' || c === '⏞') return `\\${c === '⏟' ? 'under' : 'over'}brace{${arg(e, 'e')}}`;
        return top ? `\\overset{${letters(c, '')}}{${arg(e, 'e')}}` : `\\underset{${letters(c, '')}}{${arg(e, 'e')}}`;
      }
      case 'm:oMathPara': {
        const each = kids(e).filter((c) => c.name === 'm:oMath').map(all);
        return each.length > 1 ? `\\begin{aligned}${each.join('\\\\')}\\end{aligned}` : each.join('');
      }
      default: return /Pr$/.test(e.name) ? '' : all(e);
    }
  }
  return node(omml).trim();
}
