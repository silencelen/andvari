// The vault-log chain verifier against entries built to cheat it: each test is one way a server or a member could try
// to change who may do what in a shared vault, and shows the verdict the web gives the same input. Where vaultlog.json
// has the case, the row is graded by name; the rest are signed here with the file's own cast.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import nacl from "tweetnacl";
import { b64Encode, b64Strict, frameHash, MAGIC, signedMessage } from "./statement.ts";
import { logSignerMapsTo, parseLogFrame } from "./vaultlogframe.ts";
import * as chain from "./vaultlogchain.ts";
import { compareCheckpoint, keyMatches, NONE_HELD, replayLog, type VaultState, verifyLogEntry, vkCommit } from "./vaultlogchain.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "vaultlog.json", "utf-8"));
const VAULT: string = v.vaultId;
const OTHER_VAULT: string = v.otherVaultId;

const bytes = (b64: string): Uint8Array => {
  const out = b64Strict(b64);
  assert.ok(out !== null);
  return out;
};
type Name = "alice" | "bob" | "carol" | "dave" | "eve";
const acct = (n: Name): { userId: string; seedB64: string; identityPubB64: string; signPubB64: string } => v.accounts[n];
const id = (n: Name) => acct(n).userId;
const logKey = (n: Name) => acct(n).identityPubB64;
function keyPair(n: Name) {
  const kp = nacl.sign.keyPair.fromSeed(bytes(acct(n).seedB64));
  assert.equal(b64Encode(kp.publicKey), acct(n).signPubB64, `${n}: the seed is the signing key's`);
  return kp;
}

type ChainEntry = { frameB64: string; hash: string; state: { head: { at: number } } };
const chains: Record<string, ChainEntry[]> = Object.fromEntries(v.chains.map((c: { name: string; entries: ChainEntry[] }) => [c.name, c.entries]));
const framesOf = (name: string, count: number) => chains[name]!.slice(0, count).map((e) => bytes(e.frameB64));
/** The verified state after the first `count` entries of a chain of the file. */
function stateAfter(name: string, count: number): VaultState {
  const r = replayLog(VAULT, framesOf(name, count), null, NONE_HELD);
  assert.equal(r.verdict, null);
  return r.state!;
}

/** A frame of `statement` signed by `by`'s key, as every client builds one. */
function signed(by: Name, statement: string): Uint8Array {
  const kp = keyPair(by);
  const st = new TextEncoder().encode(statement);
  const sig = nacl.sign.detached(signedMessage(0x03, kp.publicKey, st), kp.secretKey);
  const out = new Uint8Array(101 + st.length);
  out.set(MAGIC, 0);
  out[4] = 0x03;
  out.set(kp.publicKey, 5);
  out.set(sig, 37);
  out.set(st, 101);
  return out;
}

type Opts = { actor?: Name; seq?: number; prev?: string; at?: number; vaultId?: string };
/**
 * The entry after the first `after` entries of chain `name`, of `kind` with the fields `tail`, signed by `by`. Its
 * head is right (the next seq, the head's hash, a later `at`, `by` as actor) unless `opts` changes it.
 */
function next(name: string, after: number, by: Name, kind: string, tail: Record<string, string | number>, opts: Opts = {}): Uint8Array {
  const last = chains[name]![after - 1]!;
  const head = {
    v: 2, purpose: "vault-log", vaultId: opts.vaultId ?? VAULT, seq: opts.seq ?? after, prev: opts.prev ?? last.hash, kind,
    actor: id(opts.actor ?? by), at: opts.at ?? last.state.head.at + 60_000,
  };
  return signed(by, JSON.stringify({ ...head, ...tail }));
}

