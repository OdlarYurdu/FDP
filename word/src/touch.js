// Fingers in the Word editor: a tap places the caret, a long press selects a word, two handles change
// the selection, two fingers zoom. SuperDoc itself knows the mouse only and would take every scroll for a click.

const SLOP = 10;
const LONG_PRESS = 420;

export function installTouch({ doc, post, onFormula, finishWord, equations }) {
  const view = () => doc()?.activeEditor?.presentationEditor ?? doc()?.config.documents[0]?.getPresentationEditor?.();
  const editor = () => view()?.getActiveEditor() ?? doc()?.activeEditor;
  const root = document.getElementById('editor');
  let touch = null;
  let timer = 0;
  let pinch = null;
  let zoomed = false;
  let lastTap = { at: 0, x: 0, y: 0 };

  /** Lets SuperDoc handle a finished tap as if the mouse had been clicked there. */
  function click(target, x, y) {
    const base = { bubbles: true, cancelable: true, composed: true, clientX: x, clientY: y, button: 0, pointerId: 1, pointerType: 'mouse', isPrimary: true, detail: 1, view: window };
    target.dispatchEvent(new PointerEvent('pointerdown', { ...base, buttons: 1 }));
    target.dispatchEvent(new MouseEvent('mousedown', { ...base, buttons: 1 }));
    target.dispatchEvent(new PointerEvent('pointerup', { ...base, buttons: 0 }));
    target.dispatchEvent(new MouseEvent('mouseup', { ...base, buttons: 0 }));
    target.dispatchEvent(new MouseEvent('click', { ...base, buttons: 0 }));
  }

  /**
   * Finishes the word that the keyboard is still composing, then goes on. The caret would stay in that word and the
   * next one would replace it. SuperDoc takes no taps on a page that is older than the text, so wait for the new one.
   */
  function finished(then) {
    if (!finishWord()) return then();
    const v = view();
    let limit = 0;
    const go = () => { clearTimeout(limit); v.off('layoutUpdated', go); then(); };
    limit = setTimeout(go, 1500);
    v.on('layoutUpdated', go);
  }

  function posAt(x, y) {
    return view()?.hitTest(x, y)?.pos ?? null;
  }

  function select(from, to) {
    const e = editor();
    const size = e.state.doc.content.size;
    e.commands.setTextSelection({ from: Math.max(0, Math.min(from, size)), to: Math.max(0, Math.min(to, size)) });
  }

  /** Selects the word under the finger, or only places the caret where there is none. */
  function selectWord(x, y) {
    const pos = posAt(x, y);
    if (pos == null) return false;
    const { doc: d } = editor().state;
    const at = d.resolve(Math.min(pos, d.content.size));
    const start = at.depth ? blockStart(at) : 0;
    const end = at.depth ? blockEnd(at) : d.content.size;
    // Runs and marks count as positions of their own, so the word is searched position by position.
    const letter = (p) => { const t = d.textBetween(p, p + 1, ' ', ' '); return !!t && /[\p{L}\p{N}\p{M}_'’-]/u.test(t); };
    // Where a run or a mark begins or ends. A tab or a picture ends the word.
    const skip = (p) => { const $ = d.resolve(p); return !$.nodeAfter?.isText && /^(run$|smartTag|structuredContent$|passthroughInline|bookmark|comment|perm)/.test(($.nodeAfter ?? $.parent).type.name); };
    let from = pos;
    let to = pos;
    while (from > start && (letter(from - 1) || skip(from - 1))) from--;
    while (to < end && (letter(to) || skip(to))) to++;
    while (from < to && skip(from)) from++;
    while (to > from && skip(to - 1)) to--;
    if (from === to) return false;
    select(from, to);
    return true;
  }

  /** The equation at a point of the screen. One that stands alone has its whole line. */
  function equationAt(target, x, y) {
    const hit = target.closest?.('.sd-math');
    if (hit) return hit.dataset.pmStart;
    for (const e of target.closest?.('.superdoc-page')?.querySelectorAll('.sd-math') ?? []) {
      const box = e.getBoundingClientRect();
      if (y < box.top || y > box.bottom) continue;
      const line = (e.closest('.superdoc-line') ?? e).getBoundingClientRect();
      if (x >= line.left && x <= line.right && editor().state.doc.nodeAt(Number(e.dataset.pmStart))?.type.name === 'mathBlock') return e.dataset.pmStart;
    }
    return null;
  }

  /** The place of the equation, also when finishing the word that is being written has moved it. */
  function finishedAt(at, then) {
    const node = editor().state.doc.nodeAt(at);
    finished(() => {
      const places = [];
      editor().state.doc.descendants((n, pos) => { if (n === node) places.push(pos); });
      if (places.length) then(places.reduce((a, b) => (Math.abs(b - at) < Math.abs(a - at) ? b : a)));
    });
  }

  const block = (at) => { for (let i = at.depth; i > 0; i--) if (at.node(i).type.name === 'paragraph') return i; return at.depth; };
  const blockStart = (at) => at.start(block(at));
  const blockEnd = (at) => at.end(block(at));

  const isHandle = (e) => e.target.closest?.('.fdp-handle');

  // SuperDoc listens on its own elements; the window sees the events first.
  for (const name of ['pointerdown', 'pointermove', 'pointerup', 'pointercancel']) {
    window.addEventListener(name, (e) => { if (e.isTrusted && e.pointerType === 'touch') e.stopImmediatePropagation(); }, true);
  }
  for (const name of ['mousedown', 'mouseup', 'click', 'dblclick', 'contextmenu', 'selectstart']) {
    window.addEventListener(name, (e) => {
      if (!e.isTrusted || !(root.contains(e.target) || name === 'contextmenu')) return;
      // Mouse events that the browser makes up after a touch. A real mouse still works.
      if (name === 'selectstart' ? touch || pinch : e.sourceCapabilities?.firesTouchEvents || e.pointerType === 'touch') { e.preventDefault(); e.stopImmediatePropagation(); }
    }, true);
  }

  window.addEventListener('touchstart', (e) => {
    if (isHandle(e)) return;
    clearTimeout(timer);
    // When the text under the finger is drawn again, the window hears no more of this touch, only the old text does.
    const { target } = e;
    for (const [name, on] of listen) target.addEventListener(name, target[`fdp-${name}`] ??= (ev) => { if (!target.isConnected) on(ev); }, { passive: false });
    if (e.touches.length === 2) return startPinch(e);
    if (e.touches.length > 1) return;
    const t = e.touches[0];
    touch = { x: t.clientX, y: t.clientY, target: e.target, moved: false, held: false };
    timer = setTimeout(() => {
      if (!touch || touch.moved) return;
      touch.held = true;
      const { x, y, target: on } = touch;
      const equation = equationAt(on, x, y);
      if (equation) {
        return finishedAt(Number(equation), (at) => {
          equations().hold(at);
          post('hold');
          update();
        });
      }
      finished(() => {
        if (selectWord(x, y)) editor().view.focus();
        else click(document.elementFromPoint(x, y) ?? root, x, y);
        post('hold');
        update();
      });
    }, LONG_PRESS);
  }, { passive: true, capture: true });

  const onMove = (e) => {
    if (pinch) return movePinch(e);
    if (!touch) return;
    const t = e.touches[0];
    if (Math.hypot(t.clientX - touch.x, t.clientY - touch.y) > SLOP) { touch.moved = true; clearTimeout(timer); }
    if (touch.held) e.preventDefault();
  };

  const onEnd = (e) => {
    clearTimeout(timer);
    if (pinch) { if (e.touches.length < 2) endPinch(); touch = null; return; }
    const t = touch;
    touch = null;
    if (!t || t.moved) return;
    e.preventDefault();
    holdColumn();
    if (t.held) { post('keyboard', true); return; }
    const formula = equationAt(t.target, t.x, t.y);
    if (formula) return finishedAt(Number(formula), (at) => onFormula(at));
    const again = performance.now() - lastTap.at < 320 && Math.hypot(t.x - lastTap.x, t.y - lastTap.y) < 24;
    lastTap = { at: again ? 0 : performance.now(), x: t.x, y: t.y };
    finished(() => {
      const on = t.target.isConnected ? t.target : document.elementFromPoint(t.x, t.y) ?? root;
      // SuperDoc would open a window of its own for a link, and hears no tap beside the text.
      const place = on.closest('a.superdoc-link') || on.classList.contains('superdoc-page') ? posAt(t.x, t.y) : null;
      if (again) selectWord(t.x, t.y);
      else if (place != null) { select(place, place); editor().view.focus(); }
      else click(on, t.x, t.y);
      post('keyboard');
      update();
    });
  };

  const onCancel = () => { clearTimeout(timer); touch = null; if (pinch) endPinch(); };

  const listen = [['touchmove', onMove], ['touchend', onEnd], ['touchcancel', onCancel]];
  for (const [name, on] of listen) window.addEventListener(name, on, { passive: false, capture: true });

  // ---- Zoom -----------------------------------------------------------------------------------

  const mid = (e) => ({ x: (e.touches[0].clientX + e.touches[1].clientX) / 2, y: (e.touches[0].clientY + e.touches[1].clientY) / 2 });
  const gap = (e) => Math.hypot(e.touches[0].clientX - e.touches[1].clientX, e.touches[0].clientY - e.touches[1].clientY);

  /** Where the pages begin. On a wide screen they stand in the middle. */
  const start = () => (document.querySelector('.presentation-editor__viewport')?.getBoundingClientRect().left ?? 0) + window.scrollX;

  function startPinch(e) {
    touch = null;
    const m = mid(e);
    pinch = { gap: gap(e), zoom: doc().getZoom(), factor: 1, x: m.x, y: m.y, now: m, start: start(), page: { x: m.x + window.scrollX, y: m.y + window.scrollY } };
    root.style.transformOrigin = `${pinch.page.x}px ${pinch.page.y}px`;
    hide();
    frame.style.display = 'none';
  }

  function movePinch(e) {
    if (e.touches.length < 2) return;
    e.preventDefault();
    pinch.now = mid(e);
    pinch.factor = Math.min(400 / pinch.zoom, Math.max(20 / pinch.zoom, gap(e) / pinch.gap));
    root.style.transform = `translate(${pinch.now.x - pinch.x}px, ${pinch.now.y - pinch.y}px) scale(${pinch.factor})`;
  }

  function endPinch() {
    const p = pinch;
    pinch = null;
    root.style.transform = '';
    if (Math.abs(p.factor - 1) < 0.02) return update();
    const next = Math.round(p.zoom * p.factor);
    zoomed = true;
    doc().setZoom(next);
    const k = next / p.zoom;
    const place = () => window.scrollTo(start() + (p.page.x - p.start) * k - p.now.x, p.page.y * k - p.now.y);
    place();
    requestAnimationFrame(() => { place(); requestAnimationFrame(() => { place(); update(); }); });
  }

  // ---- Selection handles ----------------------------------------------------------------------

  const layer = document.createElement('div');
  layer.id = 'fdp-handles';
  const handles = ['from', 'to'].map((side) => {
    const h = document.createElement('div');
    h.className = `fdp-handle fdp-${side}`;
    layer.append(h);
    h.addEventListener('touchstart', (e) => {
      e.preventDefault();
      finishWord();
      const s = editor().state.selection;
      const box = h.getBoundingClientRect();
      const t = e.touches[0];
      // The finger covers the text, so what counts is the point the handle hangs from.
      h.drag = { fixed: side === 'from' ? s.to : s.from, dx: (side === 'from' ? box.right : box.left) - t.clientX, dy: box.top - 8 - t.clientY, at: t.clientY < box.top ? [t.clientX, t.clientY] : null };
    }, { passive: false });
    h.addEventListener('touchmove', (e) => {
      e.preventDefault();
      if (!h.drag) return;
      const t = e.touches[0];
      h.drag.last = [t.clientX, t.clientY];
      follow(h);
    }, { passive: false });
    const stop = (e) => {
      const { at, last } = h.drag ?? {};
      h.drag = null;
      // A handle reaches over the letters above it. A tap there is meant for them.
      const pos = e.type === 'touchend' && at && !last ? posAt(...at) : null;
      if (pos != null) { select(pos, pos); post('keyboard'); }
      update();
    };
    h.addEventListener('touchend', stop);
    h.addEventListener('touchcancel', stop);
    return h;
  });
  const frame = document.createElement('div');
  frame.id = 'fdp-chosen';
  layer.append(frame);
  document.body.append(layer);

  function follow(h) {
    if (!h.drag?.last) return;
    const [x, y] = h.drag.last;
    const pos = posAt(x + h.drag.dx, y + h.drag.dy);
    if (pos != null && pos !== h.drag.fixed) select(Math.min(pos, h.drag.fixed), Math.max(pos, h.drag.fixed));
    update();
    // At the edge of the screen the text moves on under the finger.
    const step = y < 60 ? -12 : y > window.innerHeight - 60 ? 12 : 0;
    if (step && !h.scrolling) {
      h.scrolling = true;
      requestAnimationFrame(() => { h.scrolling = false; window.scrollBy(0, step); follow(h); });
    }
  }

  function hide() { for (const h of handles) h.style.display = 'none'; }

  /** Puts the handles at the ends of the selection. */
  function update() {
    const s = editor()?.state.selection;
    const held = equations()?.held;
    const chosen = held == null ? null : root.querySelector(`.sd-math[data-pm-start="${held}"]`)?.getBoundingClientRect();
    frame.style.display = chosen ? 'block' : 'none';
    if (chosen) Object.assign(frame.style, { left: `${chosen.left + window.scrollX}px`, top: `${chosen.top + window.scrollY}px`, width: `${chosen.width}px`, height: `${chosen.height}px` });
    if (!s || s.node || s.empty || !s.$from.parent.inlineContent && !s.$from.depth) return hide();
    const rects = view().getRangeRects(s.from, s.to);
    if (!rects.length) return hide();
    const first = rects[0];
    const last = rects[rects.length - 1];
    const put = (h, x, y) => { h.style.display = 'block'; h.style.transform = `translate(${x + window.scrollX}px, ${y + window.scrollY}px)`; };
    put(handles[0], first.left, first.bottom);
    put(handles[1], last.right, last.bottom);
  }

  /**
   * When the keyboard opens, the web view scrolls to the field that takes the letters. SuperDoc has an
   * invisible one at the left edge, so the text would move out of sight.
   */
  let column = null;
  let height = window.innerHeight;
  let width = window.innerWidth;
  let tallest = height;
  // On a slow phone the keyboard takes seconds to come. When it is there already nothing has to be waited for.
  function holdColumn() { column = { x: window.scrollX, until: performance.now() + (window.innerHeight < tallest * 0.8 ? 1200 : 6000) }; }
  window.addEventListener('scroll', () => {
    if (column && !touch && !pinch && performance.now() < column.until && Math.abs(window.scrollX - column.x) > 1) window.scrollTo(column.x, window.scrollY);
  });

  /** Keeps the caret in sight when the keyboard has taken its part of the screen. */
  function showCaret() {
    const s = editor()?.state.selection;
    const at = s && document.activeElement !== document.body && view().coordsAtPos(s.head);
    if (!at) return;
    const edge = 24;
    if (at.bottom > window.innerHeight - edge) window.scrollBy(0, at.bottom - window.innerHeight + edge + 40);
    else if (at.top < edge) window.scrollBy(0, at.top - edge - 40);
    const x = at.left > window.innerWidth - edge ? at.left - window.innerWidth + edge * 3 : at.left < edge ? at.left - edge * 3 : 0;
    if (x) {
      if (column) column.x += x;
      window.scrollBy(x, 0);
    }
  }
  window.addEventListener('resize', () => {
    if (window.innerWidth !== width) {
      // The phone has been turned: the text gets another place.
      width = window.innerWidth;
      column = null;
      tallest = 0;
    }
    tallest = Math.max(tallest, window.innerHeight);
    if (window.innerHeight < height) {
      if (column) column.until = performance.now() + 1500;
      setTimeout(showCaret, 60);
    }
    height = window.innerHeight;
  });

  // The text can move without a touch: typing, undo, a new layout.
  const later = () => requestAnimationFrame(update);
  return { get zoomed() { return zoomed; }, update: later, get view() { return view(); }, get editor() { return editor(); } };
}
