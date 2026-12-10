import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { frozenEmpty, lookalikes, ownPropertyLiars, sealedCopy, viewAt, withRandomWatch } from "./pqhooks.testkit";
import { HybridSealFile, HybridSpec, smallOrderPoints, toHex, withByte } from "./pqrows.testkit";
import { withSpy, type SodiumSpy } from "./pqspy.testkit";
import { initSodium } from "./sodium";

/**
 * What the web's hybrid sealer refuses BEFORE it draws anything (spec 01 §6.8): a plaintext that is not a real
 * Uint8Array is refused by name (the sealer's own plaintext refusal), never sealed as something else (a string as its
 * UTF-8 bytes) and never a TypeError after both random draws; a recipient X25519 key of small order is refused before
 * the ML-KEM message or the ephemeral secret is drawn. Draws are counted at libsodium's `randombytes_buf` and at
 * WebCrypto's `crypto.getRandomValues`. Controls: an empty plaintext (frozen too) and a plaintext that is a view at a
 * byte offset above 0 seal to the vectors' own blobs and open.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const f = new HybridSealFile();
const row = f.row("grant", "typical");
const empty = f.row("grant", "empty");
const A = f.recipientOf(row);

beforeAll(async () => {
  await initSodium();
});

type Sealed = S.HSealOrPlaintextRefused;

/** Seals `plaintext` to the row's recipient under a spy, and asserts nothing was drawn, encapsulated or encrypted. */
async function refusedBeforeAnyDraw(plaintext: unknown, pkX: Uint8Array, what: string): Promise<Extract<Sealed, { kind: "refused" }>> {
  return withSpy("real", async (spy: SodiumSpy) => {
    const { result, draws } = await withRandomWatch(() => S.sealAnyPlaintext(row.purpose, pkX, A.ek.slice(), A.ekSha256.slice(), plaintext));
    expect(result.kind, `${what}: refused, never sealed`).toBe("refused");
    if (result.kind !== "refused") throw new Error(`${what}: sealed`);
    expect(spy.randomDraws, `${what}: nothing drawn from randombytes_buf`).toEqual([]);
    expect(draws, `${what}: nothing drawn from crypto.getRandomValues`).toBe(0);
    expect(spy.engineCalls, `${what}: no encapsulation`).toBe(0);
    expect(spy.aeadEncrypts, `${what}: nothing encrypted`).toBe(0);
    expect(spy.sealTos, `${what}: no fall-back to crypto_box_seal`).toBe(0);
    expect(spy.unwiped(), `${what}: nothing left behind`).toEqual([]);
    return result;
  });
}

const notBytes = (x: unknown): unknown => x;

