// node --test. The extension's ML-KEM-768 key and F3 (spec 01 §5.6), through its own checked code over
// @noble/post-quantum, graded on the same vector files as every other engine: spec/test-vectors/ml-kem-768.json (keys
// from the 64-byte seed d || z) and f3.json (the account's key from its identity seed, F3 and the signature place).
// The extension derives its encapsulation key and computes F3; it never decapsulates and never keeps a decapsulation
// key (the source guard pins the first; the wipes below the second). Every input FIPS 203 refuses, and every engine
// fault or engine answer out of form, is the ONE refusal, and an input refusal comes before any engine call.
//
// These tests pin required behaviour; change one only with a written security review.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { boxKeypairFromSeed } from "./crypto.ts";
import * as S from "./testing/pqseam.ts";
import {
  DK_BYTES,
  EK_BYTES,
  Oracle,
  RecordingEngine,
  allZero,
  f3File,
  hex,
  kemFile,
  toHex,
  withCoefficient,
  type EngineMode,
} from "./testing/pqrows.ts";

const kem = kemFile();
const v = f3File();
const ACCOUNT_KEM_INFO = new TextEncoder().encode("andvari/v2|account-mlkem768");
const EMPTY_PLACE = (): Uint8Array => new Uint8Array(3);

function value<T>(r: S.Kem<T>, what: string): T {
  if (!r.ok) throw new Error(`${what}: refused (${r.refusalType}: ${r.message})`);
  return r.value;
}

/** Every refusal of one test, so the test can prove they are one and the same. */
function collector(): { add(r: S.Kem<unknown>, what: string): void; oneRefusal(): void } {
  const seen: Array<{ refusalType: string; message: string; what: string }> = [];
  return {
    add(r, what) {
      assert.equal(r.ok, false, `${what}: refused, never a value`);
      if (!r.ok) seen.push({ refusalType: r.refusalType, message: r.message, what });
    },
    oneRefusal() {
      assert.ok(seen.length > 0);
      for (const r of seen) {
        assert.equal(r.refusalType, seen[0]!.refusalType, `${r.what}: the same refusal type as ${seen[0]!.what}`);
        assert.equal(r.message, seen[0]!.message, `${r.what}: the same message as ${seen[0]!.what}`);
      }
    },
  };
}

const lookalikes = (n: number): Array<[string, Uint8Array]> => [
  [`a string of ${n} characters`, "a".repeat(n) as unknown as Uint8Array],
  [`an array of ${n} numbers`, new Array<number>(n).fill(0) as unknown as Uint8Array],
  [`a Uint16Array of ${n}`, new Uint16Array(n) as unknown as Uint8Array],
];

// ------------------------------------------------------------------ keys from the seed

test("keysFromTheSeedAreTheVectorsKeys (ml-kem-768.json, over @noble/post-quantum)", async () => {
  assert.equal(kem.cases.length, 6);
  for (const c of kem.cases) {
    const seed = hex(c.seed);
    assert.equal(toHex(value(await S.ekFromKemSeed(seed), c.name)), c.ek, `ek of ${c.name}, the product's own engine`);
    const engine = new RecordingEngine();
    assert.equal(toHex(value(await S.ekFromKemSeed(seed, engine), c.name)), c.ek, `ek of ${c.name}, the recording engine`);
    assert.equal(engine.calls, 1, "one key generation");
    assert.equal(toHex(engine.seedsAtCall[0]!), c.seed, "the engine was handed d || z");
    assert.equal(toHex(seed), c.seed, "the seed is the caller's to wipe, untouched here");
    assert.ok(allZero(engine.secretKeys[0]!), `${c.name}: the decapsulation key the engine made is wiped: the extension never keeps one`);
  }
});

