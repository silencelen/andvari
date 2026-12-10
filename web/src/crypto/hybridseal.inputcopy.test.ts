import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { pointsOf, swap, swappedAt, type Swap, type SwapMode } from "./pqhooks.testkit";
import { HybridSealFile, f3File, flipBit, hex, kemFile, toHex, type HRecipient } from "./pqrows.testkit";
import { initSodium } from "./sodium";

/**
 * The post-quantum primitives of the web take their inputs as they were on ENTRY (spec 01 §6.8): each input is copied
 * when the call starts and only the copy is used, so an array that the caller, or anything else holding it, rewrites
 * while the call is still running changes nothing. Without that, a seal could check the anchor against one ML-KEM key
 * and encapsulate to another: the blob would then open with a key the anchor never covered, and not with the anchored
 * recipient's.
 *
 * Each test runs a call once untouched to learn its points (its first await, and before and after every call it makes
 * into libsodium, WebCrypto and the random source, see `pqhooks.testkit.ts`), then once per point with the caller's
 * array rewritten to another valid value there, both from that point on and only until the next point. Every run must
 * give the result of the entry values. Seals have their two random draws fixed, so "the same result" is the same blob.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const MODES: SwapMode[] = ["from", "only"];

const f = new HybridSealFile();
const row = f.row("grant", "typical");
const A = f.recipientOf(row);
const B = f.other(row);

/** The row's plaintext with every bit flipped: the same length, other bytes. */
const otherPlaintext = (): Uint8Array => row.plaintext.map((b) => b ^ 0xff);

/** A blob for A of another plaintext of the same length, and the row's plaintext sealed to B: same lengths as the row's blob. */
let blobOfOtherPlaintext: Uint8Array;
let blobForB: Uint8Array;

beforeAll(async () => {
  await initSodium();
  expect(row.plaintext.length, "the typical row has a plaintext to rewrite").toBeGreaterThan(0);
  const a = await S.sealDeterministic(row.purpose, A.pkX, A.ek, A.ekSha256, otherPlaintext(), row.ephPriv, row.m);
  const b = await S.sealDeterministic(row.purpose, B.pkX, B.ek, B.ekSha256, row.plaintext, row.ephPriv, row.m);
  if (a.kind !== "blob" || b.kind !== "blob") throw new Error("test: a control seal was refused");
  blobOfOtherPlaintext = a.blob;
  blobForB = b.blob;
});

/** A readable form of any outcome, so two outcomes can be compared whole. */
function describeSeal(s: S.HSeal): string {
  return s.kind === "blob" ? `blob ${toHex(s.blob)}` : `refused ${s.refusal} ${s.refusalType}: ${s.message}`;
}

function describeOpen(o: S.HOpen): string {
  return o.kind === "opened" ? `opened ${toHex(o.plaintext)}` : `refused ${o.verdict} ${o.refusalType}: ${o.message} (id ${o.id})`;
}

function describeKem<T>(r: S.Kem<T>, value: (v: T) => string): string {
  return r.ok ? `value ${value(r.value)}` : `refused ${r.refusalType}: ${r.message}`;
}

function describeF3(o: S.F3Outcome): string {
  return o.kind === "value" ? `value ${toHex(o.f3)}` : o.kind;
}

/**
 * Runs `call` over fresh swaps once per point and mode, and asserts each run's outcome (as `describe` gives it) is
 * `expected`. `make` builds the swaps; `call` gets them in the same order.
 */
async function eachPoint<T>(
  what: string, make: () => Swap[], call: (swaps: Swap[]) => Promise<T>, describe: (t: T) => string, expected: string,
): Promise<number> {
  const points = await pointsOf(() => call(make()));
  expect(points.length, `${what}: the call has points to act at`).toBeGreaterThan(1);
  for (let k = 0; k < points.length; k++) {
    for (const mode of MODES) {
      const swaps = make();
      const got = await swappedAt(swaps, k, mode, () => call(swaps));
      const where = `${what}: ${swaps.map((s) => s.what).join(" and ")} rewritten at point ${k} (${points[k]}, ${mode})`;
      expect(describe(got), where).toBe(expected);
    }
  }
  return points.length;
}

