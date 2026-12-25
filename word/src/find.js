// Finding words in the document and putting others in their place. The search itself and its marks are SuperDoc's.
const isLetter = (c) => c !== undefined && /[\p{L}\p{N}\p{M}]/u.test(c);

export function installFind({ touch, post }) {
  let query = '';
  let options = {};
  let current = -1;
  let timer = 0;
  const editor = () => touch.editor;
  // SuperDoc has given its search no name of its own.
  const storage = () => Object.values(editor().storage).find((s) => s?.searchIndex);
  const found = () => storage().searchResults ?? [];
  const from = (m) => m.ranges?.[0]?.from ?? m.from;
  const to = (m) => m.ranges?.[m.ranges.length - 1]?.to ?? m.to;

  /** Whether nothing goes on before or behind the match that would make it a part of a longer word. */
  function isWhole(match) {
    const { doc } = editor().state;
    const $from = doc.resolve(from(match));
    let depth = $from.depth;
    while (depth > 0 && !$from.node(depth).isTextblock || $from.node(depth).type.name === 'run') depth--;
    const start = $from.start(depth);
    // Runs stand between the letters, and count as places of their own.
    const before = [...doc.textBetween(start, from(match), '', '\ufffc')].at(-1);
    const end = Math.min(doc.content.size, $from.end(depth));
    const [behind] = to(match) < end ? doc.textBetween(to(match), end, '', '\ufffc') : [];
    return !(isLetter([...query][0]) && isLetter(before)) && !(isLetter([...query].at(-1)) && isLetter(behind));
  }

  function tell() { post('found', { count: found().length, current }); }

  /** Marks everything again; [near] is the place in the document from which on the current match is looked for. */
  function look(near) {
    const e = editor();
    e.commands.setSearchSession(query, { caseSensitive: !!options.matchCase, ignoreDiacritics: !!options.accents, highlight: true, searchModel: 'visible' });
    clearTimeout(timer);
    timer = 0;
    const s = storage();
    if (options.whole) s.searchResults = found().filter(isWhole);
    const next = found().findIndex((m) => from(m) >= near);
    current = found().length ? Math.max(0, next) : -1;
    s.activeMatchIndex = current;
    // Without a change nothing would be drawn again.
    e.view.dispatch(e.state.tr.setMeta('addToHistory', false).setMeta('fdpFind', true));
    tell();
  }

  /** The document has been changed in another way: what was found may stand elsewhere. */
  function renew() {
    clearTimeout(timer);
    timer = 0;
    if (query) look(found()[current] ? from(found()[current]) : 0);
  }

  function show() {
    const match = found()[current];
    if (!match) return;
    const scroll = { block: 'center', ifNeeded: true, suppressSelectionSyncScroll: true };
    if (!touch.view.scrollToPosition?.(from(match), scroll)) Promise.resolve(touch.view.scrollToPositionAsync?.(from(match), scroll)).catch(() => {});
  }

  /** Puts [text] in the place of [match] with the look of its first letter. */
  function put(tr, match, text) {
    const ranges = match.ranges?.length ? match.ranges : [{ from: match.from, to: match.to }];
    for (const r of ranges.slice(1).reverse()) tr.delete(r.from, r.to);
    const [r] = ranges;
    const marks = tr.doc.nodeAt(r.from)?.marks ?? [];
    if (text) tr.replaceWith(r.from, r.to, editor().state.schema.text(text, marks));
    else tr.delete(r.from, r.to);
  }

  return {
    find(text, how) {
      query = text;
      options = how ?? {};
      if (!query) return this.end();
      look(editor().state.selection.from);
      show();
    },
    step(by) {
      if (timer) renew();
      const n = found().length;
      if (!n) return;
      current = (((current + by) % n) + n) % n;
      storage().activeMatchIndex = current;
      const e = editor();
      e.view.dispatch(e.state.tr.setMeta('addToHistory', false).setMeta('fdpFind', true));
      show();
      tell();
    },
    replace(text) {
      if (timer) renew();
      const match = found()[current];
      if (!match) return;
      const { view } = editor();
      const tr = view.state.tr;
      put(tr, match, text);
      view.dispatch(tr);
      look(from(match) + text.length);
      show();
    },
    replaceAll(text) {
      if (timer) renew();
      const all = found();
      if (!all.length) return;
      const { view } = editor();
      const tr = view.state.tr;
      for (const match of [...all].reverse()) put(tr, match, text);
      view.dispatch(tr);
      look(0);
      post('replaced', all.length);
    },
    end() {
      query = '';
      current = -1;
      const e = editor();
      e.commands.clearSearchSession();
      e.view.dispatch(e.state.tr.setMeta('addToHistory', false).setMeta('fdpFind', true));
      tell();
    },
    changed() {
      if (!query) return;
      clearTimeout(timer);
      timer = setTimeout(renew, 400);
    },
  };
}
