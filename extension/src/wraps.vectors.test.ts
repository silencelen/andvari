// Vault keys from UVK wraps (wraps.ts) and the account state the extension reads (accountstate.ts), graded
// by the shared vectors (design 2026-11-15-onboarding-trust §12.2 rule 1, §5.4, §17):
//  - wrapad.json: the shared and personal AD strings (`ad`), which envelopes open (`open`), and EVERY `adopt`
//    row by the full client's answer (adoption.ts checkWrap on the replayed log);
//  - next/accountstate.json: the blob's AD and envelope, the merge rows whose `records` is ["vaults"], and
//    the acceptance rows' `answer`.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { adVkPersonal, fromB64, open, toB64 } from "./crypto.ts";
import { adAccountState, applyServedState, isRollback, mergeVaults, openAccountState, type VaultRecord } from "./accountstate.ts";
import { acceptAnswers, checkWrap } from "./adoption.ts";
import { frameHash } from "./statement.ts";
import { NONE_HELD, replayLog } from "./vaultlogchain.ts";
import { adVkShared } from "./wraps.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const load = (name: string) => JSON.parse(readFileSync(vectorsDir + name, "utf-8"));
const wa = load("wrapad.json");
const as = load("next/accountstate.json");
const utf8 = (s: string) => new TextEncoder().encode(s);
const text = (u: Uint8Array) => new TextDecoder().decode(u);

test("wrapad.json ad: the genesis-bound shared AD and the unchanged personal AD", () => {
  assert.equal(wa.ad.length, 4);
  for (const r of wa.ad) {
    const got = r.kind === "shared" ? adVkShared(r.vaultId, r.userId, r.genesisHash) : adVkPersonal(r.vaultId, r.userId);
    assert.equal(text(got), r.adUtf8, r.why);
  }
});

test("wrapad.json open: which envelopes open under which AD", () => {
  assert.ok(wa.open.length >= 10);
  for (const r of wa.open) {
    let vk: Uint8Array | null = null;
    try {
      vk = open(fromB64(r.uvkB64), fromB64(r.wrappedVkB64), utf8(r.adUtf8));
    } catch {
      vk = null;
    }
    assert.equal(vk !== null, r.expect.opens, `${r.name}: ${r.why}`);
    if (vk !== null) assert.equal(toB64(vk), r.expect.vkB64, r.name);
  }
});

test("wrapad.json adopt: every row's expect.adopt, expect.failed and expect.vkB64, by the web's adoption check on the verified log", () => {
  assert.ok(wa.adopt.length >= 25, `adopt rows: ${wa.adopt.length}`);
  let differ = 0;
  for (const r of wa.adopt) {
    const me = wa.accounts[r.me];
    assert.ok(me, `${r.name}: account ${r.me}`);
    const frames = (r.frames ?? wa.logs[r.log].frames).map((f: string) => fromB64(f));
    const replay = replayLog(wa.vaultId, frames, null, NONE_HELD);
    const state = replay.verdict === null ? replay.state : null;
    const hashes = frames.map((f: Uint8Array) => frameHash(f));
    const record = r.accountState.vaults[wa.vaultId] ?? null;
    const accepted = r.accountState.accepted[wa.vaultId] ?? null;
    const got = checkWrap(me.userId, fromB64(r.uvkB64), state, hashes, r.wrappedVkB64, record, accepted);
    assert.equal(got.adopt, r.expect.adopt, `${r.name}: ${r.why}`);
    if (got.adopt) {
      assert.equal(toB64(got.vk), r.expect.vkB64, r.name);
      // A row that states a read-only outcome is graded on it; the others take the key for writing too.
      assert.equal(got.readOnly, r.expect.readOnly ?? null, `${r.name}: read-only`);
    } else assert.deepEqual(got.failed, r.expect.failed, `${r.name}: failed`);
    if (r.expect.adopt !== r.expect.extensionOpens) differ++;
  }
  assert.equal(differ, 14, "the rows where the full client's answer and the old extension rule differ");
});

test("next/accountstate.json: the blob's AD, and the sample envelope opens to the sample document", () => {
  assert.equal(text(adAccountState(as.userId)), as.adUtf8);
  const got = openAccountState(fromB64(as.sampleBlobB64), fromB64(as.uvkB64), as.userId);
  assert.ok(got.ok);
  assert.equal(got.state.seq, as.sample.seq);
  assert.deepEqual(got.state.vaults, as.sample.vaults);
  assert.deepEqual(got.state.accepted, as.sample.accepted);
  assert.equal(as.rejectOpen.length, 2);
  for (const r of as.rejectOpen) {
    // Each row names the slot it is opened in by its AD; this account's own slot is `as.userId`'s.
    const slot = /^andvari\/v1\|account-state\|(.+)$/.exec(r.adUtf8)?.[1];
    assert.ok(slot, `${r.name}: an account-state AD`);
    const refused = openAccountState(fromB64(r.blobB64), fromB64(r.uvkB64), slot);
    assert.equal(refused.ok, false, `${r.name}: ${r.why}`);
  }
  assert.match(as._about.join(" "), /by the extension for the rows whose `records` is \["vaults"\]/);
});

test("next/accountstate.json merge: every row whose records is [\"vaults\"]", () => {
  const rows = as.merge.filter((r: { records: string[] }) => r.records.length === 1 && r.records[0] === "vaults");
  assert.ok(rows.length >= 6, `vaults rows: ${rows.length}`);
  for (const r of rows) {
    const local: Record<string, VaultRecord> = r.local?.vaults ?? {};
    const served: Record<string, VaultRecord> = r.served?.vaults ?? {};
    const merged = mergeVaults(local, served);
    assert.deepEqual(merged.vaults, r.expect.doc.vaults, `${r.name}: ${r.why}`);
    assert.deepEqual(merged.genesisAnomalies, r.expect.genesisAnomalies, `${r.name}: anomalies`);
    assert.deepEqual(merged.forks, r.expect.forks, `${r.name}: forks`);
    assert.equal(isRollback(r.served?.seq ?? null, r.highWater), r.expect.rollback, `${r.name}: rollback`);
    assert.equal(Math.max(r.local?.seq ?? 0, r.served?.seq ?? 0), r.expect.doc.seq, `${r.name}: seq`);
    // The extension's memory after this read: the mark rises to the larger seq, the records as merged.
    const after = applyServedState({ highWater: r.highWater, vaults: local }, r.served ? { seq: r.served.seq, vaults: served, accepted: {}, dropped: 0 } : null);
    assert.deepEqual(after.memory?.vaults, r.expect.doc.vaults, `${r.name}: memory`);
  }
});

test("next/accountstate.json acceptance: the record answers the latest add with accept only where expect.answer is accept", () => {
  assert.equal(as.acceptance.length, 8);
  for (const r of as.acceptance) {
    // (d)'s second half for a member: the record must answer the verified log's latest add (never the genesis owner here).
    const answers = acceptAnswers(r.latestAddSeq ?? null, false, r.record ?? null);
    assert.equal(answers, r.expect.answer === "accept", `${r.name}: ${r.why}`);
  }
});