test("theAccountKeyComesFromTheIdentitySeed (f3.json)", async () => {
  assert.equal(v.cases.length, 2);
  for (const c of v.cases) {
    const seed = hex(c.identitySeed);
    assert.equal(toHex(Oracle.hkdf(seed, ACCOUNT_KEM_INFO, 64)), c.kemSeed, `kemSeed of ${c.name}, independently`);
    assert.equal(toHex(value(await S.accountEkFromIdentitySeed(seed), c.name)), c.ek, `ek of ${c.name}`);
    const engine = new RecordingEngine();
    assert.equal(toHex(value(await S.accountEkFromIdentitySeed(seed, engine), c.name)), c.ek);
    assert.equal(engine.calls, 1);
    assert.equal(toHex(engine.seedsAtCall[0]!), c.kemSeed, "the engine was handed the HKDF output d || z");
    assert.ok(allZero(engine.seeds[0]!), "the 64-byte seed is wiped as soon as the key is made");
    assert.ok(allZero(engine.secretKeys[0]!), "the decapsulation key is wiped: the extension never keeps one");
    assert.equal(toHex(seed), c.identitySeed, "the identity seed is the caller's to wipe, untouched here");
    // The X25519 identity key stays tweetnacl's (crypto_box_seed_keypair's construction).
    assert.equal(toHex(boxKeypairFromSeed(hex(c.identitySeed)).publicKey), c.identityPub, `identityPub of ${c.name}`);
  }
});

test("anIdentitySeedOfTheWrongSizeIsRefusedBeforeTheEngine", async () => {
  for (const n of [0, 31, 33, 64]) {
    const engine = new RecordingEngine();
    let refused = false;
    try {
      const r = await S.accountEkFromIdentitySeed(new Uint8Array(n).fill(1), engine);
      refused = !r.ok;
    } catch {
      refused = true;
    }
    assert.ok(refused, `an identity seed of ${n} bytes gives no key`);
    assert.equal(engine.calls, 0, `an identity seed of ${n} bytes: no key generation`);
  }
});

// ------------------------------------------------------------------ the one refusal, before the engine

test("aSeedOfTheWrongLengthIsRefusedBeforeTheEngine (and the file's key-generation rows)", async () => {
  const one = collector();
  const rows = kem.refusals.mlkem.filter((r) => r.op === "keygen");
  assert.deepEqual(rows.map((r) => r.name), ["seed of 63 bytes", "seed of 65 bytes"]);
  const seed = hex(kem.cases[0]!.seed);
  const inputs: Array<[string, Uint8Array]> = [
    ...rows.map((r): [string, Uint8Array] => [r.name, hex(r.seed!)]),
    ["seed of 32 bytes (d alone)", seed.slice(0, 32)],
    ["an empty seed", new Uint8Array(0)],
    ...lookalikes(64),
  ];
  for (const [what, s] of inputs) {
    const engine = new RecordingEngine();
    one.add(await S.ekFromKemSeed(s, engine), what);
    assert.equal(engine.calls, 0, `${what}: no engine call`);
  }
  one.oneRefusal();
});

test("anEngineFaultOrAnAnswerOutOfFormIsTheSameOneRefusalAndItsKeyIsWiped", async () => {
  const one = collector();
  const seed = hex(kem.cases[0]!.seed);
  const modes: EngineMode[] = [
    "throwing", "throwing-a-non-error", "dk-all-zero", "dk-of-another-seed", "dk-hash-changed",
    "ek-coefficient-q", "ek-of-1183-bytes", "dk-of-2399-bytes",
  ];
  for (const mode of modes) {
    const engine = new RecordingEngine(mode);
    one.add(await S.ekFromKemSeed(seed, engine), mode);
    assert.equal(engine.calls, 1, `${mode}: one engine call`);
    for (const sk of engine.secretKeys) assert.ok(allZero(sk), `${mode}: the refused answer's decapsulation key is wiped`);
  }
  one.oneRefusal();
});

// ------------------------------------------------------------------ the ek check and F3

/** The ek inputs FIPS 203 §7.2 refuses. F3 calls no engine: the source guard pins that the only engine call is key generation. */
function badEks(ek: Uint8Array): Array<[string, Uint8Array]> {
  return [
    ["ek of 1,183 bytes", ek.slice(0, EK_BYTES - 1)],
    ["ek of 1,185 bytes", Uint8Array.from([...ek, 0])],
    ["an empty ek", new Uint8Array(0)],
    ["ek coefficient 0 = 3,329", withCoefficient(ek, 0, 3329)],
    ["ek coefficient 1 = 3,329", withCoefficient(ek, 1, 3329)],
    ["ek coefficient 384 = 3,329", withCoefficient(ek, 384, 3329)],
    ["ek last coefficient (767) = 3,329", withCoefficient(ek, 767, 3329)],
    ["ek coefficient 0 = 4,095", withCoefficient(ek, 0, 4095)],
    ["ek last coefficient (767) = 4,095", withCoefficient(ek, 767, 4095)],
    ...lookalikes(EK_BYTES),
  ];
}

