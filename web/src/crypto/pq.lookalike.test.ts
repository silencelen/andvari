import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { lookalikes, ownPropertyLiars, sealedCopy, viewAt, withRandomWatch } from "./pqhooks.testkit";
import { HybridSealFile, f3File, hex, kemFile, toHex } from "./pqrows.testkit";
import { withSpy, type SodiumSpy } from "./pqspy.testkit";
import { CryptoError, initSodium } from "./sodium";

/**
 * Every byte input of the web's post-quantum primitives is a REAL Uint8Array, or it is refused before anything is
 * used: a value that only answers like one (a Proxy, which an instanceof check lets through and whose reads and length
 * can lie; a plain object; another typed array; a DataView; an ArrayBuffer; null; undefined; a string, which
 * libsodium.js would read as its UTF-8 bytes) gives the module's ONE refusal for that input, with no ML-KEM engine
 * call and no random draw. A real Uint8Array is read exactly as its own bytes, whatever its own properties claim, and
 * a view into a larger buffer (a byte offset above 0) or a sealed array works like any other (the controls).
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const f = new HybridSealFile();
const row = f.row("grant", "typical");
const A = f.recipientOf(row);
const B = f.other(row);
const kem = kemFile();
const c0 = kem.cases[0]!;
const c1 = kem.cases[1]!;
const v3 = f3File();
const k0 = v3.cases[0]!;
const k1 = v3.cases[1]!;

/** Another blob of the row's length: the row's plaintext sealed to B with the row's draws. */
let blobForB: Uint8Array;

beforeAll(async () => {
  await initSodium();
  const b = await S.sealDeterministic(row.purpose, B.pkX, B.ek, B.ekSha256, row.plaintext, row.ephPriv, row.m);
  if (b.kind !== "blob") throw new Error("test: a control seal was refused");
  blobForB = b.blob;
});

/** An outcome as text, and whether it is the refusal this input must give. */
interface Outcome {
  text: string;
  refused: boolean;
}

/** One byte input of one call: its valid value, another valid value, the call, and what its one refusal is. */
interface Slot {
  name: string;
  valid: () => Uint8Array;
  other: () => Uint8Array;
  run: (x: Uint8Array) => Promise<Outcome>;
  /** The open side uses no key for a refused input: no X25519 and no AEAD either. */
  opens?: boolean;
}

function kemOutcome<T>(r: S.Kem<T>, value: (t: T) => string): Outcome {
  return r.ok ? { text: `value ${value(r.value)}`, refused: false } : { text: `refused ${r.refusalType}: ${r.message}`, refused: true };
}

function sealOutcome(r: S.HSeal, as: S.HSealRefusal[]): Outcome {
  if (r.kind === "blob") return { text: `blob ${toHex(r.blob)}`, refused: false };
  return { text: `refused ${r.refusal} ${r.refusalType}: ${r.message}`, refused: as.includes(r.refusal) };
}

function openOutcome(r: S.HOpen, as: Array<[S.HVerdict, number | null]>): Outcome {
  if (r.kind === "opened") return { text: `opened ${toHex(r.plaintext)}`, refused: false };
  const ok = as.some(([verdict, id]) => r.verdict === verdict && (verdict !== "NEEDS_NEWER_ANDVARI" || r.id === id));
  return { text: `refused ${r.verdict} ${r.refusalType}: ${r.message} (id ${r.id})`, refused: ok };
}

function f3Outcome(r: S.F3Outcome): Outcome {
  return r.kind === "value" ? { text: `value ${toHex(r.f3)}`, refused: false } : { text: r.kind, refused: r.kind === "malformed" };
}

/** The account key's refusal of an identity seed is a `CryptoError` (as for a seed of the wrong length); any other throw fails the test. */
async function accountOutcome(seed: Uint8Array): Promise<Outcome> {
  try {
    const pair = await S.accountKemFromIdentitySeed(seed);
    return { text: `value ${toHex(pair.ek)} ${toHex(pair.dk)}`, refused: false };
  } catch (e) {
    if (!(e instanceof CryptoError)) throw e;
    return { text: `refused ${e.constructor.name}: ${e.message}`, refused: true };
  }
}

