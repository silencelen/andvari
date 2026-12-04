// The vault-log frame layer (vaultlogframe.ts, x25519image.ts) graded off the SAME `vaultlog.json` core and the web
// grade: the frame split, the strict parse of all ten kinds with the template rules, the signer binding through the
// Ed25519-to-X25519 map, and the signature. The chain verdicts after the parse (wrong_vault, bad_seq, bad_prev, the
// signer rules of each kind, precondition, fork, the checkpoint comparison, vkCommit) belong to the chain verifier,
// which is not part of this layer: for those rows this file grades what the layer can say (the parse passes, the
// signature verifies or not, the signer maps to the account that signed) and names what it leaves.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { b64Strict, frameHash } from "./statement.ts";
import { logSignatureValid, logSignerMapsTo, parseLogFrame } from "./vaultlogframe.ts";
import { x25519Image } from "./x25519image.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "vaultlog.json", "utf-8"));

const bytes = (b64: string): Uint8Array => {
  const out = b64Strict(b64);
  assert.ok(out !== null, `not strict base64url: ${b64.slice(0, 20)}`);
  return out;
};
const same = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);
const PARSE_VERDICTS = ["bad_frame", "unknown_format", "non_canonical", "bad_statement"];

type Account = { userId: string; seedB64: string; identityPubB64: string; signPubB64: string };
const accounts: Record<string, Account> = v.accounts;
const names = Object.keys(accounts);
/** The X25519 key the log names for an account (a genesis's ownerKey, an add's memberKey). */
const logKey = (name: string) => bytes(accounts[name]!.identityPubB64);

/** The account whose seed signed a row: the first word of `signer`, when it is one of the cast. */
function signerAccount(signer: string | undefined): string | null {
  const first = signer?.split(/[,; ]/)[0];
  return first !== undefined && names.includes(first) ? first : null;
}
/** A row's frame carries a good signature unless its `signer` says the bytes were changed after signing. */
const signatureKept = (signer: string | undefined) => signer !== undefined && /^[a-z]+$/.test(signer);

test("vaultlog.json: the sections are the ones the web grades, and the counts are known", () => {
  assert.deepEqual(Object.keys(v), [
    "_about", "vaultId", "otherVaultId", "vkB64", "vkCommitHex", "offerMaxLifetimeMs", "maxMs", "accounts", "vkCommit", "chains", "reject", "forks",
    "checkpoints",
  ]);
  const entries = v.chains.reduce((n: number, c: { entries: unknown[] }) => n + c.entries.length, 0);
  assert.equal(entries, 47);
  assert.equal(v.reject.length, 89);
  assert.equal(v.reject.filter((r: any) => PARSE_VERDICTS.includes(r.expect.verdict)).length, 15);
  assert.equal(v.forks.length, 6);
  assert.equal(v.checkpoints.length, 9);
});

test("accounts: each account's X25519 log key is the image of its Ed25519 signing key", () => {
  for (const name of names) {
    const image = x25519Image(bytes(accounts[name]!.signPubB64));
    assert.ok(image !== null && same(image, logKey(name)), name);
  }
});

test("chains: every entry parses, is its statement, hashes to its hash, maps to its signer only, and verifies", () => {
  let graded = 0;
  for (const chain of v.chains) {
    chain.entries.forEach((e: any, i: number) => {
      const why = `${chain.name}[${i}] ${e.why}`;
      const frame = bytes(e.frameB64);
      const parsed = parseLogFrame(frame);
      assert.ok(parsed.ok, `${why}: ${parsed.ok ? "" : parsed.verdict}`);
      if (!parsed.ok) return;
      assert.equal(new TextDecoder().decode(parsed.value.statement), e.statementUtf8, why);
      assert.equal(frameHash(frame), e.hash, why);
      assert.equal(parsed.value.values.seq, i, why);
      assert.equal(parsed.value.values.vaultId, v.vaultId, why);
      for (const name of names) assert.equal(logSignerMapsTo(parsed.value, logKey(name)), name === e.signer, `${why}: maps to ${name}`);
      assert.equal(logSignatureValid(parsed.value), true, why);
      if (parsed.value.values.kind === "genesis") assert.equal(parsed.value.values.ownerKey, accounts[e.signer]!.identityPubB64, why);
      graded++;
    });
  }
  assert.equal(graded, 47);
});

