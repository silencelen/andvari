import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSpec, Oracle, f3File, hex, kemFile, toHex, withCoefficient } from "./pqrows.testkit";
import { withSpy } from "./pqspy.testkit";
import { boxKeypairFromSeed } from "./provider";
import { CryptoError, initSodium } from "./sodium";

/**
 * spec/test-vectors/f3.json (spec 01 §5.6): the account's ML-KEM-768 key from its identity seed, and the identity
 * fingerprint F3 = SHA-256("andvari/v2|identity-f3" ‖ 0x00 ‖ identityPub ‖ SHA-256(ek) ‖ pqSigPlace), whose place is
 * empty today; a filled place is never hashed as if it were empty, and no F3 is made of a key of the wrong length or of
 * an ek that FIPS 203 refuses.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const v = f3File();
const ACCOUNT_KEM_INFO = "andvari/v2|account-mlkem768";

beforeAll(async () => {
  await initSodium();
});

function f3Value(o: S.F3Outcome, what: string): Uint8Array {
  if (o.kind !== "value") throw new Error(`${what}: ${o.kind}, not a value`);
  return o.f3;
}

describe("IdentityF3VectorTest", () => {
  it("theAccountKeyComesFromTheIdentitySeed", async () => {
    expect(v.cases.length).toBe(2);
    for (const c of v.cases) {
      const seed = hex(c.identitySeed);
      // The 64-byte seed d ‖ z, from an independent HKDF.
      expect(toHex(Oracle.hkdf(seed, new TextEncoder().encode(ACCOUNT_KEM_INFO), 64)), `kemSeed of ${c.name}`).toBe(c.kemSeed);
      await withSpy("real", async (spy) => {
        const pair = await S.accountKemFromIdentitySeed(seed);
        expect(toHex(pair.ek), `ek of ${c.name}`).toBe(c.ek);
        expect(toHex(seed), "the identity seed is the caller's to wipe, untouched here").toBe(c.identitySeed);
        expect(spy.kemSeeds.length, "one key generation").toBe(1);
        expect(toHex(spy.kemSeedsAtCall[0]!), "the engine was handed d || z").toBe(c.kemSeed);
        expect(spy.kemSeeds[0]!.every((b) => b === 0), "the 64-byte seed is wiped as soon as the pair is made").toBe(true);
        // The dk is the seed-form key's own.
        const again = await S.kemKeypairFromSeed(hex(c.kemSeed));
        expect(again.ok).toBe(true);
        if (again.ok) expect(toHex(pair.dk)).toBe(toHex(again.value.dk));
      });
      expect(toHex(boxKeypairFromSeed(hex(c.identitySeed)).publicKey), `identityPub of ${c.name}`).toBe(c.identityPub);
    }
  });

  it("f3ShortFormAndLinkF", async () => {
    for (const c of v.cases) {
      const value = f3Value(await S.f3(hex(c.identityPub), hex(c.ek), hex(c.pqSigPlace)), c.name);
      expect(toHex(value), `F3 of ${c.name}`).toBe(c.f3);
      expect(toHex(Oracle.sha256(hex(c.ek)))).toBe(c.ekSha256);
      expect(S.f3ShortForm(value)).toBe(c.shortForm);
      expect(S.f3LinkF(value)).toBe(c.linkF);
    }
  });

  it("everyPlaceRow", async () => {
    expect(v.places.length).toBe(9);
    const c = v.cases[0]!;
    for (const row of v.places) {
      const got = await S.f3(hex(c.identityPub), hex(c.ek), hex(row.place));
      switch (row.expect) {
        case "empty":
          expect(toHex(f3Value(got, row.name)), row.name).toBe(c.f3);
          break;
        case "needs_newer_andvari":
          expect(got.kind, row.name).toBe("needs_newer_andvari");
          break;
        case "malformed":
          expect(got.kind, row.name).toBe("malformed");
          break;
      }
    }
  });

  it("keysOfTheWrongSizeAreMalformed", async () => {
    const c = v.cases[0]!;
    const pub = hex(c.identityPub);
    const ek = hex(c.ek);
    const empty = new Uint8Array(3);
    for (const [what, p, k] of [
      ["identity key of 31 bytes", pub.slice(0, 31), ek],
      ["identity key of 33 bytes", Uint8Array.from([...pub, 0]), ek],
      ["an empty identity key", new Uint8Array(0), ek],
      ["ek of 1,183 bytes", pub, ek.slice(0, HybridSpec.EK_BYTES - 1)],
      ["ek of 1,185 bytes", pub, Uint8Array.from([...ek, 0])],
      ["an empty ek", pub, new Uint8Array(0)],
      ["an identity key that is a string", "x".repeat(32) as unknown as Uint8Array, ek],
      ["an ek that is a string", pub, "x".repeat(HybridSpec.EK_BYTES) as unknown as Uint8Array],
    ] as Array<[string, Uint8Array, Uint8Array]>) {
      expect((await S.f3(p, k, empty)).kind, what).toBe("malformed");
    }
  });

  /** F3 is never computed over an ML-KEM key that FIPS 203 refuses: the ek rows of ml-kem-768.json, and more. */
  it("anEkTheModulusCheckRefusesIsMalformed", async () => {
    const kem = kemFile();
    const ekRows = kem.refusals.mlkem.filter((r) => r.ek !== undefined);
    expect(ekRows.map((r) => r.name)).toEqual(["ek coefficient 0 equals q (3329)", "ek last coefficient equals 4095", "ek of 1183 bytes", "ek of 1185 bytes"]);
    const c = v.cases[0]!;
    const empty = new Uint8Array(3);
    for (const row of ekRows) {
      expect(S.ekPasses(hex(row.ek!)), row.name).toBe(false);
      expect((await S.f3(hex(c.identityPub), hex(row.ek!), empty)).kind, row.name).toBe("malformed");
    }
    for (const i of [0, 1, 384, 767]) {
      for (const bad of [3329, 4095]) {
        expect((await S.f3(hex(c.identityPub), withCoefficient(hex(c.ek), i, bad), empty)).kind, `coefficient ${i} = ${bad}`).toBe("malformed");
      }
      // Control: 3,328 is below q, so that key has an F3.
      expect((await S.f3(hex(c.identityPub), withCoefficient(hex(c.ek), i, 3328), empty)).kind, `coefficient ${i} = 3,328`).toBe("value");
    }
  });

  it("anIdentitySeedOfTheWrongSizeIsRefused", async () => {
    for (const n of [0, 31, 33, 64]) {
      await withSpy("real", async (spy) => {
        let caught: unknown = null;
        try {
          await S.accountKemFromIdentitySeed(new Uint8Array(n).fill(1));
        } catch (e) {
          caught = e;
        }
        expect(caught, `identity seed of ${n} bytes`).toBeInstanceOf(CryptoError);
        expect(spy.engineCalls, `identity seed of ${n} bytes: no key generation`).toBe(0);
      });
    }
  });
});
