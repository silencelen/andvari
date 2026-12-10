import { createHash } from "node:crypto";
import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSpec, Oracle, hex, kemFile, toHex } from "./pqrows.testkit";
import { withSpy } from "./pqspy.testkit";
import { initSodium } from "./sodium";

/**
 * spec/test-vectors/ml-kem-768.json through the web's own checked ML-KEM-768 functions over libsodium: keys come only
 * from the 64-byte seed d ‖ z, encapsulation with the row's message (fixed through the random source, since no shipped
 * interface takes it), decapsulation and implicit rejection, and the 100-iteration accumulated known answer, which ties
 * the engine to FIPS 203 independently of the file's own outputs.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const v = kemFile();

function value<T>(r: S.Kem<T>, what: string): T {
  if (!r.ok) throw new Error(`${what}: refused (${r.refusalType}: ${r.message})`);
  return r.value;
}

beforeAll(async () => {
  await initSodium();
});

describe("MlKem768VectorTest", () => {
  it("keysFromTheSeedAreTheVectorsKeys", async () => {
    expect(v.cases.length).toBe(6);
    for (const c of v.cases) {
      const seed = hex(c.seed);
      const pair = value(await S.kemKeypairFromSeed(seed), c.name);
      expect(toHex(pair.ek), `ek of ${c.name}`).toBe(c.ek);
      expect(toHex(pair.dk), `dk of ${c.name}`).toBe(c.dk);
      expect(pair.ek.length).toBe(HybridSpec.EK_BYTES);
      expect(pair.dk.length).toBe(HybridSpec.DK_BYTES);
      // Seed order: dk ends with z, the second half of the seed.
      expect(toHex(pair.dk.subarray(HybridSpec.DK_Z_AT)), `dk of ${c.name} ends with z`).toBe(c.seed.slice(64));
      expect(toHex(seed), "the seed is the caller's to wipe, untouched here").toBe(c.seed);
    }
  });

  it("encapsulationWithTheVectorsMessageGivesItsCiphertextAndSecret", async () => {
    for (const c of v.cases) {
      const e = value(await S.kemEncapsWithMessage(hex(c.ek), hex(c.m)), c.name);
      expect(toHex(e.ct), `ct of ${c.name}`).toBe(c.ct);
      expect(toHex(e.ss), `ss of ${c.name}`).toBe(c.ss);
    }
  });

  it("decapsulationGivesTheSecretAndImplicitRejectionForEveryDamagedCiphertext", async () => {
    for (const c of v.cases) {
      expect(toHex(value(await S.kemDecaps(hex(c.dk), hex(c.ct)), c.name)), `ss of ${c.name}`).toBe(c.ss);
      expect(c.rejections.length).toBe(3);
      for (const r of c.rejections) {
        const ss = value(await S.kemDecaps(hex(c.dk), hex(r.ct)), `${c.name} ${r.name}: a value, never a refusal`);
        expect(toHex(ss), `${c.name} ${r.name}`).toBe(r.ss);
        // The implicit-rejection value of FIPS 203, from an independent SHAKE256.
        expect(toHex(Oracle.implicitRejection(hex(c.seed).subarray(32), hex(r.ct))), `${c.name} ${r.name} = J(z || ct)`).toBe(r.ss);
      }
    }
  });

  it("aRandomEncapsulationOpensWithTheKeysOwnDecapsulation", async () => {
    const c = v.cases[0]!;
    const e = value(await S.kemEncaps(hex(c.ek)), "fresh encapsulation");
    expect(e.ct.length).toBe(HybridSpec.CT_BYTES);
    expect(e.ss.length).toBe(32);
    expect(toHex(e.ct)).not.toBe(c.ct);
    expect(toHex(value(await S.kemDecaps(hex(c.dk), e.ct), "decapsulation"))).toBe(toHex(e.ss));
  });

  /** The shipped encapsulation draws exactly one 32-byte message from the platform random source, and wipes it. */
  it("theShippedEncapsulationDrawsOne32ByteMessageAndWipesIt", async () => {
    const c = v.cases[1]!;
    await withSpy("real", async (spy) => {
      value(await S.kemEncaps(hex(c.ek)), "fresh encapsulation");
      expect(spy.randomDraws, "one draw of 32 bytes").toEqual([32]);
      expect(spy.engineCallNames, "one call of the engine").toEqual(["crypto_kem_mlkem768_enc_deterministic"]);
      const drawn = spy.secrets.filter(([n]) => n.startsWith("randomBytes"));
      expect(drawn.length).toBe(1);
      expect(drawn[0]![1].every((b) => b === 0), "the message is wiped once the encapsulation returns").toBe(true);
    });
  });

  it("theInputChecksAloneAcceptEveryVectorKey", () => {
    for (const c of v.cases) {
      expect(S.ekPasses(hex(c.ek)), `ek of ${c.name}`).toBe(true);
      expect(S.dkPasses(hex(c.dk)), `dk of ${c.name}`).toBe(true);
    }
  });

  /**
   * The C2SP accumulated known answer (Go crypto/mlkem TestAccumulated), 100 iterations, through the product's checked
   * functions: s = SHAKE128 of the empty input, read as a stream; each iteration takes a seed (64), a message (32) and
   * a foreign ciphertext (1,088) from s, and absorbs ek, ct, ss and the decapsulation of the foreign ciphertext into a
   * SHAKE128 accumulator, whose first 32 bytes are the answer. Node's own SHAKE128 supplies both streams.
   */
  it("theAccumulatedKnownAnswerOf100IterationsMatches", async () => {
    const row = v.accumulated.rows.find((r) => r.iterations === 100);
    expect(row, "ml-kem-768.json carries the 100-iteration answer").toBeDefined();
    const n = 100;
    const step = 64 + 32 + 1088;
    const stream = new Uint8Array(createHash("shake128", { outputLength: n * step }).digest());
    const o = createHash("shake128", { outputLength: 32 });
    for (let i = 0; i < n; i++) {
      const at = i * step;
      const seed = stream.slice(at, at + 64);
      const m = stream.slice(at + 64, at + 96);
      const ct1 = stream.slice(at + 96, at + step);
      const keys = value(await S.kemKeypairFromSeed(seed), `keys at ${i}`);
      o.update(keys.ek);
      const e = value(await S.kemEncapsWithMessage(keys.ek, m), `encapsulation at ${i}`);
      o.update(e.ct);
      o.update(e.ss);
      expect(toHex(value(await S.kemDecaps(keys.dk, e.ct), `decapsulation at ${i}`)), `decapsulation at ${i}`).toBe(toHex(e.ss));
      o.update(value(await S.kemDecaps(keys.dk, ct1), `implicit rejection at ${i}`));
    }
    expect(o.digest("hex")).toBe(row!.hash);
  });
});
