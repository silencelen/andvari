import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { openVaultCache, vaultDbName } from "../vault/idbcache";
import { markRestoreStop, restoreStopped } from "../vault/restorestop";
import { ApiClient } from "../api/client";
import { endRestoreStopAtSignOut } from "./opensession";
import { loadSession, saveSession } from "./session";
import { revokeForSignOut } from "./tabsession";
import { RESTORED_KEEP_SAVES, UNSENT_SEND_FIRST_UNLOCK, unsentLine } from "./copy";
import { buttonNamed, click, closePage, draw, openPage } from "./dom.testkit";
import { markAt, webStorage } from "./restorestop.testkit";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SIGN_OUT_QUESTION, SignOutLink, signOutAsk } from "./SignOutLink";

/**
 * The sign-out of a browser whose copy stopped after a jump of the server's counter (vault/restorestop.ts) asks about
 * the backup file first (decided on 24 November 2026): its text begins with the line that says how to keep what only
 * this device may hold, then the sign-out's own question and the line of changes not sent. It does not say how to send
 * those changes first: a stopped copy never sends them. Everything else of the two-step sign-out stays.
 */
const U = "11111111-1111-4111-8111-111111111111";

beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
});
afterEach(() => {
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

describe("the sign-out ask of a stopped copy", () => {
  it("begins with the backup file's line, then the question and the unsent line, and holds no send-first line", async () => {
    const ask = await signOutAsk(U, { unsent: async () => 2, durable: async () => true, stopped: async () => true }, UNSENT_SEND_FIRST_UNLOCK);
    expect(ask).toEqual({ text: [RESTORED_KEEP_SAVES, SIGN_OUT_QUESTION, unsentLine(2)].join(" "), unsent: 2 });
    expect(ask!.text).not.toContain(UNSENT_SEND_FIRST_UNLOCK);
  });

  it("with no unsent change but the copy there: the backup file's line and the question", async () => {
    const ask = await signOutAsk(U, { unsent: async () => 0, durable: async () => true, stopped: async () => true }, UNSENT_SEND_FIRST_UNLOCK);
    expect(ask).toEqual({ text: [RESTORED_KEEP_SAVES, SIGN_OUT_QUESTION].join(" "), unsent: 0 });
  });

  it("an account that is not stopped asks as before: the question, the unsent line and the send-first line", async () => {
    const ask = await signOutAsk(U, { unsent: async () => 2, durable: async () => true, stopped: async () => false }, UNSENT_SEND_FIRST_UNLOCK);
    expect(ask).toEqual({ text: [SIGN_OUT_QUESTION, unsentLine(2), UNSENT_SEND_FIRST_UNLOCK].join(" "), unsent: 2 });
  });

  it("neither a change nor a copy: one click, as before, stopped or not", async () => {
    for (const stopped of [true, false]) expect(await signOutAsk(U, { unsent: async () => 0, durable: async () => false, stopped: async () => stopped })).toBeNull();
  });

  it("a probe of the stop that fails is not taken as a stop", async () => {
    const ask = await signOutAsk(U, { unsent: async () => 1, durable: async () => true, stopped: async () => { throw new Error("no"); } }, UNSENT_SEND_FIRST_UNLOCK);
    expect(ask!.text.startsWith(SIGN_OUT_QUESTION)).toBe(true);
  });

  it("the default probe reads the localStorage mark", async () => {
    const before = await signOutAsk(U, { unsent: async () => 1, durable: async () => true }, UNSENT_SEND_FIRST_UNLOCK);
    expect(before!.text.startsWith(SIGN_OUT_QUESTION)).toBe(true);
    markRestoreStop(U, markAt(10));
    const after = await signOutAsk(U, { unsent: async () => 1, durable: async () => true }, UNSENT_SEND_FIRST_UNLOCK);
    expect(after!.text.startsWith(RESTORED_KEEP_SAVES)).toBe(true);
    expect(after!.text).not.toContain(UNSENT_SEND_FIRST_UNLOCK);
  });

  it("the default probe reads the copy's own mark (the localStorage mark lost), and makes no copy where there is none", async () => {
    const none = await signOutAsk(U, { unsent: async () => 1, durable: async () => false }, UNSENT_SEND_FIRST_UNLOCK);
    expect(none!.text.startsWith(SIGN_OUT_QUESTION)).toBe(true);
    expect((await indexedDB.databases()).map((d) => d.name)).not.toContain(vaultDbName(U));
    const cache = await openVaultCache(U);
    expect(await cache.setRestoreStop(markAt(10))).toBe(true);
    cache.close();
    const ask = await signOutAsk(U, { unsent: async () => 1, durable: async () => true }, UNSENT_SEND_FIRST_UNLOCK);
    expect(ask!.text.startsWith(RESTORED_KEEP_SAVES)).toBe(true);
  });

  it("drawn: the armed sign-out of a stopped account shows the ask and gives it to the live region; the second click signs out", async () => {
    markRestoreStop(U, markAt(10));
    const cache = await openVaultCache(U);
    await cache.applyPull((b) => {
      b.setCursor(10);
      b.setLastSyncAt(1); // a copy that synced is there
    });
    cache.close();
    openPage();
    let signedOut = 0;
    const d = await draw(createElement(SignOutLink, { userId: U, onSignOut: () => void signedOut++, sendFirst: UNSENT_SEND_FIRST_UNLOCK }));
    try {
      await click(buttonNamed(d.page, SIGN_OUT_LABEL));
      await vi.waitFor(() => expect(d.page.querySelector(".msg")?.textContent ?? "").toContain(RESTORED_KEEP_SAVES), { timeout: 5_000, interval: 10 });
      const shown = d.page.querySelector(".msg")!.textContent ?? "";
      expect(shown.startsWith(RESTORED_KEEP_SAVES)).toBe(true);
      expect(shown).not.toContain(UNSENT_SEND_FIRST_UNLOCK);
      const live = [...d.page.querySelectorAll("[aria-live]")].map((e) => e.textContent ?? "");
      expect(live.some((t) => t.startsWith(RESTORED_KEEP_SAVES))).toBe(true);
      expect(signedOut).toBe(0);
      await click(buttonNamed(d.page, SIGN_OUT_ARMED_LABEL));
      // The second click reads the copy's state again before it signs out, so its effect is waited for like the first's.
      await vi.waitFor(() => expect(signedOut).toBe(1), { timeout: 5_000, interval: 10 });
    } finally {
      await d.unmount();
    }
  });
});

describe("the sign-out from the first screen's record of a stopped copy (no pair)", () => {
  it("posts nothing, and the stop ends at the person's sign-out (the same sign-out with a pair posts the logout)", async () => {
    const posts: string[] = [];
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      posts.push(`${init?.method ?? "GET"} ${url}`);
      return new Response("{}", { status: 200, headers: { "Content-Type": "application/json" } });
    });
    markRestoreStop(U, markAt(10));
    // The record the first screen's way into a stopped copy writes: the account, no tokens.
    saveSession({ baseUrl: "https://vault.example.org", userId: U, personalVaultId: "p", email: "alice@example.org", tokens: null });
    const client = new ApiClient("https://vault.example.org");
    expect(client.getTokens()).toBeNull();
    expect(await revokeForSignOut(client, null)).toBe(true);
    expect(posts).toEqual([]);
    expect(endRestoreStopAtSignOut(loadSession()?.userId ?? null, "user")).toBe(true);
    expect(restoreStopped(U)).toBe(false);

    // Control: a client that holds a pair posts its logout.
    const paired = new ApiClient("https://vault.example.org");
    paired.setTokens({ accessToken: "a", refreshToken: "r" });
    await revokeForSignOut(paired, null);
    expect(posts.some((p) => p.startsWith("POST ") && p.includes("/logout"))).toBe(true);
  });
});
