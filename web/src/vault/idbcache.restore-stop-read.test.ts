import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AccountKeysV2 } from "../api/wire";
import { failingOpens, markAt, webStorage } from "../ui/restorestop.testkit";
import { DB_VERSION, markCopyStopped, openVaultCache, readCopyAsItIs, vaultDbName } from "./idbcache";
import { markRestoreStop } from "./restorestop";

/**
 * A read of a browser's offline copy as it is, for the screens of a copy that may have stopped after a jump of the
 * server's counter (vault/restorestop.ts): it never makes a database, deletes nothing in any branch, and tells no copy,
 * a copy it cannot read, and what the copy holds (the stop's mark, the account keys, the pending wraps) apart.
 */
const U = "a1a1a1a1-a1a1-4a1a-8a1a-a1a1a1a1a1a1";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const KEYS = { kdfSalt: "salt", kdfParams: KDF, wrappedUvk: "wrapped", encryptedIdentitySeed: "seed", identityPub: "pub", recoveryConfirmed: true, personalWrap: "pw", genesis: "genesis" } as unknown as AccountKeysV2;
const PENDING = { kdfSalt: "salt2", kdfParams: KDF, wrappedUvk: "wrapped2" };

const g = globalThis as { indexedDB?: IDBFactory };
const exists = async (): Promise<boolean> => ((await g.indexedDB!.databases()) ?? []).some((d) => d.name === vaultDbName(U));

/** A copy of [U] holding its keys, a pending wrap and the stop's mark. */
async function stoppedCopy(): Promise<void> {
  const c = await openVaultCache(U);
  expect(await c.setAccountKeysV2(KEYS)).toBe(true);
  expect(await c.setPendingWraps([PENDING])).toBe(true);
  expect(await c.setRestoreStop(markAt(10))).toBe(true);
  c.close();
}

/** What a full open of the copy (the store's) finds in it once the opens work again. */
async function held(): Promise<{ keys: boolean; mark: boolean }> {
  const c = await openVaultCache(U);
  try {
    return { keys: (await c.accountKeysV2()) !== null, mark: (await c.restoreStop()) !== null };
  } finally {
    c.close();
  }
}

