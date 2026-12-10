import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSpec, Oracle, flipBit, hex, kemFile, toHex, withCoefficient, type KemRefusalRow } from "./pqrows.testkit";
import { withSpy, type EngineMode, type SodiumSpy } from "./pqspy.testkit";
import { initSodium } from "./sodium";

/**
 * The web's checked ML-KEM-768 functions make every FIPS 203 input check themselves (every length, the ek modulus check
 * of §7.2, the dk hash check of §7.3) BEFORE libsodium is called, whatever libsodium checks, with ONE refusal for all of
 * them and for every engine fault (spec 01 §6.8, "Recipient keys"). Every refusal here is proven to come before the
 * engine: no `crypto_kem_*` function of libsodium was called. A damaged ciphertext of the right length is not refused:
 * implicit rejection gives a value.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const v = kemFile();
const c0 = v.cases.find((c) => c.name === "stream-0")!;
const EK = (): Uint8Array => hex(c0.ek);
const DK = (): Uint8Array => hex(c0.dk);
const CT = (): Uint8Array => hex(c0.ct);
const SEED = (): Uint8Array => hex(c0.seed);

type Refused = { refusalType: string; message: string; what: string };

/** Every refusal of one test, so the test can prove they are one and the same. */
function collector(): { add(r: S.Kem<unknown>, what: string): void; oneRefusal(): void } {
  const seen: Refused[] = [];
  return {
    add(r, what) {
      expect(r.ok, `${what}: refused, never a value`).toBe(false);
      if (!r.ok) seen.push({ refusalType: r.refusalType, message: r.message, what });
    },
    oneRefusal() {
      expect(seen.length).toBeGreaterThan(0);
      for (const r of seen) {
        expect(r.refusalType, `${r.what}: the same refusal type as ${seen[0]!.what}`).toBe(seen[0]!.refusalType);
        expect(r.message, `${r.what}: the same message as ${seen[0]!.what}`).toBe(seen[0]!.message);
      }
    },
  };
}

/** Runs `call` under a spy over `mode`, and asserts the refusal came before any engine call. */
async function refusedBeforeTheEngine(mode: EngineMode, what: string, call: () => Promise<S.Kem<unknown>>): Promise<S.Kem<unknown>> {
  return withSpy(mode, async (spy: SodiumSpy) => {
    const r = await call();
    expect(r.ok, `${what}: refused`).toBe(false);
    expect(spy.engineCalls, `${what}: no ML-KEM engine call (${spy.engineCallNames.join(", ")})`).toBe(0);
    return r;
  });
}

const notBytes = (x: unknown): Uint8Array => x as Uint8Array;

/** Inputs of the right length that are not a byte array: libsodium.js would read a string as its UTF-8 bytes. */
function lookalikes(n: number): Array<[string, Uint8Array]> {
  return [
    [`a string of ${n} characters`, notBytes("a".repeat(n))],
    [`an array of ${n} numbers`, notBytes(new Array<number>(n).fill(0))],
    [`a Uint16Array of ${n}`, notBytes(new Uint16Array(n))],
  ];
}

beforeAll(async () => {
  await initSodium();
});

/** The ek inputs FIPS 203 §7.2 refuses: lengths, and coefficients of 3,329 and 4,095 at both ends and the middle. */
function badEks(): Array<[string, Uint8Array]> {
  const ek = EK();
  return [
    ["ek of 1,183 bytes", ek.slice(0, HybridSpec.EK_BYTES - 1)],
    ["ek of 1,185 bytes", Uint8Array.from([...ek, 0])],
    ["an empty ek", new Uint8Array(0)],
    ["ek coefficient 0 = 3,329", withCoefficient(ek, 0, 3329)],
    ["ek coefficient 1 = 3,329", withCoefficient(ek, 1, 3329)],
    ["ek coefficient 384 = 3,329", withCoefficient(ek, 384, 3329)],
    ["ek last coefficient (767) = 3,329", withCoefficient(ek, 767, 3329)],
    ["ek coefficient 0 = 4,095", withCoefficient(ek, 0, 4095)],
    ["ek coefficient 1 = 4,095", withCoefficient(ek, 1, 4095)],
    ["ek last coefficient (767) = 4,095", withCoefficient(ek, 767, 4095)],
    ...lookalikes(HybridSpec.EK_BYTES),
  ];
}