/** `o[key]` when the test gave that key (even as null or undefined), else a fresh copy of `fallback`. */
function given<K extends string>(o: Partial<Record<K, Uint8Array>>, key: K, fallback: Uint8Array): Uint8Array {
  return key in o ? (o[key] as Uint8Array) : fallback.slice();
}

const sealWith = (o: Partial<Record<"pkX" | "ek" | "anchor", Uint8Array>>): Promise<S.HSeal> =>
  S.sealDeterministic(row.purpose, given(o, "pkX", A.pkX), given(o, "ek", A.ek), given(o, "anchor", A.ekSha256), row.plaintext.slice(), row.ephPriv, row.m);

const openWith = (o: Partial<Record<"skX" | "pkX" | "dk" | "ek" | "blob", Uint8Array>>): Promise<S.HOpen> =>
  S.open(row.purpose, given(o, "skX", A.skX), given(o, "pkX", A.pkX), given(o, "dk", A.dk), given(o, "ek", A.ek), given(o, "blob", row.blob));

const UNOPENABLE: Array<[S.HVerdict, number | null]> = [["UNOPENABLE", 0x02]];

const SLOTS: Slot[] = [
  {
    name: "seed (ML-KEM key generation)", valid: () => hex(c0.seed), other: () => hex(c1.seed),
    run: async (x) => kemOutcome(await S.kemKeypairFromSeed(x), (p) => `${toHex(p.ek)} ${toHex(p.dk)}`),
  },
  {
    name: "ek (ML-KEM encapsulation)", valid: () => hex(c0.ek), other: () => hex(c1.ek),
    run: async (x) => kemOutcome(await S.kemEncapsWithMessage(x, hex(c0.m)), (e) => `${toHex(e.ct)} ${toHex(e.ss)}`),
  },
  {
    name: "dk (ML-KEM decapsulation)", valid: () => hex(c0.dk), other: () => hex(c1.dk),
    run: async (x) => kemOutcome(await S.kemDecaps(x, hex(c0.ct)), toHex),
  },
  {
    name: "ct (ML-KEM decapsulation)", valid: () => hex(c0.ct), other: () => hex(c1.ct),
    run: async (x) => kemOutcome(await S.kemDecaps(hex(c0.dk), x), toHex),
  },
  { name: "identity seed (the account key)", valid: () => hex(k0.identitySeed), other: () => hex(k1.identitySeed), run: accountOutcome },
  {
    name: "identityPub (F3)", valid: () => hex(k0.identityPub), other: () => hex(k1.identityPub),
    run: async (x) => f3Outcome(await S.f3(x, hex(k0.ek), hex(k0.pqSigPlace))),
  },
  {
    name: "ek (F3)", valid: () => hex(k0.ek), other: () => hex(k1.ek),
    run: async (x) => f3Outcome(await S.f3(hex(k0.identityPub), x, hex(k0.pqSigPlace))),
  },
  {
    name: "place (F3)", valid: () => hex(k0.pqSigPlace), other: () => Uint8Array.from([1, 0, 0]),
    run: async (x) => f3Outcome(await S.f3(hex(k0.identityPub), hex(k0.ek), x)),
  },
  {
    name: "ek (seal)", valid: () => A.ek.slice(), other: () => B.ek.slice(),
    run: async (x) => sealOutcome(await sealWith({ ek: x }), ["EK_INPUT", "EK_NOT_ANCHORED"]),
  },
  {
    name: "pkX (seal)", valid: () => A.pkX.slice(), other: () => B.pkX.slice(),
    run: async (x) => sealOutcome(await sealWith({ pkX: x }), ["RECIPIENT_X25519"]),
  },
  {
    name: "anchor (seal)", valid: () => A.ekSha256.slice(), other: () => B.ekSha256.slice(),
    run: async (x) => sealOutcome(await sealWith({ anchor: x }), ["EK_NOT_ANCHORED"]),
  },
  {
    name: "skX (open)", valid: () => A.skX.slice(), other: () => B.skX.slice(), opens: true,
    run: async (x) => openOutcome(await openWith({ skX: x }), UNOPENABLE),
  },
  {
    name: "pkX (open)", valid: () => A.pkX.slice(), other: () => B.pkX.slice(), opens: true,
    run: async (x) => openOutcome(await openWith({ pkX: x }), UNOPENABLE),
  },
  {
    name: "dk (open)", valid: () => A.dk.slice(), other: () => B.dk.slice(), opens: true,
    run: async (x) => openOutcome(await openWith({ dk: x }), UNOPENABLE),
  },
  {
    name: "ek (open)", valid: () => A.ek.slice(), other: () => B.ek.slice(), opens: true,
    run: async (x) => openOutcome(await openWith({ ek: x }), UNOPENABLE),
  },
  {
    // A value that is not a blob has no id to read: needs_newer_andvari naming no id (as an empty blob), or unopenable.
    name: "blob (open)", valid: () => row.blob.slice(), other: () => blobForB.slice(), opens: true,
    run: async (x) => openOutcome(await openWith({ blob: x }), [["NEEDS_NEWER_ANDVARI", null], ["UNOPENABLE", 0x02]]),
  },
];

