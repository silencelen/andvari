import { beforeAll, describe, expect, it } from "vitest";
import type { AccountKeysV2 } from "../api/wire";
import * as Seam from "../crypto/accountf3seam.testkit";
import { INSTANCE, OTHER_INSTANCE, type RigAccount, Statement, USER, f3Accounts, honestGenesisB64, q, servedKeys } from "../crypto/accountf3rig.testkit";
import { NEEDS_NEWER, OpenRecorder, isAllZero, servedFrame, v3Of } from "../crypto/genesisv3rig.testkit";
import { Oracle, toHex } from "../crypto/pqrows.testkit";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { wipeOpened } from "./accountopen";

/**
 * The genesis check at every unlock of the web (spec 01 §5.4, §5.6), through the one open every unlock funnels into
 * (`openAccount`, seam A2), mirroring core's `GenesisV3UnlockTest`:
 *
 * 1. An honest version-3 genesis opens, and the account's verified genesis names the seed's `kemKey`: the ek the open
 *    derived from the opened seed.
 * 2. A stored version-2 genesis is the identity fault (`bad_statement`): the open RETURNS the fault (it does not throw),
 *    the UVK it was handed is zero, and every array a secret of the account passed through is zero afterwards, the
 *    ML-KEM seed and dk the open derived included.
 * 3. A version-3 genesis whose `kemKey` is not the SHA-256 of the ek the opened seed derives (another account's, or 64
 *    zeros) is the identity fault (`identity_mismatch`): the open derived the ML-KEM key from the seed before the check.
 * 4. A filled `pqSig` is the identity fault (`needs_newer_andvari`), never an account opened as if the place were empty;
 *    a malformed version-3 genesis is the identity fault with its parse verdict. Each leaves nothing un-wiped.
 * 5. The ek is the seed's, never anything served: ML-KEM keys served beside the account's keys change nothing.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

let alice: RigAccount;
let bob: RigAccount;

beforeAll(async () => {
  await initSodium();
  [alice, bob] = f3Accounts() as [RigAccount, RigAccount];
});

/** Opens [keys] (sealed under [uvk]) with a recorder, and checks the fault and that nothing is left. */
async function expectFault(uvk: Uint8Array, keys: AccountKeysV2, reason: string, what: string): Promise<void> {
  const { result, rec } = await OpenRecorder.around(() => Seam.openWith(USER, uvk, keys, INSTANCE));
  expect(result, `${what}: the identity fault, returned`).toEqual({ kind: "identity_fault", reason });
  expect(isAllZero(uvk), `${what}: the UVK the open was handed is wiped`).toBe(true);
  expect(rec.seen.some((s) => s.what === "opened envelope"), `${what}: the seed was opened (the check ran after it)`).toBe(true);
  expect(rec.kemKeygens.length, `${what}: the open derived the seed's ML-KEM key before the genesis check (spec 01 §5.6)`).toBeGreaterThan(0);
  expect(rec.notWiped(), `${what}: every array that held a secret of the account is zero`).toEqual([]);
}

/** [a]'s keys sealed under a fresh UVK, serving [genesisB64]; the UVK with them. */
function served(a: RigAccount, genesisB64: string): { uvk: Uint8Array; keys: AccountKeysV2 } {
  const uvk = randomBytes(32);
  return { uvk, keys: servedKeys(a, uvk, a.identityB64, genesisB64) };
}

async function fault(a: RigAccount, genesisB64: string, reason: string, what: string): Promise<void> {
  const s = served(a, genesisB64);
  await expectFault(s.uvk, s.keys, reason, what);
}

