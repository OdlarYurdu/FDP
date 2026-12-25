// Changes the text of slides where it stands. One slide is shown at a time; the app has the field to write in.
import { read, write } from './slidetext.js';

const EMU = 9525;
/** Steps in which PowerPoint makes text smaller to fit: size and how much less there is between the lines. */
const SMALLER = [[100, 0], [90, 10], [80, 10], [70, 20], [62.5, 20], [55, 20], [47.5, 20], [40, 20], [32.5, 20], [25, 20]];
/** Letters that follow each other so fast (ms) are taken back together. */
const TOGETHER = 1200;

const part = (e, name) => [...(e?.children ?? [])].find((c) => c.localName === name) ?? null;

export class Editing {
  /** @param draw draws a slide into a sheet of its own; the promise is for its pictures */
  constructor({ slides, width, height, place, draw, post }) {
    Object.assign(this, { slides, width, height, place, draw, post, at: -1, chosen: null, texts: [], past: [], future: [], changes: 0, changed: new Map() });
    document.documentElement.classList.add('editing');
    addEventListener('resize', () => this.fit());
    let from = null;
    place.addEventListener('touchstart', (e) => { from = e.touches.length === 1 ? { x: e.touches[0].clientX, y: e.touches[0].clientY } : null; }, { passive: true });
    place.addEventListener('touchend', (e) => {
      const [x, y] = from ? [e.changedTouches[0].clientX - from.x, e.changedTouches[0].clientY - from.y] : [0, 0];
      if (Math.abs(x) > 50 && Math.abs(x) > 2 * Math.abs(y)) this.show(this.at - Math.sign(x));
    }, { passive: true });
    place.addEventListener('click', (e) => { e.preventDefault(); this.tap(e.clientX, e.clientY); }, true);
  }

  /** Text boxes of the slide itself. Those of its layout are the same on many slides and are not touched. */
  boxes() {
    return [...this.sheet.querySelectorAll('*')].filter((e) => {
      const xml = e.fdpBody;
      if (xml?.ownerDocument.documentElement.localName !== 'sld') return false;
      // PowerPoint shows the other version of it.
      for (let up = xml.parentElement; up; up = up.parentElement) if (up.localName === 'Fallback') return false;
      return true;
    });
  }

  box(xml) { return this.boxes().find((e) => e.fdpBody === xml) ?? null; }

  show(index) {
    if (index < 0 || index >= this.slides.length) return;
    if (index !== this.at) this.choose(null);
    this.at = index;
    this.redraw();
    this.tell();
  }

  redraw() {
    const { sheet, handle } = this.draw(this.slides[this.at]);
    this.place.replaceChildren(sheet);
    this.handle?.dispose();
    this.handle = handle;
    this.sheet = sheet;
    this.fit();
    for (const e of this.boxes()) e.dataset.text = e.fdpBody === this.chosen ? 'chosen' : '';
  }

  /** The whole slide is seen, in the middle. */
  fit() {
    if (!this.sheet) return;
    const [w, h] = [document.documentElement.clientWidth, innerHeight];
    const k = Math.min((w - 16) / this.width, (h - 16) / this.height);
    if (k > 0) Object.assign(this.sheet.style, { position: 'absolute', transformOrigin: '0 0', left: `${(w - this.width * k) / 2}px`, top: `${(h - this.height * k) / 2}px`, transform: `scale(${k})` });
  }

  /** The smallest box around the finger, or one close to it. */
  tap(x, y) {
    const near = (gap) => this.boxes().map((e) => ({ e, r: e.getBoundingClientRect() }))
      .filter(({ r }) => x >= r.left - gap && x <= r.right + gap && y >= r.top - gap && y <= r.bottom + gap)
      .sort((a, b) => a.r.width * a.r.height - b.r.width * b.r.height)[0]?.e.fdpBody;
    this.choose(near(0) ?? near(12) ?? null);
  }

  choose(xml) {
    if (xml === this.chosen) return;
    this.chosen = xml;
    for (const e of this.sheet ? this.boxes() : []) e.dataset.text = e.fdpBody === xml ? 'chosen' : '';
    this.last = 0;
    this.post('chosen', xml && { id: this.texts.push({ xml, slide: this.at }) - 1, text: read(xml) });
  }

  /** From one text to the next, in the order of the file. */
  step(by) {
    const all = this.boxes().map((e) => e.fdpBody);
    if (all.length) this.choose(all[(all.indexOf(this.chosen) + by + all.length) % all.length]);
  }

