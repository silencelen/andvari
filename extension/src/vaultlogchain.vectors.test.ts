// The vault-log chain verifier (vaultlogchain.ts) graded off the SAME `vaultlog.json` core and the web grade, row for
// row as the web's own suite grades it: every chain entry with the state after it, every reject row's verdict with
// the state left as it was, the forks through what a client holds, the checkpoint comparison, and vkCommit.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { b64Strict, frameHash } from "./statement.ts";
import {
  compareCheckpoint, keyMatches, MAX_OFFER_WINDOW_MS, NONE_HELD, parseLogEntry, replayLog, type VaultState, verifyLogEntry, vkCommit,
} from "./vaultlogchain.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "vaultlog.json", "utf-8"));
const vaultId: string = v.vaultId;

const bytes = (b64: string): Uint8Array => {
  const out = b64Strict(b64);
  assert.ok(out !== null, `not strict base64url: ${b64.slice(0, 20)}`);
  return out;
};
type ChainEntry = { frameB64: string; hash: string; state: Record<string, unknown>; signer: string; why: string };
const chains: Record<string, ChainEntry[]> = Object.fromEntries(v.chains.map((c: { name: string; entries: ChainEntry[] }) => [c.name, c.entries]));
const framesOf = (chain: string, count: number): Uint8Array[] => chains[chain]!.slice(0, count).map((e) => bytes(e.frameB64));
const replayAll = (vault: string, frames: readonly Uint8Array[]) => replayLog(vault, frames, null, NONE_HELD);

/** The state as the vector writes it: S of §3.3, with `head.at` and null for "none". */
function vectorForm(s: VaultState) {
  return {
    vaultId: s.vaultId,
    head: { seq: s.head.seq, hash: s.head.hash, at: s.at },
    owner: s.owner,
    ownerKey: s.ownerKey,
    vkCommit: s.vkCommit,
    members: Object.fromEntries(Object.entries(s.members).map(([id, m]) => [id, { key: m.key, role: m.role }])),
    pending: s.pending === null ? null : { ...s.pending },
    deleted: s.deleteId === null ? null : { deleteId: s.deleteId },
  };
}

test("vaultlog.json: the sections and row counts this grader walks are the file's", () => {
  assert.deepEqual(Object.keys(v), [
    "_about", "vaultId", "otherVaultId", "vkB64", "vkCommitHex", "offerMaxLifetimeMs", "maxMs", "accounts", "vkCommit", "chains", "reject", "forks",
    "checkpoints",
  ]);
  assert.deepEqual(Object.keys(v.vkCommit), ["derive", "check"]);
  assert.equal(Object.values(chains).reduce((n, e) => n + e.length, 0), 47);
  assert.equal(v.reject.length, 89);
  assert.equal(v.forks.length, 6);
  assert.equal(v.checkpoints.length, 9);
  assert.equal(v.vkCommit.derive.length, 4);
  assert.equal(v.vkCommit.check.length, 3);
  assert.equal(MAX_OFFER_WINDOW_MS, v.offerMaxLifetimeMs);
});

test("chains: every entry verifies one by one and gives the row's state; a replay of the chain gives the same", () => {
  let graded = 0;
  for (const [name, entries] of Object.entries(chains)) {
    let state: VaultState | null = null;
    entries.forEach((e, i) => {
      const why = `${name}[${i}] ${e.why}`;
      const step = verifyLogEntry(vaultId, state, bytes(e.frameB64), NONE_HELD);
      assert.ok(step.ok, `${why}: ${step.ok ? "" : step.verdict}`);
      if (!step.ok) return;
      assert.equal(step.value.hash, e.hash, `${why}: H(frame)`);
      assert.equal(step.value.entry.seq, i, why);
      assert.deepEqual(vectorForm(step.value.state), e.state, why);
      assert.equal(step.value.state.genesisHash, entries[0]!.hash, why);
      assert.equal(step.value.state.creator, (entries[0]!.state as { owner: string }).owner, why);
      const parsed = parseLogEntry(bytes(e.frameB64));
      assert.ok(parsed.ok && parsed.value.hash === e.hash, why);
      if (parsed.ok) assert.deepEqual(parsed.value.entry, step.value.entry, why);
      state = step.value.state;
      graded++;
    });
    const replay = replayAll(vaultId, entries.map((e) => bytes(e.frameB64)));
    assert.equal(replay.verdict, null, name);
    assert.equal(replay.accepted, entries.length, name);
    assert.deepEqual(replay.state, state, name);
  }
  assert.equal(graded, 47);
});

