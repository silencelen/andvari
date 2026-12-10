import { sodium } from "./sodium";

/*
 * Hooks over the platform the web's crypto runs on, for the tests that hand the post-quantum primitives hostile INPUT
 * ARRAYS rather than hostile bytes: arrays the caller (or anything else holding them) rewrites while a call is still
 * running, and values that look like a Uint8Array without being one.
 *
 * - `atEveryPoint` runs a call and stops at each of its POINTS: right after the call's synchronous part returns (its
 *   first await), and before and after every call it makes into the libsodium instance (`sodium()`, every function),
 *   into WebCrypto's `crypto.subtle` (every method, and once more as each of its promises settles, that is, during the
 *   await) and into `crypto.getRandomValues`. At each point the test may rewrite the caller's arrays. A call that copies
 *   every input on entry, and uses only the copy, gives the same result whatever is written at any point.
 * - `withRandomWatch` counts the draws from WebCrypto's random source (`crypto.getRandomValues`), next to the libsodium
 *   `randombytes_buf` draws the existing spy records.
 * - `lookalikes`, `ownPropertyLiars`, `viewAt` and `sealedCopy` build the inputs: values that are not a Uint8Array but
 *   answer like one, real Uint8Arrays whose own properties lie, and the controls (a view with a byte offset, a sealed
 *   array) that ARE real Uint8Arrays and must work.
 *
 * It names no API of the post-quantum change. The hooks are plain property replacements (not `vi.spyOn`), so they can
 * sit under or over the existing spy; each is removed after the call, whatever happens, in the reverse order.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

type Fn = (...args: unknown[]) => unknown;

interface Restorer {
  restore(): void;
}

/** Replaces `obj[name]` with `wrap(original)` as an own property, and gives back how to put it back exactly. */
function replace(obj: object, name: string, wrap: (original: Fn) => Fn): Restorer | null {
  const own = Object.getOwnPropertyDescriptor(obj, name);
  const original = (obj as Record<string, unknown>)[name];
  if (typeof original !== "function") return null;
  if (own !== undefined && !own.configurable && !own.writable) return null;
  Object.defineProperty(obj, name, { value: wrap(original as Fn), writable: true, configurable: true, enumerable: own?.enumerable ?? false });
  return {
    restore() {
      if (own === undefined) delete (obj as Record<string, unknown>)[name];
      else Object.defineProperty(obj, name, own);
    },
  };
}

function isThenable(x: unknown): x is Promise<unknown> {
  return typeof x === "object" && x !== null && typeof (x as { then?: unknown }).then === "function";
}

/**
 * Runs `call` and calls `act(index, label)` at each of its points, in order (see the file's comment). Gives the
 * result and the labels of every point reached. `act` must not throw.
 */
export async function atEveryPoint<T>(act: (index: number, label: string) => void, call: () => Promise<T>): Promise<{ result: T; points: string[] }> {
  const points: string[] = [];
  const fire = (label: string): void => {
    points.push(label);
    act(points.length - 1, label);
  };
  const restorers: Restorer[] = [];
  try {
    const s = sodium() as unknown as Record<string, unknown>;
    for (const name of Object.keys(s)) {
      const r = replace(s, name, (original) => function (this: unknown, ...args: unknown[]) {
        fire(`sodium.${name} (before)`);
        const out = original.apply(s, args);
        fire(`sodium.${name} (after)`);
        return out;
      });
      if (r !== null) restorers.push(r);
    }
    const subtle = globalThis.crypto.subtle;
    const methods = new Set<string>();
    for (let o: object | null = subtle; o !== null && o !== Object.prototype; o = Object.getPrototypeOf(o) as object | null) {
      for (const name of Object.getOwnPropertyNames(o)) if (name !== "constructor") methods.add(name);
    }
    for (const name of methods) {
      const r = replace(subtle, name, (original) => function (this: unknown, ...args: unknown[]) {
        fire(`subtle.${name} (before)`);
        const out = original.apply(subtle, args);
        fire(`subtle.${name} (after)`);
        if (!isThenable(out)) return out;
        return out.then((v) => {
          fire(`subtle.${name} (settled)`);
          return v;
        });
      });
      if (r !== null) restorers.push(r);
    }
    const c = globalThis.crypto;
    const r = replace(c, "getRandomValues", (original) => function (this: unknown, ...args: unknown[]) {
      fire("crypto.getRandomValues (before)");
      const out = original.apply(c, args);
      fire("crypto.getRandomValues (after)");
      return out;
    });
    if (r !== null) restorers.push(r);
    const pending = call();
    fire("the call's first await");
    return { result: await pending, points };
  } finally {
    for (const r of restorers.reverse()) r.restore();
  }
}

