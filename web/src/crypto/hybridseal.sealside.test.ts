import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSealFile, HybridSpec, Oracle, concat, flipBit, smallOrderPoints, toHex, withByte, withCoefficient } from "./pqrows.testkit";
import { withSpy, type EngineMode, type SodiumSpy } from "./pqspy.testkit";
import { initSodium } from "./sodium";

/**
 * The web's sender (spec 01 §6.8, "Recipient keys" and "Seal"): `ek` is checked (1,184 bytes, every 12-bit coefficient
 * below 3,329) before every encapsulation, by the shared code, whatever libsodium checks; `ek` must hash to the
 * SHA-256 its anchor covers, and a key that does not, or no key, stops the seal; a recipient X25519 key of small order
 * or of the wrong length stops it; a purpose comes only from the closed table, at run time too; these purposes are
 * sealed only as 0x02, with no fall-back to X25519 alone; every seal has its own eph and ML-KEM message. The test names
 * are the shared reference's, so the two can be read side by side.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const f = new HybridSealFile();
const row = f.row("grant", "typical");
const rc = f.recipientOf(row);

beforeAll(async () => {
  await initSodium();
});

/** Seals through a spy (over `mode`), and asserts it was refused as one of `kinds`, nothing was encrypted and nothing fell back. */
async function refusedSeal(
  kinds: S.HSealRefusal[], purpose: string, pkX: Uint8Array, ek: Uint8Array, anchor: Uint8Array, what: string, mode: EngineMode = "real",
): Promise<SodiumSpy> {
  return withSpy(mode, async (spy) => {
    const got = await S.seal(purpose, pkX, ek, anchor, row.plaintext);
    expect(got.kind, `${what}: not sealed`).toBe("refused");
    if (got.kind === "refused") expect(kinds, `${what}: refused as one of ${kinds.join(", ")}, was ${got.refusal}`).toContain(got.refusal);
    expect(spy.aeadEncrypts, `${what}: nothing was encrypted`).toBe(0);
    expect(spy.sealTos, `${what}: no fall-back to crypto_box_seal`).toBe(0);
    return spy;
  });
}

function badEks(): Array<[string, Uint8Array]> {
  return [
    ["ek of 1,183 bytes", rc.ek.slice(0, HybridSpec.EK_BYTES - 1)],
    ["ek of 1,185 bytes", concat(rc.ek, new Uint8Array(1))],
    ["ek coefficient 0 = 3,329", withCoefficient(rc.ek, 0, HybridSpec.Q)],
    ["ek coefficient 1 = 3,329", withCoefficient(rc.ek, 1, HybridSpec.Q)],
    ["ek coefficient 384 = 3,329", withCoefficient(rc.ek, 384, HybridSpec.Q)],
    ["ek last coefficient (767) = 3,329", withCoefficient(rc.ek, 767, HybridSpec.Q)],
    ["ek coefficient 0 = 4,095", withCoefficient(rc.ek, 0, 4095)],
    ["ek last coefficient (767) = 4,095", withCoefficient(rc.ek, 767, 4095)],
  ];
}

