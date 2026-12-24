// Charts of presentations come closer to the look they have in PowerPoint. The renderer calls this before it draws one.

const list = (v) => (Array.isArray(v) ? v : v ? [v] : []);
const sizeOf = (style, otherwise = 10) => Number(style?.fontSize) || otherwise;
let ruler = null;
const wide = (text, size) => {
  ruler ??= document.createElement('canvas').getContext('2d');
  ruler.font = `${size}px Calibri`;
  return ruler.measureText(String(text)).width;
};
const shown = (part) => !!part && part.show !== false;

/** Lines of a chart are a softer kind of the text's colour. */
export function soft(color) {
  const hex = /^#?([0-9a-f]{6})$/i.exec(color ?? '')?.[1];
  if (!hex) return color;
  const parts = [0, 2, 4].map((i) => parseInt(hex.slice(i, i + 2), 16));
  const dark = parts[0] + parts[1] + parts[2] < 384;
  return `#${parts.map((p) => Math.round(p + ((dark ? 255 : 0) - p) * 0.525).toString(16).padStart(2, '0')).join('')}`;
}

/** Numbers along an axis stand clear of each other. */
function spread(axis, room, across) {
  if (axis.type !== 'value' || axis.axisLabel?.show === false || !(axis.interval > 0) || !(axis.max > axis.min)) return;
  const size = sizeOf(axis.axisLabel);
  const text = (v) => (typeof axis.axisLabel.formatter === 'function' ? axis.axisLabel.formatter(v) : v);
  const need = across ? Math.max(wide(text(axis.max), size), wide(text(axis.min), size)) + size * 0.6 : size * 1.25;
  // Only steps that end at the end of the axis.
  const steps = Math.round((axis.max - axis.min) / axis.interval);
  if (steps * need <= room) return;
  // Nobody wants a million steps, but a damaged file can ask for them.
  if (steps < 10000) for (let n = 2; n <= steps; n++) {
    if (steps % n || (steps / n) * need > room) continue;
    axis.interval *= n;
    return;
  }
  axis.axisLabel.hideOverlap = true;
}

/** Names along the lower edge are broken into lines, or turned when that does not help. */
function fold(axis, room) {
  const label = axis.axisLabel;
  if (axis.type !== 'category' || !label || label.show === false || label.rotate || !axis.data?.length) return;
  const size = sizeOf(label);
  const names = axis.data.map((d) => String(d?.value ?? d ?? ''));
  const place = room / names.length;
  if (Math.max(...names.map((n) => wide(n, size))) <= place * 0.95) return;
  if (Math.max(...names.flatMap((n) => n.split(/\s+/)).map((w) => wide(w, size))) <= place * 0.95) {
    Object.assign(label, { width: place * 0.95, overflow: 'break' });
    return;
  }
  label.rotate = 45;
  const every = Math.ceil((size * 1.3) / place);
  if (every > 1) label.interval = (i) => i % every === 0;
}

export function tidy(chart, { w, h }) {
  const legend = list(chart.legend)[0];
  if (shown(legend) && legend.icon === 'rect') {
    legend.itemWidth = legend.itemHeight = Math.round(sizeOf(legend.textStyle) * 0.55);
  }
  const grid = list(chart.grid)[0];
  const across = list(chart.xAxis);
  const up = list(chart.yAxis);
  const pixels = (v, all) => (typeof v === 'string' && v.endsWith('%') ? (parseFloat(v) / 100) * all : Number(v) || 0);
  const inner = (all, a, b, size) => (size ? pixels(size, all) : all - pixels(a, all) - pixels(b, all));
  if (grid) {
    const width = inner(w, grid.left, grid.right, grid.width);
    const height = inner(h, grid.top, grid.bottom, grid.height);
    // The other axis takes some of the room with its own numbers.
    for (const axis of across) { spread(axis, width * 0.85, true); fold(axis, width * 0.88); }
    for (const axis of up) spread(axis, height * 0.8, false);
  }
  const series = list(chart.series);
  // Bars that lie: the first one of a group is the lowest.
  if (series.length > 1 && series.every((s) => s.type === 'bar' && !s.stack) && up[0]?.type === 'category' && !up[0].inverse) chart.series = [...series].reverse().map((s) => ({ ...s, itemStyle: { color: colorOf(chart, series, s), ...s.itemStyle } }));
  const family = [legend?.textStyle, list(chart.title)[0]?.textStyle, across[0]?.axisLabel].find((s) => s?.fontFamily)?.fontFamily ?? 'Calibri';
  for (const s of series) {
    // Letters with an outline would be printed twice, and found twice.
    for (const part of [s, ...list(s.data)]) if (part?.label?.show) Object.assign(part.label, { textBorderWidth: 0, color: part.label.color ?? '#000000', fontFamily: part.label.fontFamily ?? family, overflow: 'none' });
  }
  if (series.length && series.every((s) => s.type === 'pie')) round(chart, series, legend, w, h);
  if (chart.radar) star(chart, legend, w, h);
}

