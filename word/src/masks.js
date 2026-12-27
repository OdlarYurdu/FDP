// Pictures with holes in old drawings of Windows. They are painted in steps on what is there already: a mask first, then
// the picture, joined bit by bit. The converter knows no ground below the drawing and shows the holes black, so the
// steps are worked out here: what comes out of them on white and on black tells how much of the ground shows through.

const COPY = 0x00cc0020;
const NOTHING = 0x00aa0029;
const STEPS = { 0x008800c6: 'and', 0x00ee0086: 'or', 0x00660046: 'xor' };
/** Settings that may stand between two steps, in WMF and EMF. */
const BETWEEN = { wmf: new Set([0x0102, 0x0107, 0x0201, 0x0209]), emf: new Set([18, 20, 21, 24, 25]) };
const MOST_PIXELS = 16_000_000;

/** The records that paint a picture: where they say how, the picture, its cut and where it goes. */
function* records(view) {
  const size = view.byteLength;
  const long = (at) => view.getInt32(at, true);
  const short = (at) => view.getInt16(at, true);
  if (size > 44 && long(0) === 1 && long(40) === 0x464d4520) {
    for (let at = 0; at + 8 <= size; ) {
      const type = long(at);
      const length = long(at + 4);
      if (length < 8 || at + length > size) return;
      if (type === 81 && length >= 80) {
        yield { type, how: at + 68, head: at + long(at + 48), bits: at + long(at + 56), end: at + length, usage: long(at + 64), cut: [long(at + 32), long(at + 36), long(at + 40), long(at + 44)], to: [long(at + 24), long(at + 28), long(at + 72), long(at + 76)] };
      } else if ((type === 76 && length >= 100) || (type === 77 && length >= 108)) {
        const cut = type === 77 ? [long(at + 100), long(at + 104)] : [];
        yield { type, how: at + 40, head: long(at + 88) ? at + long(at + 84) : 0, bits: at + long(at + 92), end: at + length, usage: long(at + 80), cut: [long(at + 44), long(at + 48), ...cut], to: [long(at + 24), long(at + 28), long(at + 32), long(at + 36)] };
      } else yield { type };
      at += length;
    }
    return;
  }
  for (let at = view.getUint32(0, true) === 0x9ac6cdd7 ? 40 : 18; at + 6 <= size; ) {
    const type = view.getUint16(at + 4, true);
    const length = view.getUint32(at, true) * 2;
    if (length < 6 || at + length > size || !type) return;
    // All numbers stand in the opposite order: height, width, top, left.
    const four = (from) => [short(at + from + 6), short(at + from + 4), short(at + from + 2), short(at + from)];
    if (type === 0x0f43 && length >= 68) yield { type, how: at + 6, head: at + 28, end: at + length, usage: short(at + 10), cut: four(12), to: four(20) };
    else if (type === 0x0b41 && length >= 66) yield { type, how: at + 6, head: at + 26, end: at + length, usage: 0, cut: four(10), to: four(18) };
    else if (type === 0x0940 && length >= 62) yield { type, how: at + 6, head: at + 22, end: at + length, usage: 0, cut: [short(at + 12), short(at + 10)], to: four(14) };
    else if (type === 0x0626 && length >= 14 && view.getUint32(at + 10, true) === 0x43464d57) yield { type, copy: at + 10 };
    else yield { type };
    at += length;
  }
}

/** The picture of a record: its size and a way to its colours. Null when it is of a rare kind or only a part is painted. */
function pictureOf(view, record) {
  const { head, end, usage, cut } = record;
  if (!head || usage || head < 0 || head + 40 > end || view.getUint32(head, true) < 40) return null;
  const width = view.getInt32(head + 4, true);
  const tall = view.getInt32(head + 8, true);
  const height = Math.abs(tall);
  const depth = view.getUint16(head + 14, true);
  if (width < 1 || height < 1 || width * height > MOST_PIXELS || ![1, 4, 8, 24, 32].includes(depth)) return null;
  if (cut[0] || cut[1] || Math.abs(Math.abs(cut[2] ?? width) - width) > 1 || Math.abs(Math.abs(cut[3] ?? height) - height) > 1) return null;
  const table = head + view.getUint32(head, true);
  const colours = view.getUint32(head + 32, true) || (depth <= 8 ? 1 << depth : 0);
  const bits = record.bits ?? table + 4 * colours;
  const row = ((width * depth + 31) >> 5) * 4;
  if (colours > 256 || table + 4 * colours > end || bits < table) return null;
  const picture = { width, height, depth, table, colours, bits, row, isDown: tall < 0 };
  const packing = view.getUint32(head + 16, true);
  if (packing === 1 && depth === 8) picture.unpacked = unpack(view, picture, end);
  else if (packing || bits + row * height > end) return null;
  return picture;
}

/** Bytes that are written as "so many of these", line by line. */
function unpack(view, { width, height, row, bits }, end) {
  const out = new Uint8Array(row * height);
  for (let at = bits, x = 0, y = 0; at + 2 <= end && y < height; at += 2) {
    const [count, value] = [view.getUint8(at), view.getUint8(at + 1)];
    if (count) {
      for (let n = 0; n < count && x < width; n++) out[y * row + x++] = value;
    } else if (value === 0) {
      x = 0;
      y++;
    } else if (value === 1) break;
    else if (value === 2) {
      if (at + 4 > end) break;
      x += view.getUint8(at + 2);
      y += view.getUint8(at + 3);
      at += 2;
    } else {
      for (let n = 0; n < value && x < width && at + 2 + n < end; n++) out[y * row + x++] = view.getUint8(at + 2 + n);
      at += value + (value & 1);
    }
  }
  return out;
}