/** The verdict of `frame` placed after the first `after` entries of chain `name`, and that the state did not move. */
function verdictAfter(name: string, after: number, frame: Uint8Array, vault = VAULT): string {
  const prior = stateAfter(name, after);
  const one = verifyLogEntry(vault, prior, frame, NONE_HELD);
  const whole = replayLog(vault, [...framesOf(name, after), frame], null, NONE_HELD);
  assert.equal(whole.verdict, one.ok ? null : one.verdict, "the replay and the single step agree");
  if (!one.ok) {
    assert.equal(whole.accepted, after);
    assert.deepEqual(whole.state, prior);
  }
  return one.ok ? "ok" : one.verdict;
}
const row = (name: string) => {
  const r = v.reject.find((x: { name: string }) => x.name === name);
  assert.ok(r !== undefined, name);
  return r;
};
/** A reject row's verdict through this verifier, checked against the verdict the row names. */
function rowVerdict(name: string): string {
  const r = row(name);
  const got = verdictAfter(r.chain, r.after, bytes(r.frameB64), r.vaultId ?? VAULT);
  assert.equal(got, r.expect.verdict, `${name}: ${r.why}`);
  return got;
}
const DEL = b64Encode(new Uint8Array(16).fill(3));
const GRANT = b64Encode(new Uint8Array(16).fill(4));
const OFFER = b64Encode(new Uint8Array(16).fill(5));

// ---- the signer key and the signature are judged together --------------------------------------------------------

test("a frame under -A of the owner's key binds through the map yet is refused: the signature is always checked after it", () => {
  assert.equal(rowVerdict("signer-negated-point"), "bad_signature");
  // The same, built here: a good entry whose signer key is replaced by -A (the sign bit of the encoding flipped).
  for (const [name, after] of [["lifecycle", 3], ["lifecycle", 0]] as const) {
    const frame = after === 0 ? bytes(chains[name]![0]!.frameB64) : next(name, after, "alice", "role", { member: id("carol"), role: "reader" });
    frame[36] = frame[36]! ^ 0x80;
    const parsed = parseLogFrame(frame);
    assert.ok(parsed.ok && logSignerMapsTo(parsed.value, bytes(logKey("alice"))), "the map alone binds -A to the owner");
    const got = after === 0 ? replayLog(VAULT, [frame], null, NONE_HELD).verdict : verdictAfter(name, after, frame);
    assert.equal(got, "bad_signature", `${name} after ${after}`);
  }
});

test("a frame whose signer maps to the right key but whose signature is bad is refused, for a genesis and a later entry", () => {
  assert.equal(rowVerdict("signature-flipped"), "bad_signature");
  assert.equal(rowVerdict("genesis-signature-flipped"), "bad_signature");
  assert.equal(rowVerdict("statement-changed-after-signing"), "bad_signature");
  const frame = next("lifecycle", 3, "alice", "role", { member: id("carol"), role: "reader" });
  frame[40] = frame[40]! ^ 0x01;
  assert.equal(verdictAfter("lifecycle", 3, frame), "bad_signature");
});

test("the module offers no way to bind a signer without checking its signature", () => {
  // The stored form of a state (encodeVaultState / decodeVaultState) restores only what this browser verified and kept
  // in its trusted store; it binds no signer, and a frame is never read by it.
  assert.deepEqual(Object.keys(chain).sort(), [
    "MAX_OFFER_WINDOW_MS", "NONE_HELD", "compareCheckpoint", "decodeVaultState", "encodeVaultState", "keyMatches", "latestAddOf", "parseLogEntry", "replayLog", "verifyLogEntry", "vkCommit",
  ]);
});

test("a verifier given nothing for what it holds is refused before any frame is read", () => {
  const frames = framesOf("lifecycle", 1);
  assert.throws(() => verifyLogEntry(VAULT, null, frames[0]!, undefined as never));
  assert.throws(() => replayLog(VAULT, frames, null, undefined as never));
});

// ---- who may change membership -----------------------------------------------------------------------------------

