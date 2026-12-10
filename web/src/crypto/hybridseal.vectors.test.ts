import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSealFile, HybridSpec, Oracle, toHex, type HOpenRow } from "./pqrows.testkit";
import { withSpy } from "./pqspy.testkit";
import { initSodium } from "./sodium";

/**
 * spec/test-vectors/hybrid-seal.json (spec 01 §6.8), written by an independent oracle: every seal row is sealed again
 * through the web's shipped sealer with the row's ephemeral secret and ML-KEM message fixed through the random source,
 * and the blob must be the row's byte for byte; every intermediate is recomputed here from independent primitives
 * (Node's SHA-256 and HKDF, tweetnacl's X25519, @noble/ciphers' AEAD; ML-KEM from the product's checked encapsulation)
 * and must be the row's; every blob opens with the recipient's keys to the row's plaintext. Then every open row.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const f = new HybridSealFile();

beforeAll(async () => {
  await initSodium();
});

describe("HybridSealVectorTest", () => {
  it("theFileHasEveryPurposeAndEverySizeAndNamesItsOracle", () => {
    const oracle = f.json["oracle"] as Record<string, unknown> | undefined;
    expect(oracle).toBeDefined();
    for (const k of ["description", "python", "cryptography", "openssl", "mlkem", "xchacha", "x25519", "hkdf"]) {
      const val = oracle![k];
      expect(typeof val === "string" && val.trim().length > 0, `oracle.${k} is recorded`).toBe(true);
    }
    expect(f.json["label"]).toBe(HybridSpec.LABEL);
    expect(f.recipients.size, "at least two recipients").toBeGreaterThanOrEqual(2);
    for (const p of HybridSpec.PURPOSES) for (const s of ["typical", "empty", "largest"]) f.row(p, s); // exactly one each
    expect(f.seals.length, "one typical, one empty and one largest row per purpose, no more").toBe(HybridSpec.PURPOSES.length * 3);
    expect(new Set(f.seals.map((r) => r.purpose))).toEqual(new Set(HybridSpec.PURPOSES));
    expect(new Set(f.seals.map((r) => r.recipient)).size, "the seal rows use at least two recipients").toBeGreaterThanOrEqual(2);
    expect(new Set(f.seals.map((r) => toHex(r.ephPriv))).size, "every row has its own ephPriv").toBe(f.seals.length);
    expect(new Set(f.seals.map((r) => toHex(r.m))).size, "every row has its own ML-KEM message").toBe(f.seals.length);
    for (const r of f.seals) {
      if (r.size === "empty") expect(r.plaintext.length, r.name).toBe(0);
      else if (r.size === "typical") expect(r.plaintext.length >= 1 && r.plaintext.length <= 64, `${r.name}: 1..64 bytes`).toBe(true);
      else if (r.size === "largest") expect(r.plaintext.length, r.name).toBeGreaterThan(64);
      else throw new Error(`${r.name}: unknown size ${r.size}`);
      // The web's key floor refuses a sealed plaintext of 32 or 64 zero bytes as a wiped key.
      expect(r.plaintext.length === 0 || r.plaintext.some((b) => b !== 0), `${r.name}: plaintext is not all zero`).toBe(true);
    }
  });

  it("theRecipientsKeysAreWhatTheirSeedsAndSecretsGive", async () => {
    for (const rc of f.recipients.values()) {
      expect(toHex(Oracle.x25519Base(rc.skX)), `pkX of ${rc.name}`).toBe(toHex(rc.pkX));
      const pair = await S.kemKeypairFromSeed(rc.kemSeed);
      expect(pair.ok, rc.name).toBe(true);
      if (!pair.ok) continue;
      expect(toHex(pair.value.ek), `ek of ${rc.name}`).toBe(toHex(rc.ek));
      expect(toHex(pair.value.dk), `dk of ${rc.name}`).toBe(toHex(rc.dk));
      expect(toHex(Oracle.sha256(rc.ek)), `SHA-256(ek) of ${rc.name}`).toBe(toHex(rc.ekSha256));
      expect(rc.ek.length).toBe(HybridSpec.EK_BYTES);
      expect(rc.dk.length).toBe(HybridSpec.DK_BYTES);
    }
  });

  /** Every intermediate of every row, recomputed here: the oracle, the independent primitives and the product's ML-KEM agree. */
  it("everyIntermediateIsTheRowsByteForByte", async () => {
    for (const r of f.seals) {
      const rc = f.recipientOf(r);
      const n = r.name;
      // Step 2: (ssK, ct) = ML-KEM-768.Encaps(ek) with the row's message.
      const e = await S.kemEncapsWithMessage(rc.ek, r.m);
      expect(e.ok, n).toBe(true);
      if (!e.ok) continue;
      expect(toHex(e.value.ss), `ssK of ${n}`).toBe(toHex(r.ssK));
      expect(toHex(e.value.ct), `ct of ${n}`).toBe(toHex(r.ct));
      expect(r.ct.length).toBe(HybridSpec.CT_BYTES);
      // Step 3: eph and ssX, from both sides.
      expect(toHex(Oracle.x25519Base(r.ephPriv)), `eph of ${n}`).toBe(toHex(r.eph));
      expect(toHex(Oracle.x25519(r.ephPriv, rc.pkX)), `ssX of ${n} (sender)`).toBe(toHex(r.ssX));
      expect(toHex(Oracle.x25519(rc.skX, r.eph)), `ssX of ${n} (reader)`).toBe(toHex(r.ssX));
      expect(r.ssX.some((b) => b !== 0), `ssX of ${n} is not all zero`).toBe(true);
      // Step 4: ikm = ssK ‖ ssX, the ML-KEM secret first.
      expect(toHex(r.ikm), `ikm of ${n}`).toBe(toHex(r.ssK) + toHex(r.ssX));
      // Step 5: the info, raw bytes, built here from its parts.
      const info = HybridSpec.info(r.ct, r.eph, rc.ek, rc.pkX, r.purpose);
      expect(info.length, `info length of ${n}`).toBe(1215 + r.purpose.length);
      expect(r.infoLength, `infoLength of ${n}`).toBe(info.length);
      expect(toHex(r.info), `info of ${n}: raw bytes, no part hex- or base64-encoded`).toBe(toHex(info));
      expect(new TextDecoder().decode(r.info.subarray(0, 30)), "the info starts with the label").toBe(HybridSpec.LABEL);
      expect(r.info[30], "then one zero byte").toBe(0);
      expect(toHex(Oracle.hkdf(r.ikm, r.info, HybridSpec.OKM_BYTES)), `okm of ${n}`).toBe(toHex(r.okm));
      // Step 6: key, nonce, AD, AEAD.
      expect(toHex(r.key), `key of ${n}`).toBe(toHex(r.okm.subarray(0, 32)));
      expect(toHex(r.nonce), `nonce of ${n}`).toBe(toHex(r.okm.subarray(32, 56)));
      expect(toHex(r.ad), `ad of ${n}`).toBe(toHex(HybridSpec.ad(r.purpose)));
      expect(toHex(Oracle.aeadEncrypt(r.key, r.nonce, r.plaintext, r.ad)), `aead of ${n}`).toBe(toHex(r.aead));
      expect(r.aead.length).toBe(r.plaintext.length + HybridSpec.TAG_BYTES);
      // Step 7: the blob.
      expect(toHex(r.blob), `blob of ${n}`).toBe(toHex(HybridSpec.blob(r.eph, r.ct, r.aead)));
      expect(r.blob.length, `1,137 bytes over the plaintext: ${n}`).toBe(r.plaintext.length + HybridSpec.OVERHEAD);
      expect(r.blobLength).toBe(r.blob.length);
    }
  });

  /** The product, with the row's ephPriv and message as its random draws, writes the row's blob byte for byte. */
  it("theProductsSealIsTheRowsBlob", async () => {
    for (const r of f.seals) {
      const rc = f.recipientOf(r);
      const sealed = await S.sealDeterministic(r.purpose, rc.pkX, rc.ek, rc.ekSha256, r.plaintext, r.ephPriv, r.m);
      expect(sealed.kind, r.name).toBe("blob");
      if (sealed.kind !== "blob") continue;
      expect(toHex(sealed.blob), `blob of ${r.name}`).toBe(toHex(r.blob));
      expect(sealed.blob[0], r.name).toBe(HybridSpec.ID);
    }
  });

  it("everyRowsBlobOpensToItsPlaintext", async () => {
    for (const r of f.seals) {
      const rc = f.recipientOf(r);
      const opened = await S.open(r.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, r.blob.slice());
      expect(opened.kind, r.name).toBe("opened");
      if (opened.kind === "opened") expect(toHex(opened.plaintext), r.name).toBe(toHex(r.plaintext));
    }
  });

  /** A fresh seal by the shipped sealer, to the same recipient and purpose, opens to the same plaintext. */
  it("aFreshSealOfEveryRowOpens", async () => {
    for (const r of f.seals) {
      const rc = f.recipientOf(r);
      const sealed = await S.seal(r.purpose, rc.pkX, rc.ek, rc.ekSha256, r.plaintext);
      expect(sealed.kind, r.name).toBe("blob");
      if (sealed.kind !== "blob") continue;
      expect(sealed.blob.length, r.name).toBe(r.blob.length);
      expect(sealed.blob[0]).toBe(HybridSpec.ID);
      expect(toHex(sealed.blob), `${r.name}: a fresh seal is not the vector's`).not.toBe(toHex(r.blob));
      const opened = await S.open(r.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, sealed.blob);
      expect(opened.kind, r.name).toBe("opened");
      if (opened.kind === "opened") expect(toHex(opened.plaintext)).toBe(toHex(r.plaintext));
    }
  });

  /** The required open rows exist, and every open row has its outcome through the product. */
  it("everyOpenRowHasItsOutcome", async () => {
    const required: Record<string, string | null> = {
      "opens": "opens", "id": null, "empty": "needs_newer_andvari", "without-id": null,
      "truncated": "unopenable", "extended": "unopenable", "below-minimum": "unopenable",
      "flip-eph": "unopenable", "flip-ct-first": "unopenable", "flip-ct-last": "unopenable",
      "flip-aead-body": "unopenable", "flip-tag": "unopenable", "small-order-eph": "unopenable",
      "other-purpose": "unopenable", "ad-id-01": "unopenable", "ad-without-id": "unopenable",
      "ad-other-purpose": "unopenable", "info-other-purpose": "unopenable", "other-recipient": "unopenable",
      "x25519-only-other": "unopenable", "mlkem-only-other": "unopenable", "foreign-ct": "unopenable",
    };
    expect(new Set(f.opens.map((o) => o.case)), "the open rows' cases are exactly the required ones").toEqual(new Set(Object.keys(required)));
    for (const p of HybridSpec.PURPOSES) {
      for (const c of ["opens", "other-purpose", "flip-tag", "flip-ct-first", "ad-id-01"]) {
        expect(f.opens.some((o) => o.case === c && o.purpose === p), `an open row '${c}' for ${p}`).toBe(true);
      }
    }
    const ids = new Set(f.opens.filter((o) => o.case === "id").map((o) => o.blob[0]!));
    for (const id of [0x00, 0x01, 0x03, 0x80, 0xff]) expect(ids.has(id), `an id row for 0x${id.toString(16)}`).toBe(true);
    expect(f.opens.filter((o) => o.case === "small-order-eph").length, "one row per point of small order").toBe(7);

    for (const o of f.opens) {
      const want = required[o.case];
      if (want !== null && want !== undefined) expect(o.expect, `${o.name}: the case's outcome`).toBe(want);
      if (o.case === "id") expect(o.expect, o.name).toBe(o.blob[0] === 0x01 ? "old_seal" : o.blob[0] === 0x02 ? "opens" : "needs_newer_andvari");
      if (o.case === "without-id") {
        // A reader does not guess: the first byte decides, whatever it was in the seal.
        const first = o.blob[0];
        expect(o.expect, o.name).toBe(first === 0x01 ? "old_seal" : first === 0x02 ? "unopenable" : "needs_newer_andvari");
      }
      await checkOpenRow(o);
    }
  });

  /** Spec 01 §6.8 step 6: key, okm, ssK, ssX and ikm are wiped, and so are the ephemeral secret and the ML-KEM message. */
  it("aSealWipesWhatItDerived", async () => {
    const r = f.row("grant", "typical");
    const rc = f.recipientOf(r);
    await withSpy("real", async (spy) => {
      const sealed = await S.seal(r.purpose, rc.pkX, rc.ek, rc.ekSha256, r.plaintext);
      expect(sealed.kind).toBe("blob");
      const names = spy.allSecrets().map(([n]) => n);
      expect(names.filter((n) => n === "randomBytes(32)").length, "the seal drew m and the ephemeral secret").toBe(2);
      for (const n of ["ML-KEM ssK (encaps)", "X25519 output", "AEAD key (seal)", "HKDF ikm"]) expect(names, `the spy saw ${n}`).toContain(n);
      expect(spy.unwiped(), "every secret of the seal is wiped once it returns").toEqual([]);
    });
  });

  it("anOpenWipesWhatItDerived", async () => {
    const r = f.row("recovery-copy", "typical");
    const rc = f.recipientOf(r);
    await withSpy("real", async (spy) => {
      const opened = await S.open(r.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, r.blob.slice());
      expect(opened.kind).toBe("opened");
      const names = spy.allSecrets().map(([n]) => n);
      for (const n of ["ML-KEM ssK (decaps)", "X25519 output", "AEAD key (open)", "HKDF ikm"]) expect(names, `the spy saw ${n}`).toContain(n);
      expect(spy.unwiped(), "ssK, ssX, ikm and the key are wiped once the open returns").toEqual([]);
    });
  });

  it("theConstantsAreTheSpecs", () => {
    expect(S.Sizes.ID).toBe(0x02);
    expect(S.Sizes.OVERHEAD).toBe(1137);
    expect(S.Sizes.MIN_BLOB_BYTES).toBe(1 + 32 + 1088 + 16);
    expect(S.Sizes.INFO_LABEL).toBe(HybridSpec.LABEL);
  });
});

async function checkOpenRow(o: HOpenRow): Promise<void> {
  const k = o.keys;
  const got = await S.open(o.purpose, f.recipient(k.skX).skX, f.recipient(k.pkX).pkX, f.recipient(k.dk).dk, f.recipient(k.ek).ek, o.blob.slice());
  switch (o.expect) {
    case "opens":
      expect(got.kind, o.name).toBe("opened");
      if (got.kind === "opened") expect(toHex(got.plaintext), o.name).toBe(toHex(o.plaintext!));
      return;
    case "old_seal":
    case "needs_newer_andvari":
    case "unopenable": {
      expect(got.kind, o.name).toBe("refused");
      const want = o.expect === "old_seal" ? "OLD_SEAL" : o.expect === "unopenable" ? "UNOPENABLE" : "NEEDS_NEWER_ANDVARI";
      if (got.kind === "refused") expect(got.verdict, o.name).toBe(want);
      return;
    }
    default:
      throw new Error(`unknown expect in ${o.name}: ${o.expect}`);
  }
}
