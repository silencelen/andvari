import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSealFile, HybridSpec, Oracle, concat, flipBit, smallOrderPoints, toHex, withByte, type HRecipient } from "./pqrows.testkit";
import { withSpy, type EngineMode, type SodiumSpy } from "./pqspy.testkit";
import { sealTo } from "./provider";
import { Sealed } from "./sealed";
import { initSodium } from "./sodium";

/**
 * The web's reader of the hybrid purposes (spec 01 §6.7, §6.8 "Open"): the id first, before any key is used; 0x01 is
 * `old_seal` and is never opened; any other id, an empty blob and a seal written without the id are
 * `needs_newer_andvari` and never retried; every failure after the id is the ONE verdict `unopenable`, the same for a
 * damaged `ct` and a damaged tag, and never an exception. Hostile blobs are built here from the vector rows and
 * independent primitives, so this file does not depend on the open rows of the vector file. The test names are the
 * shared reference's, so the two can be read side by side.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const f = new HybridSealFile();
const typical = () => HybridSpec.PURPOSES.map((p) => f.row(p, "typical"));

beforeAll(async () => {
  await initSodium();
});

type Refused = Extract<S.HOpen, { kind: "refused" }>;

/** Opens `blob` for `purpose` through a spy; asserts the verdict, that `blob` was kept as found, and gives both back. */
async function refusedAs(
  verdict: S.HVerdict, purpose: string, rc: HRecipient, blob: Uint8Array, what: string, mode: EngineMode = "real",
): Promise<[Refused, SodiumSpy]> {
  return withSpy(mode, async (spy) => {
    const kept = blob.slice();
    const got = await S.open(purpose, rc.skX, rc.pkX, rc.dk, rc.ek, blob);
    expect(got.kind, `${what}: refused, not opened`).toBe("refused");
    if (got.kind !== "refused") throw new Error(`${what}: opened`);
    expect(got.verdict, what).toBe(verdict);
    expect(toHex(blob), `${what}: the blob is kept as found, never rewritten`).toBe(toHex(kept));
    expect(spy.sealOpens, `${what}: never opened as crypto_box_seal`).toBe(0);
    return [got, spy];
  });
}

/** No key was used: no ML-KEM engine call, no X25519, no AEAD. */
function noKeyUsed(spy: SodiumSpy, what: string): void {
  expect(spy.engineCalls, `${what}: no ML-KEM engine call`).toBe(0);
  expect(spy.x25519Calls, `${what}: no X25519`).toBe(0);
  expect(spy.aeadDecrypts, `${what}: no AEAD`).toBe(0);
}

/** Every refusal after the id in one test, so the test can prove they are one and the same. */
function afterTheId(): { add(what: string, r: Refused): void; oneVerdict(): void } {
  const seen: Array<[string, Refused]> = [];
  return {
    add(what, r) {
      seen.push([what, r]);
    },
    oneVerdict() {
      expect(seen.length).toBeGreaterThan(0);
      const [firstWhat, first] = seen[0]!;
      for (const [what, r] of seen) {
        expect(r.verdict, what).toBe("UNOPENABLE");
        expect(r.refusalType, `${what}: the same refusal type as ${firstWhat}`).toBe(first.refusalType);
        expect(r.message, `${what}: the same message as ${firstWhat}`).toBe(first.message);
      }
    },
  };
}

