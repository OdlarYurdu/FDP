// The page inside the app's locked web view. The app calls window.fdp, the page answers through window.app.
import './polyfills.js';
import './memo.js';
import './looks.js';
import { nameAll, ordered, sameBox, whole } from './names.js';
import { SuperDoc } from 'superdoc';
import { createHeadlessToolbar } from 'superdoc/headless-toolbar';
import { installTouch } from './touch.js';
import { guardEquations } from './equations.js';
import { deleting, guardDeleting, isWide } from './editing.js';
import { hasLook, toggleLook } from './styles.js';
import { installFind } from './find.js';
import { darken, fit, place } from './preview.js';

// The only ways out that the rules in index.html and the app's network lock do not cover. Nothing here needs them.
for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'WebTransport']) delete window[name];

window.fdpNameAll = nameAll;
window.fdpOrder = ordered;
window.fdpWhole = whole;
window.fdpSameBox = sameBox;
const DOCX = 'application/vnd.openxmlformats-officedocument.wordprocessingml.document';
const app = window.app ?? { on: (name, value) => console.log(name, value) };
const post = (name, value = null) => app.on(name, JSON.stringify(value));
const params = new URLSearchParams(location.search);
const printing = params.has('print');
// The usual papers with a little room beside them.
if (printing) fit(840);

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
let equations = null;
let finder = null;
let tables = null;
let pages = 0;
let ready = false;
/** What went wrong while the document was being saved. SuperDoc then returns the file as it was before. */
let failure = null;
let saving = false;
/** Changes since the page was loaded, so that the app knows which of them a saved file has. */
let changes = 0;

const report = (error) => post('error', String(error?.message ?? error ?? 'unknown'));
window.addEventListener('error', (e) => post('problem', String(e.message)));
window.addEventListener('unhandledrejection', (e) => {
  post('problem', String(e.reason?.message ?? e.reason));
  // SuperDoc says nothing else about a file that it cannot read, and would never be ready.
  if (doc && !ready && !refused) setTimeout(() => ready || refused || refuse(() => report(e.reason)), 4000);
});

/** The document was not opened. SuperDoc goes on with an empty one, which must not pass for it. */
let refused = false;
function refuse(tell) {
  refused = true;
  tell();
}
/** SuperDoc shows an empty document in the place of one that it could not read, and says nothing. */
let unread = null;
window.fdpUnread = (error) => { unread = error ?? new Error('The document cannot be read'); };
const PASSWORD = { DOCX_PASSWORD_REQUIRED: 'password-required', DOCX_PASSWORD_INVALID: 'password-invalid' };

const LOOKS = ['bold', 'italic', 'underline', 'strikethrough', 'bullet-list', 'numbered-list'];
const VALUES = ['font-size', 'font-family', 'text-color', 'highlight-color', 'text-align', 'linked-style', 'link'];
const STYLES = ['Normal', 'Title', 'Subtitle', 'Heading1', 'Heading2', 'Heading3', 'Heading4', 'Quote'];
const COMMANDS = [...LOOKS, ...VALUES, 'undo', 'redo', 'indent-increase', 'indent-decrease', 'clear-formatting', 'image', 'table-insert',
  'table-add-row-after', 'table-delete-row', 'table-add-column-after', 'table-delete-column', 'table-delete'];

/** The look at the caret, as last told to the app. */
let look = null;

function postState() {
  const all = toolbar.getSnapshot().commands;
  const state = { on: LOOKS.filter((id) => hasLook(touch.editor, id) ?? all[id]?.active), undo: all.undo?.disabled === false, redo: all.redo?.disabled === false };
  for (const id of VALUES) state[id] = all[id]?.value ?? null;
  // The look of a word is known only when the word is finished. Until then it is the one it was begun with.
  // A word that the keyboard has only taken up looks as it does.
  const editor = touch?.editor;
  if (look && editor?.view?.composing && editor.fdpLooks?.busy()) Object.assign(state, look);
  else look = Object.fromEntries(['on', ...VALUES].map((id) => [id, state[id]]));
  state.table = all['table-delete']?.disabled === false;
  state.selected = toolbar.getSnapshot().context?.selectionEmpty === false;
  touch?.update();
  post('state', state);
}

