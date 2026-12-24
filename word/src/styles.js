// Looks of letters and the styles of paragraphs, where SuperDoc is coarser than Word.

const RAISED = new Set(['subscript', 'superscript']);
const RAISING = new Set(['vertAlign', 'position']);

/**
 * A new style for a paragraph takes over what most of its letters had set for themselves, such as their size. What is
 * special about some of them stays, such as a bold word, and raised and lowered letters always do.
 */
window.fdpRestyle = (tr, pos, paragraph, names) => {
  const pieces = [];
  let all = 0;
  const counts = new Map();
  const count = (key, n) => counts.set(key, (counts.get(key) ?? 0) + n);
  const keyOf = (mark) => `${mark.type.name} ${JSON.stringify(mark.attrs)}`;
  const attrKey = (name, value) => `=${name} ${JSON.stringify(value)}`;
  paragraph.descendants((node, offset) => {
    if (!node.isText) return true;
    const n = node.text.length;
    all += n;
    pieces.push({ node, from: pos + 1 + offset, to: pos + 1 + offset + n });
    for (const mark of node.marks) {
      if (mark.type.name === 'textStyle') for (const [name, value] of Object.entries(mark.attrs)) { if (value != null) count(attrKey(name, value), n); }
      else count(keyOf(mark), n);
    }
    return false;
  });
  const most = (key) => counts.get(key) * 2 > all;
  for (const { node, from, to } of pieces) {
    for (const mark of node.marks) {
      if (!names.has(mark.type.name) || RAISED.has(mark.type.name)) continue;
      if (mark.type.name !== 'textStyle') {
        if (most(keyOf(mark))) tr.removeMark(from, to, mark);
        continue;
      }
      const attrs = { ...mark.attrs };
      for (const [name, value] of Object.entries(attrs)) if (value != null && !RAISING.has(name) && most(attrKey(name, value))) attrs[name] = null;
      if (Object.values(attrs).every((value) => value == null)) tr.removeMark(from, to, mark);
      else if (Object.keys(attrs).some((name) => attrs[name] !== mark.attrs[name])) tr.addMark(from, to, mark.type.create(attrs));
    }
  }
};

const MARKS = {
  bold: ['bold', { value: '0' }], italic: ['italic', { value: '0' }], strikethrough: ['strike', { value: '0' }], underline: ['underline', { underlineType: 'none' }],
};
const isOff = ({ attrs }) => attrs.value === false || /^(0|false|off)$/.test(String(attrs.value ?? '')) || attrs.underlineType === 'none';

/** The selected pieces of text, each with whether the style of its paragraph has this look. Only for several paragraphs. */
function pieces(editor, id) {
  const { state } = editor;
  const { selection } = state;
  const found = [];
  if (selection.empty || selection.node || selection.to - selection.from > 60_000) return found;
  const known = new Map();
  let paragraphs = 0;
  state.doc.nodesBetween(selection.from, selection.to, (node, pos, parent) => {
    if (node.type.name !== 'paragraph') return true;
    const text = [];
    node.descendants((n, offset) => {
      const from = Math.max(selection.from, pos + 1 + offset);
      const to = Math.min(selection.to, pos + 1 + offset + n.nodeSize);
      if (n.isText && to > from) text.push({ node: n, from, to });
    });
    if (!text.length) return false;
    paragraphs++;
    const key = /^table/.test(parent.type.name) ? pos : node.attrs.paragraphProperties?.styleId ?? '';
    if (!known.has(key)) {
      const { constructor: Selection } = Object.getPrototypeOf(selection.constructor).prototype;
      const here = Object.create(state, { selection: { value: Selection.near(state.doc.resolve(text[0].from + 1), 1) }, storedMarks: { value: null } });
      known.set(key, window.fdpStyled(here, editor, MARKS[id][0]));
    }
    for (const piece of text) {
      const mark = piece.node.marks.find((m) => m.type.name === MARKS[id][0]);
      found.push({ ...piece, styled: known.get(key), on: mark ? !isOff(mark) : known.get(key) });
    }
    return false;
  });
  return paragraphs > 1 ? found : [];
}

/** Whether all that is selected in several paragraphs has this look; undefined where SuperDoc knows it itself. */
export function hasLook(editor, id) {
  const all = MARKS[id] ? pieces(editor, id) : [];
  return all.length ? all.every((piece) => piece.on) : undefined;
}

/** Bold and the like for several paragraphs, of which some have it from their style. Returns false for one paragraph. */
export function toggleLook(editor, id) {
  const all = MARKS[id] ? pieces(editor, id) : [];
  if (!all.length) return false;
  const [name, off] = MARKS[id];
  const type = editor.state.schema.marks[name];
  const on = !all.every((piece) => piece.on);
  const { tr } = editor.state;
  for (const { from, to, styled, on: has } of all) {
    if (has === on) continue;
    tr.removeMark(from, to, type);
    if (styled !== on) tr.addMark(from, to, type.create(on ? {} : off));
  }
  editor.view.dispatch(tr);
  return true;
}
