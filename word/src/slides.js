// A PowerPoint presentation, laid out for printing: one slide per sheet. See word.js for how the app and the page talk.
import './polyfills.js';
import './signs.js';
import { soft, tidy } from './charts.js';
import { drawing } from './drawings.js';
import { Editing } from './slidesedit.js';
import { darken, fit, place as placeOf } from './preview.js';
import { buildPresentation, parseZip, renderSlide, RECOMMENDED_ZIP_LIMITS } from '@aiden0z/pptx-renderer';

for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'WebTransport']) delete window[name];

const app = window.app ?? { on: (name, value) => console.log(name, value) };
const post = (name, value = null) => app.on(name, JSON.stringify(value));

window.addEventListener('error', (e) => post('problem', String(e.message)));
window.addEventListener('unhandledrejection', (e) => post('problem', String(e.reason?.message ?? e.reason)));

/** A chart that cannot be tidied is drawn as it is. */
window.fdpChart = { soft, tidy: (chart, size) => { try { tidy(chart, size); } catch (e) { post('problem', `Chart: ${e.message}`); } } };

/** Web views before version 109 put the parts of an equation in a row. */
let math;
window.fdpMath = () => {
  if (math === undefined) {
    const probe = document.createElement('div');
    probe.innerHTML = '<math><mfrac><mspace width="9px" height="30px"></mspace><mspace width="9px" height="30px"></mspace></mfrac></math>';
    document.body.append(probe);
    math = probe.firstChild.getBoundingClientRect().height > 55;
    probe.remove();
  }
  return math;
};

window.fdpFilm = (name) => /\.(mp4|m4v|mov|avi|wmv|asf|mpe?g|mpg|mkv|webm|3gp|flv|swf|ogv|ogg|mp3|m4a|aac|wav|wma|aiff?|mid|midi)$/i.test(name);

/** Paper has no films. Their first picture stands for them, with the sign that there is more to it. */
function still(place) {
  for (const film of place.querySelectorAll('video, audio')) {
    if (film.localName === 'video') {
      const box = document.createElement('div');
      box.className = 'film';
      if (film.poster) box.append(Object.assign(new Image(), { src: film.poster }));
      film.replaceWith(box);
    } else film.remove();
  }
}

/** Free fonts with the same letter widths as the ones presentations ask for, or at least close to them. */
const LIKE = {
  Carlito: ['Calibri', 'Calibri Light', 'Aptos', 'Aptos Display', 'Aptos Light', 'Candara', 'Corbel', 'Gill Sans MT', 'Trebuchet MS'],
  Caladea: ['Cambria', 'Constantia'],
  LiberationSans: ['Arial', 'Helvetica', 'Helvetica Neue', 'Verdana', 'Tahoma', 'Segoe UI', 'Segoe UI Light', 'Segoe UI Semibold', 'Century Gothic', 'Franklin Gothic Book', 'Arial Unicode MS'],
  LiberationSerif: ['Times New Roman', 'Times', 'Georgia', 'Garamond', 'Palatino Linotype', 'Book Antiqua'],
  LiberationMono: ['Courier New', 'Courier', 'Consolas', 'Lucida Console'],
};
const LOOKS = [['Regular', '400', 'normal'], ['Bold', '700', 'normal'], ['Italic', '400', 'italic'], ['BoldItalic', '700', 'italic']];
for (const [file, names] of Object.entries(LIKE)) {
  for (const name of names) for (const [look, weight, style] of LOOKS) document.fonts.add(new FontFace(name, `url(fonts/${file}-${look}.ttf)`, { weight, style }));
}

document.fonts.add(new FontFace('Cambria Math', 'url(fonts/STIXTwoMath-Regular.ttf)'));