// ------------------------------------------------------------------ the seal

/** The seal of the row with its draws fixed, over the swapped arrays (in the order pkX, ek, anchor, plaintext). */
type SealInputs = { pkX: Uint8Array; ek: Uint8Array; anchor: Uint8Array; plaintext: Uint8Array };

function sealSwaps(which: Array<keyof SealInputs>): () => Swap[] {
  const others: SealInputs = { pkX: B.pkX, ek: B.ek, anchor: B.ekSha256, plaintext: otherPlaintext() };
  const entries: SealInputs = { pkX: A.pkX, ek: A.ek, anchor: A.ekSha256, plaintext: row.plaintext };
  return () => which.map((k) => swap(k, entries[k], others[k]));
}

function sealOver(which: Array<keyof SealInputs>): (swaps: Swap[]) => Promise<S.HSeal> {
  return (swaps) => {
    const input = (k: keyof SealInputs, entry: Uint8Array): Uint8Array => swaps[which.indexOf(k)]?.target ?? entry.slice();
    return S.sealDeterministic(
      row.purpose, input("pkX", A.pkX), input("ek", A.ek), input("anchor", A.ekSha256), input("plaintext", row.plaintext), row.ephPriv, row.m,
    );
  };
}

/** The blob opens with the anchored recipient's keys and with no mix that holds another recipient's secret. */
async function opensOnlyForA(blob: Uint8Array, what: string): Promise<void> {
  const mine = await S.open(row.purpose, A.skX, A.pkX, A.dk, A.ek, blob);
  expect(describeOpen(mine), `${what}: the anchored recipient opens it`).toBe(`opened ${toHex(row.plaintext)}`);
  const readers: Array<[string, HRecipient, HRecipient, Uint8Array]> = [
    ["the other recipient", B, B, B.ek],
    ["A's X25519 keys and A's ek with B's dk", A, B, A.ek],
    ["A's X25519 keys with B's ML-KEM keys", A, B, B.ek],
    ["B's X25519 keys with A's ML-KEM keys", B, A, A.ek],
  ];
  for (const [who, x, k, ek] of readers) {
    const got = await S.open(row.purpose, x.skX, x.pkX, k.dk, ek, blob);
    expect(got.kind, `${what}: ${who} does not open it`).toBe("refused");
  }
}

