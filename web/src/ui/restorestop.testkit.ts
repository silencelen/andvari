import { act, createElement, useEffect, useState } from "react";
import { expect, onTestFinished, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc } from "../api/types";
import { ALICE, BOB, browser, type Browser, contact, FakeSyncServer, type FakeSnapshot, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache, type VaultCache } from "../vault/idbcache";
import { markRestoreStop, RESTORE_STOP_PREFIX } from "../vault/restorestop";
import type { UsageWire } from "../vault/usage";
import { draw, openPage, settle } from "./dom.testkit";
import { listenForRestoreStop } from "./opensession";
import { Vault } from "./Vault";
import type { DrawnVault } from "./vaultscreen.testkit";

/**
 * Test kit for the screens of a browser whose copy stopped after a jump of the server's counter (vault/restorestop.ts):
 * a stopped copy made by writing its two marks with their own functions, or by the stop's own course (a server put back
 * from a backup, then a sync), and the vault screen drawn over it as App draws it, App's listener of a stop included.
 */

/**
 * Watches the reads of the server's card chain from here on: the `fetch` in place is wrapped, and each read of the chain
 * records what it carried (an `Authorization` header, a body). The case's own `fetch` still answers every request.
 */
export function watchCardReads(): { bearer: boolean; body: boolean }[] {
  const reads: { bearer: boolean; body: boolean }[] = [];
  const inner = globalThis.fetch;
  vi.stubGlobal("fetch", (url: string, init?: RequestInit) => {
    if ((init?.method ?? "GET") === "GET" && new URL(url, "https://relative.invalid").pathname === "/api/v1/instance") {
      reads.push({ bearer: new Headers(init?.headers).has("Authorization"), body: init?.body !== undefined && init.body !== null });
    }
    return inner(url, init);
  });
  return reads;
}

/** At least one read of the card chain was watched, and none carried a bearer or a body. */
export function cardReadsCarriedNothing(reads: { bearer: boolean; body: boolean }[]): void {
  expect(reads.length, "a read of the card chain was sent").toBeGreaterThan(0);
  expect(reads.filter((r) => r.bearer || r.body), "the card chain's read carried no bearer and no body").toEqual([]);
}

/** The browser's localStorage: one per test, as a fresh browser profile has. [refuses]: keys whose writes it refuses. */
export function webStorage(refuses: (key: string) => boolean = () => false): Storage {
  const m = new Map<string, string>();
  return {
    get length() {
      return m.size;
    },
    clear: () => m.clear(),
    getItem: (k: string) => m.get(k) ?? null,
    key: (i: number) => [...m.keys()][i] ?? null,
    removeItem: (k: string) => void m.delete(k),
    setItem: (k: string, v: string) => {
      if (refuses(k)) throw new Error("QuotaExceededError");
      m.set(k, String(v));
    },
  } as Storage;
}

/**
 * The browser's IndexedDB whose opens fail (an open-time error of the browser's own store, such as a transient
 * `UnknownError`) while [failing] says so for the open's version (undefined: an open that names no version); every other
 * open, and every deletion, is [real]'s. [opens] counts the opens that failed.
 */
export function failingOpens(real: IDBFactory, failing: (version: number | undefined) => boolean = () => true): { factory: IDBFactory; opens: () => number } {
  let failed = 0;
  const open = (name: string, version?: number): IDBOpenDBRequest => {
    if (!failing(version)) return version === undefined ? real.open(name) : real.open(name, version);
    failed++;
    const req: Record<string, unknown> = { onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null, error: new DOMException("UnknownError", "UnknownError"), result: undefined };
    setTimeout(() => (req.onerror as ((e: Event) => void) | null)?.call(req, new Event("error")), 0);
    return req as unknown as IDBOpenDBRequest;
  };
  const factory = { open, deleteDatabase: real.deleteDatabase.bind(real), cmp: real.cmp.bind(real), databases: real.databases?.bind(real) } as unknown as IDBFactory;
  return { factory, opens: () => failed };
}

/** The smallest jump the server's restore command makes. */
export const RESTORE_JUMP = 1_000_000_000;

export const login = (name: string): ItemDoc => ({ type: "login", name, login: { username: "alice", password: `pw-${name}` } }) as ItemDoc;

/**
 * Alice's browser with its copy: two items saved and synced, the server's state then kept as a backup, and a third item
 * saved and synced after it (the restored server will not have it).
 */
