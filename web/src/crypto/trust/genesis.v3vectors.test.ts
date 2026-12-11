import { beforeAll, describe, expect, it } from "vitest";
import type { AccountKeysV2 } from "../../api/wire";
import { wipeOpened } from "../../vault/accountopen";
import * as Seam from "../accountf3seam.testkit";
import { Statement, q } from "../accountf3rig.testkit";
import { adIdkey } from "../ad";
import { fromB64, toB64 } from "../bytes";
import { seal as sealEnvelope } from "../envelope";
import { NEEDS_NEWER, statementOf } from "../genesisv3rig.testkit";
import { Oracle, toHex } from "../pqrows.testkit";
import { accountKemFromIdentitySeed } from "../pqseam.testkit";
import { boxKeypairFromSeed, signKeypairFromSeed } from "../provider";
import { initSodium } from "../sodium";
import { verdictOf } from "./checked";
import { vector } from "./vectors";

/**
 * `spec/test-vectors/accountgenesis.json` after the version-3 genesis (spec 01 §5.4), graded with the web's unlock as it
 * is after the change, mirroring core's `GenesisV3VectorTest`:
 *
 * 1. Every row's `expect.verdict` is what the web's genesis check answers with the seed-derived ML-KEM key's hash handed
 *    in (seam G5), AND what the web's whole open (seam A2) answers: `ok` rows open (with the personal vault in force as
 *    the row says), every other row is the identity fault with that verdict as its reason.
 * 2. The file has version-3 rows that verify (`ok`), each naming the seed's `kemKey` and `pqSig` `"none"`; refusal rows
 *    for the account's honest version-2 genesis (`bad_statement`), a filled `pqSig` (`needs_newer_andvari`) and a
 *    `kemKey` that is not the seed's (`identity_mismatch`).
 * 3. Every row whose statement is version 2 is no `ok` row.
 *
 * The rows come from the independent oracle, not from this engine; the seed's `kemKey` is derived here with the web's
 * shared derivation (graded on f3.json by its own test), so a version-3 `ok` row is a cross-check of the two.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

interface Row {
  name: string;
  why?: string;
  genesisB64: string;
  sessionUserId: string;
  pinnedInstanceId: string;
  personalWrap: { vaultId: string; wrappedVkB64: string } | null;
  expect: { verdict: string; personalVaultInForce?: boolean };
}

const file = vector("accountgenesis.json");
const account = file.account as { userId: string; seedB64: string; identityPubB64: string; signPubB64: string; uvkB64: string; kemKey?: string };
const rows = file.rows as Row[];

let seed: Uint8Array;
let identityPub: Uint8Array;
let signPub: Uint8Array;
let ekSha256: Uint8Array;
let kemKey: string;

beforeAll(async () => {
  await initSodium();
  seed = fromB64(account.seedB64);
  identityPub = boxKeypairFromSeed(seed.slice()).publicKey;
  signPub = signKeypairFromSeed(seed.slice()).publicKey;
  const kem = await accountKemFromIdentitySeed(seed.slice());
  kem.dk.fill(0);
  ekSha256 = Oracle.sha256(kem.ek);
  kemKey = toHex(ekSha256);
});

const frameOf = (r: Row): Uint8Array => fromB64(r.genesisB64);
const atUnlock = (r: Row): string =>
  verdictOf(Seam.verifyAtUnlock(frameOf(r), signPub.slice(), identityPub.slice(), ekSha256.slice(), r.sessionUserId, r.pinnedInstanceId, r.personalWrap?.vaultId ?? null));
const kemKeyIn = (statement: string): string | null => /"kemKey":"([^"]*)"/.exec(statement)?.[1] ?? null;
const statement = (r: Row): string | null => {
  try {
    return statementOf(frameOf(r));
  } catch {
    return null;
  }
};

/** The account's keys as a server serves them with [r]'s genesis and wrap, the seed sealed under the file's UVK. */
function servedFor(r: Row): { uvk: Uint8Array; keys: AccountKeysV2 } {
  const uvk = fromB64(account.uvkB64);
  const keys: AccountKeysV2 = {
    kdfSalt: "AAAAAAAAAAAAAAAAAAAAAA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as AccountKeysV2["kdfParams"], wrappedUvk: "",
    encryptedIdentitySeed: toB64(sealEnvelope(uvk, seed.slice(), adIdkey(r.sessionUserId))),
    identityPub: account.identityPubB64,
    recoveryConfirmed: false,
    personalWrap: r.personalWrap ? { vaultId: r.personalWrap.vaultId, wrappedVk: r.personalWrap.wrappedVkB64 } : null,
    genesis: r.genesisB64,
  };
  return { uvk, keys };
}