describe("HybridSealInputCopyTest", () => {
  it("theRowsSealIsItsBlobAndOpensOnlyForItsRecipient", async () => {
    const got = await sealOver([])([]);
    expect(describeSeal(got)).toBe(`blob ${toHex(row.blob)}`);
    if (got.kind === "blob") await opensOnlyForA(got.blob, "control");
  });

  /**
   * The break this guards: the anchor is checked against the ek's SHA-256, then the seal awaits, then it encapsulates to
   * whatever the caller's array holds by then. With another valid ek written in during the await, the blob opens with
   * that key's dk and not with the anchored recipient's.
   */
  it("anEkRewrittenAtAnyPointIsNotTheEkSealedTo", async () => {
    await eachPoint("seal", sealSwaps(["ek"]), sealOver(["ek"]), describeSeal, `blob ${toHex(row.blob)}`);
  });

  it("aPkXRewrittenAtAnyPointIsNotThePkXSealedTo", async () => {
    await eachPoint("seal", sealSwaps(["pkX"]), sealOver(["pkX"]), describeSeal, `blob ${toHex(row.blob)}`);
  });

  it("anAnchorRewrittenAtAnyPointIsNotTheAnchorChecked", async () => {
    await eachPoint("seal", sealSwaps(["anchor"]), sealOver(["anchor"]), describeSeal, `blob ${toHex(row.blob)}`);
  });

  it("aPlaintextRewrittenAtAnyPointIsNotThePlaintextSealed", async () => {
    await eachPoint("seal", sealSwaps(["plaintext"]), sealOver(["plaintext"]), describeSeal, `blob ${toHex(row.blob)}`);
  });

  /** Every input at once rewritten to another recipient's (and another plaintext): still the entry values' blob. */
  it("everyInputRewrittenAtOnceAtAnyPointChangesNothing", async () => {
    const all: Array<keyof SealInputs> = ["pkX", "ek", "anchor", "plaintext"];
    await eachPoint("seal", sealSwaps(all), sealOver(all), describeSeal, `blob ${toHex(row.blob)}`);
  });

  /** Spot checks that a rewritten ek or pkX never leaves a blob for another key (the opens, not only the bytes). */
  it("aSealWithItsEkOrPkXRewrittenOpensOnlyForTheAnchoredRecipient", async () => {
    for (const which of [["ek"], ["pkX"], ["ek", "anchor"], ["pkX", "ek", "anchor"]] as Array<Array<keyof SealInputs>>) {
      const what = `${which.join(", ")} rewritten at the first await`;
      const swaps = sealSwaps(which)();
      const got = await swappedAt(swaps, 0, "from", () => sealOver(which)(swaps));
      expect(got.kind, `${what}: sealed`).toBe("blob");
      if (got.kind === "blob") await opensOnlyForA(got.blob, what);
    }
  });

  it("theCallersArraysRewrittenAfterTheSealChangeNothing", async () => {
    const all: Array<keyof SealInputs> = ["pkX", "ek", "anchor", "plaintext"];
    const swaps = sealSwaps(all)();
    const got = await sealOver(all)(swaps);
    expect(got.kind).toBe("blob");
    if (got.kind !== "blob") return;
    const kept = toHex(got.blob);
    for (const s of swaps) s.target.set(s.other);
    expect(toHex(got.blob), "the blob is its own array").toBe(kept);
    await opensOnlyForA(got.blob, "after the caller's arrays were rewritten");
  });

  // ------------------------------------------------------------------ the open

  type OpenInputs = { skX: Uint8Array; pkX: Uint8Array; dk: Uint8Array; ek: Uint8Array; blob: Uint8Array };
  const KEYS: Array<keyof OpenInputs> = ["skX", "pkX", "dk", "ek", "blob"];

  /** An open whose entry values are `entry` and whose arrays named in `which` are rewritten to `others`. */
  async function openRewritten(name: string, entry: OpenInputs, others: OpenInputs, which: Array<keyof OpenInputs>): Promise<void> {
    const make = (): Swap[] => which.map((k) => swap(k, entry[k], others[k]));
    const call = (swaps: Swap[]): Promise<S.HOpen> => {
      const input = (k: keyof OpenInputs): Uint8Array => swaps[which.indexOf(k)]?.target ?? entry[k].slice();
      return S.open(row.purpose, input("skX"), input("pkX"), input("dk"), input("ek"), input("blob"));
    };
    const expected = describeOpen(await call([]));
    await eachPoint(`open (${name})`, make, call, describeOpen, expected);
  }

  const entryOfA = (): OpenInputs => ({ skX: A.skX, pkX: A.pkX, dk: A.dk, ek: A.ek, blob: row.blob });

  /** The entry values open; another recipient's keys (or another blob) written in at any point change nothing. */
  it("anOpenUsesTheValuesAtEntry", async () => {
    const entry = entryOfA();
    expect(describeOpen(await S.open(row.purpose, A.skX, A.pkX, A.dk, A.ek, row.blob.slice()))).toBe(`opened ${toHex(row.plaintext)}`);
    const others: OpenInputs = { skX: B.skX, pkX: B.pkX, dk: B.dk, ek: B.ek, blob: blobOfOtherPlaintext };
    for (const k of KEYS) await openRewritten(`${k} rewritten`, entry, others, [k]);
    await openRewritten("every input rewritten to B's and B's blob", entry, { ...others, blob: blobForB }, KEYS);
  });

  /** An open refused for its entry values stays refused, the same way, when the right value is written in later. */
  it("anOpenRefusedAtEntryStaysRefusedWhateverIsWrittenLater", async () => {
    const right = entryOfA();
    const cases: Array<[string, Partial<OpenInputs>, keyof OpenInputs]> = [
      ["another recipient's skX on entry", { skX: B.skX }, "skX"],
      ["another recipient's pkX on entry", { pkX: B.pkX }, "pkX"],
      ["another recipient's dk on entry", { dk: B.dk }, "dk"],
      ["another recipient's ek on entry", { ek: B.ek }, "ek"],
      ["a blob with a damaged tag on entry", { blob: flipBit(row.blob, row.blob.length - 1) }, "blob"],
      ["a blob with a damaged ct on entry", { blob: flipBit(row.blob, 40) }, "blob"],
    ];
    for (const [name, wrong, k] of cases) {
      const entry: OpenInputs = { ...right, ...wrong };
      const refused = await S.open(row.purpose, entry.skX.slice(), entry.pkX.slice(), entry.dk.slice(), entry.ek.slice(), entry.blob.slice());
      expect(refused.kind, `${name}: refused on entry`).toBe("refused");
      await openRewritten(`${name}, the right ${k} written in`, entry, right, [k]);
    }
  });

  it("theCallersArraysRewrittenAfterTheOpenChangeNothing", async () => {
    const swaps = KEYS.map((k) => swap(k, entryOfA()[k], { skX: B.skX, pkX: B.pkX, dk: B.dk, ek: B.ek, blob: blobForB }[k]));
    const [skX, pkX, dk, ek, blob] = swaps.map((s) => s.target) as [Uint8Array, Uint8Array, Uint8Array, Uint8Array, Uint8Array];
    const got = await S.open(row.purpose, skX, pkX, dk, ek, blob);
    expect(got.kind).toBe("opened");
    if (got.kind !== "opened") return;
    for (const s of swaps) s.target.set(s.other);
    expect(toHex(got.plaintext), "the plaintext is its own array").toBe(toHex(row.plaintext));
  });
});