describe("HybridSealSealSideTest", () => {
  // ------------------------------------------------------------------ ek: the FIPS 203 input checks

  /** The anchor is the bad ek's own hash, so only the input checks can refuse it. */
  it("anEkFailingTheInputChecksIsRefusedBeforeEncapsulation", async () => {
    for (const [what, ek] of badEks()) {
      const spy = await refusedSeal(["EK_INPUT"], row.purpose, rc.pkX, ek, Oracle.sha256(ek), what);
      expect(spy.engineCalls, `${what}: no encapsulation`).toBe(0);
    }
  });

  /** The same refusals stand before an engine that checks nothing (spec 01 §6.8: the shared code makes every check). */
  it("theEkChecksStandBeforeAnEngineThatChecksNothing", async () => {
    for (const [what, ek] of badEks()) {
      const spy = await refusedSeal(["EK_INPUT"], row.purpose, rc.pkX, ek, Oracle.sha256(ek), `${what} (accepting engine)`, "accepting");
      expect(spy.engineCalls, what).toBe(0);
    }
  });

  /** Controls: a coefficient of 3,328 is below q, so that ek is sealed to; the modulus check is not over-strict. */
  it("aCoefficientOf3328IsAccepted", async () => {
    for (const i of [0, 1, 384, 767]) {
      const ek = withCoefficient(rc.ek, i, HybridSpec.Q - 1);
      expect(S.ekPasses(ek)).toBe(true);
      const got = await S.seal(row.purpose, rc.pkX, ek, Oracle.sha256(ek), row.plaintext);
      expect(got.kind, `coefficient ${i} = 3,328`).toBe("blob");
      if (got.kind !== "blob") continue;
      expect(got.blob[0]).toBe(HybridSpec.ID);
      expect(got.blob.length).toBe(row.plaintext.length + HybridSpec.OVERHEAD);
    }
  });

  it("anEngineFaultOnSealIsTheOneInputRefusalAndNoFallBack", async () => {
    for (const mode of ["throwing", "throwing-a-non-error", "wrong-sizes"] as const) {
      await refusedSeal(["EK_INPUT"], row.purpose, rc.pkX, rc.ek, rc.ekSha256, `an engine fault (${mode})`, mode);
    }
  });

  // ------------------------------------------------------------------ ek: the anchor

  it("anEkThatDoesNotHashToItsAnchorIsRefusedBeforeEncapsulation", async () => {
    const anchors: Array<[string, Uint8Array]> = [
      ["the anchor with one bit changed", flipBit(rc.ekSha256, 0)],
      ["the anchor's last bit changed", flipBit(rc.ekSha256, 31, 7)],
      ["another recipient's anchor", f.other(row).ekSha256],
      ["SHA3-256(ek), not SHA-256(ek)", Oracle.sha3_256(rc.ek)],
      ["an all-zero anchor", new Uint8Array(32)],
      ["an empty anchor", new Uint8Array(0)],
      ["a 31-byte anchor", rc.ekSha256.slice(0, 31)],
      ["the anchor with a byte appended", concat(rc.ekSha256, new Uint8Array(1))],
      ["the anchor's hex text as bytes", new TextEncoder().encode(toHex(rc.ekSha256))],
    ];
    for (const [what, anchor] of anchors) {
      const spy = await refusedSeal(["EK_NOT_ANCHORED"], row.purpose, rc.pkX, rc.ek, anchor, what);
      expect(spy.engineCalls, `${what}: no encapsulation`).toBe(0);
    }
    // Another recipient's valid ek under this recipient's anchor: the server swapped only the ML-KEM key.
    const spy = await refusedSeal(["EK_NOT_ANCHORED"], row.purpose, rc.pkX, f.other(row).ek, rc.ekSha256, "a swapped ek");
    expect(spy.engineCalls).toBe(0);
  });

  /** No key at all stops the seal (spec 01 §6.8: "a missing key"); the refusal is the anchor's or the input checks'. */
  it("aMissingEkStopsTheSealWithNoFallBack", async () => {
    await refusedSeal(["EK_NOT_ANCHORED", "EK_INPUT"], row.purpose, rc.pkX, new Uint8Array(0), rc.ekSha256, "no ek");
    await refusedSeal(["EK_NOT_ANCHORED", "EK_INPUT"], row.purpose, rc.pkX, undefined as unknown as Uint8Array, rc.ekSha256, "an undefined ek");
  });

  // ------------------------------------------------------------------ pkX

  it("aRecipientX25519KeyOfSmallOrderIsRefused", async () => {
    const points = smallOrderPoints();
    expect(points.length).toBe(7);
    for (const p of points) {
      await refusedSeal(["RECIPIENT_X25519"], row.purpose, p, rc.ek, rc.ekSha256, `pkX ${toHex(p).slice(0, 8)}..`);
      // The same point with the top bit set (X25519 ignores it, RFC 7748 §5).
      const high = withByte(p, 31, p[31]! | 0x80);
      await refusedSeal(["RECIPIENT_X25519"], row.purpose, high, rc.ek, rc.ekSha256, `pkX ${toHex(p).slice(0, 8)}.. top bit set`);
    }
  });

  it("aRecipientX25519KeyOfTheWrongLengthIsRefused", async () => {
    for (const n of [0, 31, 33, 64]) {
      const pk = Uint8Array.from({ length: n }, (_, i) => (i + 7) & 0xff);
      await refusedSeal(["RECIPIENT_X25519"], row.purpose, pk, rc.ek, rc.ekSha256, `pkX of ${n} bytes`);
    }
  });

  // ------------------------------------------------------------------ the purpose table

  it("thePurposesAreExactlyTheClosedTable", () => {
    const table = S.purposeTable();
    expect(table.length, `four purposes: ${table.join(", ")}`).toBe(4);
    expect(new Set(table)).toEqual(new Set(HybridSpec.PURPOSES));
    for (const p of table) {
      expect(S.productAcceptsPurpose(p), p).toBe(true);
      expect(/^[a-z-]+$/.test(p), `${p} is lowercase ASCII and '-' only`).toBe(true);
      for (const q of table) if (p !== q) expect(q.startsWith(p), `${p} is a prefix of ${q}: the info would be ambiguous`).toBe(false);
    }
  });

  const outside = [
    "", " ", "Grant", "GRANT", "grant ", " grant", "grant\u0000", "grant|", "grant\n", "grants", "gran",
    "recovery", "recovery-", "recovery-copy2", "recovery_copy", "recoverycopy", "recovery-answer ",
    "device-link", "device-link-outer\n", "device-link-outer-", "outer", "seal", "vk", "vault-grant",
    HybridSpec.LABEL, "andvari/v2|seal|x25519mlkem768|grant", "gr\u0430nt", // a Cyrillic a
    "grant\u200B", "\uFEFFgrant", "constructor", "__proto__", "toString",
  ];

  it("aPurposeOutsideTheClosedTableIsRefused", () => {
    for (const s of outside) expect(S.productAcceptsPurpose(s), `${JSON.stringify(s)} is not a purpose`).toBe(false);
  });

  /** A purpose is a closed type, but a JavaScript caller can hand over any text: the seal refuses it at run time, before any key is used. */
  it("aSealUnderAPurposeOutsideTheClosedTableIsRefusedBeforeAnyKeyIsUsed", async () => {
    for (const s of outside) {
      const spy = await refusedSeal(["PURPOSE_REFUSED"], s, rc.pkX, rc.ek, rc.ekSha256, JSON.stringify(s));
      expect(spy.engineCalls, JSON.stringify(s)).toBe(0);
      expect(spy.randomDraws, `${JSON.stringify(s)}: nothing drawn`).toEqual([]);
    }
  });

  // ------------------------------------------------------------------ only 0x02, fresh every time

  it("everyPurposeIsSealedAs02AndOpens", async () => {
    for (const p of HybridSpec.PURPOSES) {
      const blob = await withSpy("real", async (spy) => {
        const got = await S.seal(p, rc.pkX, rc.ek, rc.ekSha256, row.plaintext);
        expect(got.kind, p).toBe("blob");
        if (got.kind !== "blob") throw new Error(`${p}: refused`);
        expect(got.blob[0], `${p} is written as 0x02`).toBe(HybridSpec.ID);
        expect(got.blob.length, p).toBe(row.plaintext.length + HybridSpec.OVERHEAD);
        expect(spy.sealTos, `${p}: crypto_box_seal is never called`).toBe(0);
        expect(spy.engineCalls, `${p}: one encapsulation`).toBe(1);
        expect(spy.aeadEncrypts, `${p}: one AEAD, so each derived key seals exactly one message`).toBe(1);
        expect(spy.randomDraws, `${p}: two draws of 32 bytes, m and the ephemeral secret`).toEqual([32, 32]);
        return got.blob;
      });
      const opened = await S.open(p, rc.skX, rc.pkX, rc.dk, rc.ek, blob);
      expect(opened.kind, p).toBe("opened");
      if (opened.kind === "opened") expect(toHex(opened.plaintext)).toBe(toHex(row.plaintext));
    }
  });

  it("twoSealsOfTheSamePlaintextDifferAndEachOpens", async () => {
    const blobs = new Set<string>();
    const ephs = new Set<string>();
    const cts = new Set<string>();
    for (let i = 0; i < 8; i++) {
      const got = await S.seal(row.purpose, rc.pkX, rc.ek, rc.ekSha256, row.plaintext);
      if (got.kind !== "blob") throw new Error("a seal was refused");
      const b = got.blob;
      expect(blobs.has(toHex(b)), "a blob repeated").toBe(false);
      blobs.add(toHex(b));
      const eph = toHex(b.subarray(HybridSpec.AT_EPH, HybridSpec.AT_CT));
      expect(ephs.has(eph), "an eph repeated").toBe(false);
      ephs.add(eph);
      const ct = toHex(b.subarray(HybridSpec.AT_CT, HybridSpec.AT_AEAD));
      expect(cts.has(ct), "a ct repeated (the ML-KEM message repeated)").toBe(false);
      cts.add(ct);
      const opened = await S.open(row.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, b);
      expect(opened.kind).toBe("opened");
    }
  });

  /** Fixed draws give a fixed blob: which is exactly why no shipped interface takes them (the source guard checks that). */
  it("theDeterministicSealerRepeatsItselfAndMakesEveryCheck", async () => {
    const a = await S.sealDeterministic(row.purpose, rc.pkX, rc.ek, rc.ekSha256, row.plaintext, row.ephPriv, row.m);
    const b = await S.sealDeterministic(row.purpose, rc.pkX, rc.ek, rc.ekSha256, row.plaintext, row.ephPriv, row.m);
    expect(a.kind).toBe("blob");
    expect(b.kind).toBe("blob");
    if (a.kind !== "blob" || b.kind !== "blob") return;
    expect(toHex(a.blob)).toBe(toHex(b.blob));
    expect(toHex(a.blob)).toBe(toHex(row.blob));
    // The same checks stand with fixed draws.
    const bad = withCoefficient(rc.ek, 0, HybridSpec.Q);
    const r1 = await S.sealDeterministic(row.purpose, rc.pkX, bad, Oracle.sha256(bad), row.plaintext, row.ephPriv, row.m);
    expect(r1.kind === "refused" && r1.refusal).toBe("EK_INPUT");
    const r2 = await S.sealDeterministic(row.purpose, rc.pkX, rc.ek, flipBit(rc.ekSha256, 0), row.plaintext, row.ephPriv, row.m);
    expect(r2.kind === "refused" && r2.refusal).toBe("EK_NOT_ANCHORED");
    const r3 = await S.sealDeterministic(row.purpose, new Uint8Array(32), rc.ek, rc.ekSha256, row.plaintext, row.ephPriv, row.m);
    expect(r3.kind === "refused" && r3.refusal).toBe("RECIPIENT_X25519");
  });

  /** A refused seal wipes too: nothing it drew or derived before the refusal is left behind. */
  it("aRefusedSealLeavesNoSecretBehind", async () => {
    for (const p of smallOrderPoints()) {
      const spy = await refusedSeal(["RECIPIENT_X25519"], row.purpose, p, rc.ek, rc.ekSha256, "small-order pkX");
      expect(spy.unwiped(), "small-order pkX: every secret drawn before the refusal is wiped").toEqual([]);
    }
  });

  /** The seal leaves the caller's arrays as they were. */
  it("theCallersArraysAreLeftAsTheyWere", async () => {
    const pkX = rc.pkX.slice();
    const ek = rc.ek.slice();
    const anchor = rc.ekSha256.slice();
    const plaintext = row.plaintext.slice();
    const got = await S.seal(row.purpose, pkX, ek, anchor, plaintext);
    expect(got.kind).toBe("blob");
    expect(toHex(pkX)).toBe(toHex(rc.pkX));
    expect(toHex(ek)).toBe(toHex(rc.ek));
    expect(toHex(anchor)).toBe(toHex(rc.ekSha256));
    expect(toHex(plaintext)).toBe(toHex(row.plaintext));
  });
});
