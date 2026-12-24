// The formula editor. The app calls window.fdp, the page answers through window.app.
import { MathfieldElement, convertLatexToMarkup } from 'mathlive';
import { GROUPS, NUMBERS, LETTERS, TEXT_LETTERS } from './elements.js';

const { apart, toDrawing, toMathml, toOmml } = window.fdpMath;
for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'WebTransport']) delete window[name];
const app = window.app ?? { on: (name, value) => console.log(name, value) };
const post = (name, value = null) => app.on(name, JSON.stringify(value));
window.addEventListener('error', (e) => post('problem', String(e.message)));
window.addEventListener('unhandledrejection', (e) => post('problem', String(e.reason?.message ?? e.reason)));

MathfieldElement.soundsDirectory = null;
MathfieldElement.plonkSound = null;
MathfieldElement.computeEngine = null;
const field = document.getElementById('field');
const panel = document.getElementById('panel');
const tabs = document.getElementById('tabs');
const title = document.getElementById('name');
let labels = {};
let current = 'numbers';
let capital = false;
let writing = false;

const latex = () => field.getValue('latex-without-placeholders').replace(/\\placeholder(\[[^\]]*\])?\{([^{}]*)\}/g, '$2').replace(/\\middle\{([^{}]*)\}/g, '\\middle$1').trim();
const show = (tex, style = 'math') => convertLatexToMarkup(tex, { defaultMode: style });

/** What the formula was after each change. The editor counts several changes of one kind as one and forgets how it began. */
let past = [];
let now = -1;
let busy = false;
/** Whether a finger has just moved the formula. Then it must not jump back to the caret. */
let still = false;

function state() {
  if (busy) return;
  const value = field.getValue();
  if (past[now]?.value !== value) {
    past = [...past.slice(Math.max(0, now - 300), now + 1), { value, model: field._mathfield.model.getState() }];
    now = past.length - 1;
  }
  const text = latex();
  post('state', { latex: text, empty: !text, undo: now > 0, redo: now < past.length - 1 });
}

function go(step) {
  state();
  if (!past[now + step]) return;
  now += step;
  busy = true;
  try { field._mathfield.model.setState(past[now].model, { silenceNotifications: false, type: step < 0 ? 'undo' : 'redo' }); } finally { busy = false; }
  past[now].value = field.getValue();
  field.focus();
  state();
}

function put(tex) {
  // The key ( writes both brackets, so ) at the end of what is between them only leaves it.
  const { model } = field._mathfield;
  const next = model.at(field.position + 1);
  if (tex === ')' && field.selectionIsCollapsed && next?.type === 'leftright' && next === model.at(field.position).parent) {
    field.position += 1;
    field.focus();
    return;
  }
  if (writing && tex.length === 1) field.insert(tex, { mode: 'text', format: 'latex', focus: false, feedback: false });
  else field.insert(tex, { mode: 'math', format: 'latex', selectionMode: 'placeholder', insertionMode: 'replaceSelection', focus: false, feedback: false });
  field.focus();
}

function key(content, name, act, repeat = false) {
  const b = document.createElement('button');
  // Only the name of the key is read aloud, not each sign of its picture as well.
  b.innerHTML = `<span class="face" aria-hidden="true">${content}</span>`;
  b.setAttribute('aria-label', name.replace(/\\square ?/g, '□'));
  let timer = 0;
  const stop = () => { clearTimeout(timer); timer = 0; };
  // The caret must stay in the formula.
  b.addEventListener('pointerdown', (e) => {
    e.preventDefault();
    if (!repeat) return;
    const again = () => { act(); timer = setTimeout(again, 70); };
    timer = setTimeout(again, 450);
  });
  b.addEventListener('mousedown', (e) => e.preventDefault());
  for (const end of ['pointerup', 'pointercancel', 'pointerleave']) b.addEventListener(end, stop);
  b.addEventListener('contextmenu', (e) => e.preventDefault());
  b.addEventListener('click', () => { act(); });
  return b;
}

const row = (keys) => { const r = document.createElement('div'); r.className = 'row'; r.append(...keys); return r; };

function typing() {
  if (current === 'numbers') return NUMBERS.map((keys) => row(keys.map((k) => { const [icon, tex] = Array.isArray(k) ? k : [k, k]; return key(show(icon), icon, () => put(tex)); })));
  const letters = (writing ? TEXT_LETTERS : LETTERS).map((line) => row([...line].map((c) => {
    const l = capital ? c.toLocaleUpperCase('az') : c;
    const letter = !writing && c === 'i' && capital ? 'I' : l;
    return key(writing ? letter : show(letter), letter, () => { put(letter); if (capital) { capital = false; open('letters'); } });
  })));
  const shift = key('⇧', labels.shift ?? 'Shift', () => { capital = !capital; open('letters'); });
  shift.classList.toggle('lit', capital);
  letters[2].prepend(shift);
  const text = key(labels.text ?? 'Text', labels.text ?? 'Text', () => { writing = !writing; open('letters'); });
  text.classList.toggle('lit', writing);
  letters.push(row([text, ...[',', '.', ':', ';', "'"].map((c) => key(c, c, () => put(c)))]));
  return letters;
}

