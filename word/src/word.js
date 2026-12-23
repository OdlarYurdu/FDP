// The page inside the app's locked web view. The app calls window.fdp, the page answers through window.app.
import './polyfills.js';
import { SuperDoc } from 'superdoc';
import { createHeadlessToolbar } from 'superdoc/headless-toolbar';
import { installTouch } from './touch.js';

// The only ways out that the rules in index.html and the app's network lock do not cover. Nothing here needs them.
for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'WebTransport']) delete window[name];

const DOCX = 'application/vnd.openxmlformats-officedocument.wordprocessingml.document';
const app = window.app ?? { on: (name, value) => console.log(name, value) };
const post = (name, value = null) => app.on(name, JSON.stringify(value));
const params = new URLSearchParams(location.search);
const printing = params.has('print');

// Free fonts with the same letter widths as the ones Word documents ask for.
const face = (family, file) => ({
  family,
  faces: [['Regular', '400', 'normal'], ['Bold', '700', 'normal'], ['Italic', '400', 'italic'], ['BoldItalic', '700', 'italic']]
    .map(([name, weight, style]) => ({ source: `fonts/${file}-${name}.ttf`, weight, style })),
});
const fonts = {
  families: [face('Carlito', 'Carlito'), face('Caladea', 'Caladea'), face('Liberation Sans', 'LiberationSans'), face('Liberation Serif', 'LiberationSerif'), face('Liberation Mono', 'LiberationMono')],
  map: {
    Calibri: 'Carlito', 'Calibri Light': 'Carlito', Aptos: 'Carlito', 'Aptos Display': 'Carlito', Cambria: 'Caladea',
    Arial: 'Liberation Sans', Helvetica: 'Liberation Sans', Verdana: 'Liberation Sans', Tahoma: 'Liberation Sans', 'Segoe UI': 'Liberation Sans',
    'Times New Roman': 'Liberation Serif', Times: 'Liberation Serif', Georgia: 'Liberation Serif', Garamond: 'Liberation Serif',
    'Courier New': 'Liberation Mono', Courier: 'Liberation Mono', Consolas: 'Liberation Mono',
  },
};

let doc = null;
let toolbar = null;
let touch = null;
let pages = 0;
let ready = false;

const report = (error) => post('error', String(error?.message ?? error ?? 'unknown'));
window.addEventListener('error', (e) => post('problem', String(e.message)));
window.addEventListener('unhandledrejection', (e) => post('problem', String(e.reason?.message ?? e.reason)));

const LOOKS = ['bold', 'italic', 'underline', 'strikethrough', 'bullet-list', 'numbered-list'];
const VALUES = ['font-size', 'font-family', 'text-color', 'highlight-color', 'text-align', 'linked-style', 'link'];
const STYLES = ['Normal', 'Title', 'Subtitle', 'Heading1', 'Heading2', 'Heading3', 'Heading4', 'Quote'];
const COMMANDS = [...LOOKS, ...VALUES, 'undo', 'redo', 'indent-increase', 'indent-decrease', 'clear-formatting', 'image', 'table-insert',
  'table-add-row-after', 'table-delete-row', 'table-add-column-after', 'table-delete-column', 'table-delete'];

function postState() {
  const all = toolbar.getSnapshot().commands;
  const state = { on: LOOKS.filter((id) => all[id]?.active), undo: all.undo?.disabled === false, redo: all.redo?.disabled === false };
  for (const id of VALUES) state[id] = all[id]?.value ?? null;
  state.table = all['table-delete']?.disabled === false;
  state.selected = toolbar.getSnapshot().context?.selectionEmpty === false;
  touch?.update();
  post('state', state);
}

/** Every page in the document at its own place, one per sheet, once letters and pictures are there. */
async function preparePrint() {
  await document.fonts.ready;
  await Promise.all([...document.images].map((i) => i.decode().catch(() => {})));
  const sizes = [...document.querySelectorAll('.superdoc-page')].map((p) => [p.offsetWidth, p.offsetHeight]);
  post('print', sizes);
}

/** On a narrow screen the margins of the page are left out of sight, so that the letters get larger. */
function fitText(tries = 60) {
  const page = document.querySelector('.superdoc-page');
  const margins = touch.view?.getPages()[0]?.margins;
  if (!page || !margins) {
    if (tries) requestAnimationFrame(() => fitText(tries - 1));
    return;
  }
  const width = page.getBoundingClientRect().width / doc.getZoom() * 100;
  const edge = 14;
  const whole = window.innerWidth / width * 100;
  const zoom = Math.floor(Math.min(100, Math.max(whole, (window.innerWidth - 2 * edge) / (width - margins.left - margins.right) * 100)));
  doc.setZoom(zoom);
  const place = () => window.scrollTo(zoom > whole ? margins.left * zoom / 100 - edge : 0, window.scrollY);
  requestAnimationFrame(() => { place(); requestAnimationFrame(place); });
}

