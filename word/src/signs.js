// Signs, numbers and other small things that the renderer of presentations leaves out. Called from the corrections in build.mjs.
import { meaning } from './drawings.js';

/** What the letters of the sign fonts of Windows mean, as far as presentations use them. */
const pick = (text) => Object.fromEntries(text.trim().split(/\s+/).map((p) => [[...p][0], [...p].slice(1).join('')]));
const SIGNS = {
  wingdings: pick('l● m❍ n■ o□ p❐ q❑ r❒ s⬧ t⧫ u◆ v❖ w⬥ x⌧ y⍓ z⌘ §▪ ¨◻ ª✦ «★ ¡○ ¤◉ ¢⚬ Ø➢ Ù⮙ Ú⮚ Û⮘ à→ ß← á↑ â↓ ã↖ ä↗ å↙ æ↘ è➔ ç🡨 ð⇨ ï⇦ ñ⇧ ò⇩ ó⬄ ô⇳ õ⬀ û✗ ü✓ ý☒ þ☑ J☺ K😐 L☹ (☎ )✆ *✉ ?✍ !✏ "✂ E☜ F☞ G☝ H☟ I🖐 A✌ C👍 D👎 M💣 N☠ S❄ T✞ R☼ Q✈ 6⌛ 7⌨ &📖 $👓 4🗎 1📂 0📁 2🗋 Z☪ Y✡ X✠ {❀ |❁ €⓪ ①① v❖ ¬✴ ¯✹ ®✵'),
  'wingdings 2': pick('P✓ O✗ R☑ S☒ Q☒ T☒ —● ˜● £■ ¢■ ¡▫ Ÿ• ž▪ ê★ ì★ *🖑'),
  'wingdings 3': pick('}▶ |◀ {▲ …▲ ~▼ u▶ t◀ p▲ q▼ x◥ "→ !← #↑ $↓ Æ↻ ƒ⇧ w▶ v◀'),
  webdings: pick('4▶ 3◀ 5▲ 6▼ <■ =■ g■ n● a✓ r✕ Y♥ ;■ cн'),
};

/** Such fonts also have their signs at U+F020 and up. */
const cp1252 = (n) => (n >= 0x80 && n < 0xa0 ? new TextDecoder('windows-1252').decode(new Uint8Array([n])) : String.fromCharCode(n));
const plain = (c) => {
  const n = c.codePointAt(0);
  return n >= 0xf020 && n <= 0xf0ff ? cp1252(n - 0xf000) : c;
};

/** The sign in front of a point of a list. */
window.fdpSign = (text, font = '') => {
  const name = font.trim().toLowerCase();
  if (name === 'symbol') return [...text].map((c) => meaning(plain(c), 'symbol')).join('');
  const list = SIGNS[name];
  if (list) return [...text].map((c) => list[plain(c)] ?? (/\s/.test(c) ? c : '•')).join('');
  return [...text].map((c) => { const p = plain(c); return p === c ? c : SIGNS.wingdings[p] ?? '•'; }).join('');
};

const SIGN_FONT = /^(wingdings( [23])?|webdings|symbol)$/i;
/** A piece of text with its signs. Letters that the lists do not know stay as they are. */
window.fdpRun = (run) => {
  if (!run.text || run.math) return run;
  const face = (n) => run.properties?.child(n).attr('typeface') ?? '';
  const latin = face('latin');
  const sym = face('sym');
  const font = (SIGN_FONT.test(latin) ? latin : SIGN_FONT.test(sym) && (run.text.trim().length < 3 || /[\uf000-\uf0ff]/.test(run.text)) ? sym : '').toLowerCase();
  if (!font) return run;
  const text = [...run.text].map((c) => { const p = plain(c); return font === 'symbol' ? meaning(p, 'symbol') : SIGNS[font][p] ?? c; }).join('');
  return text === run.text ? run : { ...run, text };
};

const letters = (n) => String.fromCharCode(97 + (n - 1) % 26).repeat(Math.ceil(n / 26));
const ROMAN = [[1000, 'm'], [900, 'cm'], [500, 'd'], [400, 'cd'], [100, 'c'], [90, 'xc'], [50, 'l'], [40, 'xl'], [10, 'x'], [9, 'ix'], [5, 'v'], [4, 'iv'], [1, 'i']];
const roman = (n) => {
  let s = '';
  for (const [v, t] of ROMAN) while (n >= v) { s += t; n -= v; }
  return s;
};
/** The number of a point in a list, or undefined when the renderer knows better. */
window.fdpNumber = (type, given) => {
  const n = Math.min(Math.max(1, Math.floor(given) || 1), 32767);
  if (/^circleNum/.test(type)) return n <= 20 ? String.fromCodePoint(0x245f + n) : String(n);
  const m = /^(arabic|alphaLc|alphaUc|romanLc|romanUc)(Period|ParenR|ParenBoth|Plain|Minus)$/.exec(type);
  if (!m) return undefined;
  let s = m[1] === 'arabic' ? String(n) : m[1].startsWith('alpha') ? letters(n) : roman(n);
  if (m[1].endsWith('Uc')) s = s.toUpperCase();
  return { Period: `${s}.`, ParenR: `${s})`, ParenBoth: `(${s})`, Plain: s, Minus: `${s}-` }[m[2]];
};

/** Makes one colour of a picture transparent. */
window.fdpClear = (image, color) => {
  const hex = /([0-9a-f]{6})$/i.exec(color ?? '')?.[1];
  if (!hex) return;
  const from = [0, 2, 4].map((i) => parseInt(hex.slice(i, i + 2), 16));
  const work = () => {
    const [w, h] = [image.naturalWidth, image.naturalHeight];
    if (!w || w * h > 16e6) return;
    const canvas = Object.assign(document.createElement('canvas'), { width: w, height: h });
    const pen = canvas.getContext('2d');
    pen.drawImage(image, 0, 0);
    const all = pen.getImageData(0, 0, w, h);
    const d = all.data;
    for (let i = 0; i < d.length; i += 4) {
      if (Math.abs(d[i] - from[0]) < 12 && Math.abs(d[i + 1] - from[1]) < 12 && Math.abs(d[i + 2] - from[2]) < 12) d[i + 3] = 0;
    }
    pen.putImageData(all, 0, 0);
    image.src = canvas.toDataURL();
  };
  if (image.complete && image.naturalWidth) work();
  else image.addEventListener('load', work, { once: true });
};

/** Words on an arch start from its middle; slides.js makes them smaller when they are too long for it. */
window.fdpArch = (path, text, on) => {
  on.style.textAnchor = 'middle';
  text.dataset.arch = '1';
};