describe("HybridSealPlaintextTest", () => {
  /**
   * Every plaintext that is not a real Uint8Array, including each of the shared lookalikes (Proxies whose reads and
   * length lie, a plain object, other typed arrays, a DataView, an ArrayBuffer, null, undefined, a string): the ONE named
   * plaintext refusal, the same type and message for all, before any draw.
   */
  it("aPlaintextThatIsNotAUint8ArrayIsRefusedByNameBeforeAnyDraw", async () => {
    const inputs: Array<[string, unknown]> = [
      ["undefined", notBytes(undefined)],
      ["null", notBytes(null)],
      ["a string", notBytes("the plaintext")],
      ["an empty string", notBytes("")],
      ["an array of numbers", notBytes([1, 2, 3])],
      ["an empty array", notBytes([])],
      ["a Uint16Array", notBytes(new Uint16Array([1, 2, 3]))],
      ["an ArrayBuffer", notBytes(new Uint8Array([1, 2, 3]).buffer)],
      ["a DataView", notBytes(new DataView(new Uint8Array([1, 2, 3]).buffer))],
      ["a number", notBytes(42)],
      ["an object", notBytes({})],
      ...lookalikes(row.plaintext, row.plaintext.map((b) => b ^ 0xff)),
    ];
    const seen = new Set<string>();
    for (const [what, plaintext] of inputs) {
      const r = await refusedBeforeAnyDraw(plaintext, A.pkX.slice(), `a plaintext that is ${what}`);
      expect(r.refusal, `a plaintext that is ${what}: the named plaintext refusal`).toBe("PLAINTEXT_REFUSED");
      seen.add(`${r.refusalType}: ${r.message}`);
    }
    expect([...seen], "one refusal type and one message for every plaintext refused").toHaveLength(1);
  });

  /** The plaintext refusal is the sealer's own: none of the four seal refusals (key, anchor, recipient, purpose). */
  it("thePlaintextRefusalIsNotOneOfTheOtherSealRefusals", async () => {
    const r = await refusedBeforeAnyDraw(undefined, A.pkX.slice(), "an undefined plaintext");
    const others = await Promise.all([
      S.seal(row.purpose, A.pkX, A.ek, new Uint8Array(32), row.plaintext),
      S.seal(row.purpose, new Uint8Array(32), A.ek, A.ekSha256, row.plaintext),
      S.seal("grants", A.pkX, A.ek, A.ekSha256, row.plaintext),
    ]);
    for (const o of others) {
      expect(o.kind).toBe("refused");
      if (o.kind === "refused") expect(o.refusalType, `${o.refusal} is another refusal`).not.toBe(r.refusalType);
    }
  });

  /** A real Uint8Array whose own length or methods lie is sealed as its own bytes (or refused by name), never as the lie. */
  it("aRealArrayWhoseOwnPropertiesLieIsSealedAsItsOwnBytes", async () => {
    const { short, reads } = ownPropertyLiars(row.plaintext, row.plaintext.map((b) => b ^ 0xff));
    for (const [what, plaintext] of [
      ["a short array whose own length lies", short],
      ["an array whose own slice, subarray and buffer lie", reads],
    ] as Array<[string, Uint8Array]>) {
      // Its own bytes, read through the engine's own accessor: the input's own properties lie.
      const actual = Uint8Array.prototype.slice.call(plaintext);
      const got = await S.sealAnyPlaintext(row.purpose, A.pkX, A.ek, A.ekSha256, plaintext);
      if (got.kind === "refused") {
        expect(got.refusal, `${what}: if refused, by the named plaintext refusal`).toBe("PLAINTEXT_REFUSED");
        continue;
      }
      const opened = await S.open(row.purpose, A.skX, A.pkX, A.dk, A.ek, got.blob);
      expect(opened.kind, what).toBe("opened");
      if (opened.kind === "opened") expect(toHex(opened.plaintext), `${what}: its own bytes were sealed`).toBe(toHex(actual));
      expect(got.blob.length, `${what}: the blob's length is its own bytes'`).toBe(actual.length + HybridSpec.OVERHEAD);
    }
  });

  // ------------------------------------------------------------------ controls

  it("anEmptyPlaintextSealsToTheVectorsBlobAndOpens", async () => {
    expect(empty.plaintext.length).toBe(0);
    const E = f.recipientOf(empty);
    for (const [what, plaintext] of [
      ["an empty Uint8Array", new Uint8Array(0)],
      ["a frozen empty Uint8Array", frozenEmpty()],
      ["an empty view at byte offset 5", new Uint8Array(new ArrayBuffer(16), 5, 0)],
    ] as Array<[string, Uint8Array]>) {
      const got = await S.sealDeterministic(empty.purpose, E.pkX, E.ek, E.ekSha256, plaintext, empty.ephPriv, empty.m);
      expect(got.kind === "blob" && toHex(got.blob), what).toBe(toHex(empty.blob));
      if (got.kind !== "blob") continue;
      const opened = await S.open(empty.purpose, E.skX, E.pkX, E.dk, E.ek, got.blob);
      expect(opened.kind === "opened" && opened.plaintext.length, `${what}: opens to nothing`).toBe(0);
    }
  });

  it("aPlaintextViewAtAByteOffsetSealsToTheVectorsBlobAndOpens", async () => {
    for (const offset of [1, 3, 64]) {
      for (const [what, plaintext] of [
        [`a view at byte offset ${offset}`, viewAt(row.plaintext, offset, row.plaintext.map((b) => b ^ 0xff))],
        [`a sealed copy`, sealedCopy(row.plaintext)],
      ] as Array<[string, Uint8Array]>) {
        const got = await S.sealDeterministic(row.purpose, A.pkX, A.ek, A.ekSha256, plaintext, row.ephPriv, row.m);
        expect(got.kind === "blob" && toHex(got.blob), what).toBe(toHex(row.blob));
        if (got.kind !== "blob") continue;
        const opened = await S.open(row.purpose, A.skX, A.pkX, A.dk, A.ek, got.blob);
        expect(opened.kind === "opened" && toHex(opened.plaintext), what).toBe(toHex(row.plaintext));
      }
    }
  });

  // ------------------------------------------------------------------ the recipient's X25519 key, before the draws

  /** Every point of small order of the file (and each with its top bit set, which X25519 ignores): refused before any draw. */
  it("aRecipientX25519KeyOfSmallOrderIsRefusedBeforeAnyDraw", async () => {
    const points = smallOrderPoints();
    expect(points.length).toBe(7);
    const seen = new Set<string>();
    for (const p of points) {
      for (const [what, pk] of [
        [`pkX ${toHex(p).slice(0, 8)}..`, p],
        [`pkX ${toHex(p).slice(0, 8)}.. with its top bit set`, withByte(p, 31, p[31]! | 0x80)],
      ] as Array<[string, Uint8Array]>) {
        const r = await refusedBeforeAnyDraw(row.plaintext.slice(), pk, what);
        expect(r.refusal, what).toBe("RECIPIENT_X25519");
        seen.add(`${r.refusalType}: ${r.message}`);
      }
    }
    expect([...seen], "one refusal for every point").toHaveLength(1);
  });

  /** Both refusals stand together: a bad plaintext to a small-order key still draws nothing (whichever is named). */
  it("aBadPlaintextToASmallOrderKeyDrawsNothing", async () => {
    for (const p of smallOrderPoints()) {
      const r = await refusedBeforeAnyDraw("text", p, `a string to pkX ${toHex(p).slice(0, 8)}..`);
      expect(["PLAINTEXT_REFUSED", "RECIPIENT_X25519"]).toContain(r.refusal);
    }
  });
});
