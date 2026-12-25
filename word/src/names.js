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
export const nameAll = (parts) => Object.fromEntries(Object.entries(parts).map(([path, xml]) => [path, typeof xml === 'string' && /\.(xml|rels)$/.test(path) ? named(allowed(xml)) : xml]));

const list = (prefix, names) => new Map(names.split(' ').map((n, i) => [`${prefix}:${n}`, i]));
const picture = list('wp', 'simplePos positionH positionV extent effectExtent wrapNone wrapSquare wrapTight wrapThrough wrapTopAndBottom docPr cNvGraphicFramePr').set('a:graphic', 20);
const borders = list('w', 'top start left bottom end right insideH insideV tl2br tr2bl between bar');
const ORDER = {
  'wp:inline': picture,
  'wp:anchor': picture,
  'a:xfrm': list('a', 'off ext chOff chExt'),
  'w:numPr': list('w', 'ilvl numId numberingChange ins'),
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
  const place = (e) => order.get(e?.name) ?? 99;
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
  if (HOLDS.test(e.name)) e.elements ??= [];
  if (e.name === 'w:tbl' && e.elements) e.elements = inner(e.elements, 'w:tr').filter((c) => c.name !== 'w:tr' || c.elements?.length);
  if (e.name === 'w:tr') e.elements = inner(e.elements, 'w:tc');
  if (e.name === 'w:tc' && !e.elements.some((c) => /^w:(p|tbl|sdt|customXml)$/.test(c.name))) e.elements.push({ type: 'element', name: 'w:p', elements: [] });
  // Without a paragraph there is no page and no place to write.
  if (e.name === 'w:body' && !e.elements.some((c) => /^w:(p|tbl|sdt|customXml)$/.test(c.name))) e.elements.unshift({ type: 'element', name: 'w:p', elements: [] });
  e.elements?.forEach(whole);
  return e;
}