describe("GenesisV3UnlockTest", () => {
  it("anHonestVersion3GenesisOpensAndNamesTheSeedsKemKey", async () => {
    for (const a of [alice, bob]) {
      const s = served(a, honestGenesisB64(a, 3));
      const { result, rec } = await OpenRecorder.around(() => Seam.openWith(USER, s.uvk, s.keys, INSTANCE));
      expect(result.kind, `${a.name}: opens`).toBe("opened");
      if (result.kind !== "opened") continue;
      try {
        expect(Seam.kemKeyOfFields(result.account.genesis.fields), `${a.name}: f3.json's ek hash`).toBe(a.kemKey);
        expect(rec.kemKeygens.some((ek) => toHex(Oracle.sha256(ek)) === a.kemKey), `${a.name}: the ek the open derived is the one the genesis names`).toBe(true);
      } finally {
        wipeOpened(result.account);
      }
      // What the open derived from (the seeds, the ML-KEM seed and dk) and the private keys: zero once the account is wiped.
      expect(rec.notWiped(), `${a.name}: after the wipe`).toEqual([]);
    }
  });

  it("aStoredVersion2GenesisIsTheIdentityFaultAndLeavesNoKey", async () => {
    await fault(alice, honestGenesisB64(alice, 2), "bad_statement", "a version-2 genesis");
    await fault(bob, honestGenesisB64(bob, 2), "bad_statement", "bob's version-2 genesis");
    // A version-2 genesis of another instance: refused as version 2 first, before the instance check.
    await fault(alice, servedFrame(alice, Statement.v2(USER, alice.identityB64).with("instanceId", q(OTHER_INSTANCE))), "bad_statement",
      "a version-2 genesis of another instance");
  });

  it("aKemKeyThatIsNotTheSeedsIsTheIdentityFault", async () => {
    await fault(alice, servedFrame(alice, v3Of(alice, bob.kemKey)), "identity_mismatch", "another account's kemKey");
    await fault(alice, servedFrame(alice, v3Of(alice, "0".repeat(64))), "identity_mismatch", "a kemKey of zeros");
    // Control: the same open with alice's own kemKey passes, so the faults above are the kemKey's.
    const s = served(alice, servedFrame(alice, v3Of(alice)));
    const r = await Seam.openWith(USER, s.uvk, s.keys, INSTANCE);
    expect(r.kind).toBe("opened");
    if (r.kind === "opened") wipeOpened(r.account);
  });

  it("aFilledPqSigOrAMalformedVersion3IsTheIdentityFault", async () => {
    const good = v3Of(alice);
    await fault(alice, servedFrame(alice, good.with("pqSig", q("ed25519"))), NEEDS_NEWER, "a filled pqSig");
    await fault(alice, servedFrame(alice, good.with("pqSig", q("NONE"))), NEEDS_NEWER, "pqSig NONE");
    await fault(alice, servedFrame(bob, good.with("pqSig", q("ed25519"))), NEEDS_NEWER, "a filled pqSig signed by bob (the parse comes first)");
    await fault(alice, servedFrame(alice, good.moved("kemKey", "pqSig")), "non_canonical", "pqSig before kemKey");
    await fault(alice, servedFrame(alice, good.doubled("kemKey")), "non_canonical", "kemKey twice");
    await fault(alice, servedFrame(alice, good.without("pqSig")), "non_canonical", "no pqSig");
    await fault(alice, servedFrame(alice, good.without("kemKey")), "non_canonical", "no kemKey");
    await fault(alice, servedFrame(alice, good.with("kemKey", q(alice.kemKey.toUpperCase()))), "non_canonical", "kemKey in upper case");
    await fault(alice, servedFrame(bob, good), "signer_not_pinned_key", "signed by bob");
  });

  it("theOpenedSeedsEkIsWhatTheCheckComparesNotAnythingServed", async () => {
    // Bob's honest genesis served to alice: refused at its signer.
    await fault(alice, honestGenesisB64(bob, 3), "signer_not_pinned_key", "bob's genesis served to alice");
    // Bob's ML-KEM key served beside alice's keys, under every name a server might use, with a genesis naming bob's
    // kemKey: still the identity fault. The ek can only come from the seed.
    const withBobsKem = (k: AccountKeysV2): AccountKeysV2 =>
      ({ ...k, kemPub: Buffer.from(bob.ek).toString("base64url"), ek: Buffer.from(bob.ek).toString("base64url"), kemKey: bob.kemKey, ekSha256: bob.kemKey }) as AccountKeysV2;
    const s = served(alice, servedFrame(alice, v3Of(alice, bob.kemKey)));
    await expectFault(s.uvk, withBobsKem(s.keys), "identity_mismatch", "bob's ek served beside alice's keys");
    // And alice's honest genesis with bob's key served beside it opens as alice, naming her own kemKey.
    const h = served(alice, honestGenesisB64(alice, 3));
    const r = await Seam.openWith(USER, h.uvk, withBobsKem(h.keys), INSTANCE);
    expect(r.kind).toBe("opened");
    if (r.kind !== "opened") return;
    try {
      expect(toHex(r.account.identity.publicKey)).toBe(toHex(alice.identityPub));
      expect(Seam.kemKeyOfFields(r.account.genesis.fields)).toBe(alice.kemKey);
    } finally {
      wipeOpened(r.account);
    }
  });
});
