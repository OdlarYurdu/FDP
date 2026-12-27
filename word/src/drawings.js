// Drawings of Windows (WMF and EMF), as presentations keep old equations and pictures of other programs. No page can show them.
import { convertMetafileToSvg } from 'emf-converter';
import { putMasked, takeMasked } from './masks.js';

// What the letters of the old font "Symbol" mean, from the space on. The gap in the middle has no letters.
const SYMBOL = [...(" !∀#∃%&∍()∗+,−./0123456789:;<=>?≅ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ[∴]⊥_‾αβχδεφγηιϕκλμνοπθρστυϖωξψζ{|}∼")];
const SYMBOL_HIGH = [...('€ϒ′≤⁄∞ƒ♣♦♥♠↔←↑→↓°±″≥×∝∂•÷≠≡≈…⏐⎯↵ℵℑℜ℘⊗⊕∅∩∪⊃⊇⊄⊂⊆∈∉∠∇®©™∏√⋅¬∧∨⇔⇐⇑⇒⇓◊〈®©™∑⎛⎜⎝⎡⎢⎣⎧⎨⎩⎪ 〉∫⌠⎮⌡⎞⎟⎠⎤⎥⎦⎫⎬⎭')];
const EXTRA = { K: '…', L: '⋯', M: '⋮', O: '⋱', h: 'ℏ', l: 'ℓ', m: '∓', $: '□' };
/** Letters above 127 may have been read as Windows' western letters. */
const WESTERN = '€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008dŽ\u008f\u0090‘’“”•–—˜™š›œ\u009džŸ';

export function meaning(char, family) {
  let code = char.codePointAt(0);
  if (code >= 0xf000 && code <= 0xf0ff) code -= 0xf000;
  if (WESTERN.includes(char)) code = 128 + WESTERN.indexOf(char);
  if (family === 'mt extra') return EXTRA[String.fromCharCode(code)] ?? char;
  if (code >= 32 && code < 127) return SYMBOL[code - 32];
  if (code >= 160 && code < 255) return SYMBOL_HIGH[code - 160];
  return char;
}

const SERIF = /times|roman|serif|cambria|georgia|garamond|symbol|extra|math/i;

/** The drawing as SVG, or null. */
export async function redraw(bytes) {
  const copy = bytes.slice();
  const masked = takeMasked(copy);
  const text = await convertMetafileToSvg(copy.buffer, { timeoutMs: 5000 });
  if (!text) return null;
  const page = new DOMParser().parseFromString(text, 'image/svg+xml');
  if (page.querySelector('parsererror')) return null;
  await putMasked(page, masked);
  for (const part of page.querySelectorAll('[font-family]')) {
    const family = part.getAttribute('font-family').replace(/["']/g, '');
    const low = family.trim().toLowerCase();
    if (low === 'symbol' || low === 'mt extra') part.textContent = [...part.textContent].map((c) => meaning(c, low)).join('');
    // Fonts of the page do not reach into a picture. The phone's own ones do.
    part.setAttribute('font-family', `"${family}", ${SERIF.test(family) ? 'serif' : 'sans-serif'}`);
  }
  return new XMLSerializer().serializeToString(page);
}

export async function drawing(bytes) {
  const text = await redraw(bytes);
  return text && new TextEncoder().encode(text);
}