describe("HybridSealRefusalTest", () => {
  // ------------------------------------------------------------------ the id byte

  it("id01ForEveryHybridPurposeIsOldSealAndIsNeverOpened", async () => {
    for (const r of typical()) {
      const rc = f.recipientOf(r);
      // (a) The right hybrid blob renamed 0x01.
      const [a, spyA] = await refusedAs("OLD_SEAL", r.purpose, rc, withByte(r.blob, 0, 0x01), `${r.name} renamed 0x01`);
      noKeyUsed(spyA, `${r.name} renamed 0x01`);
      // (b) A genuine 0x01 blob, crypto_box_seal of the same plaintext to the same X25519 key, which the old reader opens.
      const genuine = Sealed.seal(rc.pkX, r.plaintext);
      expect(genuine[0]).toBe(HybridSpec.OLD_ID);
      expect(toHex(Sealed.open(rc.pkX, rc.skX, genuine)), "control: the 0x01 blob is a good one").toBe(toHex(r.plaintext));
      const [b, spyB] = await refusedAs("OLD_SEAL", r.purpose, rc, genuine, `${r.name} genuine 0x01`);
      noKeyUsed(spyB, `${r.name} genuine 0x01`);
      expect(b.refusalType).toBe(a.refusalType);
    }
  });

  it("everyOtherIdIsNeedsNewerAndIsNeverRetriedAsAnotherId", async () => {
    const r = f.row("grant", "typical");
    const rc = f.recipientOf(r);
    for (const id of [0x00, 0x03, 0x04, 0x10, 0x20, 0x7f, 0x80, 0x81, 0xfe, 0xff]) {
      // The rest of the blob is a good 0x02 seal: a reader that ignored or retried the id would open it.
      const what = `id 0x${id.toString(16)}`;
      const [ref, spy] = await refusedAs("NEEDS_NEWER_ANDVARI", r.purpose, rc, withByte(r.blob, 0, id), what);
      noKeyUsed(spy, what);
      expect(ref.id, `${what}: the refusal names the id it read`).toBe(id);
    }
  });

  it("anEmptyBlobIsNeedsNewer", async () => {
    for (const p of HybridSpec.PURPOSES) {
      const rc = f.recipientOf(f.row(p, "typical"));
      const [ref, spy] = await refusedAs("NEEDS_NEWER_ANDVARI", p, rc, new Uint8Array(0), `empty blob for ${p}`);
      noKeyUsed(spy, `empty blob for ${p}`);
      expect(ref.id, "an empty blob names no id").toBe(null);
    }
  });

  /**
   * A seal written without the id is `eph ‖ ct ‖ aead`. The reader does not guess: its first byte (eph's first) is read
   * as the id. A 0x01 first byte is old_seal and a 0x02 first byte is unopenable, never the plaintext.
   */
  it("aSealWithoutItsIdIsNeedsNewerOrOldSealOrUnopenableNeverOpened", async () => {
    const r = f.row("device-link-outer", "typical");
    const rc = f.recipientOf(r);
    let tested = 0;
    for (let i = 0; i < 64; i++) {
      const fresh = await S.seal(r.purpose, rc.pkX, rc.ek, rc.ekSha256, r.plaintext);
      if (fresh.kind !== "blob") throw new Error("a fresh seal was refused");
      const idless = fresh.blob.slice(1);
      const first = idless[0]!;
      const expected: S.HVerdict = first === 0x01 ? "OLD_SEAL" : first === 0x02 ? "UNOPENABLE" : "NEEDS_NEWER_ANDVARI";
      const [, spy] = await refusedAs(expected, r.purpose, rc, idless, `a seal without its id (first byte ${first})`);
      if (expected !== "UNOPENABLE") noKeyUsed(spy, "a seal without its id");
      if (expected === "NEEDS_NEWER_ANDVARI") tested++;
    }
    expect(tested, "at least one id-less seal read as an unknown id").toBeGreaterThan(0);
    // A bare crypto_box_seal (the form before the id) is never opened as one.
    for (let i = 0; i < 16; i++) {
      const bare = sealTo(rc.pkX, r.plaintext);
      const got = await S.open(r.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, bare);
      expect(got.kind, "a bare crypto_box_seal is never opened").toBe("refused");
    }
  });

  // ------------------------------------------------------------------ after the id: one verdict

  it("aFlippedBitInEphCtOrTheAeadIsUnopenable", async () => {
    const one = afterTheId();
    for (const r of f.seals) {
      const rc = f.recipientOf(r);
      const b = r.blob;
      const cases: Array<[string, Uint8Array]> = [
        [`${r.name}: eph's first byte`, flipBit(b, HybridSpec.AT_EPH)],
        [`${r.name}: eph's last byte`, flipBit(b, HybridSpec.AT_CT - 1, 7)],
        [`${r.name}: ct's first byte`, flipBit(b, HybridSpec.AT_CT)],
        [`${r.name}: ct's last byte`, flipBit(b, HybridSpec.AT_AEAD - 1, 7)],
        [`${r.name}: the tag's first byte`, flipBit(b, b.length - HybridSpec.TAG_BYTES)],
        [`${r.name}: the tag's last byte`, flipBit(b, b.length - 1, 7)],
      ];
      if (r.plaintext.length > 0) cases.push([`${r.name}: the AEAD body`, flipBit(b, HybridSpec.AT_AEAD)]);
      for (const [what, blob] of cases) one.add(what, (await refusedAs("UNOPENABLE", r.purpose, rc, blob, what))[0]);
    }
    one.oneVerdict();
  });

  /** ML-KEM's implicit rejection gives a wrong secret, never an error: the open goes on and ends at the AEAD. */
  it("implicitRejectionOfAWrongCtEndsInTheAeadRefusalNotAnException", async () => {
    const one = afterTheId();
    const r = f.row("grant", "typical");
    const rc = f.recipientOf(r);
    const foreign = f.seals.find((x) => x.name !== r.name)!.ct;
    for (const [what, blob] of [
      ["ct with a flipped bit", flipBit(r.blob, HybridSpec.AT_CT + 500, 3)],
      ["a foreign ct", HybridSpec.blob(r.eph, foreign, r.aead)],
      ["an all-zero ct", HybridSpec.blob(r.eph, new Uint8Array(HybridSpec.CT_BYTES), r.aead)],
    ] as Array<[string, Uint8Array]>) {
      const [ref, spy] = await refusedAs("UNOPENABLE", r.purpose, rc, blob, what);
      one.add(what, ref);
      expect(spy.engineCalls, `${what}: decapsulated once, no error`).toBe(1);
      expect(spy.aeadDecrypts, `${what}: the refusal is the AEAD's`).toBe(1);
      expect(spy.unwiped(), `${what}: a refused open wipes too`).toEqual([]);
    }
    const [tag, tagSpy] = await refusedAs("UNOPENABLE", r.purpose, rc, flipBit(r.blob, r.blob.length - 1), "a damaged tag");
    one.add("a damaged tag", tag);
    expect(tagSpy.aeadDecrypts).toBe(1);
    one.oneVerdict();
  });

  it("theRightBlobOpenedUnderAnotherPurposeIsUnopenable", async () => {
    const one = afterTheId();
    for (const r of typical()) {
      const rc = f.recipientOf(r);
      for (const other of HybridSpec.PURPOSES.filter((p) => p !== r.purpose)) {
        const what = `${r.name} opened as ${other}`;
        one.add(what, (await refusedAs("UNOPENABLE", other, rc, r.blob, what))[0]);
      }
    }
    one.oneVerdict();
  });

  /**
   * The associated data is `0x02 ‖ ASCII(purpose)` and the info names the purpose: a blob whose AEAD was made under any
   * other AD, or whose key came from another purpose's info, fails the tag itself.
   */
  it("aChangedAssociatedDataOrInfoIsUnopenable", async () => {
    const one = afterTheId();
    for (const r of typical()) {
      const rc = f.recipientOf(r);
      // Control: the right AD rebuilds the row's AEAD exactly, so the builder below makes real blobs.
      expect(toHex(Oracle.aeadEncrypt(r.key, r.nonce, r.plaintext, HybridSpec.ad(r.purpose)))).toBe(toHex(r.aead));
      const withAd = (ad: Uint8Array): Uint8Array => HybridSpec.blob(r.eph, r.ct, Oracle.aeadEncrypt(r.key, r.nonce, r.plaintext, ad));
      const cases: Array<[string, Uint8Array]> = [
        [`${r.name}: AD id 0x01`, withAd(HybridSpec.ad(r.purpose, 0x01))],
        [`${r.name}: AD without the id`, withAd(HybridSpec.ascii(r.purpose))],
        [`${r.name}: empty AD`, withAd(new Uint8Array(0))],
        [`${r.name}: AD with a trailing zero`, withAd(concat(HybridSpec.ad(r.purpose), new Uint8Array(1)))],
      ];
      for (const other of HybridSpec.PURPOSES.filter((p) => p !== r.purpose)) {
        cases.push([`${r.name}: AD of ${other}`, withAd(HybridSpec.ad(other))]);
        // The key and nonce from the other purpose's info, with this purpose's AD.
        const okm = Oracle.hkdf(r.ikm, HybridSpec.info(r.ct, r.eph, rc.ek, rc.pkX, other), HybridSpec.OKM_BYTES);
        const aead = Oracle.aeadEncrypt(okm.subarray(0, 32), okm.subarray(32, 56), r.plaintext, HybridSpec.ad(r.purpose));
        cases.push([`${r.name}: info of ${other}`, HybridSpec.blob(r.eph, r.ct, aead)]);
      }
      for (const [what, blob] of cases) one.add(what, (await refusedAs("UNOPENABLE", r.purpose, rc, blob, what))[0]);
    }
    one.oneVerdict();
  });

  /** Both secrets are needed: the wrong X25519 key alone, or the wrong ML-KEM key alone, does not open. */
  it("anotherRecipientOrEitherHalfOfAnotherRecipientIsUnopenable", async () => {
    const one = afterTheId();
    for (const r of typical()) {
      const rc = f.recipientOf(r);
      const o = f.other(r);
      for (const [what, skX, pkX, dk, ek] of [
        [`${r.name}: another recipient`, o.skX, o.pkX, o.dk, o.ek],
        [`${r.name}: another X25519 secret, the right pkX and ML-KEM keys`, o.skX, rc.pkX, rc.dk, rc.ek],
        [`${r.name}: another dk, the right ek and X25519 keys`, rc.skX, rc.pkX, o.dk, rc.ek],
      ] as Array<[string, Uint8Array, Uint8Array, Uint8Array, Uint8Array]>) {
        const got = await S.open(r.purpose, skX, pkX, dk, ek, r.blob.slice());
        expect(got.kind, what).toBe("refused");
        if (got.kind !== "refused") continue;
        expect(got.verdict, what).toBe("UNOPENABLE");
        one.add(what, got);
      }
    }
    one.oneVerdict();
  });

  /** An eph of small order gives an all-zero ssX: unopenable, before the AEAD, whatever libsodium does with it. */
  it("anEphOfSmallOrderIsUnopenableBeforeTheAead", async () => {
    const one = afterTheId();
    const points = smallOrderPoints();
    expect(points.length).toBe(7);
    for (const r of typical()) {
      const rc = f.recipientOf(r);
      for (const p of points) {
        const what = `${r.name}: eph ${toHex(p).slice(0, 8)}..`;
        const [ref, spy] = await refusedAs("UNOPENABLE", r.purpose, rc, HybridSpec.blob(p, r.ct, r.aead), what);
        one.add(what, ref);
        expect(spy.aeadDecrypts, `${what}: an all-zero ssX stops the open before the AEAD`).toBe(0);
        expect(spy.unwiped(), `${what}: what the open derived before it stopped is wiped`).toEqual([]);
      }
    }
    one.oneVerdict();
  });

  it("aBlobTruncatedOrExtendedOrBelowTheMinimumIsUnopenable", async () => {
    const one = afterTheId();
    for (const r of f.seals) {
      const rc = f.recipientOf(r);
      for (const [what, blob] of [
        [`${r.name}: one byte short`, r.blob.slice(0, r.blob.length - 1)],
        [`${r.name}: one zero byte more`, concat(r.blob, new Uint8Array(1))],
        [`${r.name}: its last byte twice`, concat(r.blob, r.blob.slice(r.blob.length - 1))],
      ] as Array<[string, Uint8Array]>) {
        one.add(what, (await refusedAs("UNOPENABLE", r.purpose, rc, blob, what))[0]);
      }
    }
    const r = f.row("grant", "empty");
    const rc = f.recipientOf(r);
    expect(r.blob.length, "the empty row is exactly the minimum").toBe(HybridSpec.OVERHEAD);
    for (const len of [1, 2, HybridSpec.AT_CT, HybridSpec.AT_AEAD, HybridSpec.OVERHEAD - 1]) {
      const what = `${len} bytes, below the minimum of 1,137`;
      const [ref, spy] = await refusedAs("UNOPENABLE", r.purpose, rc, r.blob.slice(0, len), what);
      one.add(what, ref);
      expect(spy.engineCalls, `${what}: refused before decapsulation (ct is always 1,088 bytes)`).toBe(0);
      expect(spy.aeadDecrypts).toBe(0);
    }
    one.oneVerdict();
  });

  /** The reader's dk fails FIPS 203 §7.3 (its stored H(ek)) or its length: refused before any engine call. */
  it("aDkFailingItsInputChecksIsRefusedBeforeAnyEngineCall", async () => {
    const one = afterTheId();
    const r = f.row("recovery-answer", "typical");
    const rc = f.recipientOf(r);
    for (const mode of ["real", "accepting"] as const) {
      for (const [what, dk] of [
        ["dk with its H(ek) changed", flipBit(rc.dk, HybridSpec.DK_HASH_AT)],
        ["dk with its last H(ek) byte changed", flipBit(rc.dk, HybridSpec.DK_HASH_AT + 31, 7)],
        ["dk with its ek changed", flipBit(rc.dk, HybridSpec.DK_EK_AT + 10)],
        ["dk of 2,399 bytes", rc.dk.slice(0, HybridSpec.DK_BYTES - 1)],
        ["dk of 2,401 bytes", concat(rc.dk, new Uint8Array(1))],
      ] as Array<[string, Uint8Array]>) {
        await withSpy(mode, async (spy) => {
          const got = await S.open(r.purpose, rc.skX, rc.pkX, dk, rc.ek, r.blob.slice());
          expect(got.kind, what).toBe("refused");
          if (got.kind !== "refused") return;
          expect(got.verdict, `${what}: after the id, every failure is unopenable`).toBe("UNOPENABLE");
          expect(spy.engineCalls, `${what} (${mode} engine): the shared code refused it before the engine`).toBe(0);
          expect(spy.aeadDecrypts, what).toBe(0);
          one.add(`${what} (${mode} engine)`, got);
        });
      }
    }
    one.oneVerdict();
  });

  /** An engine that throws, an Error or not, is the same one verdict, never its exception. */
  it("anEngineFaultOnOpenIsUnopenable", async () => {
    const one = afterTheId();
    const r = f.row("grant", "largest");
    const rc = f.recipientOf(r);
    for (const mode of ["throwing", "throwing-a-non-error", "wrong-sizes"] as const) {
      const [ref] = await refusedAs("UNOPENABLE", r.purpose, rc, r.blob.slice(), `an engine fault (${mode})`, mode);
      one.add(`an engine fault (${mode})`, ref);
    }
    one.oneVerdict();
  });

  /** A purpose outside the closed table is never opened under, and no key is used for it. */
  it("aPurposeOutsideTheClosedTableIsNeverOpenedUnder", async () => {
    const r = f.row("grant", "typical");
    const rc = f.recipientOf(r);
    for (const p of ["", "grants", "Grant", "grant ", "recovery", "device-link", "gr\u0430nt", "grant\u0000"]) {
      await withSpy("real", async (spy) => {
        const got = await S.open(p, rc.skX, rc.pkX, rc.dk, rc.ek, r.blob.slice());
        expect(got.kind, JSON.stringify(p)).toBe("refused");
        noKeyUsed(spy, JSON.stringify(p));
      });
    }
  });
});