test("a member added by someone with no right to add is refused (not_authorized)", () => {
  rowVerdict("add-by-member");
  rowVerdict("add-by-outsider");
  rowVerdict("add-owner-named-member-signed");
  const addDave = { member: id("dave"), memberKey: logKey("dave"), role: "writer", grantId: GRANT };
  // After entry 2 carol is a reader; after entry 3 a writer.
  assert.equal(verdictAfter("lifecycle", 4, next("lifecycle", 4, "carol", "add", addDave)), "not_authorized", "a writer adds");
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "carol", "add", addDave)), "not_authorized", "a reader adds");
  assert.equal(verdictAfter("lifecycle", 4, next("lifecycle", 4, "carol", "add", addDave, { actor: "alice" })), "not_authorized", "a writer names the owner");
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "eve", "add", addDave, { actor: "alice" })), "not_authorized", "an outsider names the owner");
});

test("a role raised by a writer is refused (not_authorized)", () => {
  rowVerdict("role-by-member");
  // After entry 2 carol is a reader and bob a writer.
  const raise = { member: id("carol"), role: "writer" };
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "bob", "role", raise)), "not_authorized");
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "bob", "role", raise, { actor: "alice" })), "not_authorized");
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "carol", "role", raise)), "not_authorized", "a reader raises itself");
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "alice", "role", raise)), "ok", "the owner may");
});

test("a removed member who signs after removal is refused", () => {
  // offer-paths: carol is removed at entry 8; entry 9 offers ownership to bob.
  assert.equal(verdictAfter("offer-paths", 10, next("offer-paths", 10, "carol", "leave", {})), "precondition", "no key in the state");
  assert.equal(verdictAfter("offer-paths", 10, next("offer-paths", 10, "carol", "accept", { offerId: "pMW5pnorQ8NOjZ3AX1xcQQ" })), "not_authorized");
  const addEve = { member: id("eve"), memberKey: logKey("eve"), role: "writer", grantId: GRANT };
  assert.equal(verdictAfter("offer-paths", 10, next("offer-paths", 10, "carol", "add", addEve)), "not_authorized");
  assert.equal(verdictAfter("offer-paths", 10, next("offer-paths", 10, "carol", "leave", {}, { actor: "bob" })), "not_authorized", "signs as a member");
  // lifecycle: carol is removed by the new owner at entry 8.
  assert.equal(verdictAfter("lifecycle", 9, next("lifecycle", 9, "carol", "leave", {})), "precondition");
  rowVerdict("leave-twice");
  rowVerdict("leave-by-non-member");
});

// ---- the chain's position ----------------------------------------------------------------------------------------

test("a seq gap or a repeated seq is refused (bad_seq)", () => {
  rowVerdict("seq-skips");
  rowVerdict("seq-repeats");
  const role = { member: id("carol"), role: "reader" };
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "alice", "role", role, { seq: 5 })), "bad_seq");
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "alice", "role", role, { seq: 2, prev: chains.lifecycle![1]!.hash })), "bad_seq");
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "alice", "role", role, { seq: 2 ** 53 - 1 })), "bad_seq");
});

test("a prev hash that names a different entry is refused (bad_prev)", () => {
  rowVerdict("prev-names-older-entry");
  rowVerdict("prev-zero");
  const role = { member: id("carol"), role: "reader" };
  assert.notEqual(chains["offer-paths"]![2]!.hash, chains.lifecycle![2]!.hash);
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "alice", "role", role, { prev: chains["offer-paths"]![2]!.hash })), "bad_prev");
  assert.equal(verdictAfter("lifecycle", 3, next("lifecycle", 3, "alice", "role", role, { prev: "f".repeat(64) })), "bad_prev");
});

