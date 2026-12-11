import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import { KeysGoneError } from "../crypto/keyfloor";
import { boxKeypairFromSeed, randomBytes, signKeypairFromSeed } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { accountIdOfSeed, type OpenedAccount } from "./accountopen";
import { holdKeys, wipeAtLock } from "./lockwipe";
import { SessionFence } from "./sessionfence";
import { type ItemWire, VaultStore } from "./store";
import { UsageTracker } from "./usage";

/**
 * A lock zeroes the opened account's key bytes (the account key, the identity and signing private keys, the personal
 * vault key, and every shared vault key its vault logs gave it), and only after the store is closed and every write or use of the keys still on its way has settled: no
 * save, sync or ledger flush seals under a zeroed key.
 */

const DOC: ItemDoc = { type: "login", name: "Mail", login: { username: "robin", password: "pw-l1", uris: ["https://mail.example.com"] } };

function gate(): { wait: Promise<void>; open: () => void } {
  let open = () => {};
  const wait = new Promise<void>((r) => (open = r));
  return { wait, open };
}

class HeldApi {
  rev = 1;
  pushes: Mutation[][] = [];
  hold: Promise<void> | null = null;
  items: WireItem[] = [];
  async sync(): Promise<SyncResponse> {
    return { rev: this.rev, full: true, vaults: [], grants: [], items: this.items, removedGrants: [] };
  }
  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    this.pushes.push(mutations);
    if (this.hold) await this.hold;
    return { rev: ++this.rev, results: mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" as const, newItemRev: 1 })) };
  }
}

async function opened(): Promise<OpenedAccount> {
  const seed = randomBytes(32);
  const accountId = await accountIdOfSeed(seed);
  return {
    accountId,
    userId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
    uvk: randomBytes(32),
    identity: boxKeypairFromSeed(seed),
    signing: signKeypairFromSeed(seed),
    genesis: null as never,
    personalVaultId: crypto.randomUUID(),
    personalVk: randomBytes(32),
  };
}

async function session() {
  const o = await opened();
  const account = Account.fromOpened(o, null);
  const api = new HeldApi();
  const itemId = account.newItemId();
  const up = account.encryptItem(account.personalVaultId, itemId, DOC);
  api.items = [{ itemId, vaultId: account.personalVaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob }];
  const fence = new SessionFence();
  const wired = fence.wrap(api);
  const store = new VaultStore(wired as unknown as ApiClient, account, undefined, undefined, wired as unknown as ItemWire);
  store.attachFence(fence);
  await store.sync();
  return { o, account, api, store, itemId };
}

const zero = (b: Uint8Array) => b.length > 0 && b.every((x) => x === 0);
const keyBytes = (o: OpenedAccount) => [o.uvk, o.identity.privateKey, o.signing.privateKey, o.personalVk!];

/** Lets pending promise steps run until the given check holds, for a bounded number of turns of the event loop. */
async function until(done: () => boolean, rounds = 200): Promise<void> {
  for (let i = 0; i < rounds && !done(); i++) await new Promise((r) => setTimeout(r, 0));
}

describe("a lock zeroes the opened account's keys after every write has settled", () => {
  beforeAll(async () => {
    await initSodium();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("after a lock the store is closed and every key byte array of the opened account is all zero", async () => {
    const { o, account, store } = await session();
    for (const b of keyBytes(o)) expect(zero(b)).toBe(false);
    await wipeAtLock(store, account, o);
    expect(store.isClosed()).toBe(true);
    for (const b of keyBytes(o)) expect(zero(b)).toBe(true);
  });

  it("a save on its way at the lock settles (saved or refused) before the bytes are zeroed", async () => {
    const { o, account, api, store, itemId } = await session();
    const held = gate();
    api.hold = held.wait;
    const saving = store.save(itemId, { ...DOC, name: "Mail 2" }, [], undefined, account.personalVaultId).then(
      () => "saved",
      (e: unknown) => e,
    );
    await until(() => api.pushes.length > 0);
    expect(api.pushes.length, String(await Promise.race([saving, Promise.resolve("still saving")]))).toBe(1);
    const wiping = wipeAtLock(store, account, o);
    await until(() => false, 5);
    for (const b of keyBytes(o)) expect(zero(b)).toBe(false);
    held.open();
    const outcome = await saving;
    await wiping;
    expect(outcome === "saved" || outcome instanceof Error).toBe(true);
    for (const b of keyBytes(o)) expect(zero(b)).toBe(true);
  });

  it("after the wipe nothing is sealed: a seal under the zeroed keys refuses", async () => {
    const { o, account, store } = await session();
    await wipeAtLock(store, account, o);
    expect(() => account.encryptItem(account.personalVaultId, account.newItemId(), DOC)).toThrow(KeysGoneError);
  });

  it("the usage ledger's flush on its way at the lock is waited for", async () => {
    const { o, account, store } = await session();
    const held = gate();
    let sealedPut: string | null = null;
    const wire = {
      usage: async () => {
        await held.wait;
        return { sealedUsage: null };
      },
      putUsage: async (sealed: string) => {
        sealedPut = sealed;
      },
    };
    const tracker = new UsageTracker(wire, account);
    const flushing = tracker.flush(new Set(["an-item"]));
    const wiping = wipeAtLock(store, account, o);
    await until(() => false, 5);
    for (const b of keyBytes(o)) expect(zero(b)).toBe(false);
    held.open();
    await flushing;
    await wiping;
    for (const b of keyBytes(o)) expect(zero(b)).toBe(true);
    if (sealedPut !== null) expect(sealedPut).not.toBe("");
  });

  it("after a lock every shared vault key the account holds is all zero, and not before the uses on their way settle", async () => {
    const { o, account, store } = await session();
    const ring = account.logKeyRing();
    const sharedA = randomBytes(32);
    const sharedB = randomBytes(32);
    ring.set("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", sharedA, 1);
    ring.set("cccccccc-cccc-4ccc-8ccc-cccccccccccc", sharedB);
    const shared = [sharedA, sharedB];
    for (const b of shared) expect(zero(b)).toBe(false);
    const held = gate();
    const using = holdKeys(account, () => held.wait);
    const wiping = wipeAtLock(store, account, o);
    await until(() => false, 5);
    for (const b of shared) expect(zero(b)).toBe(false);
    held.open();
    await using;
    await wiping;
    expect(store.isClosed()).toBe(true);
    for (const b of [...keyBytes(o), ...shared]) expect(zero(b)).toBe(true);
  });

  it("a use of the keys is waited for, and a use that never ends holds the wipe only for the bound", async () => {
    const { o, account, store } = await session();
    const held = gate();
    const using = holdKeys(account, () => held.wait);
    // The bound is a timer: on a fake clock the test decides when 20 ms have passed, so a slow machine cannot run the
    // wipe early.
    vi.useFakeTimers();
    const wiping = wipeAtLock(store, account, o, 20);
    await vi.advanceTimersByTimeAsync(19);
    for (const b of keyBytes(o)) expect(zero(b)).toBe(false);
    await vi.advanceTimersByTimeAsync(2);
    await wiping;
    for (const b of keyBytes(o)) expect(zero(b)).toBe(true);
    held.open();
    await using;
  });
});