// ------------------------------------------------------------------ ML-KEM-768 and F3

const kem = kemFile();
const c0 = kem.cases[0]!;
const c1 = kem.cases[1]!;
const pairOf = (p: S.KemPair): string => `${toHex(p.ek)} ${toHex(p.dk)}`;
const encOf = (e: S.KemEnc): string => `${toHex(e.ct)} ${toHex(e.ss)}`;

describe("MlKem768InputCopyTest", () => {
  it("aSeedRewrittenAtAnyPointIsNotTheSeedTheKeysComeFrom", async () => {
    const expected = `value ${c0.ek} ${c0.dk}`;
    await eachPoint("keys from the seed", () => [swap("seed", hex(c0.seed), hex(c1.seed))],
      (s) => S.kemKeypairFromSeed(s[0]!.target), (r) => describeKem(r, pairOf), expected);
  });

  it("anEkRewrittenAtAnyPointIsNotTheEkEncapsulatedTo", async () => {
    const expected = `value ${c0.ct} ${c0.ss}`;
    await eachPoint("encapsulation", () => [swap("ek", hex(c0.ek), hex(c1.ek))],
      (s) => S.kemEncapsWithMessage(s[0]!.target, hex(c0.m)), (r) => describeKem(r, encOf), expected);
  });

  it("aDkOrCtRewrittenAtAnyPointIsNotTheOneDecapsulated", async () => {
    const expected = `value ${c0.ss}`;
    for (const which of [["dk"], ["ct"], ["dk", "ct"]]) {
      const make = (): Swap[] => which.map((k) => (k === "dk" ? swap("dk", hex(c0.dk), hex(c1.dk)) : swap("ct", hex(c0.ct), hex(c1.ct))));
      await eachPoint("decapsulation", make, (s) => {
        const dk = which.includes("dk") ? s[which.indexOf("dk")]!.target : hex(c0.dk);
        const ct = which.includes("ct") ? s[which.indexOf("ct")]!.target : hex(c0.ct);
        return S.kemDecaps(dk, ct);
      }, (r) => describeKem(r, toHex), expected);
    }
  });

  it("theCallersArraysRewrittenAfterTheCallChangeNothing", async () => {
    const seed = hex(c0.seed);
    const pair = await S.kemKeypairFromSeed(seed);
    seed.set(hex(c1.seed));
    expect(describeKem(pair, pairOf)).toBe(`value ${c0.ek} ${c0.dk}`);
    const ek = hex(c0.ek);
    const enc = await S.kemEncapsWithMessage(ek, hex(c0.m));
    ek.set(hex(c1.ek));
    expect(describeKem(enc, encOf)).toBe(`value ${c0.ct} ${c0.ss}`);
    const dk = hex(c0.dk);
    const ct = hex(c0.ct);
    const ss = await S.kemDecaps(dk, ct);
    dk.set(hex(c1.dk));
    ct.set(hex(c1.ct));
    expect(describeKem(ss, toHex)).toBe(`value ${c0.ss}`);
  });
});

