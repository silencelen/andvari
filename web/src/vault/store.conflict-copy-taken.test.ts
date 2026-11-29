import "fake-indexeddb/auto";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { AccountKeys, ItemDoc, Mutation, PushResponse, SyncResponse, WireGrant, WireItem, WireVault } from "../api/types";
import { adVaultMeta } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { fingerprint } from "../crypto/escrow";
import type { KdfParams } from "../crypto/keys";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { type FakeRole, FakeSharedLogs } from "./fakesharedlogs.testkit";
import { IdbVaultCache, openVaultCache, type VaultCache } from "./idbcache";
import { conflictCopyId, type ItemWire, VaultStore } from "./store";

// A conflict copy waits in the kept queue while another device's pull, which found the item marked and no copy there,
// makes its own copy of the live value under the same derived id. When the waiting copy is sent, its put is answered
// "conflict" in its turn. What that displaced is decides what is kept; no name ever carries the conflict mark twice.

const g = globalThis as { indexedDB?: IDBFactory };
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const DOC: ItemDoc = { type: "login", name: "Shared login", login: { username: "fam", password: "hunter2" } };

class Server {
  queue: SyncResponse[] = [];
  rev = 1;
  offline = false;
  journaled = new Map<string, PushResponse["results"][number]>();
  rows = new Map<string, WireItem>();
  vaultRows = new Map<string, WireVault>();
  grantRows = new Map<string, WireGrant>();
  private static newest<T extends { rev: number }>(map: Map<string, T>, key: string, row: T): void {
    const cur = map.get(key);
    if (!cur || row.rev >= cur.rev) map.set(key, row);
  }
  seed(row: WireItem): void {
    this.rows.set(row.itemId, row);
    this.rev = Math.max(this.rev, row.rev);
  }
  async sync(since: number): Promise<SyncResponse> {
    if (this.offline) throw new TypeError("offline");
    const canned = this.queue.shift();
    if (canned) {
      this.rev = Math.max(this.rev, canned.rev);
      for (const v of canned.vaults) Server.newest(this.vaultRows, v.vaultId, v);
      for (const gr of canned.grants) Server.newest(this.grantRows, gr.vaultId, gr);
      for (const i of canned.items) Server.newest(this.rows, i.itemId, i);
      return canned;
    }
    return {
      rev: this.rev,
      full: since === 0,
      vaults: [...this.vaultRows.values()].filter((v) => v.rev > since),
      grants: [...this.grantRows.values()].filter((gr) => gr.rev > since),
      items: [...this.rows.values()].filter((i) => i.rev > since),
      removedGrants: [],
    };
  }
  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    if (this.offline) throw new TypeError("offline");
    return {
      rev: ++this.rev,
      results: mutations.map((m) => {
        const seen = this.journaled.get(m.mutationId);
        if (seen) return seen;
        const r = this.apply(m);
        this.journaled.set(m.mutationId, r);
        return r;
      }),
    };
  }
  private apply(m: Mutation): PushResponse["results"][number] {
    const existing = this.rows.get(m.itemId);
    const newRev = ++this.rev;
    if (m.op === "delete") {
      if (!existing || existing.deleted) return { mutationId: m.mutationId, status: "applied" as const };
      if (m.baseItemRev < existing.rev) return { mutationId: m.mutationId, status: "conflict" as const, newItemRev: existing.rev, serverItem: existing };
      this.rows.set(m.itemId, { ...existing, rev: newRev, deleted: true, blob: null, attachmentIds: [] });
      return { mutationId: m.mutationId, status: "applied" as const, newItemRev: newRev };
    }
    const up = m.item!;
    const conflict = !!existing && (m.baseItemRev < existing.rev || existing.deleted);
    this.rows.set(m.itemId, {
      itemId: m.itemId, vaultId: m.vaultId, rev: newRev, createdAt: existing?.createdAt ?? 0, updatedAt: newRev,
      deleted: false, conflict, formatVersion: up.formatVersion, attachmentIds: up.attachmentIds, blob: up.blob,
    });
    return conflict
      ? { mutationId: m.mutationId, status: "conflict" as const, newItemRev: newRev, serverItem: existing }
      : { mutationId: m.mutationId, status: "applied" as const, newItemRev: newRev };
  }
  async uploadAttachment(): Promise<void> {}
  asClient(): ApiClient {
    return this as unknown as ApiClient;
  }
}

interface Enrolled { account: Account; password: string; keys: AccountKeys; personalVault: WireVault; personalGrant: WireGrant }
async function enroll(email: string): Promise<Enrolled> {
  const recovery = boxKeypairFromSeed(randomBytes(32));
  const password = `pw ${email}`;
  const { request, account } = await Account.enroll({
    inviteToken: "test-invite", email, displayName: email, password, kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey, recoveryFingerprint: await fingerprint(recovery.publicKey),
  });
  return {
    account, password,
    keys: {
      kdfSalt: request.kdfSalt, kdfParams: request.kdfParams, wrappedUvk: request.wrappedUvk,
      encryptedIdentitySeed: request.encryptedIdentitySeed, identityPub: request.identityPub,
      escrowFingerprint: request.escrow!.fingerprint, personalWrap: request.personalWrap,
    },
    personalVault: { vaultId: request.personalVault.vaultId, type: "personal", rev: 1, metaBlob: request.personalVault.metaBlob, createdAt: 0 },
    personalGrant: { vaultId: request.personalVault.vaultId, userId: request.userId, role: "owner", wrappedVk: request.personalVault.wrappedVk, rev: 1 },
  };
}

