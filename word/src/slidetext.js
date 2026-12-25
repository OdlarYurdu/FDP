// The text of one shape as one string, and back into the runs of the file. Everything that is not text stays as it is.

/** Stands for what cannot be typed, like an equation in the line. */
export const THING = '\uFFFC';

const parts = (e, name) => [...e.children].filter((c) => c.localName === name);
const part = (e, name) => parts(e, name)[0] ?? null;

/** Every letter with the element it is from. Lines end with what makes them end: a break, or the paragraph that follows. */
function letters(body) {
  const all = [];
  parts(body, 'p').forEach((p, i) => {
    if (i) all.push({ c: '\n', p });
    for (const e of p.children) {
      if (e.localName === 'pPr' || e.localName === 'endParaRPr') continue;
      if (e.localName === 'br') all.push({ c: '\n', e, whole: true });
      else if (e.localName === 'r' || e.localName === 'fld') for (const c of (part(e, 't')?.textContent ?? '').replace(/[\r\n\v\uFFFC]/g, ' ')) for (const half of c.split('')) all.push({ c: half, e });
      else all.push({ c: THING, e, whole: true });
    }
  });
  return all;
}

export const read = (body) => letters(body).map((l) => l.c).join('');

/** What a file may hold, with one sign for the end of a line. */
const clean = (text) => text.replace(/\r\n?|[\u2028\u2029\v]/g, '\n').replace(/[\0-\x08\x0C\x0E-\x1F\uFFFE\uFFFF]/g, '');

function make(like, name, look) {
  const e = like.ownerDocument.createElementNS(like.namespaceURI, like.prefix ? `${like.prefix}:${name}` : name);
  if (look) {
    for (const a of look.attributes) if (!a.name.startsWith('xmlns')) e.setAttributeNS(a.namespaceURI, a.name, a.value);
    for (const c of look.childNodes) e.append(c.cloneNode(true));
  }
  return e;
}

/** Gives [body] the text. Letters that stay keep their looks; new ones look like those before them. Returns false when it has that text already. */
export function write(body, wanted) {
  const old = letters(body);
  const before = old.map((l) => l.c).join('');
  const text = clean(wanted);
  if (text === before) return false;
  let start = 0;
  while (start < text.length && start < before.length && text[start] === before[start]) start++;
  let end = 0;
  while (end < text.length - start && end < before.length - start && text[text.length - 1 - end] === before[before.length - 1 - end]) end++;
  // Never half a sign.
  const half = (s, i) => i > 0 && i < s.length && /[\uD800-\uDBFF]/.test(s[i - 1]) && /[\uDC00-\uDFFF]/.test(s[i]);
  if (half(text, start) || half(before, start)) start--;
  if (half(text, text.length - end) || half(before, before.length - end)) end--;
  let added = text.slice(start, text.length - end);
  // A line begun at the end of another belongs to that one and not to the next.
  while (start > 0 && start + end <= before.length && added.endsWith('\n') && before.length - end === start && before[start - 1] === '\n') {
    start--;
    end++;
    added = `\n${added.slice(0, -1)}`;
  }

  const first = part(body, 'p');
  if (!first) return false;
  // Without a whole line the next one keeps its own look, although it now follows where the other began.
  let next = null;
  if (!added) {
    let [from, to] = [start, before.length - end];
    while (from > 0 && before[from - 1] !== '\n' && before[from - 1] === before[to - 1]) from--, to--;
    if (to > from && old[to - 1].p && (!from || before[from - 1] === '\n')) {
      next = old[to - 1];
      start = from;
      end = before.length - to;
    }
  }
  const head = old.slice(0, start);
  if (next && start) head[start - 1] = next;
  const tail = old.slice(old.length - end);
  // Whose looks new letters take: of what stands before them in the line, else of what follows.
  const near = (list, step) => {
    for (let i = step > 0 ? 0 : list.length - 1; i >= 0 && i < list.length && !(list[i].c === '\n' && list[i].p); i += step) if (!list[i].whole) return list[i].e;
    return null;
  };
  const own = [...head].reverse().find((l) => l.p)?.p ?? first;
  const model = near(head, -1) ?? near(tail, 1) ?? near(old.slice(start), 1);
  const look = (model && part(model, 'rPr')) ?? part(own, 'endParaRPr');
  const run = model?.localName === 'r' ? model : null;
  const fresh = { look };
  const middle = [...added.replaceAll(THING, '')].flatMap((c) => c.split('').map((c) => (c === '\n' ? { c, p: own.cloneNode(false), like: own } : { c, e: run ?? fresh })));

  // One list for each paragraph.
  const lines = [{ p: next && !start ? next.p : first, all: [] }];
  for (const l of [...head, ...middle, ...tail]) {
    if (l.p) {
      if (l.like && part(l.like, 'pPr')) l.p.append(part(l.like, 'pPr').cloneNode(true));
      lines.push({ p: l.p, all: [], look: l.like ? look : null });
    } else lines.at(-1).all.push(l);
  }
  const used = new Set();
  const built = lines.map(({ p, all, look: given }) => {
    const pieces = [];
    for (const l of all) {
      const last = pieces.at(-1);
      if (!l.whole && last && !last.whole && last.e === l.e) last.text += l.c;
      else pieces.push({ e: l.e, whole: l.whole, text: l.c });
    }
    const content = pieces.map(({ e, whole, text }) => {
      if (whole) return e;
      if (e.localName === 'fld' && (part(e, 't')?.textContent ?? '') === text && !used.has(e)) return used.add(e), e;
      const again = e === fresh || e.localName === 'fld' || used.has(e);
      const r = again ? make(p, 'r') : e;
      if (again) {
        const from = e === fresh ? e.look : part(e, 'rPr');
        if (from) r.append(make(p, 'rPr', from));
      }
      used.add(e);
      part(r, 'rPr')?.removeAttribute('err');
      let t = part(r, 't');
      if (!t) r.append(t = make(p, 't'));
      return { r, t, text };
    });
    return { p, content, given };
  });
  // Only now, because the old text was needed up to here. An empty line keeps the looks for what is written next.
  body.append(...built.map(({ p, content, given }) => {
    const close = part(p, 'endParaRPr') ?? ((given ?? look) && !content.length ? make(p, 'endParaRPr', given ?? look) : null);
    for (const e of [...p.childNodes]) if (e.localName !== 'pPr') e.remove();
    for (const c of content) {
      if (c.r) c.t.textContent = c.text;
      p.append(c.r ?? c);
    }
    if (close) p.append(close);
    return p;
  }));
  const kept = new Set(built.map((b) => b.p));
  for (const p of parts(body, 'p')) if (!kept.has(p)) p.remove();
  return true;
}