describe("GenesisV3VectorTest", () => {
  it("theFilesAccountIsAnAccountOfThisEngine", () => {
    expect(toB64(identityPub)).toBe(account.identityPubB64);
    expect(toB64(signPub)).toBe(account.signPubB64);
    if (account.kemKey !== undefined) expect(account.kemKey, "the file's kemKey is the seed's").toBe(kemKey);
  });

  it("everyRowGetsItsVerdictFromTheWebsGenesisCheck", () => {
    for (const r of rows) expect(atUnlock(r), `${r.name}: ${r.why ?? ""}`).toBe(r.expect.verdict);
  });

  it("everyRowGetsItsVerdictFromTheWebsWholeOpen", async () => {
    for (const r of rows) {
      const s = servedFor(r);
      const got = await Seam.openWith(r.sessionUserId, s.uvk, s.keys, r.pinnedInstanceId);
      if (r.expect.verdict === "ok") {
        expect(got.kind, r.name).toBe("opened");
        if (got.kind !== "opened") continue;
        expect(got.account.personalVaultId !== null, `${r.name}: the personal vault in force`).toBe(r.expect.personalVaultInForce);
        expect(Seam.kemKeyOfFields(got.account.genesis.fields), r.name).toBe(kemKey);
        wipeOpened(got.account);
      } else {
        expect(got, r.name).toEqual({ kind: "identity_fault", reason: r.expect.verdict });
      }
    }
  }, 120_000);

  it("version3RowsVerifyAndTheFileHasARefusalRowForEachNewRule", () => {
    const ok = rows.filter((r) => r.expect.verdict === "ok");
    expect(ok.length, "the file has rows that verify").toBeGreaterThan(0);
    for (const r of ok) {
      const st = statement(r);
      expect(st?.startsWith('{"v":3,"purpose":"account-genesis",'), `${r.name}: an ok row is version 3: ${st}`).toBe(true);
      expect(kemKeyIn(st ?? ""), `${r.name}: names the seed's ML-KEM key (oracle and engine agree)`).toBe(kemKey);
      expect(st?.includes('"pqSig":"none",'), `${r.name}: the empty place`).toBe(true);
    }
    expect(rows.some((r) => r.expect.verdict === NEEDS_NEWER), "a row with a filled pqSig").toBe(true);
    expect(
      rows.some((r) => {
        const st = statement(r);
        if (st === null || !st.startsWith('{"v":3,"purpose":"account-genesis",')) return false;
        const k = kemKeyIn(st);
        return st.includes(`"identityKey":"${account.identityPubB64}"`) && k !== null && k !== kemKey && r.expect.verdict === "identity_mismatch";
      }),
      "a row whose kemKey is not the seed's (identity_mismatch)",
    ).toBe(true);
    // The account's honest version-2 genesis: right signer, right fields, refused as bad_statement.
    expect(
      rows.some((r) => {
        const st = statement(r);
        if (st === null) return false;
        const createdAt = /"createdAt":(\d+)\}$/.exec(st)?.[1] ?? "-1";
        const honest = Statement.v2(account.userId, account.identityPubB64)
          .with("instanceId", q(file.instanceId))
          .with("personalVaultId", q(file.personalVaultId))
          .with("createdAt", createdAt)
          .render();
        return st === honest && r.expect.verdict === "bad_statement";
      }),
      "a row with the account's honest version-2 genesis, bad_statement",
    ).toBe(true);
  });

  it("everyVersion2RowIsNoOkRow", () => {
    const v2 = rows.filter((r) => statement(r)?.startsWith('{"v":2,') === true);
    expect(v2.length, "the file keeps version-2 rows as refusal rows").toBeGreaterThan(0);
    for (const r of v2) {
      expect(r.expect.verdict, `${r.name}: a version-2 genesis is no ok row`).not.toBe("ok");
      expect(atUnlock(r), `${r.name}: the web's check refuses it`).not.toBe("ok");
    }
  });
});
