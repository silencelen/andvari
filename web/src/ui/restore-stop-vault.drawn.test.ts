// The vault screen of a browser whose copy stopped after a jump of the server's counter (vault/restorestop.ts; decided on
// 24 November 2026): it says why and what to do, its status says that nothing is synced, and it offers nothing that
// writes or asks the server. Over the real store and its real IndexedDB copy, drawn by React into a happy-dom page.
// These cases are about what the honest app shows with a server's data: a server that serves another page is out of
// reach of every one of them.
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, type Browser, browser, FakeSyncServer, freshDb, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { markRestoreStop, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import type { SettingsSession } from "../vault/settingsflow";
import { CARD_FORK, DEVICES_TITLE, DEVICES_UNAVAILABLE, OFFLINE_COPY_ABOUT, OFFLINE_TRY_SERVER, POSTURE_TITLE, POSTURE_UNAVAILABLE, RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_STATUS, RESTORED_STOPPED, SESSION_ENDED_COPY, SHARE_ACCEPT, SHARE_ANSWER_UNKNOWN, SHARE_ASK, SHARE_DECLINE, TWO_STEP_CHECK_FAILED, TWO_STEP_TITLE } from "./copy";
import { buttonsNamed, click, closePage, draw, openPage, settle } from "./dom.testkit";
import { Settings } from "./Settings";
import { ServerCounterJumpedError } from "../vault/store";
import { endRestoreStopAtSignOut, stopForRestore } from "./opensession";
import { wipeVaultCache } from "./session";
import { aliceAfterBackup, bobAsked, drawAsApp, login, markAt, markFromAnotherTab, RESTORE_JUMP, statusOf, stoppedByMarks, webStorage } from "./restorestop.testkit";
import type { DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
});
afterEach(() => {
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

const LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];

/** The stop's block: its paragraphs' text in order, from the one alert that holds the first line ([] when none does). */
function stopBlock(screen: DrawnVault): string[] {
  const block = [...screen.page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map((p) => p.textContent ?? "") : [];
}

/** What of the stopped screen is on the page. */
const shown = (screen: DrawnVault) => ({
  lines: stopBlock(screen),
  fork: screen.text().includes(CARD_FORK),
  status: statusOf(screen.page),
  syncNow: buttonsNamed(screen.page, "Sync now").length + buttonsNamed(screen.page, OFFLINE_TRY_SERVER).length,
  add: buttonsNamed(screen.page, "+ Login").length + buttonsNamed(screen.page, "+ Note").length + buttonsNamed(screen.page, "+ Card").length,
  importButton: screen.page.querySelectorAll('button[aria-label="Import"]').length,
});

const STOPPED = { lines: LINES, fork: false, status: RESTORED_STATUS, syncNow: 0, add: 0, importButton: 0 };

const askLine = (ask: { ownerLabel: string; vaultName: string }): string => SHARE_ASK.replace("{name}", ask.ownerLabel).replace("{vault}", ask.vaultName);

describe("the vault screen of a stopped copy", () => {
  it("stopped by its marks: the three lines in their order and not the fork's, the stopped status, no shared-vault prompt, no Sync now, no add button", async () => {
    const { server, bob } = await bobAsked();
    const ask = bob.shared.pendingAsks()[0]!;
    // Before the stop, the same screen offers the shared vault's prompt and the add buttons.
    const before = await drawAsApp(bob);
    expect(before.text()).toContain(askLine(ask));
    expect(shown(before).add).toBeGreaterThan(0);
    await before.unmount();

    const stopped = await stoppedByMarks(server, bob);
    expect(stopped.store.readOnlyCopyReason()).toBe("restored");
    expect(stopped.shared.pendingAsks().map((a) => a.vaultId), "the ask is still there to be offered").toEqual([ask.vaultId]);
    const writes = server.writes.length;
    const screen = await drawAsApp(stopped);
    expect(shown(screen)).toEqual(STOPPED);
    expect(screen.text()).not.toContain(askLine(ask));
    expect(server.writes.length).toBe(writes);
  });

  it("after the stop's own course (a server put back from a backup, then the screen's sync): the same, and the item saved after the backup still listed", async () => {
    const { server, alice, backup } = await aliceAfterBackup();
    const screen = await drawAsApp(alice);
    expect(screen.text()).toContain("three");
    expect(shown(screen).lines).toEqual([]);
    expect(statusOf(screen.page)).toBe("Connected");
    server.restoreTo(backup, RESTORE_JUMP);
    const writes = server.writes.length;
    await screen.bell(); // the dirty bell: the screen syncs and meets the jump
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    expect(restoreStopped(ALICE)).toBe(true);
    // The sync failed, so "Sync now" and "Last sync failed" would show on any other copy.
    expect(shown(screen)).toEqual(STOPPED);
    expect(screen.text()).toContain("three");
    expect(server.writes.length).toBe(writes);
  });

  it("a stop raised in another tab while the vault is open (App's listener freezes this tab): the screen turns into the stopped one", async () => {
    const server = new FakeSyncServer();
    const cache = await openVaultCache(ALICE);
    const alice = await browser(server, person(ALICE), [], { cache });
    await alice.store.save(null, login("one"));
    await alice.store.sync();
    const screen = await drawAsApp(alice);
    expect(shown(screen).add).toBeGreaterThan(0);
    expect(statusOf(screen.page)).toBe("Connected");
    await markFromAnotherTab(screen.page, ALICE, await cache.cursor());
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    expect(screen.cuts()).toBe(1);
    expect(shown(screen)).toEqual(STOPPED);
    expect(screen.text()).toContain("one");
  });

  it("two restores: a stop, the person's sign-out, a sign-in again (not refused: it takes what the server holds), then a second stop: the stopped screen again", async () => {
    const { server, alice, backup } = await aliceAfterBackup();
    server.restoreTo(backup, RESTORE_JUMP);
    expect(await alice.store.sync().catch((e: unknown) => e)).toBeInstanceOf(ServerCounterJumpedError);
    // The person's sign-out (App.signOut's own steps for the stop): the copy's wipe, then the mark goes.
    await wipeVaultCache(ALICE);
    expect(endRestoreStopAtSignOut(ALICE, "user")).toBe(true);
    // Signed in again: a new copy, from nothing, takes what the restored server holds.
    const again = await browser(server, alice.person, [], { cache: await openVaultCache(ALICE), again: alice.profile });
    expect(again.store.isReadOnlyCopy()).toBe(false);
    expect(again.store.list().map((i) => i.doc.name).sort()).toEqual(["one", "two"]);
    const screen = await drawAsApp(again);
    expect(shown(screen)).toMatchObject({ lines: [], fork: false, status: "Connected" });
    await again.store.save(null, login("four"));
    await again.store.sync();
    const second = server.snapshot();
    await again.store.save(null, login("five"));
    await again.store.sync();
    server.restoreTo(second, RESTORE_JUMP);
    await screen.bell();
    expect(again.store.readOnlyCopyReason()).toBe("restored");
    expect(shown(screen)).toEqual(STOPPED);
    expect(screen.text()).toContain("five");
  });

  it("a fork still wins: a store frozen as forked that then meets a stop keeps its reason and shows the fork's warning (so already)", async () => {
    const server = new FakeSyncServer();
    const cache = await openVaultCache(ALICE);
    const alice = await browser(server, person(ALICE), [], { cache });
    await alice.store.save(null, login("one"));
    await alice.store.sync();
    alice.store.freezeAsReadOnlyCopy("forked");
    markRestoreStop(ALICE, markAt(await cache.cursor()));
    expect(stopForRestore({ client: { cutLiveTraffic: () => {} } as never }, alice.store, ALICE)).toBe(true);
    expect(alice.store.readOnlyCopyReason()).toBe("forked");
    const screen = await drawAsApp(alice);
    expect(shown(screen)).toMatchObject({ lines: [], fork: true });
    expect(statusOf(screen.page)).not.toBe(RESTORED_STATUS);
    for (const l of LINES) expect(screen.text()).not.toContain(l);
  });

  it("the copy of a session the server ended keeps its own line, its status and its shared-vault prompt (so already)", async () => {
    const { bob } = await bobAsked();
    const ask = bob.shared.pendingAsks()[0]!;
    bob.store.freezeAsReadOnlyCopy("ended");
    const screen = await drawAsApp(bob);
    expect(screen.text()).toContain(SESSION_ENDED_COPY);
    expect(screen.text()).toContain(askLine(ask));
    expect(shown(screen)).toMatchObject({ lines: [], fork: false });
    expect(statusOf(screen.page)).not.toBe(RESTORED_STATUS);
  });
});

describe("the answer to a share in a tab that has not seen another tab's stop (the browser refused the localStorage mark)", () => {
  it("sends nothing, and the screen turns to the stopped one (the same answer before the stop is sent)", async () => {
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { server, bob } = await bobAsked();
    const ask = bob.shared.pendingAsks()[0]!;
    // Another tab of Bob's, on the same copy, meets the jump: only the copy's own mark is kept. Here both tabs share
    // one module, so that tab's stop is met before this tab's screen listens (a refused mark sends no `storage` event
    // to this tab), and what that tab holds for itself, which lives in its own memory, is let go.
    const tab = await browser(server, bob.person, bob.contacts, { cache: await openVaultCache(BOB), again: bob.profile, sync: false });
    server.restoreTo(server.snapshot(), RESTORE_JUMP);
    expect(await tab.store.sync().catch((e: unknown) => e)).toBeInstanceOf(ServerCounterJumpedError);
    resetRestoreStopHoldsForTest();
    const screen = await drawAsApp(bob);
    expect(screen.text()).toContain(askLine(ask));
    expect(restoreStopped(BOB)).toBe(false);
    expect(bob.store.isReadOnlyCopy()).toBe(false);
    const before = { writes: server.writes.length, logs: JSON.stringify([...server.logs.entries()]) };
    await click(buttonsNamed(screen.page, SHARE_ACCEPT)[0]!);
    await settle(20);
    expect({ writes: server.writes.length, logs: JSON.stringify([...server.logs.entries()]) }).toEqual(before);
    expect(bob.store.readOnlyCopyReason()).toBe("restored");
    expect(shown(screen)).toMatchObject({ lines: LINES, status: RESTORED_STATUS });
    expect(screen.text()).not.toContain(askLine(ask));
    expect(screen.text()).not.toContain(SHARE_ANSWER_UNKNOWN);
  });

  it("sends nothing for a decline either, and the screen turns to the stopped one (the same decline before the stop is sent)", async () => {
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { server, bob } = await bobAsked();
    const ask = bob.shared.pendingAsks()[0]!;
    // Another tab of Bob's, on the same copy, meets the jump: only the copy's own mark is kept (see the case above).
    const tab = await browser(server, bob.person, bob.contacts, { cache: await openVaultCache(BOB), again: bob.profile, sync: false });
    server.restoreTo(server.snapshot(), RESTORE_JUMP);
    expect(await tab.store.sync().catch((e: unknown) => e)).toBeInstanceOf(ServerCounterJumpedError);
    resetRestoreStopHoldsForTest();
    const screen = await drawAsApp(bob);
    expect(screen.text()).toContain(askLine(ask));
    expect(restoreStopped(BOB)).toBe(false);
    expect(bob.store.isReadOnlyCopy()).toBe(false);
    const before = { writes: server.writes.length, logs: JSON.stringify([...server.logs.entries()]) };
    await click(buttonsNamed(screen.page, SHARE_DECLINE)[0]!);
    await settle(20);
    expect({ writes: server.writes.length, logs: JSON.stringify([...server.logs.entries()]) }).toEqual(before);
    expect(bob.store.readOnlyCopyReason()).toBe("restored");
    expect(shown(screen)).toMatchObject({ lines: LINES, status: RESTORED_STATUS });
    expect(screen.text()).not.toContain(askLine(ask));
    expect(screen.text()).not.toContain(SHARE_ANSWER_UNKNOWN);
  });

  it("the same answer in a tab that is not stopped is sent", async () => {
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const { server, bob } = await bobAsked();
    const screen = await drawAsApp(bob);
    const ask = bob.shared.pendingAsks()[0]!;
    const writes = server.writes.length;
    await click(buttonsNamed(screen.page, SHARE_ACCEPT)[0]!);
    await settle(20);
    expect(server.writes.slice(writes)).toEqual([`selfwrap:${ask.vaultId}`]);
  });
});

/**
 * Settings over [who]'s store, with a transport and a session for its flows that count what Settings asks of the server
 * by name and refuse each ask, as the transport's gate refuses it on a stopped copy. The server's private card offers
 * operator recovery, so that the recovery choice asks too.
 */
async function drawSettings(who: Browser) {
  const asked: string[] = [];
  const refused = (what: string) => {
    asked.push(what);
    return Promise.reject(new TypeError("refused"));
  };
  const client = { totpStatus: () => refused("two-step"), fetchStatic: () => refused("downloads") } as unknown as ApiClient;
  const settings = {
    opened: { userId: who.person.userId },
    origin: "https://vault.example.org",
    pins: { pinFor: () => ({ kind: "private", recoveryFp: "ab".repeat(32), origin: "https://vault.example.org" }), refresh: () => refused("pin") },
    wire: { devices: () => refused("devices") },
  } as unknown as SettingsSession;
  openPage().history.replaceState(null, "", "/");
  const drawn = await draw(
    createElement(Settings, { client, account: who.account, store: who.store, policy: null, onPasswordChanged: () => {}, onBackup: () => {}, onCsv: () => {}, email: "alice@example.org", onAccountDeleted: () => {}, settings }),
  );
  await settle(20);
  const page = drawn.page;
  const headings = () => [...page.querySelectorAll("h2")].map((h) => h.textContent ?? "");
  return { asked, page, headings, unmount: drawn.unmount, text: () => page.textContent ?? "" };
}

const DEVICES_LINK = "Get andvari on your other devices →";

describe("Settings of a stopped copy", () => {
  it("draws none of its parts that ask the server, and nothing in their place; the parts that work on the copy alone stay (the same Settings before the stop asks for each)", async () => {
    const server = new FakeSyncServer();
    const cache = await openVaultCache(ALICE);
    const alice = await browser(server, person(ALICE), [], { cache });
    await alice.store.save(null, login("one"));
    await alice.store.sync();
    const before = await drawSettings(alice);
    expect([...before.asked].sort()).toEqual(["devices", "pin", "two-step"]);
    for (const l of [TWO_STEP_CHECK_FAILED, DEVICES_UNAVAILABLE, POSTURE_UNAVAILABLE]) expect(before.text()).toContain(l);
    const headingsBefore = before.headings();
    expect(headingsBefore).toEqual(expect.arrayContaining([TWO_STEP_TITLE, DEVICES_TITLE, POSTURE_TITLE]));
    // The offline copy's card, whose switch would delete a stopped copy with its stop: closed on a stopped copy too.
    const offlineCard = [...before.page.querySelectorAll("h2")].find((h) => h.parentElement?.textContent?.includes(OFFLINE_COPY_ABOUT))?.textContent ?? null;
    expect(offlineCard, "the offline copy's card before the stop").not.toBeNull();
    await click(buttonsNamed(before.page, DEVICES_LINK)[0]!);
    expect(before.asked).toContain("downloads");
    await before.unmount();

    const stopped = await stoppedByMarks(server, alice);
    expect(stopped.store.readOnlyCopyReason()).toBe("restored");
    const screen = await drawSettings(stopped);
    expect(screen.asked).toEqual([]);
    for (const l of [TWO_STEP_CHECK_FAILED, DEVICES_UNAVAILABLE, POSTURE_UNAVAILABLE]) expect(screen.text()).not.toContain(l);
    expect(buttonsNamed(screen.page, DEVICES_LINK)).toEqual([]);
    expect(screen.headings()).toEqual(headingsBefore.filter((h) => ![TWO_STEP_TITLE, DEVICES_TITLE, POSTURE_TITLE, offlineCard].includes(h)));
    await screen.unmount();
  });

  it("after the stop's own course: Settings asks nothing and says nothing of a check that failed", async () => {
    const { alice, server, backup } = await aliceAfterBackup();
    server.restoreTo(backup, RESTORE_JUMP);
    expect(await alice.store.sync().catch((e: unknown) => e)).toBeInstanceOf(ServerCounterJumpedError);
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    const screen = await drawSettings(alice);
    expect(screen.asked).toEqual([]);
    for (const l of [TWO_STEP_CHECK_FAILED, DEVICES_UNAVAILABLE, POSTURE_UNAVAILABLE]) expect(screen.text()).not.toContain(l);
    expect(buttonsNamed(screen.page, DEVICES_LINK)).toEqual([]);
    await screen.unmount();
  });
});