/** Bold and the like in the middle of a word, without a word to the keyboard. */
function toggleInWord(id) {
  const editor = touch?.editor;
  const mark = { bold: 'bold', italic: 'italic', underline: 'underline', strikethrough: 'strike' }[id];
  if (!mark || !editor?.view?.composing || !look) return false;
  const on = look.on.includes(id);
  if (!editor.fdpLooks?.toggle(editor, mark, on)) return false;
  look.on = on ? look.on.filter((l) => l !== id) : [...look.on, id];
  postState();
  return true;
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
  // A narrow page stands in the middle of a wider one further on.
  const start = () => (document.querySelector('.superdoc-page')?.getBoundingClientRect().left ?? 0) + window.scrollX;
  const place = () => window.scrollTo(zoom > whole ? start() + margins.left * zoom / 100 - edge : 0, window.scrollY);
  requestAnimationFrame(() => { place(); requestAnimationFrame(place); });
}

/** How wide the text is where the table with the caret stands. */
function roomForTable() {
  const { $from } = touch.editor.state.selection;
  let depth = $from.depth;
  while (depth > 0 && $from.node(depth).type.name !== 'table') depth--;
  if (!depth) return 0;
  // A table in a cell of another one stays as it is.
  for (let i = depth - 1; i > 0; i--) if ($from.node(i).type.name === 'table') return 0;
  const from = $from.before(depth);
  const near = (f) => Math.abs(f.pmStart - from);
  const lines = touch.view.getPages().flatMap((p) => p.fragments ?? []).filter((f) => f.kind === 'para' && f.width > 0);
  return lines.length ? lines.reduce((a, b) => (near(b) < near(a) ? b : a)).width : 0;
}

let width = window.innerWidth;
document.addEventListener('compositionend', () => setTimeout(() => ready && !printing && postState()));

window.addEventListener('resize', () => {
  // The phone has been turned.
  if (window.innerWidth !== width && touch && !touch.zoomed) fitText();
  width = window.innerWidth;
});

/** Drawing equations takes a large script, so only documents that have some load it. */
let math = null;
const load = (src) => new Promise((done, fail) => {
  const script = document.createElement('script');
  script.src = src;
  script.onload = done;
  script.onerror = () => fail(new Error(`No ${src}`));
  document.head.append(script);
});
const loadMath = () => (math ??= load('math.js'));

/** Drawings of Windows, by their names, as pictures that a page can show. SuperDoc knows only some of what they can have. */
const drawings = new Map();
window.fdpDrawing = (path) => drawings.get(path);
async function redraw() {
  const names = (await (await fetch('drawings')).text()).split('\n').filter(Boolean);
  if (!names.length || drawings.size) return;
  await load('drawings.js');
  for (const [i, name] of names.entries()) {
    try {
      const picture = await window.fdpRedraw(new Uint8Array(await (await fetch(`drawing/${i}`)).arrayBuffer()));
      if (picture) drawings.set(name, { dataUri: `data:image/svg+xml;charset=utf-8,${encodeURIComponent(picture)}`, format: 'svg' });
    } catch (e) {
      post('problem', `${name}: ${e?.message ?? e}`);
    }
  }
}

function changed() {
  if (!ready || printing) return;
  post('changed', ++changes);
  finder?.changed();
}

/** Footnotes, headers and footers have editors of their own, whose changes SuperDoc does not tell. */
let asides = new WeakSet();
function watchAside() {
  const { editor } = touch ?? {};
  if (!editor || editor === doc.activeEditor || asides.has(editor)) return;
  asides.add(editor);
  editor.on('update', ({ transaction } = {}) => { if (transaction?.docChanged !== false) changed(); });
}

async function open(password) {
  try {
    if (await (await fetch('has-math')).text() === '1') await loadMath();
    await redraw();
    const answer = await fetch('document.docx');
    if (!answer.ok) throw new Error('No document');
    const data = new File([await answer.blob()], 'document.docx', { type: DOCX });
    doc?.destroy();
    ready = false;
    unread = null;
    let settle = 0;
    doc = new SuperDoc({
      selector: '#editor', document: data, documentMode: printing ? 'viewing' : 'editing', password: password ?? undefined,
      telemetry: { enabled: false }, user: { name: params.get('author') || 'FDP', email: '' }, fonts, disableContextMenu: true,
      // The app asks for passwords itself.
      modules: { comments: false, surfaces: { passwordPrompt: false }, trackChanges: { visible: false, mode: 'final' } },
      zoom: { initial: 100 },
      layoutEngineOptions: printing ? { virtualization: { enabled: false } } : undefined,
      onReady: () => {
        if (refused) return;
        if (unread) return refuse(() => report(unread));
        ready = true;
        if (!printing) {
          toolbar = createHeadlessToolbar({ superdoc: doc, commands: COMMANDS });
          touch ??= installTouch({ finishWord, doc: () => doc, post, onFormula: editFormula, equations: () => equations });
          tables ??= guardDeleting(touch.editor);
          equations ??= guardEquations(touch.editor, editFormula);
          finder ??= installFind({ touch, post });
          toolbar.subscribe(() => { watchAside(); postState(); });
          postState();
          fitText();
          post('styles', (touch.editor.helpers.linkedStyles?.getStyles() ?? []).map((s) => s.id).filter((id) => STYLES.includes(id)));
        }
        post('ready', pages);
        // Its author allows no changes, and what is typed would simply not appear.
        if (!printing && touch.editor?.isEditable === false) post('locked');
      },
      onPaginationUpdate: ({ totalPages }) => {
        pages = totalPages;
        post('pages', pages);
        if (!printing || refused) return;
        // Fonts and pictures that arrive late move the text again.
        clearTimeout(settle);
        settle = setTimeout(preparePrint, 400);
      },
      onEditorUpdate: ({ editor } = {}) => { if (!asides.has(editor)) changed(); },
      onException: (e) => {
        const locked = PASSWORD[e.code ?? e.error?.code];
        if (saving) failure = e.error;
        else if (ready) report(e.error);
        else if (!refused) refuse(() => (locked ? post('password', locked) : report(e.error)));
      },
      onContentError: (e) => (ready ? report(e.error) : refused || refuse(() => report(e.error))),
    });
  } catch (e) {
    report(e);
  }
}

