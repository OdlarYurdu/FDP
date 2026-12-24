// Equations are single things to SuperDoc. A tap beside one that stands alone chose it without showing that, and then
// one press of the delete key took the whole equation away, and any letter was written in its place. Here such keys open
// the equation instead, with the caret at the end from which they came. Only one held with the finger is deleted.

const isMath = (node) => /^math/.test(node?.type.name);
const unseen = (node) => /^(bookmark|comment|perm|proof)/.test(node.type.name);

/** The equation right before the caret (side -1) or after it (1). */
function beside(state, side) {
  const { selection } = state;
  if (selection.node) return isMath(selection.node) ? selection.from : null;
  if (!selection.empty) return null;
  let at = selection.$from;
  for (;;) {
    const node = side < 0 ? at.nodeBefore : at.nodeAfter;
    if (isMath(node)) return side < 0 ? at.pos - node.nodeSize : at.pos;
    if (node) {
      if (node.type.name === 'run') at = state.doc.resolve(at.pos + side);
      else if (!node.isText && unseen(node)) at = state.doc.resolve(at.pos + side * node.nodeSize);
      else return null;
      continue;
    }
    if (!at.depth || !/^(run|paragraph)$/.test(at.parent.type.name)) return null;
    const paragraph = at.parent.type.name === 'paragraph';
    at = state.doc.resolve(side < 0 ? at.before() : at.after());
    // Another paragraph is joined to this one as always.
    if (paragraph && !isMath(side < 0 ? at.nodeBefore : at.nodeAfter)) return null;
  }
}

/** The equation that a change takes away, by its place in the text before the change. */
function lost(tr) {
  const inside = (doc, from, to) => {
    const found = [];
    if (to > from) doc.nodesBetween(from, to, (node, pos) => { if (isMath(node) && pos >= from && pos < to) found.push(pos); });
    return found;
  };
  for (let i = 0; i < tr.steps.length; i++) {
    let at = null;
    tr.mapping.maps[i].forEach((from, to, newFrom, newTo) => {
      const old = at == null ? inside(tr.docs[i], from, to) : [];
      if (old.length > inside(tr.docs[i + 1] ?? tr.doc, newFrom, newTo).length) at = old[old.length - 1];
    });
    if (at != null) return tr.mapping.slice(0, i).invert().map(at);
  }
  return null;
}

/** [open] gets the place of an equation and whether the caret belongs to its beginning. */
export function guardEquations(editor, open) {
  let commands = 0;
  let held = null;
  /** When the browser last deleted something that it was not to delete. */
  let refused = -1000;
  const { constructor: Plugin } = editor.state.plugins[0];

  const isHeld = () => held && editor.state.selection === held;

  function press(view, side) {
    const { state } = view;
    if (isHeld()) {
      view.dispatch(state.tr.deleteSelection().setMeta('fdpMath', true).scrollIntoView());
      return true;
    }
    const at = beside(state, side);
    if (at == null) return false;
    const { $from } = state.selection;
    let depth = $from.depth;
    while (depth && $from.node(depth).type.name !== 'paragraph') depth--;
    const paragraph = depth ? $from.node(depth) : null;
    // An empty line beside an equation goes away as any other.
    if (paragraph && !isInside(paragraph) && $from.index(depth - 1) < $from.node(depth - 1).childCount - 1) {
      const start = $from.before(depth);
      const tr = state.tr.delete(start, start + paragraph.nodeSize);
      const near = state.selection.constructor;
      view.dispatch(tr.setSelection(near.near(tr.doc.resolve(start), side)).scrollIntoView());
      return true;
    }
    open(at, side > 0);
    return true;
  }

  /** Whether there is anything to see in a paragraph. */
  function isInside(paragraph) {
    let found = false;
    paragraph.descendants((n) => { if (n.isText || n.isAtom && !unseen(n)) found = true; });
    return found;
  }

  const plugin = new Plugin({
    props: {
      handleDOMEvents: {
        // The browser itself would split the paragraph here, or take the equation out of it.
        beforeinput(view, event) {
          const side = { deleteContentBackward: -1, deleteContentForward: 1 }[event.inputType];
          if (!side || !view.state.selection.empty && !view.state.selection.node || beside(view.state, side) == null) return false;
          const done = press(view, side);
          if (event.cancelable) event.preventDefault();
          else refused = performance.now();
          return done;
        },
      },
      handleKeyDown(view, event) {
        if (event.key === 'Backspace' || event.key === 'Delete') return press(view, event.key === 'Delete' ? 1 : -1);
        const { selection, schema, tr } = view.state;
        if (event.key !== 'Enter' || selection.node?.type.name !== 'mathBlock') return false;
        // A new line below the equation.
        tr.insert(selection.to, schema.nodes.paragraph.create());
        view.dispatch(tr.setSelection(selection.constructor.near(tr.doc.resolve(selection.to + 1), 1)).scrollIntoView());
        return true;
      },
    },
    // Keyboards of phones change the text by themselves, without a key.
    filterTransaction(tr, { selection }) {
      if (!tr.docChanged || commands || !selection.empty && !isMath(selection.node)) return true;
      if (['fdpMath', 'history$', 'uiEvent'].some((name) => tr.getMeta(name) !== undefined)) return true;
      if (performance.now() - refused < 100) {
        refused = -1000;
        return false;
      }
      const at = lost(tr);
      if (at == null) return true;
      queueMicrotask(() => open(at, false));
      return false;
    },
  });
  editor.registerPlugin(plugin, (own, others) => [own, ...others]);

  return {
    /** Runs a command of the app. Those may take equations away. */
    command(act) {
      commands++;
      try { return act(); } finally { commands--; }
    },
    /** Chooses an equation as a whole, for copying and deleting. */
    hold(at) {
      const { view, state } = editor;
      let { constructor: Selection } = state.selection;
      // The class of all selections knows how to make each kind.
      while (!Object.prototype.hasOwnProperty.call(Selection, 'jsonID')) Selection = Object.getPrototypeOf(Selection);
      view.dispatch(state.tr.setSelection(Selection.fromJSON(state.doc, { type: 'node', anchor: at })));
      held = editor.state.selection;
      view.focus();
    },
    /** The place of the equation that is chosen as a whole. */
    get held() { return isHeld() ? held.from : null; },
  };
}