/** One array the caller handed over, what it held on entry, and what a test writes into it instead. */
export interface Swap {
  what: string;
  target: Uint8Array;
  entry: Uint8Array;
  other: Uint8Array;
}

/** A swap of `entry` (a fresh copy is the caller's array) for `other`, of the same length. */
export function swap(what: string, entry: Uint8Array, other: Uint8Array): Swap {
  if (entry.length !== other.length) throw new Error(`test bug: ${what}: the other value has another length`);
  return { what, target: entry.slice(), entry: entry.slice(), other: other.slice() };
}

/**
 * How a test rewrites the caller's arrays: from point `k` on ("from"), or only between point `k` and the next one, after
 * which the entry values are written back ("only").
 */
export type SwapMode = "from" | "only";

/** Runs `call` with every swap's array rewritten at point `k` (see {@link SwapMode}); fails if point `k` was never reached. */
export async function swappedAt<T>(swaps: Swap[], k: number, mode: SwapMode, call: () => Promise<T>): Promise<T> {
  let made = false;
  const { result } = await atEveryPoint((i) => {
    if (i === k) {
      for (const s of swaps) s.target.set(s.other);
      made = true;
    } else if (mode === "only" && i === k + 1) {
      for (const s of swaps) s.target.set(s.entry);
    }
  }, call);
  if (!made) throw new Error(`test: point ${k} was never reached, so nothing was rewritten`);
  return result;
}

/** The number of points of `call` when nothing is rewritten. */
export async function pointsOf(call: () => Promise<unknown>): Promise<string[]> {
  return (await atEveryPoint(() => undefined, call)).points;
}

/**
 * Runs `body` with WebCrypto's random source (`crypto.getRandomValues`) counted, and gives its result and the number
 * of draws. The draws still happen.
 */
export async function withRandomWatch<T>(body: () => Promise<T>): Promise<{ result: T; draws: number }> {
  let draws = 0;
  const c = globalThis.crypto;
  const r = replace(c, "getRandomValues", (original) => function (this: unknown, ...args: unknown[]) {
    draws++;
    return original.apply(c, args);
  });
  try {
    return { result: await body(), draws };
  } finally {
    r?.restore();
  }
}

// ------------------------------------------------------------------ inputs that look like a Uint8Array

const isIndex = (key: PropertyKey): key is string => typeof key === "string" && /^(0|[1-9][0-9]*)$/.test(key);

/** A Proxy around `target` whose `length` (and `byteLength`) answer `length` and whose index reads answer `byteAt`. */
function proxyOver(target: Uint8Array, length: number, byteAt: (i: number) => number | undefined): Uint8Array {
  return new Proxy(target, {
    get(t, key) {
      if (key === "length" || key === "byteLength") return length;
      if (isIndex(key)) return byteAt(Number(key));
      const v: unknown = Reflect.get(t, key, t);
      return typeof v === "function" ? (v as Fn).bind(t) : v;
    },
  });
}

/**
 * Values that are NOT a Uint8Array but answer like one, built from a valid value `valid` and another valid value
 * `other` of the same length: Proxies (an instanceof check passes them), plain objects, other typed arrays, a
 * DataView, an ArrayBuffer, null, undefined and a string. Each is typed as a Uint8Array, as a JavaScript caller could
 * hand it over.
 */
