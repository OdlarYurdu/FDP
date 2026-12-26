/**
 * SuperDoc writes elements of Word's extensions into parts whose files do not name them, for example the date into the
 * properties of a document that had none. Such XML cannot be read: Word calls the file damaged. Here every part gets the
 * names it uses.
 */
const OFFICE = 'http://schemas.openxmlformats.org/';
const WORD = 'http://schemas.microsoft.com/office/word/';
const NAMES = {
  w: `${OFFICE}wordprocessingml/2006/main`,
  r: `${OFFICE}officeDocument/2006/relationships`,
  m: `${OFFICE}officeDocument/2006/math`,
  mc: `${OFFICE}markup-compatibility/2006`,
  wp: `${OFFICE}drawingml/2006/wordprocessingDrawing`,
  a: `${OFFICE}drawingml/2006/main`,
  pic: `${OFFICE}drawingml/2006/picture`,
  cp: `${OFFICE}package/2006/metadata/core-properties`,
  vt: `${OFFICE}officeDocument/2006/docPropsVTypes`,
  dc: 'http://purl.org/dc/elements/1.1/',
  dcterms: 'http://purl.org/dc/terms/',
  xsi: 'http://www.w3.org/2001/XMLSchema-instance',
  v: 'urn:schemas-microsoft-com:vml',
  o: 'urn:schemas-microsoft-com:office:office',
  w10: 'urn:schemas-microsoft-com:office:word',
  wps: `${WORD}2010/wordprocessingShape`,
  wpg: `${WORD}2010/wordprocessingGroup`,
};
/** What older programs may pass over. */
const NEWER = {
  w14: `${WORD}2010/wordml`,
  wp14: `${WORD}2010/wordprocessingDrawing`,
  w15: `${WORD}2012/wordml`,
  w16cex: `${WORD}2018/wordml/cex`,
  w16cid: `${WORD}2016/wordml/cid`,
  w16: `${WORD}2018/wordml`,
  w16du: `${WORD}2023/wordml/word16du`,
  w16sdtdh: `${WORD}2020/wordml/sdtdatahash`,
  w16se: `${WORD}2015/wordml/symex`,
};