/** Runs `slot` on `x` under a spy and a watch on WebCrypto's random source, and asserts nothing reached the platform. */
async function refusedBeforeAnything(slot: Slot, x: Uint8Array, what: string): Promise<Outcome> {
  return withSpy("real", async (spy: SodiumSpy) => {
    const { result, draws } = await withRandomWatch(() => slot.run(x));
    expect(result.refused, `${slot.name}, ${what}: its one refusal, was ${result.text.slice(0, 160)}`).toBe(true);
    expect(spy.engineCalls, `${slot.name}, ${what}: no ML-KEM engine call (${spy.engineCallNames.join(", ")})`).toBe(0);
    expect(spy.randomDraws, `${slot.name}, ${what}: nothing drawn from randombytes_buf`).toEqual([]);
    expect(draws, `${slot.name}, ${what}: nothing drawn from crypto.getRandomValues`).toBe(0);
    expect(spy.aeadEncrypts + spy.aeadDecrypts, `${slot.name}, ${what}: no AEAD`).toBe(0);
    expect(spy.sealTos + spy.sealOpens, `${slot.name}, ${what}: no X25519-only sealed box`).toBe(0);
    if (slot.opens) expect(spy.x25519Calls, `${slot.name}, ${what}: no X25519`).toBe(0);
    return result;
  });
}

