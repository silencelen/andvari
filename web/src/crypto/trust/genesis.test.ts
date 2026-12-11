import { beforeAll, describe, expect, it } from "vitest";
import { fromB64, toB64 } from "../bytes";
import { AccountKem } from "../identityf3";
import { boxKeypairFromSeed, ed25519PkToCurve25519, sha256Sync, signKeypairFromSeed } from "../provider";
import { initSodium } from "../sodium";
import { signatureValid, splitFrame } from "./frame";
import { kemKeyOf, personalWrapInForce, signGenesis, verifyGenesis } from "./genesis";
import { expectSections, gradeEvery, vector } from "./vectors";

/** The account's own ML-KEM-768 encapsulation key, derived from its identity seed. */
async function ekOf(seedB64: string): Promise<Uint8Array> {
  const pair = await AccountKem.fromIdentitySeed(fromB64(seedB64));
  pair.privateKey.fill(0);
  return pair.publicKey;
}

/**
 * The account genesis of design 2026-11-15 §5, graded off the SAME `accountgenesis.json` core's
 * `AccountGenesisVectorTest` consumes: one unlock of alice's account per row, one verdict per check in
 * §2.4's order (VR-13), and §5.3's personal wrap in force. Every client binds the signer to the
 * seed-derived Ed25519 key byte for byte (§2.4, row 0x05), so `expect.extensionVerdict` must equal
 * `expect.verdict` on every row, and this suite checks that it does.
 */
const v = vector("accountgenesis.json");

beforeAll(async () => {
  await initSodium();
});

describe("accountgenesis.json", () => {
  it("the file has the sections this suite grades, and no other", () => {
    expectSections(v, ["_about", "account", "instanceId", "personalVaultId", "personalVkB64", "rows"]);
  });

  it("the account's keys are the seed's", () => {
    const seed = fromB64(v.account.seedB64);
    expect(toB64(boxKeypairFromSeed(seed).publicKey)).toBe(v.account.identityPubB64);
    expect(toB64(signKeypairFromSeed(seed).publicKey)).toBe(v.account.signPubB64);
  });

  it("the account's kemKey is the hash of the seed's ML-KEM key", async () => {
    expect(kemKeyOf(await ekOf(v.account.seedB64))).toBe(v.account.kemKey);
  });

  it("every row gets its exact verdict, and ok rows their personal vault", async () => {
    const ekSha256 = sha256Sync(await ekOf(v.account.seedB64));
    const identityPub = boxKeypairFromSeed(fromB64(v.account.seedB64)).publicKey;
    const signPub = signKeypairFromSeed(fromB64(v.account.seedB64)).publicKey;
    const uvk = fromB64(v.account.uvkB64);
    gradeEvery("accountgenesis.rows", v.rows, (r: any) => {
      expect(r.expect.extensionVerdict, `${r.name}: every client binds the signer the same way`).toBe(r.expect.verdict);
      // The expectations this grader checks, and no other: a key the oracle adds later fails here.
      const graded = r.expect.verdict === "ok" ? ["extensionVerdict", "personalVaultInForce", "verdict"] : ["extensionVerdict", "verdict"];
      expect(Object.keys(r.expect).sort(), r.name).toEqual(graded);
      const wrap = r.personalWrap as { vaultId: string; wrappedVkB64: string } | null;
      const result = verifyGenesis(fromB64(r.genesisB64), {
        signPub, identityPub, userId: r.sessionUserId, instanceId: r.pinnedInstanceId, personalVaultId: wrap?.vaultId ?? null, ekSha256,
      });
      expect(result.ok ? "ok" : result.verdict, `${r.name}: ${r.why}`).toBe(r.expect.verdict);
      if (!result.ok) return;
      expect(result.value.fields.personalVaultId, r.name).toBe(v.personalVaultId);
      expect(result.value.fields.instanceId, r.name).toBe(v.instanceId);
      const vk = personalWrapInForce(result.value, uvk, wrap === null ? null : { vaultId: wrap.vaultId, wrappedVk: fromB64(wrap.wrappedVkB64) });
      expect(vk !== null, `${r.name}: personalVaultInForce`).toBe(r.expect.personalVaultInForce);
      if (vk !== null) expect(toB64(vk), r.name).toBe(v.personalVkB64);
    });
  });

  it("a genesis this client signs verifies, and only for the key it names", async () => {
    const seed = fromB64(v.account.seedB64);
    const identityPub = boxKeypairFromSeed(seed).publicKey;
    const ek = await ekOf(v.account.seedB64);
    const ekSha256 = sha256Sync(ek);
    const fields = {
      userId: v.account.userId, identityKey: v.account.identityPubB64, kemKey: kemKeyOf(ek), instanceId: v.instanceId, personalVaultId: v.personalVaultId,
      createdAt: 1_763_164_800_000,
    };
    const signer = signKeypairFromSeed(seed);
    const frame = signGenesis(signer, fields);
    const back = verifyGenesis(frame, { signPub: signer.publicKey, identityPub, userId: fields.userId, instanceId: fields.instanceId, personalVaultId: null, ekSha256 });
    expect(back.ok && back.value.fields).toEqual(fields);
    // A verified genesis cannot be changed after the fact: the value and its fields are frozen.
    if (back.ok) {
      expect(Object.isFrozen(back.value) && Object.isFrozen(back.value.fields)).toBe(true);
      expect(() => { (back.value.fields as { personalVaultId: string }).personalVaultId = "ffffffff-ffff-4fff-8fff-ffffffffffff"; }).toThrow(TypeError);
      expect(back.value.fields.personalVaultId).toBe(fields.personalVaultId);
    }
    const other = signKeypairFromSeed(new Uint8Array(32).fill(7));
    expect(() => signGenesis(other, fields)).toThrow();
    // The X25519 key in the Ed25519 key's place binds nothing.
    const swapped = verifyGenesis(frame, { signPub: identityPub, identityPub, userId: fields.userId, instanceId: fields.instanceId, personalVaultId: null, ekSha256 });
    expect(swapped.ok ? "ok" : swapped.verdict).toBe("signer_not_pinned_key");
  });

  it("a genesis validly signed under the negated key is refused (§2.4, Signer binding row 0x05)", async () => {
    // The `valid` row re-signed with the scalar L - s, built outside andvari; its signer maps to alice's X25519 key.
    const frame = fromB64(v.rows.find((r: { name: string }) => r.name === "genesis-signed-under-the-negated-key").genesisB64);
    const seed = fromB64(v.account.seedB64);
    const signPub = signKeypairFromSeed(seed).publicKey;
    const identityPub = boxKeypairFromSeed(seed).publicKey;
    const parts = splitFrame(frame);
    if (!parts.ok) throw new Error("the fixture splits");
    expect(toB64(parts.value.signerPub)).not.toBe(toB64(signPub));
    expect(toB64(ed25519PkToCurve25519(parts.value.signerPub))).toBe(toB64(identityPub));
    expect(signatureValid(parts.value)).toBe(true);
    const ekSha256 = sha256Sync(await ekOf(v.account.seedB64));
    const result = verifyGenesis(frame, { signPub, identityPub, userId: v.account.userId, instanceId: v.instanceId, personalVaultId: null, ekSha256 });
    expect(result.ok ? "ok" : result.verdict).toBe("signer_not_pinned_key");
  });
});
