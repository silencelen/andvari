// node --test. The one write gate for a shared vault (writegate.ts): a copy of the web's rule, read from what this
// browser holds of the vault's log, the key it took up and its read-only mark.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { type GateStanding, sharedWriteHead, stampLogHead, type WriteGateFacts } from "./writegate.ts";

const ME = "00000000-0000-4000-8000-0000000000a1";
const OWNER = "00000000-0000-4000-8000-0000000000b2";
const HEAD = { seq: 4, hash: "ab".repeat(32) };

function state(role: string, opts: { addSeq?: number | null; deleteId?: string | null; member?: boolean } = {}): NonNullable<GateStanding["state"]> {
  const members: Record<string, { key: string; role: string; addSeq: number | null }> = { [OWNER]: { key: "k0", role: "owner", addSeq: null } };
  if (opts.member !== false) members[ME] = { key: "k1", role, addSeq: opts.addSeq === undefined ? 1 : opts.addSeq };
  return { head: HEAD, members, deleteId: opts.deleteId ?? null } as unknown as NonNullable<GateStanding["state"]>;
}

function facts(over: Partial<WriteGateFacts> = {}): WriteGateFacts {
  return { me: ME, standing: { kind: "verified", state: state("writer") }, keyHeld: true, keyAdd: 1, readOnly: undefined, forkBlock: false, serverEnded: false, ...over };
}

test("a writer on a verified log may write, and the write carries the verified head", () => {
  assert.deepEqual(sharedWriteHead(facts()), HEAD);
});

test("the owner on a verified log may write (the creator, never added, holds its key under add 0)", () => {
  assert.deepEqual(sharedWriteHead(facts({ standing: { kind: "verified", state: state("owner", { addSeq: null }) }, keyAdd: 0 })), HEAD);
});

test("a reader is refused", () => {
  assert.equal(sharedWriteHead(facts({ standing: { kind: "verified", state: state("reader") } })), null);
});

test("a role the gate does not know is refused", () => {
  assert.equal(sharedWriteHead(facts({ standing: { kind: "verified", state: state("admin") } })), null);
});

test("an account the verified state does not name is refused", () => {
  assert.equal(sharedWriteHead(facts({ standing: { kind: "verified", state: state("writer", { member: false }) } })), null);
});

for (const kind of ["frozen", "withheld", "failed", "unknown", "removed", "purged", "unavailable", "unreadable", "too_long", "refused", "unreachable"]) {
  test(`a log that stands ${kind} is refused, though its last verified state names a writer`, () => {
    assert.equal(sharedWriteHead(facts({ standing: { kind, state: state("writer") } })), null);
  });
}

test("a log still short of a head the server named (part-read: held as withheld) is refused", () => {
  assert.equal(sharedWriteHead(facts({ standing: { kind: "withheld", state: state("writer") } })), null);
});

test("no standing held, or a verified standing with no state, is refused", () => {
  assert.equal(sharedWriteHead(facts({ standing: undefined })), null);
  assert.equal(sharedWriteHead(facts({ standing: { kind: "verified", state: null } })), null);
});

test("a deletion in force (deleteId set) is refused", () => {
  assert.equal(sharedWriteHead(facts({ standing: { kind: "verified", state: state("writer", { deleteId: "AAAAAAAAAAAAAAAAAAAAAA==" }) } })), null);
});

for (const mark of ["ahead", "fork"] as const) {
  test(`a key taken read-only (${mark}) is refused`, () => {
    assert.equal(sharedWriteHead(facts({ readOnly: mark })), null);
  });
}

test("a key not held, or held under another add than the log names now, is refused", () => {
  assert.equal(sharedWriteHead(facts({ keyHeld: false })), null);
  assert.equal(sharedWriteHead(facts({ keyAdd: undefined })), null);
  assert.equal(sharedWriteHead(facts({ keyAdd: 3 })), null);
});

test("a fork block, or a session the server ended, is refused", () => {
  assert.equal(sharedWriteHead(facts({ forkBlock: true })), null);
  assert.equal(sharedWriteHead(facts({ serverEnded: true })), null);
});

test("the head stamp: set, replaced, removed, every other field kept", () => {
  const doc = { type: "login", name: "a", login: { username: "u" }, extra: 7 };
  assert.deepEqual(stampLogHead(doc, HEAD), { ...doc, logHead: HEAD });
  const old = { ...doc, logHead: { seq: 1, hash: "cd".repeat(32) } };
  assert.deepEqual(stampLogHead(old, HEAD), { ...doc, logHead: HEAD });
  assert.deepEqual(stampLogHead(old, null), doc);
  assert.equal("logHead" in stampLogHead(old, null), false);
});