interface Sc { owner: Enrolled; member: Enrolled; vaultId: string; vk: Uint8Array; role: FakeRole; vault: WireVault; grant: WireGrant; itemId: string; item: WireItem }
async function scenario(role: FakeRole = "writer"): Promise<Sc> {
  const owner = await enroll("owner@example.com");
  const member = await enroll("member@example.com");
  const vaultId = owner.account.newItemId();
  const vk = randomBytes(32);
  owner.account.logKeyRing().set(vaultId, vk.slice());
  owner.account.attachLogRoles(() => "owner", () => true);
  const itemId = owner.account.newItemId();
  return {
    owner, member, vaultId, vk, role,
    vault: { vaultId, type: "shared", rev: 2, metaBlob: toB64(seal(vk, utf8(JSON.stringify({ name: "Family" })), adVaultMeta(vaultId))), createdAt: 0 },
    grant: { vaultId, userId: member.account.userId, role, wrappedVk: "", rev: 3 },
    itemId,
    item: { itemId, vaultId, rev: 4, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: 1, attachmentIds: [], blob: owner.account.encryptItem(vaultId, itemId, DOC).blob },
  };
}
function storeFor(s: Sc, api: Server, account: Account, cache?: VaultCache): VaultStore {
  const store = new VaultStore(api.asClient(), account, cache, undefined, api as unknown as ItemWire);
  new FakeSharedLogs(account).attachTo(store).share(s.vaultId, s.vk, s.role);
  return store;
}
async function onePerPart<T>(run: () => Promise<T>): Promise<T> {
  const holder = VaultStore as unknown as { SERVER_BATCH_MAX: number };
  const was = holder.SERVER_BATCH_MAX;
  holder.SERVER_BATCH_MAX = 1;
  try {
    return await run();
  } finally {
    holder.SERVER_BATCH_MAX = was;
  }
}
const quiet = async <T>(run: () => Promise<T>): Promise<T> => {
  const w = vi.spyOn(console, "warn").mockImplementation(() => {});
  try {
    return await run();
  } finally {
    w.mockRestore();
  }
};
const result = (p: Promise<unknown>): Promise<unknown> => p.then(() => "ok", (e: unknown) => e);

/** Every live item of the vault on the server that opens, opened. */
function docs(s: Sc, api: Server): ItemDoc[] {
  const out: ItemDoc[] = [];
  for (const r of api.rows.values()) {
    if (r.vaultId !== s.vaultId || r.deleted || r.blob === null) continue;
    try {
      out.push(s.owner.account.decryptItem(r));
    } catch {
      /* a row this client cannot open */
    }
  }
  return out;
}
const names = (s: Sc, api: Server): string[] => docs(s, api).map((d) => d.name).sort();
const doubles = (s: Sc, api: Server): string[] => names(s, api).filter((n) => n.split("(conflict").length > 2);
const PEER_COPY = "peer value (conflict 1970-01-01)";

/** Item edited here offline ("mine") and a new item queued after it; another device saved "peer value" over the item. */
async function setup() {
  const s = await scenario();
  const cache = (await openVaultCache(s.member.account.userId)) as IdbVaultCache;
  const api = new Server();
  const store = storeFor(s, api, s.member.account, cache);
  api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [s.item], removedGrants: [] });
  await store.sync();
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
  api.offline = true;
  await store.save(s.itemId, { ...DOC, name: "mine" }, [], undefined, s.vaultId);
  await store.save(null, { ...DOC, name: "new item" }, [], undefined, s.vaultId);
  const [, newRow] = await cache.pending();
  const row = api.rows.get(s.itemId)!;
  const rev = api.rev + 10;
  api.seed({ ...row, rev, updatedAt: rev, blob: s.owner.account.encryptItem(s.vaultId, s.itemId, { ...DOC, name: "peer value" }).blob });
  api.offline = false;
  const isCopy = (m: Mutation): boolean => m.itemId !== s.itemId && m.itemId !== newRow!.itemId;
  return { s, api, cache, store, isCopy };
}
type Setup = Awaited<ReturnType<typeof setup>>;

/** The part with the item is answered (conflict), then the connection is gone: the copy waits in the queue. */
async function conflictThenOutage(c: Setup): Promise<void> {
  const push = c.api.pushMutations.bind(c.api);
  let n = 0;
  vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
    if (++n > 1) throw new TypeError("offline");
    return push(ms);
  });
  expect(await quiet(() => onePerPart(() => result(c.store.sync())))).toBeInstanceOf(Error);
  expect((await c.cache.pending()).filter(c.isCopy)).toHaveLength(1);
  vi.restoreAllMocks();
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
}