let width = window.innerWidth;
window.addEventListener('resize', () => {
  // The phone has been turned.
  if (window.innerWidth !== width && touch && !touch.zoomed) fitText();
  width = window.innerWidth;
});

async function open(password) {
  try {
    const answer = await fetch('document.docx');
    if (!answer.ok) throw new Error('No document');
    const data = new File([await answer.blob()], 'document.docx', { type: DOCX });
    doc?.destroy();
    ready = false;
    let settle = 0;
    doc = new SuperDoc({
      selector: '#editor', document: data, documentMode: printing ? 'viewing' : 'editing', password: password ?? undefined,
      telemetry: { enabled: false }, user: { name: params.get('author') || 'FDP', email: '' }, fonts, disableContextMenu: true,
      modules: { comments: false }, trackChanges: { visible: false },
      zoom: { initial: 100 },
      layoutEngineOptions: printing ? { virtualization: { enabled: false } } : undefined,
      onReady: () => {
        ready = true;
        if (!printing) {
          toolbar = createHeadlessToolbar({ superdoc: doc, commands: COMMANDS });
          touch ??= installTouch({ doc: () => doc, post });
          toolbar.subscribe(postState);
          postState();
          fitText();
          post('styles', (touch.editor.helpers.linkedStyles?.getStyles() ?? []).map((s) => s.id).filter((id) => STYLES.includes(id)));
        }
        post('ready', pages);
      },
      onPaginationUpdate: ({ totalPages }) => {
        pages = totalPages;
        post('pages', pages);
        if (!printing) return;
        // Fonts and pictures that arrive late move the text again.
        clearTimeout(settle);
        settle = setTimeout(preparePrint, 400);
      },
      onEditorUpdate: () => ready && !printing && post('changed'),
      onException: (e) => (e.code === 'password-required' || e.code === 'password-invalid' ? post('password', e.code) : report(e.error)),
      onContentError: (e) => report(e.error),
    });
  } catch (e) {
    report(e);
  }
}

const CHUNK = 1 << 20;

window.fdp = {
  open,
  run: (id, value) => toolbar.execute(id, value ?? undefined),
  fitText,
  getZoom: () => doc.getZoom(),
  /** Hands the document to the app in pieces, because one long text could take too much memory. */
  async save(id) {
    try {
      const blob = await doc.export({ triggerDownload: false, exportType: ['docx'] });
      const bytes = new Uint8Array(await blob.arrayBuffer());
      for (let at = 0; at < bytes.length; at += CHUNK) {
        const part = bytes.subarray(at, at + CHUNK);
        let text = '';
        for (let i = 0; i < part.length; i += 8192) text += String.fromCharCode.apply(null, part.subarray(i, i + 8192));
        app.data(id, btoa(text));
      }
      post('saved', { id, size: bytes.length });
    } catch (e) {
      post('saved', { id, error: String(e?.message ?? e) });
    }
  },
  /** What is selected, for the clipboard of the phone. */
  copy() {
    const { view } = touch.editor;
    const slice = view.state.selection.content();
    const { dom, text } = view.serializeForClipboard(slice);
    return { html: dom.innerHTML, text };
  },
  cut() {
    const copied = this.copy();
    const { view } = touch.editor;
    view.dispatch(view.state.tr.deleteSelection().scrollIntoView());
    return copied;
  },
  paste(html, text) {
    const { view } = touch.editor;
    view.focus();
    const clipboardData = new DataTransfer();
    if (html) clipboardData.setData('text/html', html);
    clipboardData.setData('text/plain', text ?? '');
    view.dom.dispatchEvent(new ClipboardEvent('paste', { clipboardData, bubbles: true, cancelable: true }));
  },
  setStyle(id) {
    const { view, commands } = touch.editor;
    view.focus();
    return commands.setStyleById(id);
  },
  /** Puts a picture at the caret, not wider than the text. */
  addImage(data, type) {
    const src = `data:${type};base64,${data}`;
    const img = new Image();
    img.onload = () => {
      const margins = touch.view.getPages()[0]?.margins ?? { left: 96, right: 96 };
      const page = document.querySelector('.superdoc-page').getBoundingClientRect().width / doc.getZoom() * 100;
      const k = Math.min(1, (page - margins.left - margins.right) / img.width, 600 / img.height);
      touch.editor.commands.setImage({ src, alt: '', size: { width: Math.round(img.width * k), height: Math.round(img.height * k) } });
    };
    img.onerror = () => post('error', 'Unknown picture');
    img.src = src;
  },
  selectAll() { touch.editor.commands.selectAll(); touch.update(); },
  get touch() { return touch; },
  get doc() { return doc; },
  get toolbar() { return toolbar; },
};
post('loaded');