test("anEkFailingTheInputChecksIsRefusedAndHasNoF3", async () => {
  const c = v.cases[0]!;
  const ekRows = kem.refusals.mlkem.filter((r) => r.ek !== undefined);
  assert.deepEqual(ekRows.map((r) => r.name), ["ek coefficient 0 equals q (3329)", "ek last coefficient equals 4095", "ek of 1183 bytes", "ek of 1185 bytes"]);
  const all: Array<[string, Uint8Array]> = [...ekRows.map((r): [string, Uint8Array] => [r.name, hex(r.ek!)]), ...badEks(hex(c.ek))];
  for (const [what, ek] of all) {
    assert.equal(S.ekPasses(ek), false, what);
    assert.equal((await S.f3(hex(c.identityPub), ek, EMPTY_PLACE())).kind, "malformed", `${what}: no F3 is made of it`);
  }
});

test("aCoefficientOf3328IsAccepted", async () => {
  const c = v.cases[0]!;
  for (const i of [0, 1, 384, 767]) {
    const ek = withCoefficient(hex(c.ek), i, 3328);
    assert.equal(S.ekPasses(ek), true, `coefficient ${i} = 3,328`);
    assert.equal((await S.f3(hex(c.identityPub), ek, EMPTY_PLACE())).kind, "value", `coefficient ${i} = 3,328 has an F3`);
  }
  for (const k of kem.cases) assert.equal(S.ekPasses(hex(k.ek)), true, `ek of ${k.name}`);
});

test("f3OfEveryRow (f3.json)", async () => {
  for (const c of v.cases) {
    const got = await S.f3(hex(c.identityPub), hex(c.ek), hex(c.pqSigPlace));
    assert.equal(got.kind, "value", c.name);
    if (got.kind === "value") assert.equal(toHex(got.f3), c.f3, `F3 of ${c.name}`);
    assert.equal(toHex(Oracle.sha256(hex(c.ek))), c.ekSha256);
    assert.equal(toHex(hex(c.ek)).length, 2 * EK_BYTES);
  }
});

test("everyPlaceRow (f3.json)", async () => {
  assert.equal(v.places.length, 9);
  const c = v.cases[0]!;
  for (const row of v.places) {
    const got = await S.f3(hex(c.identityPub), hex(c.ek), hex(row.place));
    if (row.expect === "empty") {
      assert.equal(got.kind, "value", row.name);
      if (got.kind === "value") assert.equal(toHex(got.f3), c.f3, row.name);
    } else {
      assert.equal(got.kind, row.expect, row.name);
    }
  }
});

test("keysOfTheWrongSizeAreMalformed", async () => {
  const c = v.cases[0]!;
  const pub = hex(c.identityPub);
  const ek = hex(c.ek);
  for (const [what, p, k] of [
    ["identity key of 31 bytes", pub.slice(0, 31), ek],
    ["identity key of 33 bytes", Uint8Array.from([...pub, 0]), ek],
    ["an empty identity key", new Uint8Array(0), ek],
    ["an identity key that is a string", "x".repeat(32) as unknown as Uint8Array, ek],
  ] as Array<[string, Uint8Array, Uint8Array]>) {
    assert.equal((await S.f3(p, k, EMPTY_PLACE())).kind, "malformed", what);
  }
});

test("theDecapsulationKeySizeIsTheSpecs", () => {
  // The recording engine's real answers are FIPS 203's sizes, so the wipes above are of real keys.
  const e = new RecordingEngine();
  const out = e.keygen(hex(kem.cases[0]!.seed));
  assert.equal(out.publicKey.length, EK_BYTES);
  assert.equal(out.secretKey.length, DK_BYTES);
});