// ---- Equations, in the form in which SuperDoc keeps XML ----------------------------------------

const element = (name, elements = [], attributes = {}) => ({ type: 'element', name, attributes, elements });
const toJson = (n) => (n.nodeType === Node.TEXT_NODE ? { type: 'text', text: n.data }
  : element(n.nodeName, [...n.childNodes].map(toJson), Object.fromEntries([...n.attributes].map((a) => [a.name, a.value]))));
const letters = (e) => (e.type === 'text' ? e.text : (e.elements ?? []).map(letters).join(''));
const hasAtom = (node) => { let found = false; node.descendants((n) => { if (n.isAtom && !n.isText) found = true; }); return found; };

function firstSize(e) {
  if (e?.name === 'w:sz') return parseFloat(e.attributes?.['w:val']);
  for (const c of e?.elements ?? []) { const v = firstSize(c); if (v) return v; }
  return 0;
}

function setSize(e, half) {
  if (e.name === 'w:rPr') e.elements.push(element('w:sz', [], { 'w:val': String(Math.round(half)) }), element('w:szCs', [], { 'w:val': String(Math.round(half)) }));
  else for (const c of e.elements ?? []) setSize(c, half);
}

/** The place of an equation that was at [at]. The page may have been loaded again meanwhile, from a slightly older copy. */
function placeOf(at, latex) {
  const { doc: text } = touch.editor.state;
  const is = (node) => /^math/.test(node?.type.name) && window.fdpMath.toLatex(node.attrs.originalXml) === latex;
  if (at < text.content.size && is(text.nodeAt(at))) return at;
  let found = null;
  text.descendants((node, pos) => { if ((found == null || Math.abs(pos - at) < Math.abs(found - at)) && is(node)) found = pos; });
  if (found == null) throw new Error('The equation is gone');
  return found;
}

/** Opens the equation at the position [at], with the caret at its end or its beginning. */
async function editFormula(at, start = false) {
  try {
    const node = touch.editor.state.doc.nodeAt(at);
    if (!/^math/.test(node?.type.name)) return;
    await loadMath();
    post('formula', { at, start, latex: window.fdpMath.toLatex(node.attrs.originalXml) });
  } catch (e) {
    post('error', String(e?.message ?? e));
  }
}

/**
 * Takes the word that the keyboard is still composing as it is. A command would otherwise get lost in it.
 * Returns true when the document changed by that, so that the page is about to be drawn again.
 */
function finishWord() {
  const view = ready && !printing && touch?.editor?.view;
  if (!view?.composing) return false;
  const before = view.state.doc;
  // Leaving the field would end the word too, but then some keyboards begin the next one with a capital letter.
  view.dom.dispatchEvent(new Event('fdpfinish'));
  return view.state.doc !== before;
}

/** Takes away what is selected in several paragraphs or cells, before something is put in its place. */
function clearWide() {
  const { view } = touch.editor;
  if (isWide(view.state.selection)) view.dispatch(deleting(view.state));
}

/** What is put in never takes the place of an equation that stands alone and was only touched: it goes behind it. */
function leaveEquation() {
  const { view } = touch.editor;
  const { selection, schema, tr } = view.state;
  if (selection.node?.type.name !== 'mathBlock') return;
  const behind = () => selection.constructor.near(tr.doc.resolve(selection.to), 1);
  // At the end of the document a line has to be made for it.
  if (!behind().$from.parent.inlineContent) tr.insert(selection.to, schema.nodes.paragraph.create());
  view.dispatch(tr.setSelection(behind()));
}