function open(id) {
  if (id !== 'letters') writing = false;
  const moved = id !== current;
  current = id;
  for (const t of tabs.children) {
    t.setAttribute('aria-selected', String(t.dataset.id === id));
    if (moved && t.dataset.id === id) t.scrollIntoView({ block: 'nearest', inline: 'center', behavior: 'smooth' });
  }
  const group = GROUPS.find((g) => g.id === id);
  panel.className = group ? (group.wide ? `wide ${group.wide}` : '') : 'typing';
  title.textContent = labels[id] ?? '';
  panel.replaceChildren(...(group ? group.items.map((item) => {
    const [icon, tex] = Array.isArray(item) ? item : [item, item + (/\\[a-zA-Z]+$/.test(item) ? ' ' : '')];
    return key(show(icon), icon, () => put(tex));
  }) : typing()));
  if (moved) panel.scrollTop = 0;
}

const command = (name) => { field.executeCommand(name); field.focus(); };

/** Deletes one letter or sign. What holds others, such as a matrix or a line above, is entered first and goes when it is empty. */
function erase() {
  const { model } = field._mathfield;
  const remove = () => field.executeCommand('deleteBackward');
  const holds = (atom) => !!atom.children?.some((c) => c.type !== 'first' && c.type !== 'placeholder');
  const solid = (atom) => /^(array|accent|group|overunder)$/.test(atom.type) || /^\\(over|under)line$/.test(atom.command ?? '');
  busy = true;
  const at = model.at(field.position);
  const around = at.parent;
  if (!field.selectionIsCollapsed) remove();
  else if (at.type !== 'first') {
    const word = at.command === '\\operatorname' ? (at.body ?? []).map((c) => c.value ?? '').join('') : '';
    if (solid(at) && holds(at)) field.position -= 1;
    else if (/^\p{L}{2,}$/u.test(word)) {
      // A word of an equation of Word is one sign to the editor. From here on it is letters.
      remove();
      field.insert(`\\text{${word.slice(0, -1)}}`, { format: 'latex', mode: 'math', selectionMode: 'after' });
    } else remove();
  } else if (!around || !solid(around)) remove();
  else if (holds(around)) field.executeCommand('moveToPreviousChar');
  else {
    field.position = model.offsetOf(around);
    remove();
  }
  busy = false;
  field.focus();
  state();
}

function nextPlace() {
  const before = field.position;
  field.executeCommand('moveToNextPlaceholder');
  if (field.position === before && field.selectionIsCollapsed) field.executeCommand('moveAfterParent');
  field.focus();
}

/** A finger that moves over a long formula moves the formula. The editor itself would select with it, and the next key replace all that. */
function scrolling(content) {
  let last = null;
  let far = false;
  let touched = 0;
  let place = null;
  // Two quick taps would choose a whole part, and the next key replace it. A finger only says where the caret goes.
  const settle = (at) => {
    const { model } = field._mathfield;
    const [from, to] = [model.position, model.anchor].sort((a, b) => a - b);
    const box = to - from === 1 && model.at(to).type === 'placeholder';
    if (from !== to && !box) field.position = Math.max(0, at);
    place = field.selection;
  };
  const paper = document.getElementById('paper');
  field.addEventListener('pointerdown', (e) => {
    last = e.pointerType === 'touch' ? { x: e.clientX, y: e.clientY } : null;
    far = false;
    if (!last) return;
    place = null;
    // Asked now: right after a change the editor finds no letters.
    touched = field.getOffsetFromPoint(e.clientX, e.clientY);
    setTimeout(() => place || settle(touched));
  }, true);
  window.addEventListener('pointermove', (e) => {
    if (!last || e.pointerType !== 'touch') return;
    e.stopImmediatePropagation();
    const dx = e.clientX - last.x;
    const dy = e.clientY - last.y;
    if (!far && Math.hypot(dx, dy) < 8) return;
    far = true;
    last = { x: e.clientX, y: e.clientY };
    content.scrollLeft -= dx;
    paper.scrollTop -= dy;
  }, true);
  window.addEventListener('pointercancel', () => { last = null; }, true);
  window.addEventListener('pointerup', (e) => {
    if (!last || e.pointerType !== 'touch') return;
    if (!place) settle(touched);
    last = null;
    // The editor now puts the caret where the finger leaves, and when it finds no letter there, at the very beginning.
    still = far;
    setTimeout(() => {
      if (JSON.stringify(field.selection.ranges) !== JSON.stringify(place.ranges)) field.selection = place;
      setTimeout(() => { still = false; }, 50);
    });
  }, true);
}
const ICONS = {
  left: '<svg viewBox="0 0 24 24"><path d="M15.4 7.4 14 6l-6 6 6 6 1.4-1.4L10.8 12z"/></svg>',
  right: '<svg viewBox="0 0 24 24"><path d="M8.6 16.6 13.2 12 8.6 7.4 10 6l6 6-6 6z"/></svg>',
  next: '<svg viewBox="0 0 24 24"><path d="M11.6 7.4 15.2 11H1v2h14.2l-3.6 3.6L13 18l6-6-6-6zM20 6v12h2V6z"/></svg>',
  space: '<svg viewBox="0 0 24 24"><path d="M18 9v4H6V9H4v6h16V9z"/></svg>',
  erase: '<svg viewBox="0 0 24 24"><path d="M22 3H7c-.7 0-1.2.4-1.6.9L0 12l5.4 8.1c.4.5.9.9 1.6.9h15c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zm-3 12.6L17.6 17 14 13.4 10.4 17 9 15.6 12.6 12 9 8.4 10.4 7 14 10.6 17.6 7 19 8.4 15.4 12z"/></svg>',
};