export function lookalikes(valid: Uint8Array, other: Uint8Array): Array<[string, Uint8Array]> {
  const n = valid.length;
  const as = (x: unknown): Uint8Array => x as Uint8Array;
  const plain: Record<string, number> = { length: n };
  valid.forEach((b, i) => (plain[String(i)] = b));
  const spoofed: Record<string, number> = { ...plain };
  Object.setPrototypeOf(spoofed, Uint8Array.prototype);
  return [
    ["a Proxy over the valid array whose index reads give another value's bytes", proxyOver(valid.slice(), n, (i) => other[i])],
    ["a Proxy over a shorter array whose length lies", proxyOver(valid.slice(0, Math.max(0, n - 1)), n, (i) => valid[i])],
    ["a Proxy over a longer array whose length lies", proxyOver(Uint8Array.from([...valid, ...other]), n, (i) => valid[i])],
    ["a Proxy that passes every read through", proxyOver(valid.slice(), n, (i) => valid[i])],
    ["a plain object with a length and indices", as(plain)],
    ["a plain object whose prototype is Uint8Array's", as(spoofed)],
    ["an array of numbers", as(Array.from(valid))],
    ["a Uint16Array", as(Uint16Array.from(valid))],
    ["a Uint8ClampedArray of the same bytes", as(Uint8ClampedArray.from(valid))],
    ["an Int8Array of the same bytes", as(new Int8Array(valid.slice().buffer))],
    ["a DataView over the same bytes", as(new DataView(valid.slice().buffer))],
    ["an ArrayBuffer of the same bytes", as(valid.slice().buffer)],
    ["null", as(null)],
    ["undefined", as(undefined)],
    ["a string of the same length", as("a".repeat(n))],
    ["a Uint16Array of the same values re-dressed with Uint8Array's prototype", as(Object.setPrototypeOf(Uint16Array.from(valid), Uint8Array.prototype))],
    ["a real Uint8Array whose prototype chain throws when it is walked", hostileChain(valid.slice())],
  ];
}

/** A REAL Uint8Array whose prototype is a Proxy whose getPrototypeOf throws, so `instanceof` throws when it walks the chain. */
export function hostileChain(real: Uint8Array): Uint8Array {
  const trap = new Proxy(Object.create(Uint8Array.prototype) as object, {
    getPrototypeOf() {
      throw new Error("a hostile prototype chain");
    },
  });
  Object.setPrototypeOf(real, trap);
  return real;
}

/**
 * REAL Uint8Arrays (`ArrayBuffer.isView` and `instanceof Uint8Array` both hold) whose own properties lie. Only the
 * engine's own accessors (`%TypedArray%.prototype`) tell the truth about them; a copy made through the input's own
 * `slice`, `subarray`, `length`, `buffer` or `byteOffset` reads the lie.
 * - `short`: 10 real bytes (one fewer than the valid length, when that is shorter) whose own `length` claims the valid
 *   length. A call must refuse it (wrong length).
 * - `reads`: the valid bytes, whose own `slice`, `subarray`, `buffer`, `byteOffset` and `byteLength` lead to `other`'s
 *   bytes. A call must read the valid bytes (or refuse it), never `other`'s.
 */
export function ownPropertyLiars(valid: Uint8Array, other: Uint8Array): { short: Uint8Array; reads: Uint8Array } {
  const n = valid.length;
  const short = valid.slice(0, n > 10 ? 10 : Math.max(0, n - 1));
  Object.defineProperty(short, "length", { get: () => n });
  Object.defineProperty(short, "byteLength", { get: () => n });
  const reads = valid.slice();
  const decoy = other.slice();
  Object.defineProperty(reads, "slice", { value: () => other.slice() });
  Object.defineProperty(reads, "subarray", { value: () => decoy });
  Object.defineProperty(reads, "buffer", { get: () => decoy.buffer });
  Object.defineProperty(reads, "byteOffset", { get: () => 0 });
  Object.defineProperty(reads, "byteLength", { get: () => n });
  return { short, reads };
}

/**
 * A control: `valid` as a view at byte offset `offset` of a larger buffer whose other bytes are `junk`'s (or 0xff), so
 * a reader that ignores the offset or the view's length reads the wrong bytes.
 */
export function viewAt(valid: Uint8Array, offset: number, junk?: Uint8Array): Uint8Array {
  const big = new Uint8Array(offset + valid.length + 9).fill(0xff);
  if (junk !== undefined) big.set(junk.subarray(0, Math.min(junk.length, big.length)));
  big.set(valid, offset);
  const view = big.subarray(offset, offset + valid.length);
  if (view.byteOffset !== offset || view.length !== valid.length) throw new Error("test bug: the view is not where it was put");
  return view;
}

/** A control: a copy of `valid` that cannot be extended or reconfigured (`Object.seal`; a non-empty typed array cannot be frozen). */
export function sealedCopy(valid: Uint8Array): Uint8Array {
  const copy = valid.slice();
  Object.seal(copy);
  return copy;
}

/** A control: an empty Uint8Array, frozen. */
export function frozenEmpty(): Uint8Array {
  return Object.freeze(new Uint8Array(0));
}