const colorOf = (chart, series, s) => list(chart.color)[series.indexOf(s) % (list(chart.color).length || 1)];

/** What a title above and a legend below leave of the height. */
function between(chart, legend, h) {
  const title = list(chart.title)[0];
  const top = title?.text && title.top === undefined ? sizeOf(title.textStyle, 14) * 1.7 + 8 : h * 0.05;
  const low = shown(legend) && legend.bottom !== undefined ? sizeOf(legend.textStyle) * 1.4 + h * 0.06 : h * 0.05;
  return [top, h - low];
}

function round(chart, series, legend, w, h) {
  // Without a wish of its own a label stands on its piece, if that is large enough. A ring has no other place for it.
  for (const s of series) {
    const all = s.data.reduce((sum, d) => sum + (Number(d.value) || 0), 0);
    for (const d of s.data) {
      const label = d.label ?? s.label;
      if (!label?.show || (!Array.isArray(s.radius) && label.asked && label.asked !== 'bestFit')) continue;
      if (Array.isArray(s.radius) || d.value / all > 0.07) d.label = { ...label, position: 'inside' };
    }
  }
  const [top, end] = between(chart, legend, h);
  const x = parseFloat(series[0].center?.[0] ?? '50') / 100 * w;
  const outside = series.some((s) => s.data.some((d) => (d.label ?? s.label)?.show && (d.label ?? s.label).position === 'outside'));
  const label = outside ? sizeOf(series[0].label) : 0;
  const room = Math.min((end - top) / 2 - label * 1.4, Math.min(x, w - x) * 0.95 - label * 2.5);
  const outer = Math.max(room, Math.min(w, h) * 0.15);
  const widest = Math.max(...series.map((s) => parseFloat(list(s.radius).at(-1)) || 75));
  for (const s of series) {
    s.center = [x, (top + end) / 2];
    // Pieces that are pulled out need room too.
    const scale = (outer - (s.selectedOffset ?? 0)) / widest;
    s.radius = Array.isArray(s.radius) ? s.radius.map((r) => parseFloat(r) * scale) : (parseFloat(s.radius) || 75) * scale;
    // Labels stand right at their piece, as long as nobody asked for lines to them.
    if (outside) s.labelLine = { ...s.labelLine, show: !!s.labelLine?.show, length: label * 0.3, length2: label * 0.2 };
  }
}

function star(chart, legend, w, h) {
  for (const radar of list(chart.radar)) {
    const name = radar.axisName ?? radar.name ?? {};
    const size = sizeOf(name);
    const [top, end] = between(chart, legend, h);
    const names = list(radar.indicator).map((i) => wide(i.name ?? i.text ?? '', size));
    const x = typeof radar.center?.[0] === 'string' ? parseFloat(radar.center[0]) / 100 * w : radar.center?.[0] ?? w / 2;
    radar.center = [x, (top + end) / 2 + size * 0.3];
    radar.radius = Math.max(Math.min((end - top) / 2 - size * 1.7, Math.min(x, w - x) - Math.max(0, ...names) - size * 0.6), Math.min(w, h) * 0.15);
  }
}