/**
 * The other device pulls the marked item, finds no copy there and copies the marked value (this browser's "mine") under
 * the derived id, named [name], then clears the mark. [edit], when given, is a later save of that copy by the person.
 */
async function otherDeviceFallback(c: Setup, name: string, opts: { edit?: ItemDoc; formatVersion?: number } = {}): Promise<{ copyId: string; blob: string }> {
  const flagged = c.api.rows.get(c.s.itemId)!;
  expect(flagged.conflict).toBe(true);
  const copyId = await conflictCopyId(c.s.itemId, flagged.rev);
  const flaggedDoc = c.s.owner.account.decryptItem(flagged);
  const r1 = c.api.rev + 1;
  const blob = c.s.owner.account.encryptItem(c.s.vaultId, copyId, { ...flaggedDoc, name }).blob;
  c.api.seed({ ...flagged, itemId: copyId, rev: r1, updatedAt: r1, conflict: false, blob, formatVersion: opts.formatVersion ?? flagged.formatVersion });
  c.api.seed({ ...flagged, rev: r1 + 1, updatedAt: r1 + 1, conflict: false });
  if (opts.edit) {
    const edited = c.s.owner.account.encryptItem(c.s.vaultId, copyId, opts.edit).blob;
    c.api.seed({ ...c.api.rows.get(copyId)!, rev: r1 + 2, updatedAt: r1 + 2, blob: edited });
    return { copyId, blob: edited };
  }
  return { copyId, blob };
}

async function reopen(c: Setup): Promise<VaultStore> {
  const fresh = await Account.unlock(c.s.member.account.userId, c.s.member.password, c.s.member.keys);
  const cache2 = (await openVaultCache(fresh.userId)) as IdbVaultCache;
  const store2 = storeFor(c.s, c.api, fresh, cache2);
  await store2.hydrate();
  return store2;
}

describe("a conflict copy whose derived id is already taken when it is sent", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  for (const reload of [false, true]) {
    it(`the id holds the other device's copy of the live value: nothing more is made${reload ? " (after a reload)" : ""}`, async () => {
      const c = await setup();
      await conflictThenOutage(c);
      await otherDeviceFallback(c, "mine (conflict 1970-01-01)");
      const st = reload ? await reopen(c) : c.store;
      await st.sync();
      await st.sync();
      expect(names(c.s, c.api)).toEqual(["mine", "new item", PEER_COPY]);
      expect(doubles(c.s, c.api)).toEqual([]);
      expect(await c.cache.pending()).toEqual([]);
    });
  }

  it("two tabs that send without the lock: one copy of the other device's value", async () => {
    const c = await setup();
    const store2 = await reopen(c);
    await Promise.all([quiet(() => result(c.store.sync())), quiet(() => result(store2.sync()))]);
    await c.store.sync();
    await store2.sync();
    expect(names(c.s, c.api).filter((n) => n.startsWith("peer value (conflict"))).toEqual([PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  it("the other device's copy was edited by the person: the edit is kept as an item of its own, with one mark", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    const edit: ItemDoc = { ...DOC, name: "mine (conflict 2026-01-02)", login: { username: "fam", password: "edited there" } };
    await otherDeviceFallback(c, "mine (conflict 2026-01-02)", { edit });
    await c.store.sync();
    await c.store.sync();
    const kept = docs(c.s, c.api).filter((d) => d.name === "mine (conflict 2026-01-02)");
    expect(kept.map((d) => d.login?.password)).toEqual(["edited there"]);
    expect(names(c.s, c.api)).toEqual(["mine", "mine (conflict 2026-01-02)", "new item", PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  it("the live item changed after the other device copied it: the older value is kept, with one mark", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    await otherDeviceFallback(c, "mine (conflict 2026-01-02)");
    c.api.offline = true;
    await quiet(() => c.store.save(c.s.itemId, { ...DOC, name: "mine 2" }, [], undefined, c.s.vaultId));
    c.api.offline = false;
    await onePerPart(() => c.store.sync());
    await c.store.sync();
    const kept = docs(c.s, c.api).filter((d) => d.name === "mine (conflict 2026-01-02)");
    expect(kept.map((d) => d.login?.password)).toEqual(["hunter2"]);
    expect(names(c.s, c.api).filter((n) => n.startsWith("peer value"))).toEqual([PEER_COPY]);
    expect(names(c.s, c.api)).toContain("mine 2");
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  it("the value under the id cannot be opened here: it is kept, and the send does not fail for it", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    const { copyId, blob } = await otherDeviceFallback(c, "mine (conflict 1970-01-01)", { formatVersion: 99 });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    const there = c.api.rows.get(copyId)!;
    expect([there.deleted, there.formatVersion, there.blob]).toEqual([false, 99, blob]);
    expect(names(c.s, c.api)).toEqual(["mine", "new item", PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
  });
});
