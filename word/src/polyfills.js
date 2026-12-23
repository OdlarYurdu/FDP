// What SuperDoc uses and web views from before 2023 do not have.
const add = (target, name, value) => { if (!(name in target)) Object.defineProperty(target, name, { value, writable: true, configurable: true }); };

function at(i) { const n = Math.trunc(i) || 0; return this[n < 0 ? this.length + n : n]; }
for (const T of [Array, String, Object.getPrototypeOf(Uint8Array)]) add(T.prototype, 'at', at);
add(Array.prototype, 'findLast', function findLast(f, self) { for (let i = this.length - 1; i >= 0; i--) if (f.call(self, this[i], i, this)) return this[i]; return undefined; });
add(Array.prototype, 'findLastIndex', function findLastIndex(f, self) { for (let i = this.length - 1; i >= 0; i--) if (f.call(self, this[i], i, this)) return i; return -1; });
add(Array.prototype, 'toSorted', function toSorted(f) { return [...this].sort(f); });
add(Array.prototype, 'toReversed', function toReversed() { return [...this].reverse(); });
add(Array.prototype, 'toSpliced', function toSpliced(...args) { const copy = [...this]; copy.splice(...args); return copy; });
add(Array.prototype, 'with', function withItem(i, v) { const copy = [...this]; copy[i < 0 ? copy.length + i : i] = v; return copy; });
add(Object, 'hasOwn', (o, k) => Object.prototype.hasOwnProperty.call(o, k));
add(Object, 'groupBy', (items, f) => { const r = Object.create(null); let i = 0; for (const x of items) (r[f(x, i++)] ??= []).push(x); return r; });
add(Map, 'groupBy', (items, f) => { const r = new Map(); let i = 0; for (const x of items) { const k = f(x, i++); if (r.has(k)) r.get(k).push(x); else r.set(k, [x]); } return r; });
add(Promise, 'withResolvers', () => { let resolve; let reject; const promise = new Promise((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; });
add(crypto, 'randomUUID', () => '10000000-1000-4000-8000-100000000000'.replace(/[018]/g, (c) => (c ^ (crypto.getRandomValues(new Uint8Array(1))[0] & (15 >> (c / 4)))).toString(16)));
add(globalThis, 'reportError', (e) => console.error(e));
add(globalThis, 'structuredClone', function structuredClone(value) {
  const seen = new Map();
  const copy = (v) => {
    if (typeof v === 'function' || typeof v === 'symbol') throw new DOMException('Cannot be cloned', 'DataCloneError');
    if (v === null || typeof v !== 'object') return v;
    if (seen.has(v)) return seen.get(v);
    const keep = (r) => { seen.set(v, r); return r; };
    if (v instanceof Date) return keep(new Date(v));
    if (v instanceof RegExp) return keep(new RegExp(v.source, v.flags));
    if (v instanceof ArrayBuffer) return keep(v.slice(0));
    if (ArrayBuffer.isView(v)) return keep(v instanceof DataView ? new DataView(copy(v.buffer), v.byteOffset, v.byteLength) : new v.constructor(v));
    if (v instanceof Blob) return keep(v);
    if (v instanceof Map) { const r = keep(new Map()); for (const [a, b] of v) r.set(copy(a), copy(b)); return r; }
    if (v instanceof Set) { const r = keep(new Set()); for (const a of v) r.add(copy(a)); return r; }
    if (v instanceof Error) return keep(Object.assign(new v.constructor(v.message), { stack: v.stack }));
    const r = keep(Array.isArray(v) ? new Array(v.length) : {});
    for (const k of Object.keys(v)) r[k] = copy(v[k]);
    return r;
  };
  return copy(value);
});