describe("PqLookalikeInputTest", () => {
  /** The controls first: each slot's valid value gives a value, so a refusal below is the input's doing. */
  it("everySlotsValidValueIsAccepted", async () => {
    for (const slot of SLOTS) {
      const got = await slot.run(slot.valid());
      expect(got.refused, `${slot.name}: ${got.text.slice(0, 160)}`).toBe(false);
      expect(got.text.startsWith("refused"), `${slot.name}: not refused`).toBe(false);
    }
  });

  it("aValueThatIsNotAUint8ArrayIsTheOneRefusalBeforeAnyEngineCallOrDraw", async () => {
    for (const slot of SLOTS) {
      const seen: string[] = [];
      for (const [what, x] of lookalikes(slot.valid(), slot.other())) seen.push((await refusedBeforeAnything(slot, x, what)).text);
      expect(new Set(seen).size, `${slot.name}: every lookalike gives the same one refusal: ${[...new Set(seen)].join(" | ")}`).toBe(1);
    }
  });

  /** The lookalikes' refusal is the same one a wrong-length real array gets, for the ML-KEM inputs (one refusal per module). */
  it("theMlKemRefusalOfALookalikeIsTheOneForAWrongLength", async () => {
    for (const slot of SLOTS.slice(0, 4)) {
      const short = await slot.run(slot.valid().slice(1));
      expect(short.refused, `${slot.name}: a real array one byte short is refused`).toBe(true);
      for (const [what, x] of lookalikes(slot.valid(), slot.other())) {
        expect((await slot.run(x)).text, `${slot.name}, ${what}`).toBe(short.text);
      }
    }
  });

  /**
   * A real Uint8Array whose own `length` claims the valid length over fewer real bytes is refused like a short array, before
   * the engine: a length check made on the input's own property, or a copy sized by it, would let it through.
   */
  it("aRealArrayWhoseOwnLengthLiesIsRefusedBeforeAnything", async () => {
    for (const slot of SLOTS) {
      const { short } = ownPropertyLiars(slot.valid(), slot.other());
      expect(ArrayBuffer.isView(short) && short instanceof Uint8Array, "test: a real Uint8Array").toBe(true);
      await refusedBeforeAnything(slot, short, "a short real array whose own length lies");
    }
  });

  /**
   * A real Uint8Array holding the valid bytes, whose own `slice`, `subarray`, `buffer`, `byteOffset` and `byteLength`
   * lead to another value's bytes, is read as its own bytes: the value of the valid input, or the one refusal; never a
   * result for the other value (for the seal: never a blob for another key).
   */
  it("aRealArrayWhoseOwnMethodsLieIsReadAsItsOwnBytes", async () => {
    for (const slot of SLOTS) {
      const expected = (await slot.run(slot.valid())).text;
      const { reads } = ownPropertyLiars(slot.valid(), slot.other());
      const got = await slot.run(reads);
      if (!got.refused) expect(got.text, `${slot.name}: read as its own bytes, never as the other value's`).toBe(expected);
    }
  });

  it("aViewWithAByteOffsetIsReadExactlyAsItsOwnBytes", async () => {
    for (const slot of SLOTS) {
      const expected = (await slot.run(slot.valid())).text;
      for (const offset of [1, 7, 64]) {
        const view = viewAt(slot.valid(), offset, slot.other());
        expect((await slot.run(view)).text, `${slot.name}: a view at byte offset ${offset}`).toBe(expected);
      }
    }
  });

  it("aSealedOrNonExtensibleArrayWorks", async () => {
    for (const slot of SLOTS) {
      const expected = (await slot.run(slot.valid())).text;
      expect((await slot.run(sealedCopy(slot.valid()))).text, `${slot.name}: a sealed array`).toBe(expected);
      const fixed = slot.valid();
      Object.preventExtensions(fixed);
      expect((await slot.run(fixed)).text, `${slot.name}: a non-extensible array`).toBe(expected);
    }
  });

  /** The controls' values are the vectors' own, so "read exactly" above means the right bytes, not merely the same ones. */
  it("theControlsAreTheVectorsValues", async () => {
    expect((await SLOTS[0]!.run(viewAt(hex(c0.seed), 7))).text).toBe(`value ${c0.ek} ${c0.dk}`);
    expect((await SLOTS[1]!.run(viewAt(hex(c0.ek), 7))).text).toBe(`value ${c0.ct} ${c0.ss}`);
    expect((await SLOTS[2]!.run(viewAt(hex(c0.dk), 7))).text).toBe(`value ${c0.ss}`);
    expect((await SLOTS[6]!.run(viewAt(hex(k0.ek), 7))).text).toBe(`value ${k0.f3}`);
    expect((await SLOTS[8]!.run(viewAt(A.ek, 7))).text).toBe(`blob ${toHex(row.blob)}`);
    expect((await SLOTS[15]!.run(viewAt(row.blob, 7))).text).toBe(`opened ${toHex(row.plaintext)}`);
  });
});
