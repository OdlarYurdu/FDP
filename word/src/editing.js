// Deleting on phones. Their keyboards tell the browser to delete, without a key, and the browser changes the page by
// itself. Between two letters that is fine. At the start of a paragraph, beside a picture and over several paragraphs
// the editor could not make sense of the outcome: lines were added, looks were lost, cells of a table moved.

const unseen = (node) => /^(bookmark|comment|perm|proof)/.test(node.type.name);
const isCell = (node) => /^table(Cell|Header)$/.test(node.type.name);

/** The position before the nearest node around [at] that is a [what], or -1. */
function around(at, what) {
  for (let i = at.depth; i > 0; i--) if (what(at.node(i))) return at.before(i);
  return -1;
}

const paragraphOf = (at) => around(at, (node) => node.type.name === 'paragraph');

/** Whether more than a part of one paragraph is selected. */
export const isWide = ({ empty, node, $from, $to }) => !empty && !node && ($from.depth === 0 || paragraphOf($from) !== paragraphOf($to));

const crossesCells = (selection) => isWide(selection) && around(selection.$from, isCell) !== around(selection.$to, isCell);

/** Deletes what is selected. Cells of a table that are only partly selected stay where they are and get empty. */
export function deleting(state) {
  const { selection, tr, doc } = state;
  if (!crossesCells(selection)) return tr.deleteSelection().scrollIntoView();
  const { from, to } = selection;
  const parts = [];
  doc.nodesBetween(from, to, (node, pos, parent) => {
    const end = pos + node.nodeSize;
    const text = node.type.name === 'paragraph';
    if (!text && !(pos >= from && end <= to && !isCell(node) && node.type.name !== 'tableRow')) return true;
    const last = parts[parts.length - 1];
    const part = { parent, from: Math.max(from, text ? pos + 1 : pos), to: Math.min(to, text ? end - 1 : end) };
    if (last?.parent === parent) last.to = part.to;
    else parts.push(part);
    return false;
  });
  for (const part of parts.reverse()) if (part.to > part.from) tr.delete(part.from, part.to);
  let { constructor: Selection } = selection;
  while (!Object.prototype.hasOwnProperty.call(Selection, 'jsonID')) Selection = Object.getPrototypeOf(Selection);
  return tr.setSelection(Selection.near(tr.doc.resolve(tr.mapping.map(from, -1)), 1)).scrollIntoView();
}

/** For the moment before a word is written over what is selected, see build.mjs. */
window.fdpClear = (state) => {
  const { selection } = state;
  return !selection.empty && !selection.node && (!selection.$from.depth || !selection.$from.sameParent(selection.$to)) ? deleting(state) : null;
};

/** Whether something other than a letter stands at the caret on this side (-1 or 1): the edge of the paragraph, a picture, a tab. */
function atEdge(state, side) {
  let at = state.selection.$from;
  for (;;) {
    const node = side < 0 ? at.nodeBefore : at.nodeAfter;
    if (node?.isText) return false;
    if (node?.type.name === 'run' && node.content.size) at = state.doc.resolve(at.pos + side);
    else if (node && (node.type.name === 'run' || unseen(node))) at = state.doc.resolve(at.pos + side * node.nodeSize);
    else if (node || !/^run$/.test(at.parent.type.name)) return true;
    else at = state.doc.resolve(side < 0 ? at.before() : at.after());
  }
}

export function guardDeleting(editor) {
  const { constructor: Plugin } = editor.state.plugins[0];
  const columns = (table) => {
    let most = 0;
    table.forEach((row) => { let n = 0; row.forEach((cell) => { n += cell.attrs.colspan ?? 1; }); most = Math.max(most, n); });
    return most;
  };
  let changing = false;

  editor.registerPlugin(new Plugin({
    props: {
      handleDOMEvents: {
        // A keyboard can select and press a key at once, before the editor has heard of the selection.
        keydown(view, event) {
          if (/^(Backspace|Delete|Enter)$/.test(event.key) && !view.composing) view.domObserver.flush();
          return false;
        },
        beforeinput(view, event) {
          const type = event.inputType ?? '';
          if (!event.cancelable || view.composing) return false;
          const { selection } = view.state;
          if (isWide(selection)) {
            const text = type === 'insertText' && event.data && !event.data.includes('\n') ? event.data : null;
            if (!text && !/^delete/.test(type) && !(type === 'insertText' && event.data === '')) return false;
            event.preventDefault();
            const tr = deleting(view.state);
            view.dispatch(text ? tr.insertText(text) : tr);
            return true;
          }
          const side = { deleteContentBackward: -1, deleteContentForward: 1 }[type];
          if (!side || !selection.empty || !atEdge(view.state, side)) return false;
          event.preventDefault();
          const key = side < 0 ? ['Backspace', 8] : ['Delete', 46];
          view.someProp('handleKeyDown', (press) => press(view, new KeyboardEvent('keydown', { key: key[0], code: key[0], keyCode: key[1], bubbles: true, cancelable: true })));
          return true;
        },
      },
      handleKeyDown(view, event) {
        if (!/^(Backspace|Delete|Enter)$/.test(event.key) || !crossesCells(view.state.selection)) return false;
        view.dispatch(deleting(view.state));
        return event.key !== 'Enter';
      },
      handleTextInput(view, from, to, text) {
        if (view.composing || !crossesCells(view.state.selection)) return false;
        view.dispatch(deleting(view.state).insertText(text));
        return true;
      },
    },
    // A table remembers how many columns it had in the file. Those beyond that were left out when it was saved.
    appendTransaction(transactions, before, { doc, tr }) {
      if (!changing || !transactions.some((t) => t.docChanged)) return null;
      doc.descendants((node, pos) => {
        if (node.type.name === 'table' && node.attrs.grid?.length && columns(node) !== node.attrs.grid.length) tr.setNodeMarkup(pos, null, { ...node.attrs, grid: null });
        return !node.isTextblock;
      });
      return tr.docChanged ? tr : null;
    },
  }), (own, others) => [own, ...others]);

  return {
    /** Runs a command that adds or takes away columns. */
    columns(act) {
      changing = true;
      try { return act(); } finally { changing = false; }
    },
  };
}