test("two entries at one seq: the second replay is refused as a fork through what the first one left held", () => {
  const first = framesOf("lifecycle", 5);
  const one = replayLog(VAULT, first, null, NONE_HELD);
  assert.equal(one.verdict, null);
  const held = new Map(first.map((f, i) => [i, frameHash(f)]));
  // Another valid entry at seq 3: the same change, one millisecond later.
  const other = next("lifecycle", 3, "alice", "role", { member: id("carol"), role: "writer" }, { at: chains.lifecycle![3]!.state.head.at + 1 });
  assert.equal(verdictAfter("lifecycle", 3, other), "ok", "on its own it is a valid entry");
  const two = replayLog(VAULT, [...framesOf("lifecycle", 3), other], null, (seq) => held.get(seq));
  assert.equal(two.verdict, "fork");
  assert.equal(two.accepted, 3);
  assert.deepEqual(two.state, stateAfter("lifecycle", 3));
  // One by one, the same.
  const step = verifyLogEntry(VAULT, stateAfter("lifecycle", 3), other, (seq) => held.get(seq) ?? null);
  assert.ok(!step.ok && step.verdict === "fork");
  // The frames it saw before replay with no fork, and a held hash in another case is not the same hash.
  assert.equal(replayLog(VAULT, first, null, (seq) => held.get(seq)).verdict, null);
  assert.equal(replayLog(VAULT, first, null, (seq) => held.get(seq)?.toUpperCase()).verdict, "fork");
  rowVerdict("order-signature-before-precondition");
});

test("a delete followed by any entry but a leave or the matching restore is refused (precondition)", () => {
  // deleted: the vault is deleted at entry 4; alice owns it, bob writes, carol reads, no offer is pending.
  const after = 5;
  const refused: [Name, string, Record<string, string | number>][] = [
    ["alice", "add", { member: id("dave"), memberKey: logKey("dave"), role: "writer", grantId: GRANT }],
    ["alice", "role", { member: id("bob"), role: "reader" }],
    ["alice", "remove", { member: id("bob") }],
    ["alice", "offer", { to: id("bob"), toKey: logKey("bob"), offerId: OFFER, expiresAt: chains.deleted![4]!.state.head.at + 3_600_000 }],
    ["alice", "cancel", { offerId: "XVVEtizj4U3I6ehQTEpNAA" }],
    ["bob", "accept", { offerId: "XVVEtizj4U3I6ehQTEpNAA" }],
    ["alice", "delete", { deleteId: DEL }],
    ["alice", "restore", { deleteId: DEL }],
  ];
  for (const [by, kind, tail] of refused) assert.equal(verdictAfter("deleted", after, next("deleted", after, by, kind, tail)), "precondition", kind);
  for (const name of ["add-after-delete", "role-after-delete", "remove-after-delete", "offer-after-delete", "accept-after-delete", "delete-while-deleted"]) {
    rowVerdict(name);
  }
  assert.equal(verdictAfter("deleted", after, next("deleted", after, "bob", "leave", {})), "ok", "a member may still leave");
  assert.equal(verdictAfter("deleted", after, next("deleted", after, "alice", "restore", { deleteId: "7AXBCYQSL18L1tJVQsLCFw" })), "ok");
});

test("an entry of another vault, or a log judged as another vault, is refused (wrong_vault)", () => {
  rowVerdict("wrong-vault");
  rowVerdict("wrong-vault-genesis");
  rowVerdict("order-vault-before-seq");
  const role = { member: id("carol"), role: "reader" };
  const otherFrame = next("lifecycle", 3, "alice", "role", role, { vaultId: OTHER_VAULT });
  assert.equal(verdictAfter("lifecycle", 3, otherFrame), "wrong_vault");
  // A state of this vault handed in while another vault is verified, even with an entry that names the other vault.
  const step = verifyLogEntry(OTHER_VAULT, stateAfter("lifecycle", 3), otherFrame, NONE_HELD);
  assert.ok(!step.ok && step.verdict === "wrong_vault");
  assert.equal(replayLog(OTHER_VAULT, framesOf("lifecycle", 4), null, NONE_HELD).verdict, "wrong_vault");
  assert.equal(replayLog(VAULT.toUpperCase(), framesOf("lifecycle", 1), null, NONE_HELD).verdict, "wrong_vault");
});