beforeEach(() => {
  g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("the read of a copy as it is", () => {
  it("no database: no copy, and no database is made (the store's open of the same name makes one)", async () => {
    expect(await readCopyAsItIs(U)).toEqual({ kind: "none" });
    expect(await exists()).toBe(false);
    // Control: the store's open makes it.
    (await openVaultCache(U)).close();
    expect(await exists()).toBe(true);
  });

  it("no IndexedDB at all: no copy", async () => {
    delete g.indexedDB;
    expect(await readCopyAsItIs(U)).toEqual({ kind: "none" });
  });

  it("a copy with its mark, its keys and a pending wrap: all three are read", async () => {
    await stoppedCopy();
    const r = await readCopyAsItIs(U);
    expect(r.kind).toBe("read");
    if (r.kind !== "read") return;
    expect(r.stop).toEqual(markAt(10));
    expect(r.keys).toMatchObject({ kdfSalt: "salt", genesis: "genesis" });
    expect(r.pending.map((w) => w.wrappedUvk)).toEqual(["wrapped2"]);
  });

  it("a copy without the mark or keys: read, with neither", async () => {
    (await openVaultCache(U)).close();
    expect(await readCopyAsItIs(U)).toEqual({ kind: "read", stop: null, keys: null, pending: [] });
  });

  it("a copy whose keys row is there and is not a usable key set: cannot be read (never as a copy without keys)", async () => {
    const c = await openVaultCache(U);
    expect(await c.setAccountKeysV2({ ...KEYS, genesis: "" } as AccountKeysV2)).toBe(true);
    c.close();
    expect(await readCopyAsItIs(U)).toEqual({ kind: "unreadable" });
  });

  it("a copy whose opens fail: cannot be read, and once the opens heal the copy still holds its keys and its mark (the store's open over the same failing opens deletes them)", async () => {
    const real = g.indexedDB!;
    await stoppedCopy();
    const failing = failingOpens(real);
    g.indexedDB = failing.factory;
    expect(await readCopyAsItIs(U)).toEqual({ kind: "unreadable" });
    expect(failing.opens()).toBe(1);
    g.indexedDB = real;
    expect(await held()).toEqual({ keys: true, mark: true });

    // Control: an open made to delete the copy, over the same failing opens, deletes it.
    g.indexedDB = failing.factory;
    (await openVaultCache(U, { forDeletion: true })).close();
    g.indexedDB = real;
    expect(await held()).toEqual({ keys: false, mark: false });
  });

  it("a copy of another owner, or with a store missing: cannot be read, and nothing of it changes", async () => {
    const real = g.indexedDB!;
    await stoppedCopy();
    const c = await openVaultCache(U);
    c.close();
    // Another owner's row in the copy's place.
    const db = await new Promise<IDBDatabase>((resolve) => {
      const r = real.open(vaultDbName(U));
      r.onsuccess = () => resolve(r.result);
    });
    await new Promise<void>((resolve) => {
      const tx = db.transaction("kv", "readwrite");
      tx.objectStore("kv").put({ key: "userId", value: "someone-else" });
      tx.oncomplete = () => resolve();
    });
    db.close();
    expect(await readCopyAsItIs(U)).toEqual({ kind: "unreadable" });
    const after = await new Promise<IDBDatabase>((resolve) => {
      const r = real.open(vaultDbName(U));
      r.onsuccess = () => resolve(r.result);
    });
    const keys = await new Promise<unknown>((resolve) => {
      const r = after.transaction("kv", "readonly").objectStore("kv").get("accountKeys.v2");
      r.onsuccess = () => resolve(r.result);
    });
    after.close();
    expect(keys, "the copy's keys stay where they were").toBeDefined();
  });
});

describe("where the stop is known, an open-time failure of the copy deletes nothing", () => {
  it("the localStorage mark set, an open-time error: after the opens heal the copy still holds its keys and its mark (without the mark, the same open deletes)", async () => {
    const real = g.indexedDB!;
    await stoppedCopy();
    markRestoreStop(U, markAt(10));
    const failing = failingOpens(real);
    g.indexedDB = failing.factory;
    const c = await openVaultCache(U, { forDeletion: true });
    expect(c.durable).toBe(false);
    c.close();
    expect(failing.opens()).toBeGreaterThan(0);
    g.indexedDB = real;
    expect(await held()).toEqual({ keys: true, mark: true });

    // Control: the same open of an account that is not stopped deletes the copy (an open made to delete it).
    localStorage.clear();
    g.indexedDB = failing.factory;
    (await openVaultCache(U, { forDeletion: true })).close();
    g.indexedDB = real;
    expect(await held()).toEqual({ keys: false, mark: false });
  });

  it("the localStorage mark set, a database with a store missing: it is neither deleted nor made again, and the copy keeps its keys and its mark (without the mark, it is deleted and made again)", async () => {
    const real = g.indexedDB!;
    // The copy's database at the copy's own version holding its owner, keys and mark, with every store but `kv` missing.
    await new Promise<void>((resolve) => {
      const r = real.open(vaultDbName(U), DB_VERSION);
      r.onupgradeneeded = () => {
        const kv = r.result.createObjectStore("kv", { keyPath: "key" });
        kv.put({ key: "userId", value: U });
        kv.put({ key: "accountKeys.v2", value: KEYS });
        kv.put({ key: "restoreStop", value: markAt(10) });
      };
      r.onsuccess = () => {
        r.result.close();
        resolve();
      };
    });
    expect(await readCopyAsItIs(U)).toEqual({ kind: "unreadable" });
    markRestoreStop(U, markAt(10));
    const c = await openVaultCache(U);
    expect(c.durable).toBe(false);
    c.close();
    const kept = await new Promise<{ keys: unknown; mark: unknown }>((resolve) => {
      const r = real.open(vaultDbName(U));
      r.onsuccess = () => {
        const kv = r.result.transaction("kv", "readonly").objectStore("kv");
        const k = kv.get("accountKeys.v2");
        const m = kv.get("restoreStop");
        m.onsuccess = () => {
          resolve({ keys: k.result, mark: m.result });
          r.result.close();
        };
      };
    });
    expect(kept.keys).toBeDefined();
    expect(kept.mark).toBeDefined();

    // Control: without the mark the same database is deleted and made again, empty.
    localStorage.clear();
    const again = await openVaultCache(U);
    expect(again.durable).toBe(true);
    expect(await again.accountKeysV2()).toBeNull();
    again.close();
  });
});

/** The row [key] of the `kv` store of the database of [U]'s name, as it is (undefined: no such row). */
async function kvRow(key: string): Promise<unknown> {
  const db = await new Promise<IDBDatabase>((resolve) => {
    const r = g.indexedDB!.open(vaultDbName(U));
    r.onsuccess = () => resolve(r.result);
  });
  try {
    return await new Promise<unknown>((resolve) => {
      const r = db.transaction("kv", "readonly").objectStore("kv").get(key);
      r.onsuccess = () => resolve(r.result);
    });
  } finally {
    db.close();
  }
}

/** Writes [row] into the `kv` store of the database of [U]'s name, as it is. */
async function putKv(row: { key: string; value: unknown }): Promise<void> {
  const db = await new Promise<IDBDatabase>((resolve) => {
    const r = g.indexedDB!.open(vaultDbName(U));
    r.onsuccess = () => resolve(r.result);
  });
  await new Promise<void>((resolve) => {
    const tx = db.transaction("kv", "readwrite");
    tx.objectStore("kv").put(row);
    tx.oncomplete = () => resolve();
  });
  db.close();
}

describe("the copy's own mark written from outside a store (markCopyStopped, as the policy's run writes it)", () => {
  it("a database of this account's name stamped as another account's: no mark is written, the answer is no, and the stamp stays (stamped as this account's: the mark is written)", async () => {
    (await openVaultCache(U)).close();
    await putKv({ key: "userId", value: "someone-else" });
    expect(await markCopyStopped(U, markAt(10))).toBe(false);
    expect(await kvRow("restoreStop"), "no mark written").toBeUndefined();
    expect(await kvRow("userId"), "the stamp stays").toEqual({ key: "userId", value: "someone-else" });

    // Control: the same database stamped as this account's takes the mark.
    await putKv({ key: "userId", value: U });
    expect(await markCopyStopped(U, markAt(10))).toBe(true);
    expect(await kvRow("restoreStop")).toEqual({ key: "restoreStop", value: markAt(10) });
  });

  it("a database of this account's name at the copy's version, stamped as this account's, with every store but `kv` missing: no mark is written, the answer is no, and nothing of it changes (the full copy: the mark is written)", async () => {
    await new Promise<void>((resolve) => {
      const r = g.indexedDB!.open(vaultDbName(U), DB_VERSION);
      r.onupgradeneeded = () => {
        r.result.createObjectStore("kv", { keyPath: "key" }).put({ key: "userId", value: U });
      };
      r.onsuccess = () => {
        r.result.close();
        resolve();
      };
    });
    expect(await markCopyStopped(U, markAt(10))).toBe(false);
    expect(await kvRow("restoreStop"), "no mark written").toBeUndefined();
    const stores = await new Promise<string[]>((resolve) => {
      const r = g.indexedDB!.open(vaultDbName(U));
      r.onsuccess = () => {
        resolve([...r.result.objectStoreNames]);
        r.result.close();
      };
    });
    expect(stores, "no store made").toEqual(["kv"]);

    // Control: the full copy of this account takes the mark.
    g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    (await openVaultCache(U)).close();
    expect(await markCopyStopped(U, markAt(10))).toBe(true);
    expect(await kvRow("restoreStop")).toEqual({ key: "restoreStop", value: markAt(10) });
  });
});
