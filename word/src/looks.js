// A keyboard may write a whole word anew with each letter, also a word that is partly bold. The browser then gives
// all of it the look of its beginning, and a look just chosen for the next letters is forgotten. So the document from
// before the word is kept, and when the word is finished every letter gets back the look it had or was meant to have.
// Until then the text that the keyboard writes in stays as the browser made it: whatever changes there in the middle of a
// word makes a keyboard give the word up, and begin again with a capital letter or write it twice. Only what is drawn on
// the page and written to a file has the right looks at once.

const LOOKS = new Set(['bold', 'italic', 'underline', 'strike', 'textStyle', 'highlight']);
const looksOf = (marks) => marks.filter((m) => LOOKS.has(m.type.name));
const linkOf = (marks) => marks.find((m) => m.type.name === 'link') ?? null;
// Remarks and changes that somebody else is to look at.
const notesOf = (marks) => marks.filter((m) => /^(comment|track)/.test(m.type.name));
const same = (a, b) => a.length === b.length && a.every((m) => b.some((n) => n.eq(m)));

/** The paragraph at the caret: where it starts, how long it is, and its letters. */
function paragraph(doc, pos) {
  const at = doc.resolve(Math.min(pos, doc.content.size));
  let depth = at.depth;
  while (depth > 0 && at.node(depth).type.name !== 'paragraph') depth--;
  if (!depth) return null;
  const start = at.start(depth);
  const letters = [];
  at.node(depth).descendants((node, offset) => {
    // By whole signs: half of an emoji must never get a look of its own.
    if (node.isText) { let i = 0; for (const c of node.text) { letters.push({ c, pos: start + offset + i, looks: looksOf(node.marks), link: linkOf(node.marks), notes: notesOf(node.marks) }); i += c.length; } }
    else if (node.isLeaf) letters.push({ c: '\ufffc', pos: start + offset, looks: null });
  });
  return { start, size: at.node(depth).content.size, rest: doc.content.size - at.node(depth).content.size, letters };
}

