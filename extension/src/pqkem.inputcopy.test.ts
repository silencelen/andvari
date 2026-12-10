// node --test. The extension's ML-KEM-768 key and F3 (spec 01 §5.6) take their inputs as they were on ENTRY: each is
// copied when the call starts and only the copy is used, so a caller (or a key generator) that rewrites the caller's
// array while the call runs changes nothing. The derivation is synchronous, so the rewrite happens inside the key
// generator the test hands in (before and after it generates), and right after the call's synchronous part returns
// (should the derivation ever await). And every input is a REAL Uint8Array or the one refusal: a Proxy (an instanceof
// check lets it through, and its reads and length can lie), a number array, another typed array, null and the rest
// never reach the key generator; a view at a byte offset above 0 and a sealed array work (the controls).
//
// These tests pin required behaviour; change one only with a written security review.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as S from "./testing/pqseam.ts";
import { RecordingEngine, f3File, hex, kemFile, toHex } from "./testing/pqrows.ts";

const kem = kemFile();
const v = f3File();
const c0 = kem.cases[0]!;
const c1 = kem.cases[1]!;
const k0 = v.cases[0]!;
const k1 = v.cases[1]!;

function value<T>(r: S.Kem<T>, what: string): T {
  if (!r.ok) throw new Error(`${what}: refused (${r.refusalType}: ${r.message})`);
  return r.value;
}

/** The real key generator, which first (or afterwards) writes `other` into the caller's array `target`. */
class RewritingEngine implements S.TestEngine {
  readonly inner = new RecordingEngine();
  readonly target: Uint8Array;
  readonly other: Uint8Array;
  readonly when: "before" | "after";
  constructor(target: Uint8Array, other: Uint8Array, when: "before" | "after") {
    this.target = target;
    this.other = other;
    this.when = when;
  }
  keygen(seed: Uint8Array): { publicKey: Uint8Array; secretKey: Uint8Array } {
    if (this.when === "before") this.target.set(this.other);
    const out = this.inner.keygen(seed);
    if (this.when === "after") this.target.set(this.other);
    return out;
  }
}

// ------------------------------------------------------------------ the caller's array rewritten while the call runs

test("aSeedRewrittenDuringTheDerivationIsNotTheSeedTheKeyComesFrom", async () => {
  for (const when of ["before", "after"] as const) {
    const seed = hex(c0.seed);
    const engine = new RewritingEngine(seed, hex(c1.seed), when);
    assert.equal(toHex(value(await S.ekFromKemSeed(seed, engine), "rewritten")), c0.ek, `the seed rewritten ${when} key generation: the entry seed's ek`);
    assert.equal(engine.inner.calls, 1);
    assert.equal(toHex(engine.inner.seedsAtCall[0]!), c0.seed, `rewritten ${when}: the key generator was handed the entry seed`);
  }
  // Rewritten right after the call's synchronous part returns: the result is the entry seed's, should the call await.
  const seed = hex(c0.seed);
  const pending = S.ekFromKemSeed(seed);
  seed.set(hex(c1.seed));
  assert.equal(toHex(value(await pending, "rewritten at the first await")), c0.ek);
});

test("anIdentitySeedRewrittenDuringTheDerivationIsNotTheSeedTheAccountKeyComesFrom", async () => {
  for (const when of ["before", "after"] as const) {
    const seed = hex(k0.identitySeed);
    const engine = new RewritingEngine(seed, hex(k1.identitySeed), when);
    assert.equal(toHex(value(await S.accountEkFromIdentitySeed(seed, engine), "rewritten")), k0.ek, `rewritten ${when} key generation`);
    assert.equal(toHex(engine.inner.seedsAtCall[0]!), k0.kemSeed, `rewritten ${when}: the key generator was handed the entry seed's d || z`);
  }
  const seed = hex(k0.identitySeed);
  const pending = S.accountEkFromIdentitySeed(seed);
  seed.set(hex(k1.identitySeed));
  assert.equal(toHex(value(await pending, "rewritten at the first await")), k0.ek);
});

test("anF3InputRewrittenAfterTheCallStartsIsNotTheOneHashed", async () => {
  const entries = { pub: hex(k0.identityPub), ek: hex(k0.ek), place: hex(k0.pqSigPlace) };
  const others = { pub: hex(k1.identityPub), ek: hex(k1.ek), place: Uint8Array.from([1, 0, 0]) };
  for (const which of [["pub"], ["ek"], ["place"], ["pub", "ek", "place"]] as Array<Array<keyof typeof entries>>) {
    const args = { pub: entries.pub.slice(), ek: entries.ek.slice(), place: entries.place.slice() };
    const pending = S.f3(args.pub, args.ek, args.place);
    for (const k of which) args[k].set(others[k]);
    const got = await pending;
    assert.equal(got.kind, "value", which.join(", "));
    if (got.kind === "value") assert.equal(toHex(got.f3), k0.f3, `${which.join(", ")} rewritten at the first await`);
  }
});