/** Drawings of Windows become pictures that a page can show, see drawings.js. */
async function redraw(files) {
  const drawings = [...files.media.keys()].filter((name) => /\.(emf|wmf)$/i.test(name));
  if (!drawings.length) return;
  const done = new Set();
  for (const name of drawings) {
    try {
      const picture = await drawing(files.media.get(name));
      if (!picture) continue;
      files.media.set(`${name}.svg`, picture);
      done.add(name.split('/').pop().toLowerCase());
    } catch (e) {
      post('problem', `${name}: ${e?.message ?? e}`);
    }
  }
  for (const rels of [files.slideRels, files.slideLayoutRels, files.slideMasterRels]) {
    for (const [part, text] of rels) {
      rels.set(part, text.replace(/([^"'/]+\.(?:emf|wmf))(?=["'])/gi, (name) => (done.has(name.toLowerCase()) ? `${name}.svg` : name)));
    }
  }
}

/** The text bodies of the file with what the renderer has made of them, for changing them. See slidesedit.js. */
window.fdpBodies = new WeakMap();

/** What can be settled only when everything has its place. */
function settle(place) {
  // PowerPoint lets the last column run over below. A page would begin another one beside it.
  for (const box of place.querySelectorAll('[data-columns]')) {
    const full = box.clientHeight;
    if (box.scrollWidth > box.clientWidth + 2) Object.assign(box.style, { height: 'auto', bottom: 'auto', minHeight: `${full}px`, columnFill: 'balance', overflow: 'visible' });
  }
  for (const text of place.querySelectorAll('[data-arch]')) {
    const arch = document.getElementById(text.firstChild?.getAttribute('href')?.slice(1) ?? '');
    const room = (arch?.getTotalLength?.() ?? 0) * 0.98;
    const long = text.getComputedTextLength();
    if (room > 0 && long > room) text.setAttribute('font-size', `${(parseFloat(text.getAttribute('font-size')) * room) / long}pt`);
  }
}

const ready = (broken = () => {}) => Promise.all([...document.images].map((image) => image.decode().catch(() => broken(image))));

async function open(editing) {
  try {
    const answer = await fetch('document.pptx');
    if (!answer.ok) throw new Error('No document');
    const files = await parseZip(await answer.arrayBuffer(), LIMITS);
    await redraw(files);
    const presentation = buildPresentation(files);
    const { slides } = presentation;
    // Whole pixels, as the app is told: the smallest bit more would spill over to another sheet.
    const [width, height] = [Math.round(presentation.width), Math.round(presentation.height)];
    if (!slides.length) throw new Error('No slides');
    // PowerPoint allows 56 inches at most.
    if (!(width > 0 && height > 0 && width < 10000 && height < 10000)) throw new Error('Bad size of slides');
    // Text is measured while it is laid out.
    await Promise.all(['', 'bold ', 'italic ', 'bold italic '].map((look) => document.fonts.load(`${look}12px Calibri`, 'Əş')));
    const place = document.getElementById('slides');
    const pictures = new Map();
    const waits = [];
    let blank = 0;
    const leaf = (i) => {
      const sheet = document.createElement('div');
      sheet.id = `slide${i + 1}`;
      sheet.className = 'slide';
      sheet.style.width = `${width}px`;
      sheet.style.height = `${height}px`;
      return sheet;
    };
    const render = (slide) => renderSlide(presentation, slide, {
      // Slides can lead to each other. A phone may need its time for the fonts of a presentation.
      onNavigate: () => {}, embeddedFontLimits: { maxProcessingMs: 5000 },
      mediaUrlCache: pictures, externalMedia: 'block', pdfjs: false, onNodeError: (id, e) => post('problem', `${id}: ${e?.message ?? e}`),
    });
    if (editing) {
      const draw = (slide) => {
        const sheet = leaf(slide.index);
        const handle = render(slide);
        sheet.append(handle.element);
        still(sheet);
        return { sheet, handle };
      };
      edit = new Editing({ slides, width, height, place, draw, post });
      post('ready', slides.length);
      return edit.show(Math.min(editing.at ?? 0, slides.length - 1));
    }
    fit(width);
    for (const [i, slide] of slides.entries()) {
      const sheet = leaf(i);
      place.append(sheet);
      // One slide that cannot be drawn must not take the others with it.
      try {
        const handle = render(slide);
        sheet.append(handle.element);
        waits.push(handle.ready);
      } catch (e) {
        blank++;
        post('problem', String(e?.message ?? e));
      }
      // Lets the page breathe, so that a long presentation does not count as hung.
      post('slide', i + 1);
      await new Promise((done) => setTimeout(done));
      // While more slides are made, the first one would not get onto the screen.
      if (i === 0) await Promise.race([isPainted, new Promise((done) => setTimeout(done, 1000))]);
    }
    await Promise.allSettled(waits);
    still(place);
    await document.fonts.ready;
    await ready();
    // Some have been changed meanwhile, see signs.js.
    // Better nothing than the sign of a broken picture, as for TIFF.
    await ready((image) => { image.style.visibility = 'hidden'; });
    settle(place);
    // Before the sizes: the app must not keep a copy in which slides are missing.
    if (blank) post('blank', blank);
    post('print', slides.map(() => [width, height]));
  } catch (e) {
    post('error', String(e?.message ?? e ?? 'unknown'));
  }
}

/** The app has looked at the sizes before, see WordFile. Pictures of slides are often larger than recommended. */
const LIMITS = { ...RECOMMENDED_ZIP_LIMITS, maxEntries: 20000, maxEntryUncompressedBytes: 128 << 20, maxTotalUncompressedBytes: 400 << 20, maxMediaBytes: 400 << 20 };

let edit = null;
let painted;
const isPainted = new Promise((done) => { painted = done; });
window.fdp = {
  open, darken, painted, place: () => placeOf('.slide'), show: (index) => edit?.show(index), write: (id, text) => edit?.write(id, text), step: (by) => edit?.step(by), leave: () => edit?.choose(null),
  undo: () => edit?.undo(), redo: () => edit?.redo(), parts: () => edit?.parts() ?? null,
};
post('loaded');