function createLooks() {
  let chosen = null; // the look for the next letters: { marks, pos }
  let before = null; // the paragraph before the word that is being written

  let shown = null; // the document with the right looks, for one state

  /** Whether the look for the next letters has to be told to the editor again. */
  check.waits = () => !!chosen;

  /** Whether letters are on their way whose look the text does not show yet. */
  check.busy = () => !!chosen || !!before && !before.opening;

  /** The document as it is meant to look, also while a word is being written. */
  check.shown = (state) => {
    if (!before || before.opening) return state.doc;
    if (shown?.of !== state.doc) shown = { of: state.doc, doc: restore(before, state)?.doc ?? state.doc };
    return shown.doc;
  };

  /**
   * Turns bold and the like on or off for the letters that follow in the word that is being written. The keyboard must
   * not notice. Returns false when the editor has to do it, and the word has to be finished for that.
   */
  check.toggle = (editor, name, on) => {
    const { state } = editor;
    const { selection } = state;
    const type = state.schema.marks[name];
    if (!selection.empty || !type) return false;
    const now = paragraph(check.shown(state), selection.from);
    if (!now) return false;
    const marks = (before ? before.chosen : chosen?.marks) ?? [...now.letters].reverse().find((l) => l.pos < selection.from)?.looks;
    if (!marks) return false;
    // As the editor does it: what the style of the paragraph turns on has to be turned off by a mark that says so.
    const off = name === 'underline' ? { underlineType: 'none' } : { value: '0' };
    const mark = marks.find((m) => m.type === type);
    const never = !!mark && Object.entries(off).every(([k, v]) => mark.attrs[k] === v || k === 'value' && mark.attrs[k] === false);
    const styled = window.fdpStyled(state, editor, name);
    if ((mark ? !never : styled) !== on) return false;
    const next = marks.filter((m) => m.type !== type);
    if (on && styled) next.push(type.create(off));
    else if (!on && !never) next.push(type.create());
    if (before) before = { ...now, chosen: next, told: true };
    else chosen = { marks: next, pos: selection.from, since: 0, untold: true };
    return true;
  };

  return check;

  /** For every change; returns a transaction when something has to be put right. */
  function check(transactions, oldState, newState, composing) {
    const changed = transactions.some((t) => t.docChanged);
    const { selection, storedMarks } = newState;
    // Selected text goes a moment before the word that is written over it begins.
    const opening = changed && !composing && transactions.some((t) => t.getMeta('fdpCompose'));
    if ((composing || opening) && changed) {
      if (!before) {
        const p = paragraph(oldState.doc, oldState.selection.from);
        const late = chosen?.since && Date.now() - chosen.since > 300;
        before = p && { ...p, chosen: (late ? null : chosen?.marks) ?? oldState.storedMarks, opening: opening && Date.now() };
      } else if (composing) before.opening = false;
      chosen = null;
      return null;
    }
    // The word that was to begin has not come.
    if (!composing && before?.opening && Date.now() - before.opening > 1000) before = null;
    // A key can end the word without any sign, and its letter comes before the editor has been told the look again.
    if (!composing && !before && changed && chosen?.untold) {
      const p = paragraph(oldState.doc, oldState.selection.from);
      before = p && { ...p, chosen: chosen.marks, told: true };
    }
    if (!composing && before && !before.opening) {
      const old = before;
      before = null;
      const tr = restore(old, newState);
      if (tr) return tr;
    }
    if (storedMarks) chosen = selection.empty ? { marks: storedMarks, pos: selection.from } : null;
    else if (changed || !chosen || chosen.pos < selection.from || chosen.pos > selection.to) chosen = null;
    // A keyboard may select the word at the caret just before it writes it anew. A person takes longer.
    else if (!selection.empty) chosen.since ??= Date.now();
    else if (chosen.since && Date.now() - chosen.since > 300) chosen = null;
    // Setting the look now would end the word that the keyboard has just taken.
    else if (composing) Object.assign(chosen, { since: 0, untold: true });
    else return newState.tr.setStoredMarks(chosen.marks);
    return null;
  }

  function restore(old, state) {
    const now = paragraph(state.doc, state.selection.from);
    if (!now || now.start !== old.start || now.rest !== old.rest) return null;
    const a = old.letters;
    const b = now.letters;
    const shorter = Math.min(a.length, b.length);
    let from = 0;
    while (from < shorter && a[from].c === b[from].c) from++;
    let end = 0;
    while (end < shorter && a[a.length - 1 - end].c === b[b.length - 1 - end].c) end++;
    // One of two equal letters is new or gone: the letters alone do not tell which, but it is the one at the caret.
    const behind = b.filter((l) => l.pos >= state.selection.from).length;
    const atCaret = Math.min(end, behind);
    const beforeCaret = Math.min(from, shorter - atCaret);
    end = Math.min(end, shorter - from);
    if (state.selection.empty && beforeCaret + atCaret === from + end) { from = beforeCaret; end = atCaret; }
    // New letters look like the ones they replace, or else like the letter before them.
    const replaced = a.length - end > from ? a[from].looks : null;
    // A picture has no look: behind one, letters look like the nearest ones.
    const near = a[from - 1] && (a.slice(0, from).reverse().find((l) => l.looks) ?? a.slice(from).find((l) => l.looks))?.looks;
    const added = old.chosen ? looksOf(old.chosen) : replaced ?? near;
    const tr = state.tr;
    // A letter within a link belongs to it, one behind it does not.
    const around = a[from - 1]?.link && a[a.length - end]?.link && a[from - 1].link.eq(a[a.length - end].link) ? a[from - 1].link : null;
    b.forEach((letter, i) => {
      const link = i < from ? a[i].link : i >= b.length - end ? a[a.length - b.length + i].link : a.length - end > from ? a[from].link : around;
      const was = i < from ? a[i] : i >= b.length - end ? a[a.length - b.length + i] : null;
      if (letter.notes && was?.notes) for (const m of was.notes) if (!letter.notes.some((n) => n.eq(m))) tr.addMark(letter.pos, letter.pos + letter.c.length, m);
      if (letter.looks && link && !letter.link) tr.addMark(letter.pos, letter.pos + letter.c.length, link);
      const want = i < from ? a[i].looks : i >= b.length - end ? a[a.length - b.length + i].looks : added;
      if (!letter.looks || !want || same(letter.looks, want)) return;
      const to = letter.pos + letter.c.length;
      for (const m of letter.looks) if (!want.some((n) => n.eq(m))) tr.removeMark(letter.pos, to, m);
      for (const m of want) tr.addMark(letter.pos, to, m);
    });
    if (!tr.docChanged && !old.told) return null;
    // Whoever goes on writing goes on in the same look.
    const last = [...b].reverse().find((l) => l.pos < state.selection.from);
    if (state.selection.empty && last && last === b[b.length - end - 1] && added) tr.setStoredMarks([...(state.storedMarks ?? []).filter((m) => !LOOKS.has(m.type.name)), ...added]);
    return tr;
  }
}

window.fdpLooks = createLooks;