/** The dk inputs FIPS 203 §7.3 refuses: lengths, and a stored H(ek) that is not the hash of the ek inside. */
function badDks(): Array<[string, Uint8Array]> {
  const dk = DK();
  return [
    ["dk of 2,399 bytes", dk.slice(0, HybridSpec.DK_BYTES - 1)],
    ["dk of 2,401 bytes", Uint8Array.from([...dk, 0])],
    ["an empty dk", new Uint8Array(0)],
    ["dk with its H(ek) changed (first byte)", flipBit(dk, HybridSpec.DK_HASH_AT)],
    ["dk with its H(ek) changed (last byte)", flipBit(dk, HybridSpec.DK_HASH_AT + 31, 7)],
    ["dk with the ek inside it changed", flipBit(dk, HybridSpec.DK_EK_AT + 10)],
    ["dk with the last byte of the ek inside it changed", flipBit(dk, HybridSpec.DK_HASH_AT - 1, 7)],
    ...lookalikes(HybridSpec.DK_BYTES),
  ];
}

function badCts(): Array<[string, Uint8Array]> {
  const ct = CT();
  return [
    ["ct of 1,087 bytes", ct.slice(0, HybridSpec.CT_BYTES - 1)],
    ["ct of 1,089 bytes", Uint8Array.from([...ct, 0])],
    ["an empty ct", new Uint8Array(0)],
    ...lookalikes(HybridSpec.CT_BYTES),
  ];
}

function badSeeds(): Array<[string, Uint8Array]> {
  const seed = SEED();
  return [
    ["seed of 63 bytes", seed.slice(0, 63)],
    ["seed of 65 bytes", Uint8Array.from([...seed, 0])],
    ["seed of 32 bytes (d alone)", seed.slice(0, 32)],
    ["an empty seed", new Uint8Array(0)],
    ...lookalikes(HybridSpec.SEED_BYTES),
  ];
}

