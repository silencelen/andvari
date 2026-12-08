import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import { fromB64, toB64 } from "./bytes";
import { sealOpen, sealTo } from "./provider";
import { Sealed, SealedAlgorithmUnknownError } from "./sealed";
import { CryptoError, initSodium } from "./sodium";

/**
 * `sealed-prefix.json` (spec 01 §6.7), the same file core's `SealedPrefixVectorTest` grades: every blob sealed to a
 * public key is `id ‖ seal`, and a reader opens only id 0x01. Graded row by row through {@link Sealed}.
 */
const vectorsDir = fileURLToPath(new URL("../../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "sealed-prefix.json", "utf-8"));

interface Row {
  name: string;
  sealedB64: string;
  expect: { ok: boolean; algorithm: number | null; verdict?: string };
}

beforeAll(async () => {
  await initSodium();
});

describe("sealed-prefix.json", () => {
  const pub = () => fromB64(v.recipientPubB64);
  const priv = () => fromB64(v.recipientPrivB64);
  const plain = () => fromB64(v.plaintextB64);

  it("every row has its outcome: id 0x01 opens, every other id, none and a bare seal need a newer andvari", () => {
    const rows = v.open as Row[];
    expect(rows.length).toBeGreaterThanOrEqual(8);
    for (const r of rows) {
      const sealed = fromB64(r.sealedB64);
      expect(Sealed.algorithmOf(sealed), r.name).toBe(r.expect.algorithm);
      expect(Sealed.isKnown(sealed), r.name).toBe(r.expect.ok);
      if (r.expect.ok) {
        expect(toB64(Sealed.open(pub(), priv(), sealed)), r.name).toBe(v.plaintextB64);
      } else {
        expect(r.expect.verdict, r.name).toBe("needs_newer_andvari");
        let caught: unknown = null;
        try {
          Sealed.open(pub(), priv(), sealed);
        } catch (e) {
          caught = e;
        }
        expect(caught, r.name).toBeInstanceOf(SealedAlgorithmUnknownError);
        expect(caught, r.name).toBeInstanceOf(CryptoError);
        expect((caught as SealedAlgorithmUnknownError).algorithm, r.name).toBe(r.expect.algorithm);
        expect((caught as SealedAlgorithmUnknownError).verdict, r.name).toBe("needs_newer_andvari");
      }
    }
  });

  it("the id is read before any key is used: an unknown id is refused even with a wrong key pair", () => {
    const wrong = new Uint8Array(32).fill(7);
    for (const r of (v.open as Row[]).filter((x) => !x.expect.ok)) {
      expect(() => Sealed.open(wrong, wrong, fromB64(r.sealedB64)), r.name).toThrow(SealedAlgorithmUnknownError);
    }
    // A known id under the wrong key is a seal that does not open: a CryptoError, never the newer-andvari state.
    const known = (v.open as Row[]).find((x) => x.expect.ok)!;
    let caught: unknown = null;
    try {
      Sealed.open(wrong, wrong, fromB64(known.sealedB64));
    } catch (e) {
      caught = e;
    }
    expect(caught).toBeInstanceOf(CryptoError);
    expect(caught).not.toBeInstanceOf(SealedAlgorithmUnknownError);
  });

  it("the bare seal is seal.json's and still opens as crypto_box_seal; the 0x01 row is the same bytes with the id in front", () => {
    const bare = fromB64(v.bareSealB64);
    expect(Sealed.algorithmOf(bare)).toBe(0x48);
    // The refusal is the reader's rule, not a broken seal.
    expect(toB64(sealOpen(pub(), priv(), bare))).toBe(v.plaintextB64);
    const row01 = (v.open as Row[]).find((x) => x.expect.ok && x.expect.algorithm === 1)!;
    const bytes01 = fromB64(row01.sealedB64);
    expect(bytes01[0]).toBe(0x01);
    expect(toB64(bytes01.subarray(1))).toBe(v.bareSealB64);
  });

  it("a seal written here has id 0x01, one byte more than crypto_box_seal, and opens here and as a bare seal after the id", () => {
    expect(Sealed.X25519_SEALED_BOX).toBe(0x01);
    expect(Sealed.RESERVED_HYBRID).toBe(0x02);
    const fresh = Sealed.seal(pub(), plain());
    expect(Sealed.algorithmOf(fresh)).toBe(Sealed.X25519_SEALED_BOX);
    expect(fresh.length).toBe(1 + 48 + plain().length);
    expect(toB64(Sealed.open(pub(), priv(), fresh))).toBe(v.plaintextB64);
    // What core opens: crypto_box_seal_open of the bytes after the id.
    expect(toB64(sealOpen(pub(), priv(), fresh.subarray(1)))).toBe(v.plaintextB64);
    expect(sealTo(pub(), plain()).length).toBe(fresh.length - 1);
  });
});