export function named(xml) {
  const root = /<(?![?!])(?:"[^"]*"|'[^']*'|[^>"'])+>/.exec(xml);
  if (!root) return xml;
  const has = (prefix) => new RegExp(`\\sxmlns:${prefix}\\s*=`).test(root[0]);
  const used = new Set();
  for (const [tag] of xml.slice(root.index).matchAll(/<(?:"[^"]*"|'[^']*'|[^>"'])+>/g)) {
    for (const [, prefix] of tag.replace(/"[^"]*"|'[^']*'/g, '""').matchAll(/[<\s]([\w.-]+):/g)) used.add(prefix);
  }
  const missing = [...used].filter((p) => (NAMES[p] || NEWER[p]) && !has(p));
  if (!missing.length) return xml;
  const newer = missing.filter((p) => NEWER[p]);
  if (newer.length && !missing.includes('mc') && !has('mc')) missing.push('mc');
  let start = root[0].replace(/\s*\/?>$/, '');
  for (const p of missing) start += ` xmlns:${p}="${NAMES[p] ?? NEWER[p]}"`;
  if (newer.length) {
    start = /\smc:Ignorable="/.test(start) ? start.replace(/(\smc:Ignorable="[^"]*)"/, `$1 ${newer.join(' ')}"`) : `${start} mc:Ignorable="${newer.join(' ')}"`;
  }
  return xml.slice(0, root.index) + start + /\s*\/?>$/.exec(root[0])[0] + xml.slice(root.index + root[0].length);
}

/** What no file may hold. It comes with text that is pasted, and nothing could open the document any more. */
const allowed = (xml) => xml.replace(/[\0-\x08\x0B\x0C\x0E-\x1F\uFFFE\uFFFF]/g, '');

/** The parts of a file by their paths. Those that are to be removed are null. */
export const nameAll = (parts) => Object.fromEntries(Object.entries(parts).map(([path, xml]) => [path, typeof xml === 'string' && /\.(xml|rels)$/.test(path) ? named(allowed(xml).replace(/<(\/?)w:(comment\w+)Kept\b/g, '<$1w:$2')) : xml]));

const list = (prefix, names) => new Map(names.split(' ').map((n, i) => [`${prefix}:${n}`, i]));
const picture = list('wp', 'simplePos positionH positionV extent effectExtent wrapNone wrapSquare wrapTight wrapThrough wrapTopAndBottom docPr cNvGraphicFramePr').set('a:graphic', 20);
const borders = list('w', 'top start left bottom end right insideH insideV tl2br tr2bl between bar');
const ORDER = {
  'wp:inline': picture,
  'wp:anchor': picture,
  'a:xfrm': list('a', 'off ext chOff chExt'),
  'w:numPr': list('w', 'ilvl numId numberingChange ins'),
  'w:p': list('w', 'pPr'),
  'w:tr': list('w', 'tblPrEx trPr'),
  'w:pPr': list('w', 'pStyle keepNext keepLines pageBreakBefore framePr widowControl numPr suppressLineNumbers pBdr shd tabs suppressAutoHyphens kinsoku wordWrap overflowPunct topLinePunct autoSpaceDE autoSpaceDN bidi adjustRightInd snapToGrid spacing ind contextualSpacing mirrorIndents suppressOverlap jc textDirection textAlignment textboxTightWrap outlineLvl divId cnfStyle rPr sectPr pPrChange'),
  'w:tblPr': list('w', 'tblStyle tblpPr tblOverlap bidiVisual tblStyleRowBandSize tblStyleColBandSize tblW jc tblCellSpacing tblInd tblBorders shd tblLayout tblCellMar tblLook tblCaption tblDescription tblPrChange'),
  'w:tcPr': list('w', 'cnfStyle tcW gridSpan hMerge vMerge tcBorders shd noWrap tcMar textDirection tcFitText vAlign hideMark headers cellIns cellDel cellMerge tcPrChange'),
  'w:tblBorders': borders,
  'w:tcBorders': borders,
  'w:tblCellMar': borders,
  'w:tcMar': borders,
};

const holdsText = (e) => (e?.name === 'w:t' ? e.elements?.some((t) => /\S/.test(t.text ?? '')) : /^w:(r|hyperlink|ins)$/.test(e?.name) && e.elements?.some(holdsText)) ?? false;

/**
 * Word reads these parts only in one order. SuperDoc puts some of them at the end. An equation that stood alone in its
 * line, and has got words beside it since, is one within the text.
 */
export function ordered(name, elements) {
  if (name === 'w:p' && elements?.some((e) => e?.name === 'm:oMathPara') && elements.some(holdsText)) {
    return elements.flatMap((e) => (e?.name === 'm:oMathPara' ? (e.elements ?? []).filter((m) => m.name === 'm:oMath') : [e]));
  }
  const order = ORDER[name];
  if (!order || !(elements?.length > 1)) return elements;
  /** What a newer version has another form of stands where the form itself would. */
  const kind = (e) => (e?.name === 'mc:AlternateContent' ? e.elements?.[0]?.elements?.[0]?.name : e?.name);
  const place = (e) => order.get(kind(e)) ?? 99;
  return elements.every((e, i) => !i || place(elements[i - 1]) <= place(e)) ? elements : [...elements].sort((a, b) => place(a) - place(b));
}

const HOLDS = /^w:(document|body|sectPr|sdtPr|sdtContent|tr|tc|styles|numbering|settings)$/;
const AROUND = /^w:(sdt|customXml|smartTag)$/;
/** What stands in a table or a row, also when controls or marks of other programs are around it. */
const within = (e) => (e.name === 'w:sdt' ? e.elements?.find((c) => c.name === 'w:sdtContent')?.elements : e.elements) ?? [];
const has = (e, name) => within(e).some((c) => c.name === name || AROUND.test(c.name) && has(c, name));
/** A control right around a cell is known to SuperDoc and stays. */
const isKnown = (e, name) => name === 'w:tc' && e.name === 'w:sdt' && within(e).every((c) => !AROUND.test(c.name));
const inner = (list, name) => list.flatMap((e) => (AROUND.test(e.name) && has(e, name) && !isKnown(e, name) ? inner(within(e), name) : [e]));
/** SuperDoc takes for granted that these parts of a file have something in them, and leaves out rows and cells within others. */
export function whole(e) {
  if (!e.name) begin(e.elements?.find((c) => c.type === 'element'));
  if (e.name === 'w:tbl') columns(e);
  if (HOLDS.test(e.name)) e.elements ??= [];
  if (e.name === 'w:tbl' && e.elements) e.elements = inner(e.elements, 'w:tr').filter((c) => c.name !== 'w:tr' || c.elements?.length);
  if (e.name === 'w:tr') e.elements = inner(e.elements, 'w:tc');
  if (e.name === 'w:tc' && !e.elements.some((c) => /^w:(p|tbl|sdt|customXml)$/.test(c.name))) e.elements.push({ type: 'element', name: 'w:p', elements: [] });
  // Without a paragraph there is no page and no place to write.
  if (e.name === 'w:body' && !e.elements.some((c) => /^w:(p|tbl|sdt|customXml)$/.test(c.name))) e.elements.unshift({ type: 'element', name: 'w:p', elements: [] });
  e.elements?.forEach(whole);
  return e;
}

const MARKUP = `${OFFICE}markup-compatibility/2006`;
/** What SuperDoc would not show, or would lose. */
function begin(root) {
  if (!root) return;
  // Word 2008 for Mac calls the markup of newer versions "ve". Both names on one element are too many.
  const others = Object.keys(root.attributes ?? {}).filter((k) => /^xmlns:/.test(k) && k !== 'xmlns:mc' && root.attributes[k] === MARKUP).map((k) => k.slice(6));
  if (others.length) {
    const other = new RegExp(`^(${others.join('|')}):`);
    const rename = (e) => {
      e.name = e.name?.replace(other, 'mc:');
      for (const [k, v] of Object.entries(e.attributes ?? {})) if (other.test(k)) {
        const to = k.replace(other, 'mc:');
        e.attributes[to] = e.attributes[to] ? `${e.attributes[to]} ${v}` : v;
        delete e.attributes[k];
      }
      e.elements?.forEach(rename);
    };
    rename(root);
    for (const o of others) delete root.attributes[`xmlns:${o}`];
    root.attributes['xmlns:mc'] = MARKUP;
  }
  if (!/^w:(document|hdr|ftr|footnotes|endnotes)$/.test(root.name)) return;
  // A comment on no words at all goes through the editor under a name it does not know, see nameAll.
  const words = new Set();
  const open = new Map();
  let letters = 0;
  const count = (e) => {
    const id = e.attributes?.['w:id'];
    if (e.type === 'text') letters += String(e.text ?? '').trim().length;
    if (e.name === 'w:commentRangeStart') open.set(id, letters);
    if (e.name === 'w:commentRangeEnd' && letters > (open.get(id) ?? letters)) words.add(id);
    e.elements?.forEach(count);
  };
  count(root);
  // Text that was moved is deleted text in one place and inserted text in the other.
  const walk = (e, deleted) => {
    if (!e.elements) return;
    e.elements = e.elements.filter((c) => !/^w:move(From|To)Range(Start|End)$/.test(c.name));
    // Around whole paragraphs Word sets the marks of a comment between them, where SuperDoc does not look.
    if (e.name !== 'w:p' && e.elements.some((c) => c.name === 'w:p')) for (const c of e.elements.filter((c) => /^w:commentRange(Start|End)$/.test(c.name))) {
      const at = e.elements.indexOf(c);
      const next = e.elements.slice(at + 1).find((p) => p.name === 'w:p');
      const last = e.elements.slice(0, at).reverse().find((p) => p.name === 'w:p');
      const start = c.name === 'w:commentRangeStart';
      const home = start ? next ?? last : last ?? next;
      if (!home) continue;
      e.elements.splice(at, 1);
      home.elements ??= [];
      if (home === next) home.elements.splice(home.elements[0]?.name === 'w:pPr' ? 1 : 0, 0, c); else home.elements.push(c);
    }
    for (const c of e.elements) {
      if (c.name === 'w:moveTo') c.name = 'w:ins';
      if (c.name === 'w:moveFrom') c.name = 'w:del';
      const gone = deleted || c.name === 'w:del';
      if (gone && c.name === 'w:t') c.name = 'w:delText';
      if (gone && c.name === 'w:instrText') c.name = 'w:delInstrText';
      if (/^w:comment(Reference|RangeStart|RangeEnd)$/.test(c.name) && !words.has(c.attributes?.['w:id'])) c.name += 'Kept';
      walk(c, gone);
    }
  };
  walk(root, false);
}

/** A row with more cells than the table has columns lost those cells. */
function columns(table) {
  const grid = table.elements?.find((c) => c.name === 'w:tblGrid');
  if (!grid?.elements?.length) return;
  const get = (e, name) => e?.elements?.find((c) => c.name === name);
  const number = (e, name) => +(get(e, name)?.attributes?.['w:val'] ?? 0) || 0;
  let has = grid.elements.filter((c) => c.name === 'w:gridCol').length;
  for (const row of table.elements) {
    if (row.name !== 'w:tr') continue;
    let at = number(get(row, 'w:trPr'), 'w:gridBefore');
    for (const e of row.elements ?? []) {
      const cell = e.name === 'w:sdt' ? within(e).find((c) => c.name === 'w:tc') : e.name === 'w:tc' ? e : null;
      if (!cell) continue;
      const span = Math.max(1, number(get(cell, 'w:tcPr'), 'w:gridSpan'));
      const width = get(get(cell, 'w:tcPr'), 'w:tcW')?.attributes;
      const twips = width && (width['w:type'] ?? 'dxa') === 'dxa' ? +width['w:w'] || 0 : 0;
      for (at += span; has < at; has++) grid.elements.push({ type: 'element', name: 'w:gridCol', attributes: { 'w:w': String(Math.max(60, Math.round((twips || 1440 * span) / span))) } });
    }
  }
}

/** Whether a text box with a table or a control in it still has the words it had. SuperDoc makes lines out of such. */
export function sameBox(box, now) {
  const words = (e) => (e.name === 'w:t' ? (e.elements ?? []).map((t) => t.text ?? '').join('') : (e.elements ?? []).map(words).join(''));
  const bare = (e) => words(e).replace(/\[\[sdspace\]\]|\s/g, '');
  const holds = (e) => /^w:(tbl|sdt)$/.test(e.name) || (e.elements ?? []).some(holds);
  return holds(box) && bare(box) === bare({ elements: now });
}