test("a genesis anywhere but seq 0, and a first entry that is not a genesis, are refused", () => {
  assert.equal(rowVerdict("genesis-seq-not-zero"), "bad_statement");
  assert.equal(rowVerdict("genesis-with-a-later-seq"), "bad_statement");
  assert.equal(rowVerdict("genesis-placed-later"), "bad_seq");
  assert.equal(rowVerdict("another-genesis-placed-later"), "bad_seq");
  assert.equal(rowVerdict("first-entry-add-with-seq-1"), "bad_seq");
  // The genesis again, as the next entry of its own log.
  assert.equal(verdictAfter("lifecycle", 3, bytes(chains.lifecycle![0]!.frameB64)), "bad_seq");
  const r = replayLog(VAULT, framesOf("lifecycle", 3).slice(1), null, NONE_HELD);
  assert.equal(r.verdict, "bad_seq");
  assert.equal(r.state, null);
});

test("a checkpoint that disagrees with the replayed chain is a fork, and one beyond its end is withheld", () => {
  const served = framesOf("offer-paths", 4);
  assert.equal(replayLog(VAULT, served, null, NONE_HELD).verdict, null);
  const hashes = served.map(frameHash);
  const lifecycleAt2 = { seq: 2, hash: chains.lifecycle![2]!.hash };
  assert.equal(compareCheckpoint(lifecycleAt2, hashes), "fork");
  assert.equal(compareCheckpoint({ seq: 2, hash: hashes[2]! }, hashes), "ok");
  assert.equal(compareCheckpoint({ seq: 2, hash: hashes[2]!.toUpperCase() }, hashes), "fork");
  assert.equal(compareCheckpoint({ seq: 2, hash: hashes[2]!.slice(0, 63) }, hashes), "fork");
  assert.equal(compareCheckpoint({ seq: 4, hash: hashes[2]! }, hashes), "withheld");
  assert.equal(compareCheckpoint({ seq: 0, hash: hashes[0]! }, []), "withheld");
});

test("a key or vkCommit that would match only after truncation or a case change does not match", () => {
  const vk = bytes(v.vkB64);
  const commit: string = v.vkCommitHex;
  assert.equal(keyMatches(VAULT, commit, vk), true);
  assert.equal(keyMatches(VAULT, commit.toUpperCase(), vk), false, "upper-case commit");
  assert.equal(keyMatches(VAULT, commit.slice(0, 63), vk), false, "commit cut by one");
  assert.equal(keyMatches(VAULT, commit.slice(0, 32), vk), false, "commit cut by half");
  assert.equal(keyMatches(VAULT, commit + "0", vk), false, "commit lengthened");
  assert.equal(keyMatches(VAULT, ` ${commit}`, vk), false, "commit with a space");
  assert.equal(keyMatches(VAULT, "", vk), false, "empty commit");
  assert.equal(keyMatches(VAULT, commit, vk.slice(0, 31)), false, "key cut by one");
  const longer = new Uint8Array(33);
  longer.set(vk);
  assert.equal(keyMatches(VAULT, commit, longer), false, "key lengthened");
  assert.equal(keyMatches(VAULT.toUpperCase(), commit, vk), false, "vault id in upper case");
  assert.equal(keyMatches(VAULT, commit, new Uint8Array(32)), false, "a key of zeros");
  assert.throws(() => vkCommit(vk.slice(0, 31), VAULT));
  assert.throws(() => vkCommit(vk, VAULT.toUpperCase()));
  assert.throws(() => vkCommit(new Uint8Array(32), VAULT));
  assert.equal(vkCommit(vk, VAULT), commit);
});

test("a verified state cannot be changed at any level, so nothing can add an owner to it after the fact", () => {
  const s = stateAfter("lifecycle", 7) as unknown as Record<string, any>;
  assert.ok(Object.isFrozen(s) && Object.isFrozen(s.members) && Object.isFrozen(s.head) && Object.isFrozen(s.latestAdds));
  for (const m of Object.values(s.members)) assert.ok(Object.isFrozen(m));
  for (const a of Object.values(s.latestAdds)) assert.ok(Object.isFrozen(a));
  if (s.pending !== null) assert.ok(Object.isFrozen(s.pending));
  assert.throws(() => {
    s.members[id("eve")] = { key: logKey("eve"), role: "owner", addSeq: null };
  });
});