const v3 = f3File();
const k0 = v3.cases[0]!;
const k1 = v3.cases[1]!;

describe("IdentityF3InputCopyTest", () => {
  it("anyF3InputRewrittenAtAnyPointIsNotTheOneHashed", async () => {
    // A place of the same length whose alg names a signature key: a reader of it would say needs_newer_andvari.
    const filledPlace = Uint8Array.from([1, 0, 0]);
    const entries = { pub: hex(k0.identityPub), ek: hex(k0.ek), place: hex(k0.pqSigPlace) };
    const others = { pub: hex(k1.identityPub), ek: hex(k1.ek), place: filledPlace };
    expect(entries.place.length, "the place of the row is the empty one, 3 bytes").toBe(3);
    for (const which of [["pub"], ["ek"], ["place"], ["pub", "ek", "place"]] as Array<Array<keyof typeof entries>>) {
      await eachPoint("F3", () => which.map((k) => swap(k, entries[k], others[k])), (s) => {
        const input = (k: keyof typeof entries): Uint8Array => s[which.indexOf(k)]?.target ?? entries[k].slice();
        return S.f3(input("pub"), input("ek"), input("place"));
      }, describeF3, `value ${k0.f3}`);
    }
  });

  it("anIdentitySeedRewrittenAtAnyPointIsNotTheSeedTheAccountKeyComesFrom", async () => {
    const expected = `${k0.ek}`;
    await eachPoint("the account key", () => [swap("identity seed", hex(k0.identitySeed), hex(k1.identitySeed))],
      (s) => S.accountKemFromIdentitySeed(s[0]!.target), (p) => toHex(p.ek), expected);
  });

  it("theCallersArraysRewrittenAfterTheCallChangeNothing", async () => {
    const pub = hex(k0.identityPub);
    const ek = hex(k0.ek);
    const place = hex(k0.pqSigPlace);
    const got = await S.f3(pub, ek, place);
    pub.set(hex(k1.identityPub));
    ek.set(hex(k1.ek));
    place.set([1, 0, 0]);
    expect(describeF3(got)).toBe(`value ${k0.f3}`);
    const seed = hex(k0.identitySeed);
    const pair = await S.accountKemFromIdentitySeed(seed);
    seed.set(hex(k1.identitySeed));
    expect(toHex(pair.ek)).toBe(k0.ek);
  });
});