  /** @param id what [choose] called the text: meanwhile another one may have been chosen */
  write(id, text) {
    const { xml, slide } = this.texts[id] ?? {};
    if (!xml) return;
    const before = this.picture(xml);
    const roomy = this.fits(xml);
    if (!write(xml, text)) return;
    const now = Date.now();
    if (!(now - this.last < TOGETHER && this.past.at(-1)?.xml === xml)) {
      this.past.push({ slide, xml, before });
      if (this.past.length > 200) this.past.shift();
    }
    this.last = now;
    this.future = [];
    this.touch(xml, slide);
    // The last letters may come when the next slide is there already.
    if (slide === this.at) {
      this.redraw();
      this.settle(xml, roomy);
    }
    this.tell();
  }

  /** The model of the renderer follows the file. */
  touch(xml, slide = this.at) {
    const model = window.fdpBodies.get(xml);
    const fresh = window.fdpParse(xml);
    if (model) {
      Object.assign(model, fresh);
      window.fdpBodies.set(xml, model);
    }
    this.changed.set(this.slides[slide].slidePath, xml.ownerDocument);
    this.changes++;
  }

  /** Whether the letters have the room they need. The renderer makes them smaller by itself where they have not. */
  fits(xml) {
    const e = this.box(xml);
    if (!e || e.closest('td')) return true;
    return e.scrollHeight <= e.clientHeight + 2 && !/scale\(/.test(e.style.transform);
  }

  /** As PowerPoint does it: the shape grows with its text, or the text becomes smaller. */
  settle(xml, roomy) {
    const box = part(xml, 'bodyPr');
    const e = this.box(xml);
    if (!box || !e || e.closest('td') || !e.clientHeight) return;
    if (part(box, 'spAutoFit') && this.grow(xml, e)) return;
    let own = part(box, 'normAutofit');
    if (this.fits(xml) && !(own && own.hasAttribute('fontScale'))) return;
    if (!own) {
      // It ran over before, and whoever made the slide wanted it so.
      if (!roomy) return;
      for (const name of ['noAutofit', 'spAutoFit']) part(box, name)?.remove();
      own = xml.ownerDocument.createElementNS(xml.firstElementChild.namespaceURI, `${xml.firstElementChild.prefix ? `${xml.firstElementChild.prefix}:` : ''}normAutofit`);
      const after = part(box, 'prstTxWarp');
      if (after) after.after(own); else box.prepend(own);
    }
    for (const [size, less] of SMALLER) {
      if (size === 100) {
        own.removeAttribute('fontScale');
        own.removeAttribute('lnSpcReduction');
      } else {
        own.setAttribute('fontScale', String(size * 1000));
        own.setAttribute('lnSpcReduction', String(less * 1000));
      }
      this.touch(xml);
      this.redraw();
      if (this.fits(xml)) return;
    }
  }

  /** Returns false when the shape cannot become higher. */
  grow(xml, e) {
    const shape = xml.parentElement;
    const place = part(part(shape, 'spPr'), 'xfrm');
    const size = part(place, 'ext');
    const from = part(place, 'off');
    if (!size || !from || shape.parentElement?.localName !== 'spTree' || +place.getAttribute('rot')) return false;
    const more = Math.ceil(e.scrollHeight - e.clientHeight);
    if (more <= 2) return true;
    const height = +size.getAttribute('cy') + more * EMU;
    if ((+from.getAttribute('y') + height) / EMU > this.height) return false;
    size.setAttribute('cy', String(height));
    const node = this.slides[this.at].nodes.find((n) => n.source?.element === shape);
    if (node) node.size = { ...node.size, h: height / EMU };
    this.redraw();
    return true;
  }

  /** A copy of the text with what [settle] may change. */
  picture(xml) {
    const size = part(part(part(xml.parentElement, 'spPr'), 'xfrm'), 'ext');
    return { children: [...xml.childNodes].map((c) => c.cloneNode(true)), size, cy: size?.getAttribute('cy') };
  }

  back(from, to) {
    const step = from.pop();
    if (!step) return;
    const { xml, before, slide } = step;
    to.push({ slide, xml, before: this.picture(xml) });
    this.at = slide;
    xml.replaceChildren(...before.children);
    if (before.size) {
      before.size.setAttribute('cy', before.cy);
      const node = this.slides[slide].nodes.find((n) => n.source?.element === xml.parentElement);
      if (node) node.size = { ...node.size, h: before.cy / EMU };
    }
    this.last = 0;
    this.touch(xml);
    this.redraw();
    this.chosen = null;
    this.choose(xml);
    this.tell();
  }

  undo() { this.back(this.past, this.future); }
  redo() { this.back(this.future, this.past); }

  tell() { this.post('state', { slide: this.at, undo: this.past.length > 0, redo: this.future.length > 0, changes: this.changes, texts: this.boxes().length }); }

  /** The parts of the file that are different now. */
  parts() {
    const files = {};
    for (const [path, xml] of this.changed) files[path] = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\r\n${new XMLSerializer().serializeToString(xml.documentElement)}`;
    return { files, changes: this.changes };
  }
}
