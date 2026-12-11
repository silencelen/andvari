import { beforeAll, describe, expect, it } from "vitest";
import * as Seam from "../accountf3seam.testkit";
import {
  CREATED_AT, INSTANCE, OTHER_INSTANCE, OTHER_USER, PERSONAL_VAULT, type RigAccount, Statement, USER, f3Accounts, frame, q, refusedEks,
  withBrokenSignature,
} from "../accountf3rig.testkit";
import { NEEDS_NEWER, purposeOf, signerOf, statementOf } from "../genesisv3rig.testkit";
import { lookalikes, ownPropertyLiars, sealedCopy, viewAt } from "../pqhooks.testkit";
import { Oracle, toHex, withCoefficient } from "../pqrows.testkit";
import { accountKemFromIdentitySeed } from "../pqseam.testkit";
import { type KeyPairBytes, signKeypairFromSeed } from "../provider";
import { initSodium } from "../sodium";
import { verdictOf } from "./checked";

/**
 * The version-3 genesis (spec 01 §5.1 "Version-3 templates for F3", §5.4) at the level of the web's own signer and its
 * unlock check, mirroring core's `GenesisV3FormTest`:
 *
 * 1. The registration's signer writes the version-3 template and nothing else: `kemKey` = `hexLower(SHA-256(ek))`,
 *    `pqSig` = `"none"`, every key once, in the template's order, the frame byte for byte the one this file builds with
 *    another Ed25519 (tweetnacl).
 * 2. The genesis' `kemKey` is made only from an ek that is 1,184 bytes and passes the FIPS 203 check, through one maker
 *    with ONE refusal (for ml-kem-768.json's four refused eks, a coefficient at q or 4,095, and every value that is not a
 *    real Uint8Array); a coefficient of 3,328 is a key and is taken.
 * 3. A version-2 genesis is `bad_statement` at unlock: the web reads purpose 0x05 at version 3 only.
 * 4. Every malformed version-3 genesis gets its parse verdict: a `kemKey` outside `hex64` (the full ek included), keys
 *    reordered, repeated, extra or missing, white space.
 * 5. A filled `pqSig` is `needs_newer_andvari` (decided with the parse, before the signer and the signature), never read
 *    as empty; an empty or over-long one is `non_canonical`.
 * 6. A genesis signed by another key is `signer_not_pinned_key`; a flipped signature is `bad_signature`.
 * 7. At unlock `kemKey` must be the SHA-256 of the seed's ek, checked with `identityKey` (`identity_mismatch`), after the
 *    signature and before the user.
 *
 * The web has no register check (the server's): what core checks at both readers is checked here at the unlock's.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

let alice: RigAccount;
let bob: RigAccount;
let aliceSigner: KeyPairBytes;

beforeAll(async () => {
  await initSodium();
  [alice, bob] = f3Accounts() as [RigAccount, RigAccount];
  aliceSigner = signKeypairFromSeed(alice.seed.slice());
});

const aliceV3 = (): Statement => Statement.v3(USER, alice.identityB64, alice.kemKey);
const signedByAlice = (s: Statement): Uint8Array => frame(alice, s.render());

function atUnlock(f: Uint8Array, ekSha256: Uint8Array = alice.ekSha256, userId = USER): string {
  return verdictOf(Seam.verifyAtUnlock(f, alice.signPub.slice(), alice.identityPub.slice(), ekSha256.slice(), userId, INSTANCE, PERSONAL_VAULT));
}

describe("GenesisV3FormTest", () => {
  it("theRigsKeysAreF3sKeys", async () => {
    // The rig's ek is f3.json's (another engine's); the web derives the same from the seed, or every kemKey below is
    // someone else's.
    for (const a of [alice, bob]) {
      const kem = await accountKemFromIdentitySeed(a.seed.slice());
      expect(toHex(kem.ek), a.name).toBe(toHex(a.ek));
      expect(toHex(Oracle.sha256(kem.ek)), a.name).toBe(a.kemKey);
      kem.dk.fill(0);
    }
  });

  // ------------------------------------------------------------------ 1. the signer writes version 3 only

  it("theRegistrationsSignerWritesTheVersion3TemplateAndNothingElse", () => {
    for (const a of [alice, bob]) {
      const signer = signKeypairFromSeed(a.seed.slice());
      const f = Seam.signGenesisFrame(signer, Seam.genesisFields(USER, a.identityB64, a.kemKey, INSTANCE, PERSONAL_VAULT, CREATED_AT));
      const expected =
        `{"v":3,"purpose":"account-genesis","userId":"${USER}","identityKey":"${a.identityB64}","kemKey":"${a.kemKey}",` +
        `"pqSig":"none","instanceId":"${INSTANCE}","personalVaultId":"${PERSONAL_VAULT}","createdAt":${CREATED_AT}}`;
      expect(statementOf(f), `${a.name}: the genesis statement, byte for byte (spec 01 §5.1, account-genesis v3)`).toBe(expected);
      expect(purposeOf(f)).toBe(0x05);
      expect(toHex(signerOf(f)), `${a.name}: signed by the account's own Ed25519 key`).toBe(toHex(a.signPub));
      expect(toHex(f), `${a.name}: the whole frame, as another Ed25519 writes it`).toBe(toHex(frame(a, expected)));
      // What the signer writes, the unlock takes; and the same bytes again from the fields it hands out.
      const v = Seam.verifyAtUnlock(f, a.signPub.slice(), a.identityPub.slice(), a.ekSha256.slice(), USER, INSTANCE, PERSONAL_VAULT);
      expect(v.ok, a.name).toBe(true);
      if (!v.ok) continue;
      expect(Seam.kemKeyOfFields(v.value.fields)).toBe(a.kemKey);
      expect(toHex(Seam.signGenesisFrame(signer, v.value.fields)), `${a.name}: re-signed from the verified fields`).toBe(toHex(f));
      signer.privateKey.fill(0);
    }
  });

  it("theSignerRefusesAKemKeyOutsideItsGrammar", () => {
    const bad = [
      alice.kemKey.toUpperCase(), alice.kemKey.slice(0, -1), `${alice.kemKey}0`, "none", "", Buffer.from(alice.ekSha256).toString("base64url"),
      toHex(alice.ek), `${alice.kemKey.slice(0, 63)}\u0430`, ` ${alice.kemKey.slice(1)}`,
    ];
    for (const kemKey of bad) {
      expect(
        () => Seam.signGenesisFrame(aliceSigner, Seam.genesisFields(USER, alice.identityB64, kemKey, INSTANCE, PERSONAL_VAULT, CREATED_AT)),
        `kemKey '${kemKey.slice(0, 70)}' is not hex64`,
      ).toThrow(Seam.SIGN_REFUSAL);
    }
  });

  // ------------------------------------------------------------------ 2. kemKey only from an ek that passes

  it("theGenesisKemKeyIsMadeOnlyFromAnEkThatPasses", async () => {
    for (const a of [alice, bob]) {
      const ek = a.ek.slice();
      const got = await Seam.kemKeyOutcome(ek);
      expect(got, a.name).toEqual({ ok: true, kemKey: a.kemKey });
      expect(toHex(ek), `${a.name}: the caller's ek is left as it was`).toBe(toHex(a.ek));
    }
    const refused: Array<[string, Uint8Array]> = [
      ...refusedEks(),
      ["coefficient 5 at q (3,329)", withCoefficient(alice.ek, 5, 3329)],
      ["coefficient 767 at 4,095", withCoefficient(alice.ek, 767, 4095)],
      ["empty", new Uint8Array(0)],
      ["1,184 zero bytes followed by one more", new Uint8Array(1185)],
      ["the dk's length", new Uint8Array(2400)],
      ["the ek's hash instead of the ek", alice.ekSha256.slice()],
      ...lookalikes(alice.ek, bob.ek),
      ["a real array of 10 bytes whose own length claims 1,184", ownPropertyLiars(alice.ek, bob.ek).short],
    ];
    const refusals = new Set<string>();
    for (const [name, ek] of refused) {
      const r = await Seam.kemKeyOutcome(ek);
      expect(r.ok, `${name}: no genesis names a key FIPS 203 refuses`).toBe(false);
      if (!r.ok) refusals.add(`${r.refusalType}: ${r.message}`);
    }
    expect([...refusals], "one refusal for every refused ek").toHaveLength(1);
    // Controls: 3,328 is a coefficient in range; a view at an offset and a sealed array are real arrays.
    const edge = withCoefficient(alice.ek, 5, 3328);
    expect(await Seam.kemKeyOutcome(edge)).toEqual({ ok: true, kemKey: toHex(Oracle.sha256(edge)) });
    expect(await Seam.kemKeyOutcome(viewAt(alice.ek, 7, bob.ek))).toEqual({ ok: true, kemKey: alice.kemKey });
    expect(await Seam.kemKeyOutcome(sealedCopy(alice.ek))).toEqual({ ok: true, kemKey: alice.kemKey });
    // A real array whose own properties lead to bob's bytes: alice's key, or refused; never bob's.
    const liar = await Seam.kemKeyOutcome(ownPropertyLiars(alice.ek, bob.ek).reads);
    expect(liar.ok && liar.kemKey === bob.kemKey, "the maker read the array's own lies").toBe(false);
    if (liar.ok) expect(liar.kemKey).toBe(alice.kemKey);
  });

  // ------------------------------------------------------------------ 3. version 2 is refused

  it("aVersion2GenesisIsBadStatementAtUnlock", () => {
    expect(atUnlock(signedByAlice(Statement.v2(USER, alice.identityB64))), "the web reads 0x05 at version 3 only (spec 01 §5.1)").toBe("bad_statement");
    // The version-3 key set marked 2 is a version that template does not have.
    expect(atUnlock(signedByAlice(aliceV3().with("v", "2")))).toBe("bad_statement");
    // The version-2 key set marked 3 is no version-3 genesis.
    expect(["bad_statement", "non_canonical"]).toContain(atUnlock(signedByAlice(Statement.v2(USER, alice.identityB64).with("v", "3"))));
    // Another version.
    expect(atUnlock(signedByAlice(aliceV3().with("v", "4")))).toBe("bad_statement");
  });

  // ------------------------------------------------------------------ 4. malformed version 3

  it("everyMalformedVersion3GenesisGetsItsParseVerdict", () => {
    const good = aliceV3();
    const s = signedByAlice;
    const cases: Array<[string, Uint8Array, string]> = [
      ["kemKey in upper case", s(good.with("kemKey", q(alice.kemKey.toUpperCase()))), "non_canonical"],
      ["kemKey of 63 hex", s(good.with("kemKey", q(alice.kemKey.slice(0, -1)))), "non_canonical"],
      ["kemKey of 65 hex", s(good.with("kemKey", q(`${alice.kemKey}0`))), "non_canonical"],
      ["kemKey none", s(good.with("kemKey", q("none"))), "non_canonical"],
      ["kemKey as base64url", s(good.with("kemKey", q(Buffer.from(alice.ekSha256).toString("base64url")))), "non_canonical"],
      ["kemKey as a number", s(good.with("kemKey", "1")), "non_canonical"],
      // The whole 1,184-byte key where its hash belongs: the statement is over 1,024 bytes, so the frame is too long.
      ["kemKey is the whole ek in hex", s(good.with("kemKey", q(toHex(alice.ek)))), "bad_frame"],
      ["pqSig before kemKey", s(good.moved("kemKey", "pqSig")), "non_canonical"],
      ["kemKey after instanceId", s(good.moved("kemKey", "instanceId")), "non_canonical"],
      ["identityKey after kemKey", s(good.moved("identityKey", "kemKey")), "non_canonical"],
      ["kemKey twice", s(good.doubled("kemKey")), "non_canonical"],
      ["pqSig twice", s(good.doubled("pqSig")), "non_canonical"],
      ["an extra ek field at the end", s(good.plus("ek", q(Buffer.from(alice.ekSha256).toString("base64url")))), "non_canonical"],
      ["an extra field after kemKey", s(good.plus("kemAlg", q("mlkem768"), "kemKey")), "non_canonical"],
      ["no kemKey", s(good.without("kemKey")), "non_canonical"],
      ["no pqSig", s(good.without("pqSig")), "non_canonical"],
      ["white space after a comma", frame(alice, good.render().replace(',"kemKey"', ', "kemKey"')), "non_canonical"],
      ["pqSig empty", s(good.with("pqSig", q(""))), "non_canonical"],
      ["pqSig of 201 characters", s(good.with("pqSig", q("x".repeat(201)))), "non_canonical"],
      ["pqSig as a number", s(good.with("pqSig", "0")), "non_canonical"],
    ];
    for (const [name, f, verdict] of cases) expect(atUnlock(f), name).toBe(verdict);
  });

  // ------------------------------------------------------------------ 5. a filled pqSig

  it("aFilledPqSigNeedsANewerAndvariAndIsNeverReadAsEmpty", () => {
    // Spec 01 §5.1, `pqsig`: any value other than "none" of 1 to 200 printable ASCII characters.
    const filled = ["ed25519", `mldsa65:${"ab".repeat(32)}`, "NONE", "none ", " none", "nonE", "0", "x".repeat(200), "none,"];
    for (const pqSig of filled) {
      expect(atUnlock(signedByAlice(aliceV3().with("pqSig", q(pqSig)))), `pqSig '${pqSig.slice(0, 40)}'`).toBe(NEEDS_NEWER);
    }
    // Decided with the parse: before the signer and the signature are looked at.
    expect(atUnlock(frame(bob, aliceV3().with("pqSig", q("ed25519")).render())), "the parse verdict comes before the signer").toBe(NEEDS_NEWER);
    expect(atUnlock(withBrokenSignature(signedByAlice(aliceV3().with("pqSig", q("ed25519"))))), "and before the signature").toBe(NEEDS_NEWER);
  });

  // ------------------------------------------------------------------ 6. signed by another key

  it("aGenesisSignedByAnotherKeyIsRefused", () => {
    expect(atUnlock(frame(bob, aliceV3().render())), "alice's statement signed by bob").toBe("signer_not_pinned_key");
    expect(atUnlock(frame(bob, Statement.v3(USER, bob.identityB64, bob.kemKey).render())), "bob's own genesis offered as alice's").toBe("signer_not_pinned_key");
    expect(atUnlock(withBrokenSignature(signedByAlice(aliceV3())))).toBe("bad_signature");
  });

  // ------------------------------------------------------------------ 7. kemKey at unlock

  it("atUnlockKemKeyMustBeTheSeedsEkHashCheckedWithTheIdentityKey", () => {
    expect(atUnlock(signedByAlice(aliceV3())), "the honest genesis").toBe("ok");
    const otherKem = signedByAlice(Statement.v3(USER, alice.identityB64, bob.kemKey));
    expect(atUnlock(otherKem), "kemKey is not the seed's ek hash (spec 01 §5.4)").toBe("identity_mismatch");
    expect(atUnlock(signedByAlice(Statement.v3(USER, alice.identityB64, "0".repeat(64)))), "a kemKey of zeros").toBe("identity_mismatch");
    // The hash the caller hands in is what kemKey is held to.
    expect(atUnlock(signedByAlice(aliceV3()), bob.ekSha256)).toBe("identity_mismatch");
    // Order: the signature before kemKey; kemKey with identityKey, before the user and the instance.
    expect(atUnlock(withBrokenSignature(otherKem))).toBe("bad_signature");
    expect(atUnlock(frame(bob, Statement.v3(USER, alice.identityB64, bob.kemKey).render()))).toBe("signer_not_pinned_key");
    expect(atUnlock(signedByAlice(Statement.v3(OTHER_USER, alice.identityB64, bob.kemKey)))).toBe("identity_mismatch");
    expect(atUnlock(signedByAlice(Statement.v3(USER, alice.identityB64, bob.kemKey).with("instanceId", q(OTHER_INSTANCE))))).toBe("identity_mismatch");
    // Control: the right kemKey and another user is the user's verdict.
    expect(atUnlock(signedByAlice(Statement.v3(OTHER_USER, alice.identityB64, alice.kemKey)))).toBe("user_mismatch");
  });
});