const SLICE = 'application/x-superdoc-slice';
const MEDIA = 'application/x-superdoc-media';
/** What was copied last, with all that SuperDoc knows about it. */
let copied = null;

const CHUNK = 1 << 20;

/** Hands the document to the app in pieces, because one long text could take too much memory. */
async function save(id) {
  try {
    failure = null;
    saving = true;
    const has = changes;
    const blob = await doc.export({ triggerDownload: false, exportType: ['docx'] }).finally(() => { saving = false; });
    if (failure) throw failure;
    const bytes = new Uint8Array(await blob.arrayBuffer());
    for (let at = 0; at < bytes.length; at += CHUNK) {
      const part = bytes.subarray(at, at + CHUNK);
      let text = '';
      for (let i = 0; i < part.length; i += 8192) text += String.fromCharCode.apply(null, part.subarray(i, i + 8192));
      app.data(id, btoa(text));
    }
    post('saved', { id, size: bytes.length, changes: has });
  } catch (e) {
    post('saved', { id, error: String(e?.message ?? e) });
  }
}

window.fdp = {
  open,
  darken,
  place: () => place('.superdoc-page'),
  save,
  /**
   * Like save, for a copy that nobody asked for. It must not finish the word that is being written: the keyboard hears
   * of that too late, and writes the beginning twice or goes on with a capital letter.
   */
  keep: save,
  /** Called when the formula editor opens, so that the finished equation appears at once. */
  prepareMath: () => void loadMath().catch(() => {}),
  run(id, value) {
    if (toggleInWord(id)) return true;
    finishWord();
    const act = () => equations.command(() => toggleLook(touch.editor, id) || toolbar.execute(id, value ?? undefined));
    return /^table-.*column/.test(id) ? tables.columns(act, roomForTable()) : act();
  },
  /** What is selected, for the clipboard of the phone. */
  copy() {
    const { view } = touch.editor;
    const { dom, text } = view.serializeForClipboard(view.state.selection.content());
    // SuperDoc puts everything into the clipboard that HTML has no words for, such as equations.
    const clipboardData = new DataTransfer();
    view.dom.dispatchEvent(new ClipboardEvent('copy', { clipboardData, bubbles: true, cancelable: true }));
    const whole = clipboardData.getData('text/html');
    // The clipboard of the phone takes no more than this. Within the document nothing is lost all the same.
    const html = [whole, dom.innerHTML].find((h) => h && h.length < 200_000) ?? '';
    copied = { from: view.state.doc, html, text, slice: clipboardData.getData(SLICE), media: clipboardData.getData(MEDIA) };
    return { html, text };
  },
  /** Takes away what was copied, once the clipboard has it. */
  removeCopied() {
    const { view } = touch.editor;
    if (copied?.from === view.state.doc) view.dispatch(deleting(view.state));
  },
  paste(html, text) {
    const { view } = touch.editor;
    view.focus();
    const clipboardData = new DataTransfer();
    if (html) clipboardData.setData('text/html', html);
    clipboardData.setData('text/plain', text ?? '');
    if (copied?.slice && copied.text === (text ?? '') && copied.html === (html ?? '')) {
      clipboardData.setData(SLICE, copied.slice);
      if (copied.media) clipboardData.setData(MEDIA, copied.media);
    }
    leaveEquation();
    clearWide();
    const { doc: before, selection: { to } } = view.state;
    view.dom.dispatchEvent(new ClipboardEvent('paste', { clipboardData, bubbles: true, cancelable: true }));
    // After several paragraphs the caret stood in the one behind them.
    const { state } = view;
    const end = state.doc.content.size - (before.content.size - to);
    if (state.doc !== before && state.selection.empty && state.selection.from > end) view.dispatch(state.tr.setSelection(state.selection.constructor.near(state.doc.resolve(end), -1)));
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
      if (!img.width || !img.height) return img.onerror();
      const margins = touch.view.getPages()[0]?.margins ?? { left: 96, right: 96 };
      // 816 px is a page of 8.5 inches, for the moment in which none is drawn.
      const page = (document.querySelector('.superdoc-page')?.getBoundingClientRect().width / doc.getZoom() * 100) || 816;
      leaveEquation();
      clearWide();
      // In a table, not wider than its cell: the other columns would make room for it.
      const { $from } = touch.editor.state.selection;
      let cell = null;
      for (let i = $from.depth; i > 0 && !cell; i--) if (/^table(Cell|Header)$/.test($from.node(i).type.name)) cell = $from.node(i);
      const wide = cell?.attrs.colwidth?.every((w) => w > 0) ? Math.max(24, cell.attrs.colwidth.reduce((a, b) => a + b, 0) - 16)
        // The width of the text here, which is less in columns and more on a page that lies.
        : touch.view.getPages().flatMap((p) => p.fragments ?? []).find((f) => f.kind === 'para' && f.pmStart <= $from.pos && $from.pos <= f.pmEnd)?.width ?? page - margins.left - margins.right;
      const k = Math.min(1, wide / img.width, 600 / img.height);
      // The picture may take the place of an equation that is held with the finger.
      equations.command(() => touch.editor.commands.setImage({ src, alt: '', size: { width: Math.round(img.width * k), height: Math.round(img.height * k) } }));
    };
    img.onerror = () => post('error', 'Unknown picture');
    img.src = src;
  },
  /**
   * Puts an equation at the caret, or in the place of the one at the position [at], which is removed when there is no
   * new one; [original] is how it was. In an empty paragraph it stands by itself and is drawn large, as Word does.
   */
  async addFormula(xml, at, original) {
    try {
      await loadMath();
      const { view } = touch.editor;
      if (at == null) { leaveEquation(); clearWide(); }
      const { state } = view;
      if (at != null && original != null) at = placeOf(at, original);
      const old = at == null ? null : state.doc.nodeAt(at);
      if (at != null && !/^math/.test(old?.type.name)) throw new Error('The equation is gone');
      const tr = state.tr;
      const { constructor: Selection } = state.selection;
      tr.setMeta('fdpMath', true);
      if (!xml) {
        view.dispatch(tr.delete(at, at + old.nodeSize));
        return;
      }
      const math = toJson(new DOMParser().parseFromString(xml, 'application/xml').documentElement);
      const size = old ? firstSize(old.attrs.originalXml) : parseFloat(toolbar.getSnapshot().commands['font-size']?.value) * 2;
      if (size > 0) setSize(math, size);
      const attrs = (whole) => ({ originalXml: whole, textContent: letters(math) });
      if (old) {
        const para = old.attrs.originalXml;
        tr.setNodeMarkup(at, null, { ...old.attrs, ...attrs(para.name === 'm:oMathPara' ? { ...para, elements: [...para.elements.filter((e) => e.name !== 'm:oMath'), math] } : math) });
        // The caret goes on behind the equation.
        view.dispatch(tr.setSelection(Selection.near(tr.doc.resolve(at + old.nodeSize), 1)));
        return;
      }
      tr.deleteSelection();
      let { $from } = tr.selection;
      const paragraph = $from.node($from.depth - ($from.parent.type.name === 'run' ? 1 : 0));
      const alone = paragraph.textContent === '' && !hasAtom(paragraph);
      let pos = $from.pos;
      if ($from.parent.type.name === 'run') {
        // Equations stand between the runs of a paragraph, not in them.
        if ($from.parentOffset === 0) pos = $from.before();
        else if ($from.parentOffset === $from.parent.content.size) pos = $from.after();
        else { tr.split(pos, 1); pos += 1; }
      }
      const side = { center: 'center', right: 'right' }[toolbar.getSnapshot().commands['text-align']?.value] ?? 'left';
      const whole = alone ? element('m:oMathPara', [element('m:oMathParaPr', [element('m:jc', [], { 'm:val': side })]), math], { 'xmlns:m': math.attributes['xmlns:m'] }) : math;
      tr.insert(pos, state.schema.nodes.mathInline.create(attrs(whole)));
      tr.setSelection(Selection.near(tr.doc.resolve(pos + 1), 1));
      view.dispatch(tr.scrollIntoView());
      view.focus();
    } catch (e) {
      post('error', String(e?.message ?? e));
    }
  },
  selectAll() { touch.editor.commands.selectAll(); touch.update(); },
  find(text, how) { finder.find(text, how); },
  findStep(by) { finder.step(by); },
  replaceFound(text) { finder.replace(text); },
  replaceAllFound(text) { finder.replaceAll(text); },
  endFind() { finder?.end(); },
  get touch() { return touch; },
};
for (const name of ['prepareMath', 'save', 'copy', 'removeCopied', 'paste', 'setStyle', 'addImage', 'addFormula', 'selectAll', 'find', 'replaceFound', 'replaceAllFound']) {
  const act = window.fdp[name];
  window.fdp[name] = function (...args) { finishWord(); return equations ? equations.command(() => act.apply(this, args)) : act.apply(this, args); };
}
post('loaded');