export async function aliceAfterBackup(server: FakeSyncServer = new FakeSyncServer()): Promise<{ server: FakeSyncServer; cache: VaultCache; alice: Browser; backup: FakeSnapshot; cursor: number }> {
  const cache = await openVaultCache(ALICE);
  const alice = await browser(server, person(ALICE), [], { cache });
  await alice.store.save(null, login("one"));
  await alice.store.save(null, login("two"));
  await alice.store.sync();
  const backup = server.snapshot();
  await alice.store.save(null, login("three"));
  await alice.store.sync();
  return { server, cache, alice, backup, cursor: await cache.cursor() };
}

/** A mark as the stop writes it, for a copy whose cursor is [cursor]. */
export const markAt = (cursor: number) => ({ at: 1, cursor, served: cursor + RESTORE_JUMP });

/**
 * [who]'s copy stopped by its two marks, written with their own functions (the localStorage mark unless [localMark] is
 * false; the copy's own mark always), and the same browser profile opened again on that copy: a reload.
 */
export async function stoppedByMarks(server: FakeSyncServer, who: Browser, opts: { localMark?: boolean } = {}): Promise<Browser> {
  const cache = await openVaultCache(who.person.userId);
  const mark = markAt(await cache.cursor());
  expect(await cache.setRestoreStop(mark)).toBe(true);
  if (opts.localMark !== false) markRestoreStop(who.person.userId, mark);
  return browser(server, who.person, who.contacts, { cache, again: who.profile });
}

/** Bob's browser with its copy, asked by Alice to join her shared vault "Family" (his answer not given). */
export async function bobAsked(): Promise<{ server: FakeSyncServer; alice: Browser; bob: Browser; vaultId: string }> {
  const server = new FakeSyncServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache: await openVaultCache(BOB) });
  const vaultId = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(vaultId, BOB, "writer");
  await bob.store.sync();
  expect(bob.shared.pendingAsks().length).toBe(1);
  return { server, alice, bob, vaultId };
}

/**
 * The vault screen over [who]'s store, drawn as App draws it: its read-only flag is the store's at the opening, and App's
 * listener of a stop (opensession.ts listenForRestoreStop, as App.tsx sets it) sets it when this account's copy stops
 * here or in another tab. The rest is as `vaultscreen.testkit.ts` draws it.
 */
export async function drawAsApp(who: Browser): Promise<DrawnVault & { cuts: () => number }> {
  const page = openPage();
  page.history.replaceState(null, "", "/");
  let onRev: ((rev: number) => void) | null = null;
  let cuts = 0;
  const client = {
    events: (rev: (rev: number) => void) => {
      onRev = rev;
      return () => {
        onRev = null;
      };
    },
    hibpRange: async () => "",
    cutLiveTraffic: () => {
      cuts++;
    },
  } as unknown as ApiClient;
  const usageWire: UsageWire = { usage: async () => ({ sealedUsage: null }), putUsage: async () => ({}) };
  function Shell() {
    const [readOnlyCopy, setReadOnlyCopy] = useState(who.store.isReadOnlyCopy());
    useEffect(() => listenForRestoreStop({ client }, who.person.userId, () => who.store, () => setReadOnlyCopy(true)), []);
    return createElement(Vault, {
      account: who.account,
      store: who.store,
      client,
      usageWire,
      email: `${who.person.userId.slice(0, 8)}@example.org`,
      policy: null,
      readOnlyCopy,
      isAdmin: false,
      mustChangePassword: false,
      offlineRecoveryReminder: false,
      onLock: () => {},
      onRevoked: () => {},
    });
  }
  const drawn = await draw(createElement(Shell));
  await settle();
  let mounted = true;
  onTestFinished(async () => {
    if (mounted) await drawn.unmount();
  });
  return {
    ...drawn,
    ranges: [],
    cuts: () => cuts,
    unmount: async () => {
      mounted = false;
      await drawn.unmount();
    },
    bell: async () => {
      if (onRev === null) throw new Error("the screen holds no events socket");
      const ring = onRev;
      await act(async () => ring(0));
      await settle(40);
    },
    text: () => drawn.page.textContent ?? "",
    html: () => drawn.page.ownerDocument.body.outerHTML,
  };
}

/** Another tab of this browser writes [userId]'s stop mark: the write, then the browser's `storage` event in this tab. */
export async function markFromAnotherTab(page: HTMLElement, userId: string, cursor: number): Promise<void> {
  const value = JSON.stringify(markAt(cursor));
  localStorage.setItem(RESTORE_STOP_PREFIX + userId, value);
  const win = page.ownerDocument.defaultView as unknown as Window & typeof globalThis;
  await act(async () => {
    win.dispatchEvent(new win.StorageEvent("storage", { key: RESTORE_STOP_PREFIX + userId, newValue: value }));
  });
  await settle();
}

/** The app bar's connectivity status as a screen reader hears it. */
export const statusOf = (page: HTMLElement): string => page.querySelector(".who [role=status]")?.textContent ?? "";