test("reject: all 89 rows get their exact verdict at their frame, and the verified state stays the one before", () => {
  const counts: Record<string, number> = {};
  for (const r of v.reject) {
    const asVault: string = r.vaultId ?? vaultId;
    const before = replayAll(asVault, framesOf(r.chain, r.after));
    assert.equal(before.verdict, null, `${r.name}: the entries before the row verify`);
    const one = verifyLogEntry(asVault, before.state, bytes(r.frameB64), NONE_HELD);
    assert.equal(one.ok ? "ok" : one.verdict, r.expect.verdict, `${r.name}: ${r.why}`);
    const whole = replayAll(asVault, [...framesOf(r.chain, r.after), bytes(r.frameB64)]);
    assert.equal(whole.verdict, r.expect.verdict, r.name);
    assert.equal(whole.accepted, r.after, r.name);
    assert.deepEqual(whole.state, before.state, r.name);
    counts[r.expect.verdict] = (counts[r.expect.verdict] ?? 0) + 1;
  }
  assert.deepEqual(counts, {
    not_authorized: 20, precondition: 37, bad_seq: 6, bad_prev: 3, wrong_vault: 3, bad_signature: 5, bad_statement: 7, non_canonical: 5,
    bad_frame: 2, unknown_format: 1,
  });
});

test("forks: each of the 6 rows, replayed against the hashes the row says this client saw", () => {
  for (const r of v.forks) {
    const seen = new Map<number, string>(r.seen.map((s: { seq: number; hash: string }) => [s.seq, s.hash]));
    const replay = replayLog(vaultId, r.frames.map(bytes), null, (seq) => seen.get(seq));
    if (r.expect.verdict === "ok") {
      assert.equal(replay.verdict, null, r.name);
      assert.equal(replay.accepted, r.frames.length, r.name);
    } else {
      assert.equal(replay.verdict, r.expect.verdict, `${r.name}: ${r.why}`);
      assert.equal(replay.accepted, r.expect.failedAt, `${r.name}: failedAt`);
    }
  }
});

test("checkpoints: each of the 9 served chains verifies, and its hashes against the held head give the row's verdict", () => {
  for (const r of v.checkpoints) {
    const served: Uint8Array[] = r.frames.map(bytes);
    assert.equal(replayAll(vaultId, served).verdict, null, r.name);
    assert.equal(compareCheckpoint(r.held, served.map(frameHash)), r.expect.verdict, `${r.name}: ${r.why}`);
  }
});

test("vkCommit: the 4 derive rows and the 3 check rows, and the genesis commits to the file's key", () => {
  for (const r of v.vkCommit.derive) assert.equal(vkCommit(bytes(r.vkB64), r.vaultId), r.vkCommit, r.why);
  for (const r of v.vkCommit.check) assert.equal(keyMatches(r.vaultId, r.vkCommit, bytes(r.candidateVkB64)), r.matches, r.why);
  const state = replayAll(vaultId, framesOf("lifecycle", 1)).state!;
  assert.equal(state.vkCommit, v.vkCommitHex);
  assert.equal(keyMatches(state.vaultId, state.vkCommit, bytes(v.vkB64)), true);
  assert.equal(keyMatches(state.vaultId, state.vkCommit, new Uint8Array(32)), false);
  assert.equal(keyMatches(state.vaultId, state.vkCommit, new Uint8Array(31)), false);
});
