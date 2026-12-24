// SuperDoc walks through the whole document several times for each letter that is typed, which a phone feels from some ten
// pages on. ProseMirror keeps the parts of a document that have not changed as the same objects, so what was found out
// about them once can be remembered. The corrections in build.mjs call these functions.

/** Tells whether a part of the document or anything in it passes the test. */
function holds(test) {
  const known = new WeakMap();
  const look = (node) => {
    let found = known.get(node);
    if (found === undefined) {
      found = test(node);
      for (let i = 0; !found && i < node.childCount; i++) found = look(node.child(i));
      known.set(node, found);
    }
    return found;
  };
  return look;
}

const parts = new WeakMap();

/** The document as JSON. Blocks that have not changed are the same objects as the last time. */
function json(doc) {
  const seen = new Set();
  const whole = { type: doc.type.name };
  // As ProseMirror does it: only when there are any.
  for (const _ in doc.attrs) { whole.attrs = doc.attrs; break; }
  if (doc.content.size) {
    whole.content = [];
    doc.forEach((node) => {
      // The place of a block is looked up by its object, so one that is there twice needs two.
      let part = seen.has(node) ? null : parts.get(node);
      if (!part) {
        part = node.toJSON();
        if (!seen.has(node)) parts.set(node, part);
      }
      seen.add(node);
      whole.content.push(part);
    });
  }
  if (doc.marks.length) whole.marks = doc.marks.map((m) => m.toJSON());
  return whole;
}

/** What has no positions in it. It is shared by all copies and not looked through again. */
const still = new WeakSet();

/** A copy of a laid out table whose text has moved by some positions. */
function moved(value, by) {
  if (value === null || typeof value !== 'object' || still.has(value)) return value;
  const list = Array.isArray(value);
  if (!list && Object.getPrototypeOf(value) !== Object.prototype) return value;
  const copy = list ? new Array(value.length) : {};
  let placed = false;
  for (const key in value) {
    const v = value[key];
    if (!list && (key === 'pmStart' || key === 'pmEnd') && typeof v === 'number') {
      copy[key] = v + by;
      placed = true;
    } else {
      copy[key] = moved(v, by);
      if (copy[key] !== v) placed = true;
    }
  }
  if (placed) return copy;
  still.add(value);
  return value;
}

let tables = new WeakMap();

/** Tables are converted again only when something in them, their style or the numbers of the blocks before them has changed. */
function table(node, { nextBlockId: ids, positions, bookmarks, converterContext, trackedChangesConfig: tracks, enableComments }, convert) {
  const at = positions.get(node)?.start;
  const key = [ids.count(), converterContext?.sectionDirection, tracks?.mode, tracks?.enabled, enableComments].join();
  const old = tables.get(node);
  if (old && old.key === key && at !== undefined) {
    ids.skip(old.ids);
    return moved(old.block, at - old.at);
  }
  const first = ids.count();
  const marks = bookmarks?.size;
  const block = convert();
  // Bookmarks are collected on the way, so a table that has some is always gone through.
  if (block && at !== undefined && bookmarks?.size === marks) tables.set(node, { key, at, ids: ids.count() - first, block: moved(block, 0) });
  return block;
}

const equations = new WeakMap();
const numbers = new Map();

/** Tells equations apart by all that is in them. */
function equation({ ommlJson, textContent, width, height }) {
  let number = ommlJson && equations.get(ommlJson);
  if (ommlJson && number === undefined) {
    const text = JSON.stringify(ommlJson);
    number = numbers.get(text);
    if (number === undefined) numbers.set(text, number = numbers.size);
    equations.set(ommlJson, number);
  }
  return `math:${number ?? textContent}:${width}:${height}`;
}

window.fdpMemo = {
  equation,
  tracked: holds((n) => n.attrs.trackChange != null || n.marks.some((m) => /^track(Insert|Delete|Format)$/.test(m.type.name))),
  marked: holds((n) => n.marks.some((m) => m.type.name === 'aiMark')),
  permits: holds((n) => /^perm(Start|End)/.test(n.type.name)),
  notes: holds((n) => /^(foot|end)noteReference$/.test(n.type.name)),
  fields: holds((n) => n.type.name === 'fieldAnnotation'),
  threads: holds((n) => n.marks.some((m) => /^(commentMark|track(Insert|Delete|Format))$/.test(m.type.name))),
  reformatted: holds((n) => !!n.attrs.paragraphProperties?.change),
  controls: holds((n) => /^structuredContent(Block)?$/.test(n.type.name)),
  json, table, moved,
  forgetTables() { tables = new WeakMap(); },
};
