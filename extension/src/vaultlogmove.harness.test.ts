// node --test. A shared vault's held log names its server's key in its body. A followed server move carries the record
// to the new namespace and names the new key there, so the next wake reads it: a frozen vault stays frozen and a held
// place stays held. A record left by a move made before that, which still names the old key, is read under the key it
// names rather than staying closed for good.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { nsKey, originKeyFor } from "./serverurl.ts";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import type { KvArea } from "./trustedkv.ts";
import { decodeUnverifiedMark, encodeHeldLog, heldLogStanding, vaultLogRecordName } from "./vaultloghold.ts";

const json = (status: number, b: unknown) => new Response(JSON.stringify(b), { status, headers: { "content-type": "application/json" } });
const LOG = /^\/api\/v1\/vaults\/([0-9a-f-]{36})\/log$/;
const PLACE_HASH = "ab".repeat(32);

/** A trusted store over [m], cloning as IndexedDB does. */
function areaOver(m: Map<string, unknown>): KvArea {
  return {
    async get(keys) {
      const out: Record<string, unknown> = {};
      const list = keys === null ? [...m.keys()] : typeof keys === "string" ? [keys] : [...keys];
      for (const k of list) if (m.has(k)) out[k] = structuredClone(m.get(k));
      return out;
    },
    async set(items) {
      for (const [k, v] of Object.entries(items)) m.set(k, structuredClone(v));
    },
    async remove(keys) {
      for (const k of typeof keys === "string" ? [keys] : keys) m.delete(k);
    },
  };
}

/** A frozen mark at seq 3, nothing verified. */
const frozenMark = (originKey: string, userId: string, vaultId: string) =>
  encodeHeldLog({ originKey, userId, vaultId, state: null, genesisHash: null, hashes: [], flag: "frozen:3", places: [] });
/** A place held at seq 5, nothing verified. */
const placeMark = (originKey: string, userId: string, vaultId: string) =>
  encodeHeldLog({ originKey, userId, vaultId, state: null, genesisHash: null, hashes: [], flag: "", places: [{ seq: 5, hash: PLACE_HASH }] });

test("after a followed move the next wake reads each held log: a freeze stays frozen and a held place stays held", async () => {
  let shared: string[] = [];
  const { world, chain, server, acct, w } = await signedInWorld({
    setup: ({ server, acct }: { server: { override: unknown }; acct: { addSharedVault(): string } }) => {
      shared = [acct.addSharedVault(), acct.addSharedVault()];
      server.override = (_m: string, path: string) => (LOG.test(path.split("?")[0]!) ? json(404, { error: "not_found", message: "not_found" }) : null);
    },
  });
  await settle();
  const [frozenV, placeV] = [...shared].sort() as [string, string];
  const A = originKeyFor(server.origin);
  world.trusted().set(vaultLogRecordName(A, acct.userId, frozenV), frozenMark(A, acct.userId, frozenV));
  world.trusted().set(vaultLogRecordName(A, acct.userId, placeV), placeMark(A, acct.userId, placeV));
  const B = "https://moved.smith.example";
  world.servers.set(B, server);
  chain.add({ origin: B });
  await w.alarm("resync");
  assert.deepEqual(await w.popup({ type: "followServerChange", hash: chain.newest.hash }), { ok: true, url: B });
  await settle();
  const to = originKeyFor(B);
  const area = areaOver(world.trusted());
  for (const v of shared) assert.equal(world.trusted().has(vaultLogRecordName(to, acct.userId, v)), true, "the record moved");
  const before = world.dialed().length;
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true);
  await settle();
  await w.alarm("resync");
  await settle();
  const frozen = await heldLogStanding(area, { originKey: to, userId: acct.userId, vaultId: frozenV }, null);
  assert.equal(frozen.kind, "frozen", "a held freeze is still frozen");
  assert.equal((frozen as { atSeq: number }).atSeq, 3);
  const placed = await heldLogStanding(area, { originKey: to, userId: acct.userId, vaultId: placeV }, null);
  assert.equal(placed.kind, "withheld", "not unreadable");
  const mark = decodeUnverifiedMark(world.trusted().get(vaultLogRecordName(to, acct.userId, placeV)), { originKey: to, userId: acct.userId, vaultId: placeV });
  assert.ok(mark !== null, "the record names the new key");
  assert.ok(
    mark.places.some((p) => p.seq === 5 && p.hash === PLACE_HASH),
    "a held place is still held",
  );
  const asked = world.dialed().slice(before).map((l) => LOG.exec(l.split(" ")[1]!.split("?")[0]!)?.[1]);
  assert.ok(asked.includes(placeV), "the next wake reads the vault's log again");
  assert.ok(!asked.includes(frozenV), "a frozen vault's log is not read again");
  assert.deepEqual([...world.trusted().keys()].filter((k) => k.startsWith(nsKey(A, ""))), [], "the old namespace is gone");
});

test("a record a move before this left naming the old key is read under the key it names, not closed for good", async () => {
  const OLD = "0123456789abcdef";
  const NEW = "fedcba9876543210";
  const U = "b0b0b0b0-0000-4000-8000-00000000000b";
  const V1 = "a0a0a0a0-0000-4000-8000-00000000000a";
  const V2 = "a0a0a0a0-0000-4000-8000-00000000000c";
  const m = new Map<string, unknown>();
  m.set(vaultLogRecordName(NEW, U, V1), frozenMark(OLD, U, V1));
  m.set(vaultLogRecordName(NEW, U, V2), placeMark(OLD, U, V2));
  const area = areaOver(m);
  const frozen = await heldLogStanding(area, { originKey: NEW, userId: U, vaultId: V1 }, null);
  assert.equal(frozen.kind, "frozen", "the freeze holds");
  const placed = await heldLogStanding(area, { originKey: NEW, userId: U, vaultId: V2 }, null);
  assert.equal(placed.kind, "withheld", "the place holds");
  // Only the server's key may differ: another account's or vault's record, or a key out of form, stays closed.
  const other = "c0c0c0c0-0000-4000-8000-00000000000c";
  m.set(vaultLogRecordName(NEW, U, V1), frozenMark(OLD, other, V1));
  assert.equal((await heldLogStanding(area, { originKey: NEW, userId: U, vaultId: V1 }, null)).kind, "unreadable");
  m.set(vaultLogRecordName(NEW, U, V1), frozenMark(OLD, U, V2));
  assert.equal((await heldLogStanding(area, { originKey: NEW, userId: U, vaultId: V1 }, null)).kind, "unreadable");
  m.set(vaultLogRecordName(NEW, U, V1), { ...frozenMark(OLD, U, V1), originKey: "not-a-key" });
  assert.equal((await heldLogStanding(area, { originKey: NEW, userId: U, vaultId: V1 }, null)).kind, "unreadable");
});
