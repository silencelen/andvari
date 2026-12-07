// The vault list right after an unlock, before the vault has been read from the server: the list waits (the Busy dial)
// and never says the vault is empty; the empty line comes only from a read that found nothing, and a read that failed
// says that it failed.
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, browser, type Browser, FakeSyncServer, freshDb, person, type Person } from "../vault/fakesyncserver.testkit";
import { closePage, settle } from "./dom.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

/** The list's empty line and the connection's failure line, as the screen says them (these tests are about them). */
const HOARD_EMPTY_LINE = "Your hoard is empty.";
const LAST_SYNC_FAILED = "Last sync failed";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const ITEM_NAME = "Garden shed";

/** How the next session's reads of the server go: held until let go, refused, or answered at once. */
interface Reads {
  mode: "slow" | "fail" | "plain";
  release: () => void;
}

/**
 * The server's answers to a sync of the sessions made after this call follow [reads]: "slow" holds each one until
 * `release` is called, "fail" refuses it as a lost connection, "plain" answers at once.
 */
function steered(server: FakeSyncServer): Reads {
  let gate: Promise<void> = Promise.resolve();
  let open: () => void = () => {};
  const reads: Reads = {
    mode: "plain",
    release: () => {
      reads.mode = "plain";
      open();
    },
  };
  const hold = () => {
    gate = new Promise<void>((r) => {
      open = r;
    });
  };
  const real = server.wireFor.bind(server);
  server.wireFor = (userId: string) => {
    const w = real(userId);
    const sync = w.sync.bind(w);
    w.sync = async (since: number) => {
      if (reads.mode === "fail") throw new TypeError("Failed to fetch");
      if (reads.mode === "slow") {
        hold();
        await gate;
      }
      return sync(since);
    };
    return w;
  };
  return reads;
}

/** An account whose vault on the server holds [names], and the server's steering for the sessions after it. */
async function account(names: readonly string[]): Promise<{ server: FakeSyncServer; p: Person; first: Browser; reads: Reads }> {
  freshDb();
  const server = new FakeSyncServer();
  const p = person(ALICE);
  const first = await browser(server, p, []);
  for (const name of names) await first.store.save(null, { type: "login", name, login: { username: "u-1", password: "pw-a1" } });
  const reads = steered(server);
  return { server, p, first, reads };
}

/**
 * An unlock of [p] in a browser that holds no copy of the vault: the session's first read starts and is not awaited
 * (as the unlock starts it), and the vault screen is drawn at once.
 */
async function unlock(server: FakeSyncServer, p: Person, first: Browser): Promise<{ who: Browser; screen: DrawnVault }> {
  const who = await browser(server, p, [], { again: first.profile, sync: false });
  void who.store.sync().catch(() => {});
  const screen = await drawVault(who);
  return { who, screen };
}

const waiting = (screen: DrawnVault): boolean => screen.page.querySelector("main .busy") !== null;
const saysEmpty = (screen: DrawnVault): boolean => screen.text().includes(HOARD_EMPTY_LINE);
const saysFailed = (screen: DrawnVault): boolean => screen.page.querySelector("main")?.textContent?.includes(LAST_SYNC_FAILED) === true;

describe("the vault list before the first read since the unlock", () => {
  it("items on the server and a slow first read: the list waits, never says empty, then shows the items", async () => {
    const { server, p, first, reads } = await account([ITEM_NAME]);
    reads.mode = "slow";
    const { screen } = await unlock(server, p, first);
    await settle(10);
    expect(saysEmpty(screen), screen.text()).toBe(false);
    expect(waiting(screen), screen.text()).toBe(true);
    reads.release();
    await settle(40);
    expect(screen.text()).toContain(ITEM_NAME);
    expect(saysEmpty(screen)).toBe(false);
    expect(waiting(screen)).toBe(false);
    await screen.unmount();
  });

  it("a vault with nothing in it: the list waits during the read and says empty only after it", async () => {
    const { server, p, first, reads } = await account([]);
    reads.mode = "slow";
    const { screen } = await unlock(server, p, first);
    await settle(10);
    expect(saysEmpty(screen), screen.text()).toBe(false);
    expect(waiting(screen)).toBe(true);
    reads.release();
    await settle(40);
    expect(saysEmpty(screen), screen.text()).toBe(true);
    expect(waiting(screen)).toBe(false);
    await screen.unmount();
  });

  it("a first read that fails: the list says the sync failed, never that the vault is empty", async () => {
    const { server, p, first, reads } = await account([ITEM_NAME]);
    reads.mode = "fail";
    const { screen } = await unlock(server, p, first);
    await settle(40);
    expect(saysEmpty(screen), screen.text()).toBe(false);
    expect(saysFailed(screen), screen.text()).toBe(true);
    expect(waiting(screen)).toBe(false);
    await screen.unmount();
  });

  it("a lock and a second unlock follow the same rules: waiting, then the items; a failed read is said as failed", async () => {
    const { server, p, first, reads } = await account([ITEM_NAME]);
    const once = await unlock(server, p, first);
    await settle(40);
    expect(once.screen.text()).toContain(ITEM_NAME);
    // The lock: the screen goes, and with it the session's store.
    await once.screen.unmount();
    reads.mode = "slow";
    const again = await unlock(server, p, first);
    await settle(10);
    expect(saysEmpty(again.screen), again.screen.text()).toBe(false);
    expect(waiting(again.screen)).toBe(true);
    reads.release();
    await settle(40);
    expect(again.screen.text()).toContain(ITEM_NAME);
    await again.screen.unmount();
    reads.mode = "fail";
    const third = await unlock(server, p, first);
    await settle(40);
    expect(saysEmpty(third.screen), third.screen.text()).toBe(false);
    expect(saysFailed(third.screen), third.screen.text()).toBe(true);
    await third.screen.unmount();
  });
});