test("theCallersArraysRewrittenAfterTheCallChangeNothing", async () => {
  const seed = hex(c0.seed);
  const ek = value(await S.ekFromKemSeed(seed), c0.name);
  seed.set(hex(c1.seed));
  assert.equal(toHex(ek), c0.ek);
  const identitySeed = hex(k0.identitySeed);
  const accountEk = value(await S.accountEkFromIdentitySeed(identitySeed), k0.name);
  identitySeed.set(hex(k1.identitySeed));
  assert.equal(toHex(accountEk), k0.ek);
});

// ------------------------------------------------------------------ inputs that are not a Uint8Array

type Fn = (...args: unknown[]) => unknown;

/** A Proxy around `target` whose `length` answers `length` and whose index reads answer `byteAt`. */
function proxyOver(target: Uint8Array, length: number, byteAt: (i: number) => number | undefined): Uint8Array {
  return new Proxy(target, {
    get(t, key) {
      if (key === "length" || key === "byteLength") return length;
      if (typeof key === "string" && /^(0|[1-9][0-9]*)$/.test(key)) return byteAt(Number(key));
      const x: unknown = Reflect.get(t, key, t);
      return typeof x === "function" ? (x as Fn).bind(t) : x;
    },
  });
}

/** Values that answer like a Uint8Array of `valid`'s length without being one (the web's tests use the same list). */
function lookalikes(valid: Uint8Array, other: Uint8Array): Array<[string, Uint8Array]> {
  const n = valid.length;
  const as = (x: unknown): Uint8Array => x as Uint8Array;
  const plain: Record<string, number> = { length: n };
  valid.forEach((b, i) => (plain[String(i)] = b));
  const spoofed: Record<string, number> = { ...plain };
  Object.setPrototypeOf(spoofed, Uint8Array.prototype);
  return [
    ["a Proxy over the valid array whose index reads give another value's bytes", proxyOver(valid.slice(), n, (i) => other[i])],
    ["a Proxy over a shorter array whose length lies", proxyOver(valid.slice(0, n - 1), n, (i) => valid[i])],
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
function hostileChain(real: Uint8Array): Uint8Array {
  const trap = new Proxy(Object.create(Uint8Array.prototype) as object, {
    getPrototypeOf() {
      throw new Error("a hostile prototype chain");
    },
  });
  Object.setPrototypeOf(real, trap);
  return real;
}

/** A real Uint8Array of fewer real bytes whose own `length` claims `valid`'s length. */
function shortLiar(valid: Uint8Array): Uint8Array {
  const short = valid.slice(0, 10);
  Object.defineProperty(short, "length", { get: () => valid.length });
  Object.defineProperty(short, "byteLength", { get: () => valid.length });
  return short;
}

/** A real Uint8Array of `valid`'s bytes whose own `slice`, `subarray`, `buffer` and `byteOffset` lead to `other`'s. */
function readsLiar(valid: Uint8Array, other: Uint8Array): Uint8Array {
  const reads = valid.slice();
  const decoy = other.slice();
  Object.defineProperty(reads, "slice", { value: () => other.slice() });
  Object.defineProperty(reads, "subarray", { value: () => decoy });
  Object.defineProperty(reads, "buffer", { get: () => decoy.buffer });
  Object.defineProperty(reads, "byteOffset", { get: () => 0 });
  return reads;
}

function viewAt(valid: Uint8Array, offset: number, junk: Uint8Array): Uint8Array {
  const big = new Uint8Array(offset + valid.length + 9).fill(0xff);
  big.set(junk.subarray(0, Math.min(junk.length, big.length)));
  big.set(valid, offset);
  const view = big.subarray(offset, offset + valid.length);
  assert.equal(view.byteOffset, offset, "test: the view is where it was put");
  return view;
}

/** Every refusal of one test, so the test can prove they are one and the same. */
function oneRefusal(): { add(r: S.Kem<unknown>, what: string): void; check(): void } {
  const seen: Array<{ text: string; what: string }> = [];
  return {
    add(r, what) {
      assert.equal(r.ok, false, `${what}: refused, never a value`);
      if (!r.ok) seen.push({ text: `${r.refusalType}: ${r.message}`, what });
    },
    check() {
      assert.ok(seen.length > 0);
      for (const r of seen) assert.equal(r.text, seen[0]!.text, `${r.what}: the same refusal as ${seen[0]!.what}`);
    },
  };
}

test("aSeedThatIsNotAUint8ArrayIsTheOneRefusalWithNoEngineCall", async () => {
  const one = oneRefusal();
  const short = hex(c0.seed).slice(0, 63);
  const base = new RecordingEngine();
  one.add(await S.ekFromKemSeed(short, base), "a real seed of 63 bytes");
  const inputs = [...lookalikes(hex(c0.seed), hex(c1.seed)), ["a short real array whose own length lies", shortLiar(hex(c0.seed))] as [string, Uint8Array]];
  for (const [what, seed] of inputs) {
    const engine = new RecordingEngine();
    one.add(await S.ekFromKemSeed(seed, engine), `a seed that is ${what}`);
    assert.equal(engine.calls, 0, `a seed that is ${what}: no key generation`);
  }
  one.check();
});

/** The identity seed's lookalikes give the same one refusal as the key seed's, with no key generation. */
test("anIdentitySeedThatIsNotAUint8ArrayIsTheOneRefusalWithNoEngineCall", async () => {
  const one = oneRefusal();
  one.add(await S.ekFromKemSeed(hex(c0.seed).slice(0, 63), new RecordingEngine()), "a real key seed of 63 bytes");
  const inputs = [...lookalikes(hex(k0.identitySeed), hex(k1.identitySeed)), ["a short real array whose own length lies", shortLiar(hex(k0.identitySeed))] as [string, Uint8Array]];
  for (const [what, seed] of inputs) {
    const engine = new RecordingEngine();
    one.add(await S.accountEkFromIdentitySeed(seed, engine), `an identity seed that is ${what}`);
    assert.equal(engine.calls, 0, `an identity seed that is ${what}: no key generation`);
  }
  one.check();
});

test("anF3InputThatIsNotAUint8ArrayIsMalformed", async () => {
  const pub = hex(k0.identityPub);
  const ek = hex(k0.ek);
  const place = hex(k0.pqSigPlace);
  for (const [what, x] of [...lookalikes(pub, hex(k1.identityPub)), ["a short real array whose own length lies", shortLiar(pub)] as [string, Uint8Array]]) {
    assert.equal((await S.f3(x, ek, place)).kind, "malformed", `an identity key that is ${what}`);
  }
  for (const [what, x] of [...lookalikes(ek, hex(k1.ek)), ["a short real array whose own length lies", shortLiar(ek)] as [string, Uint8Array]]) {
    assert.equal((await S.f3(pub, x, place)).kind, "malformed", `an ek that is ${what}`);
    assert.equal(S.ekPasses(x), false, `an ek that is ${what} fails the ek check`);
  }
  for (const [what, x] of lookalikes(place, Uint8Array.from([1, 0, 0]))) {
    assert.equal((await S.f3(pub, ek, x)).kind, "malformed", `a place that is ${what}`);
  }
});

/** A real array whose own methods lie is read as its own bytes: the entry value's result, or the one refusal. */
test("aRealArrayWhoseOwnMethodsLieIsReadAsItsOwnBytes", async () => {
  const seed = readsLiar(hex(c0.seed), hex(c1.seed));
  const r = await S.ekFromKemSeed(seed, new RecordingEngine());
  if (r.ok) assert.equal(toHex(r.value), c0.ek, "a key seed whose own methods lie: its own bytes' ek");
  const id = readsLiar(hex(k0.identitySeed), hex(k1.identitySeed));
  const a = await S.accountEkFromIdentitySeed(id, new RecordingEngine());
  if (a.ok) assert.equal(toHex(a.value), k0.ek, "an identity seed whose own methods lie: its own bytes' ek");
  const got = await S.f3(readsLiar(hex(k0.identityPub), hex(k1.identityPub)), readsLiar(hex(k0.ek), hex(k1.ek)), hex(k0.pqSigPlace));
  if (got.kind === "value") assert.equal(toHex(got.f3), k0.f3, "F3 of keys whose own methods lie: their own bytes' F3");
  else assert.equal(got.kind, "malformed");
});

// ------------------------------------------------------------------ controls

test("aViewWithAByteOffsetOrASealedArrayIsReadExactlyAsItsOwnBytes", async () => {
  for (const offset of [1, 7, 64]) {
    const engine = new RecordingEngine();
    assert.equal(toHex(value(await S.ekFromKemSeed(viewAt(hex(c0.seed), offset, hex(c1.seed)), engine), "view")), c0.ek, `a key seed at byte offset ${offset}`);
    assert.equal(toHex(engine.seedsAtCall[0]!), c0.seed, `a key seed at byte offset ${offset}: the engine was handed its own bytes`);
    assert.equal(toHex(value(await S.accountEkFromIdentitySeed(viewAt(hex(k0.identitySeed), offset, hex(k1.identitySeed))), "view")), k0.ek);
    const got = await S.f3(viewAt(hex(k0.identityPub), offset, hex(k1.identityPub)), viewAt(hex(k0.ek), offset, hex(k1.ek)), viewAt(hex(k0.pqSigPlace), offset, Uint8Array.from([1, 0, 0])));
    assert.equal(got.kind === "value" && toHex(got.f3), k0.f3, `F3 of views at byte offset ${offset}`);
    assert.equal(S.ekPasses(viewAt(hex(k0.ek), offset, hex(k1.ek))), true);
  }
  const sealed = (b: Uint8Array): Uint8Array => Object.seal(b.slice());
  assert.equal(toHex(value(await S.ekFromKemSeed(sealed(hex(c0.seed))), "sealed")), c0.ek, "a sealed key seed");
  assert.equal(toHex(value(await S.accountEkFromIdentitySeed(sealed(hex(k0.identitySeed))), "sealed")), k0.ek, "a sealed identity seed");
  const got = await S.f3(sealed(hex(k0.identityPub)), sealed(hex(k0.ek)), sealed(hex(k0.pqSigPlace)));
  assert.equal(got.kind === "value" && toHex(got.f3), k0.f3, "F3 of sealed arrays");
});