test("reject: the 15 parse rows get their exact verdict", () => {
  const rows = v.reject.filter((r: any) => PARSE_VERDICTS.includes(r.expect.verdict));
  for (const r of rows) {
    const parsed = parseLogFrame(bytes(r.frameB64));
    assert.equal(parsed.ok ? "ok" : parsed.verdict, r.expect.verdict, `${r.name}: ${r.why}`);
  }
  assert.equal(rows.length, 15);
});

/**
 * The 74 rows whose verdict comes after the parse. Their verdict itself (wrong_vault, bad_seq, bad_prev,
 * not_authorized by a kind's signer rule, precondition) needs the chain state and is left to the chain verifier.
 * Graded here: the parse passes (it runs first), the statement is the row's, the signature verifies exactly
 * when the row's bytes were not changed after signing, and the signer maps to the account that signed.
 */
test("reject: the 74 chain rows pass the parse, and their signature and signer are what the row says", () => {
  const rows = v.reject.filter((r: any) => !PARSE_VERDICTS.includes(r.expect.verdict));
  const counts: Record<string, number> = {};
  for (const r of rows) {
    const why = `${r.name}: ${r.why}`;
    const parsed = parseLogFrame(bytes(r.frameB64));
    assert.ok(parsed.ok, `${why}: ${parsed.ok ? "" : parsed.verdict}`);
    if (!parsed.ok) continue;
    if (r.statementUtf8 !== undefined) assert.equal(new TextDecoder().decode(parsed.value.statement), r.statementUtf8, why);
    assert.equal(logSignatureValid(parsed.value), signatureKept(r.signer), `${why}: signature`);
    const account = signerAccount(r.signer);
    const replaced = /replaced by/.test(r.signer ?? "");
    if (account !== null && !replaced) assert.equal(logSignerMapsTo(parsed.value, logKey(account)), true, `${why}: maps to ${account}`);
    counts[r.expect.verdict] = (counts[r.expect.verdict] ?? 0) + 1;
  }
  assert.deepEqual(counts, { not_authorized: 20, precondition: 37, bad_seq: 6, bad_prev: 3, wrong_vault: 3, bad_signature: 5 });
});

test("reject: the three signer-key rows, by the map alone", () => {
  const row = (name: string) => {
    const r = v.reject.find((x: any) => x.name === name);
    const parsed = parseLogFrame(bytes(r.frameB64));
    assert.ok(parsed.ok, name);
    return parsed.value;
  };
  // -A has A's image: the map binds it to the owner, and only the signature refuses it (bad_signature, as the row says).
  const negated = row("signer-negated-point");
  assert.equal(logSignerMapsTo(negated, logKey("alice")), true);
  assert.equal(logSignatureValid(negated), false);
  // The identity point and the all-zero key have no image: they map to nobody (not_authorized, as the rows say).
  for (const name of ["signer-identity-point", "signer-all-zero"]) {
    const parts = row(name);
    assert.equal(x25519Image(parts.signerPub), null, name);
    for (const who of names) assert.equal(logSignerMapsTo(parts, logKey(who)), false, `${name} -> ${who}`);
  }
});

/**
 * Forks and checkpoints: every frame a replay accepts parses and verifies here; a fork row's failing frame gets
 * the parse verdict or the signature verdict its row names, and otherwise passes both (its verdict is the chain's).
 */
test("forks and checkpoints: the frames they serve parse and verify up to the row's failing frame", () => {
  let frames = 0;
  for (const r of [...v.forks, ...v.checkpoints]) {
    const failedAt: number = r.expect.verdict === "ok" || r.expect.failedAt === undefined ? r.frames.length : r.expect.failedAt;
    r.frames.forEach((b64: string, i: number) => {
      const parsed = parseLogFrame(bytes(b64));
      frames++;
      if (i < failedAt) return assert.ok(parsed.ok && logSignatureValid(parsed.value), `${r.name}[${i}]`);
      if (i > failedAt) return;
      if (PARSE_VERDICTS.includes(r.expect.verdict)) return assert.equal(parsed.ok ? "ok" : parsed.verdict, r.expect.verdict, r.name);
      assert.ok(parsed.ok, `${r.name}[${i}]`);
      if (parsed.ok && r.expect.verdict === "bad_signature") assert.equal(logSignatureValid(parsed.value), false, r.name);
    });
  }
  assert.ok(frames > 0);
});