window.fdp = {
  /** options: latex to start with, or what a new one begins with, whether the caret stands before it, labels for this language, colors by name of the variable. */
  open({ latex: tex = '', start = false, begin = null, labels: words = {}, colors = {} }) {
    labels = words;
    for (const [name, value] of Object.entries(colors)) document.documentElement.style.setProperty(`--${name}`, value);
    field.menuItems = [];
    field.mathVirtualKeyboardPolicy = 'manual';
    field.popoverPolicy = 'off';
    field.environmentPopoverPolicy = 'off';
    field.smartFence = false;
    field.smartMode = false;
    field.inlineShortcuts = {};
    field.addEventListener('input', state);
    const showCaret = () => still || field.shadowRoot?.querySelector('.ML__caret, .ML__text-caret')?.scrollIntoView?.({ block: 'nearest', inline: 'nearest' });
    field.addEventListener('selection-change', showCaret);
    // Only the paper around scrolls up and down.
    const inside = field.shadowRoot?.querySelector('[part=content]');
    inside?.addEventListener('scroll', () => { if (inside.scrollTop) inside.scrollTop = 0; });
    if (inside) scrolling(inside);
    tabs.replaceChildren(...[['numbers', '123'], ['letters', 'abc'], ...GROUPS.map((g) => [g.id, g.icon])].map(([id, icon]) => {
      const t = key(show(icon), labels[id] ?? id, () => open(id));
      t.dataset.id = id;
      t.setAttribute('role', 'tab');
      return t;
    }));
    document.getElementById('keys').replaceChildren(
      key(ICONS.left, labels.left ?? 'Left', () => command('moveToPreviousChar'), true),
      key(ICONS.right, labels.right ?? 'Right', () => command('moveToNextChar'), true),
      key(ICONS.next, labels.next ?? 'Next place', nextPlace),
      key(ICONS.space, labels.space ?? 'Space', () => (writing ? put(' ') : put('\\ '))),
      key(ICONS.erase, labels.erase ?? 'Delete', erase, true),
    );
    open('numbers');
    field.setValue(tex, { silenceNotifications: true });
    // The phone's own keyboard must not come up when the formula is touched.
    field.shadowRoot?.querySelector('[part=keyboard-sink]')?.setAttribute('inputmode', 'none');
    field.focus();
    field.position = start ? 0 : field.lastOffset;
    if (begin && !tex) put(begin);
    past = [];
    now = -1;
    state();
    // The formula gets wider when its letters arrive.
    document.fonts.ready.then(() => setTimeout(showCaret, 100));
    post('ready');
  },
  undo: () => go(-1),
  redo: () => go(1),
  /** Everything the app needs to put the formula on a PDF page or into a Word document. */
  finish(drawn = true) {
    state();
    const text = apart(latex());
    try {
      const omml = toOmml(toMathml(text, true));
      // A Word document draws its equations itself, also with signs that the letters for PDF files do not have.
      post('done', { latex: text, omml, ...(drawn ? toDrawing(text, true) : {}) });
    } catch (e) {
      post('failed', String(e?.message ?? e));
    }
  },
  put, show: open, field, latex, groups: GROUPS, numbers: NUMBERS, toDrawing, toMathml, toOmml: (tex) => toOmml(toMathml(tex, true)),
};
post('loaded');