describe("MlKem768RefusalTest", () => {
  /**
   * Every ML-KEM row of the file's refusals, through the product. The two rows that give a 31- or 33-byte message are
   * not walked: no shipped interface takes a message (the source guard proves it), so there is no input to give them.
   */
  it("everyRefusalRowIsRefusedBeforeTheEngine", async () => {
    expect(v.refusals.mlkem.length).toBe(13);
    const withMessage = v.refusals.mlkem.filter((r) => r.m !== undefined).map((r) => r.name);
    expect(withMessage).toEqual(["m of 31 bytes", "m of 33 bytes"]);
    const one = collector();
    for (const mode of ["real", "accepting"] as const) {
      for (const row of v.refusals.mlkem.filter((r) => r.m === undefined)) {
        one.add(await refusedBeforeTheEngine(mode, `${row.name} (${mode} engine)`, () => walk(row)), row.name);
      }
    }
    one.oneRefusal();
  });

  it("anEkFailingTheInputChecksIsRefusedBeforeTheEngine", async () => {
    const one = collector();
    for (const mode of ["real", "accepting"] as const) {
      for (const [what, ek] of badEks()) one.add(await refusedBeforeTheEngine(mode, `${what} (${mode})`, () => S.kemEncaps(ek)), what);
    }
    one.oneRefusal();
    for (const [what, ek] of badEks()) expect(S.ekPasses(ek), what).toBe(false);
  });

  /** Controls: a coefficient of 3,328 is below q, so that ek passes and is encapsulated to; the check is not over-strict. */
  it("aCoefficientOf3328IsAccepted", async () => {
    for (const i of [0, 1, 384, 767]) {
      const ek = withCoefficient(EK(), i, 3328);
      expect(S.ekPasses(ek), `coefficient ${i} = 3,328`).toBe(true);
      await withSpy("real", async (spy) => {
        const r = await S.kemEncaps(ek);
        expect(r.ok, `coefficient ${i} = 3,328 is encapsulated to`).toBe(true);
        expect(spy.engineCalls).toBe(1);
      });
    }
  });

  it("aDkFailingTheInputChecksIsRefusedBeforeTheEngine", async () => {
    const one = collector();
    for (const mode of ["real", "accepting"] as const) {
      for (const [what, dk] of badDks()) one.add(await refusedBeforeTheEngine(mode, `${what} (${mode})`, () => S.kemDecaps(dk, CT())), what);
    }
    one.oneRefusal();
    for (const [what, dk] of badDks()) expect(S.dkPasses(dk), what).toBe(false);
  });

  it("aCtOfTheWrongLengthIsRefusedBeforeTheEngine", async () => {
    const one = collector();
    for (const mode of ["real", "accepting"] as const) {
      for (const [what, ct] of badCts()) one.add(await refusedBeforeTheEngine(mode, `${what} (${mode})`, () => S.kemDecaps(DK(), ct)), what);
    }
    one.oneRefusal();
  });

  it("aSeedOfTheWrongLengthIsRefusedBeforeTheEngine", async () => {
    const one = collector();
    for (const mode of ["real", "accepting"] as const) {
      for (const [what, seed] of badSeeds()) one.add(await refusedBeforeTheEngine(mode, `${what} (${mode})`, () => S.kemKeypairFromSeed(seed)), what);
    }
    one.oneRefusal();
  });

  /** An engine that throws, an Error or not, is the one refusal on every call, never its own exception. */
  it("anEngineFaultIsTheSameOneRefusal", async () => {
    const one = collector();
    for (const mode of ["throwing", "throwing-a-non-error"] as const) {
      await withSpy(mode, async (spy) => {
        one.add(await S.kemKeypairFromSeed(SEED()), `keys (${mode})`);
        one.add(await S.kemEncaps(EK()), `encapsulation (${mode})`);
        one.add(await S.kemDecaps(DK(), CT()), `decapsulation (${mode})`);
        expect(spy.engineCalls, "each call reached the engine once").toBe(3);
      });
    }
    one.oneRefusal();
  });

  /** An engine's answer is held to the same form: keys that would be refused, or secrets of the wrong size, never pass. */
  it("anEngineAnswerOutOfFormIsRefused", async () => {
    const one = collector();
    // The accepting engine's all-zero dk does not hold the SHA3-256 of its ek: the pair is refused.
    await withSpy("accepting", async () => {
      one.add(await S.kemKeypairFromSeed(SEED()), "keys whose dk fails the hash check");
    });
    await withSpy("wrong-sizes", async () => {
      one.add(await S.kemKeypairFromSeed(SEED()), "keys with an ek of 1,183 bytes");
      one.add(await S.kemEncaps(EK()), "an encapsulation with a ct of 1,087 bytes and a secret of 33");
      one.add(await S.kemDecaps(DK(), CT()), "a decapsulation giving a secret of 31 bytes");
    });
    one.oneRefusal();
  });

  /** ML-KEM's implicit rejection gives a wrong secret, never an error: a damaged ct of the right length is decapsulated. */
  it("implicitRejectionGivesAValueNotARefusal", async () => {
    for (const [what, ct] of [
      ["ct with its first bit flipped", flipBit(CT(), 0)],
      ["ct with its last bit flipped", flipBit(CT(), HybridSpec.CT_BYTES - 1, 7)],
      ["an all-zero ct", new Uint8Array(HybridSpec.CT_BYTES)],
      ["another case's ct", hex(v.cases[1]!.ct)],
    ] as Array<[string, Uint8Array]>) {
      await withSpy("real", async (spy) => {
        const r = await S.kemDecaps(DK(), ct);
        expect(r.ok, `${what}: a value`).toBe(true);
        if (r.ok) expect(toHex(r.value), what).toBe(toHex(Oracle.implicitRejection(SEED().subarray(32), ct)));
        expect(spy.engineCalls, `${what}: decapsulated once`).toBe(1);
      });
    }
  });

  /** The checked functions leave the caller's arrays as they were: the keys are the caller's to wipe. */
  it("theCallersArraysAreLeftAsTheyWere", async () => {
    const ek = EK();
    const dk = DK();
    const ct = CT();
    const seed = SEED();
    expect((await S.kemEncaps(ek)).ok).toBe(true);
    expect((await S.kemDecaps(dk, ct)).ok).toBe(true);
    expect((await S.kemKeypairFromSeed(seed)).ok).toBe(true);
    expect(toHex(ek)).toBe(c0.ek);
    expect(toHex(dk)).toBe(c0.dk);
    expect(toHex(ct)).toBe(c0.ct);
    expect(toHex(seed)).toBe(c0.seed);
  });
});

function walk(row: KemRefusalRow): Promise<S.Kem<unknown>> {
  const base = v.cases.find((c) => c.name === row.case);
  const input = (key: "seed" | "ek" | "ct" | "dk"): Uint8Array => {
    const own = row[key];
    if (own !== undefined) return hex(own);
    if (base === undefined) throw new Error(`test bug: ${row.name} names no case`);
    return hex(base[key]);
  };
  switch (row.op) {
    case "keygen":
      return S.kemKeypairFromSeed(input("seed"));
    case "encaps":
      return S.kemEncaps(input("ek"));
    case "decaps":
      return S.kemDecaps(input("dk"), input("ct"));
  }
}