/** Red, green and blue of all pixels, in as many as [width] and [height] say. */
function pixels(view, p, width, height) {
  const out = new Uint8Array(width * height * 3);
  for (let y = 0, i = 0; y < height; y++) {
    const from = Math.floor((y * p.height) / height);
    const row = (p.unpacked ? 0 : p.bits) + p.row * (p.isDown ? from : p.height - 1 - from);
    for (let x = 0; x < width; x++, i += 3) {
      const at = Math.floor((x * p.width) / width);
      let colour;
      if (p.depth > 8) colour = row + (at * p.depth) / 8;
      else {
        const byte = row + ((at * p.depth) >> 3);
        const left = 8 - p.depth - ((at * p.depth) & 7);
        const n = ((p.unpacked ? p.unpacked[byte] : view.getUint8(byte)) >> left) & ((1 << p.depth) - 1);
        if (n >= p.colours) continue;
        colour = p.table + 4 * n;
      }
      for (let c = 0; c < 3; c++) out[i + c] = view.getUint8(colour + 2 - c);
    }
  }
  return out;
}

/** What a run of steps leaves, with its holes. */
function together(view, steps) {
  const width = Math.max(...steps.map((s) => s.picture.width));
  const height = Math.max(...steps.map((s) => s.picture.height));
  if (width * height > MOST_PIXELS) return null;
  const layers = steps.map((s) => pixels(view, s.picture, width, height));
  // Soft masks are no matter of single bits, though programs paint them like this. Only "xor" cannot do without.
  const isExact = steps.some((s) => s.step === 'xor');
  const on = (ground, i) => layers.reduce((d, layer, n) => {
    const s = layer[i];
    if (isExact) return steps[n].step === 'and' ? d & s : steps[n].step === 'or' ? d | s : d ^ s;
    return steps[n].step === 'and' ? (d * s) / 255 : 255 - ((255 - d) * (255 - s)) / 255;
  }, ground);
  const data = new Uint8ClampedArray(width * height * 4);
  for (let i = 0, o = 0; i < layers[0].length; i += 3, o += 4) {
    const black = [on(0, i), on(0, i + 1), on(0, i + 2)];
    const shows = Math.max(0, Math.min(on(255, i) - black[0], on(255, i + 1) - black[1], on(255, i + 2) - black[2]));
    data[o + 3] = 255 - shows;
    for (let c = 0; c < 3; c++) data[o + c] = shows < 255 ? (black[c] * 255) / (255 - shows) : 0;
  }
  return { width, height, data };
}

const keyOf = (n) => [1 + n, 0xa7, 0x5c];

/** Puts a plain colour in the place of every such picture in [bytes], and returns what belongs there. */
export function takeMasked(bytes) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  if (bytes.length < 60) return [];
  const between = view.getUint32(0, true) === 1 ? BETWEEN.emf : BETWEEN.wmf;
  const runs = [];
  const copies = [];
  let run = [];
  for (const record of records(view)) {
    if (record.copy) copies.push(record.copy);
    if (!record.how && between.has(record.type)) continue;
    const step = record.how && STEPS[view.getUint32(record.how, true)];
    const picture = step && pictureOf(view, record);
    if (!picture) { run = []; continue; }
    if (!run.length || run[0].to.join() !== record.to.join()) runs.push(run = []);
    run.push({ ...record, step, picture });
  }
  const made = [];
  for (const steps of runs) {
    if (steps.length < 2 || made.length === 250) continue;
    const whole = together(view, steps);
    if (!whole) continue;
    const [red, green, blue] = keyOf(made.length);
    const { table, colours, bits, row, height, depth, width } = steps[0].picture;
    const paint = (from, count, size) => { for (let n = 0; n < count; n++) bytes.set([blue, green, red], from + n * size); };
    if (depth <= 8) paint(table, colours, 4);
    else for (let y = 0; y < height; y++) paint(bits + y * row, width, depth / 8);
    steps.forEach((s, n) => view.setUint32(s.how, n ? NOTHING : COPY, true));
    made.push(whole);
  }
  // Such a drawing may have itself in it once more as an EMF, which the converter would take instead.
  if (made.length) for (const at of copies) view.setUint32(at, 0, true);
  return made;
}

/** Puts the pictures of [takeMasked] where their colours are in the drawing. */
export async function putMasked(page, made) {
  if (!made.length) return;
  for (const image of page.querySelectorAll('image')) {
    const href = image.getAttribute('href') ?? '';
    if (!href.startsWith('data:image/png;base64,')) continue;
    const picture = await createImageBitmap(new Blob([Uint8Array.from(atob(href.slice(href.indexOf(',') + 1)), (c) => c.charCodeAt(0))], { type: 'image/png' })).catch(() => null);
    if (!picture) continue;
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 1;
    const one = canvas.getContext('2d', { willReadFrequently: true });
    one.drawImage(picture, picture.width >> 1, picture.height >> 1, 1, 1, 0, 0, 1, 1);
    picture.close();
    const found = made.findIndex((_, n) => keyOf(n).join() === [...one.getImageData(0, 0, 1, 1).data.slice(0, 3)].join());
    if (found < 0) continue;
    const { width, height, data } = made[found];
    canvas.width = width;
    canvas.height = height;
    canvas.getContext('2d').putImageData(new ImageData(data, width, height), 0, 0);
    image.setAttribute('href', canvas.toDataURL('image/png'));
  }
}
