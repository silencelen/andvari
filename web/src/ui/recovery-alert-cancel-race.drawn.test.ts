import { createElement, useState } from "react";
import { act } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import type { RecoveryRequestList, RecoveryRequestSummary } from "../api/wire";
import { signKeypairFromSeed } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { SettingsSession } from "../vault/settingsflow";
import { RECOVERY_ALERT_CANCEL } from "./copy";
import { buttonsNamed, click, closePage, draw, openPage, settle } from "./dom.testkit";
import { HOLD_MS } from "./recoveryalert";
import { RecoveryAlert } from "./RecoveryAlert";

/**
 * The alert of a reset request drawn alone, over a session whose reads of the account's list the case answers by hand:
 * a read that follows a sync and is still on its way when a Cancel begins does not put back, when it lands, a request the
 * Cancel's own read of the list no longer holds.
 */
const A = "AAECAwQFBgcICQoLDA0ODw";
const B = "EBESExQVFhcYGRobHB0eHw";
const NOW = Date.now();
const row = (requestId: string): RecoveryRequestSummary => ({
  requestId, state: "holding", createdAt: NOW - 3_600_000, verifiedAt: NOW - 3_000_000, holdEndsAt: NOW - 3_000_000 + HOLD_MS, platform: "android",
});

/** A read of the list the case answers when it chooses. */
interface Held {
  answer(list: RecoveryRequestSummary[]): void;
}

beforeAll(async () => {
  await initSodium();
  openPage();
});
afterAll(async () => {
  await closePage();
});

describe("a read of the list after a sync, still on its way when a Cancel begins", () => {
  it("lands after the Cancel's own read of the list and is dropped: the request the Cancel removed is not put back", async () => {
    const held: Held[] = [];
    const vetoes: string[] = [];
    const wire = {
      recoveryRequests: () =>
        new Promise<RecoveryRequestList>((resolve) => {
          held.push({ answer: (rows) => resolve({ rows, unreadable: 0 }) });
        }),
      vetoRecoveryRequest: async (requestId: string) => {
        vetoes.push(requestId);
      },
    };
    const settings = { wire, opened: { userId: "11111111-2222-3333-4444-555555555555", signing: signKeypairFromSeed(new Uint8Array(32).fill(7)) } } as unknown as SettingsSession;
    let counted = 2;
    let sync: (() => void) | null = null;
    function Harness() {
      const [syncs, setSyncs] = useState(0);
      sync = () => setSyncs((n) => n + 1);
      return createElement(RecoveryAlert, { settings, userId: "11111111-2222-3333-4444-555555555555", stopped: false, mayAsk: () => true, syncs, counted: () => counted });
    }
    const app = await draw(createElement(Harness));
    try {
      const rows = () => [...app.page.querySelectorAll('[data-testid="recovery-alert-row"]')].length;
      // The opening's read: A and B.
      expect(held.length).toBe(1);
      await act(async () => held[0]!.answer([row(A), row(B)]));
      await settle();
      expect(rows()).toBe(2);

      // A sync whose count differs: its read is held unanswered.
      counted = 3;
      await act(async () => sync!());
      await settle();
      expect(held.length, "the read after the sync").toBe(2);

      // Cancel of A: the veto, then the Cancel's own read of the list, which answers B alone.
      await click(buttonsNamed(app.page, RECOVERY_ALERT_CANCEL)[0]!);
      await settle();
      expect(vetoes).toEqual([A]);
      expect(held.length, "the Cancel's read of the list").toBe(3);
      await act(async () => held[2]!.answer([row(B)]));
      await settle();
      expect(rows(), "after the Cancel").toBe(1);

      // The held read lands last, with A and B.
      await act(async () => held[1]!.answer([row(A), row(B)]));
      await settle();
      expect(rows(), "one row: B").toBe(1);
      // The row that stays is B's: its Cancel sends B's veto.
      await click(buttonsNamed(app.page, RECOVERY_ALERT_CANCEL)[0]!);
      await settle();
      expect(vetoes).toEqual([A, B]);
    } finally {
      await app.unmount();
    }
  });

  it("no read starts while a Cancel runs: a sync whose count differs, while the veto waits, reads nothing; the next one after it reads again", async () => {
    const held: Held[] = [];
    let veto: (() => void) | null = null;
    const wire = {
      recoveryRequests: () =>
        new Promise<RecoveryRequestList>((resolve) => {
          held.push({ answer: (rows) => resolve({ rows, unreadable: 0 }) });
        }),
      vetoRecoveryRequest: () =>
        new Promise<void>((resolve) => {
          veto = resolve;
        }),
    };
    const settings = { wire, opened: { userId: "11111111-2222-3333-4444-555555555555", signing: signKeypairFromSeed(new Uint8Array(32).fill(7)) } } as unknown as SettingsSession;
    let counted = 2;
    let sync: (() => void) | null = null;
    function Harness() {
      const [syncs, setSyncs] = useState(0);
      sync = () => setSyncs((n) => n + 1);
      return createElement(RecoveryAlert, { settings, userId: "11111111-2222-3333-4444-555555555555", stopped: false, mayAsk: () => true, syncs, counted: () => counted });
    }
    const app = await draw(createElement(Harness));
    try {
      await act(async () => held[0]!.answer([row(A), row(B)]));
      await settle();
      await click(buttonsNamed(app.page, RECOVERY_ALERT_CANCEL)[0]!);
      await settle();
      expect(veto, "the veto waits").not.toBeNull();
      counted = 3;
      await act(async () => sync!());
      await settle();
      expect(held.length, "no read while the Cancel runs").toBe(1);
      await act(async () => veto!());
      await settle();
      expect(held.length, "the Cancel's own read of the list").toBe(2);
      await act(async () => held[1]!.answer([row(B)]));
      await settle();
      counted = 4;
      await act(async () => sync!());
      await settle();
      expect(held.length, "a sync after the Cancel whose count differs reads again").toBe(3);
    } finally {
      await app.unmount();
    }
  });
});

describe("a request the server already answered, drawn", () => {
  it("its row draws the answered line, byte for byte", async () => {
    const C = "ICEiIyQlJicoKSorLC0uLw";
    const answered: RecoveryRequestSummary = {
      requestId: C, state: "ready", createdAt: NOW - HOLD_MS - 3_600_000, verifiedAt: NOW - HOLD_MS - 3_000_000, holdEndsAt: NOW - 3_000_000, platform: "android",
    };
    const wire = {
      recoveryRequests: async (): Promise<RecoveryRequestList> => ({ rows: [answered], unreadable: 0 }),
      vetoRecoveryRequest: async () => {},
    };
    const settings = { wire, opened: { userId: "11111111-2222-3333-4444-666666666666", signing: signKeypairFromSeed(new Uint8Array(32).fill(9)) } } as unknown as SettingsSession;
    const app = await draw(createElement(RecoveryAlert, { settings, userId: "11111111-2222-3333-4444-666666666666", stopped: false, mayAsk: () => true, syncs: 0, counted: () => 1 }));
    try {
      await settle();
      const rows = [...app.page.querySelectorAll('[data-testid="recovery-alert-row"]')];
      expect(rows.length).toBe(1);
      const lines = [...rows[0]!.querySelectorAll("p")].map((p) => p.textContent);
      expect(lines).toContain("The server's admin has already answered this request, so whoever made it may already be able to open your vault. If it wasn't you, change your master password now, move what matters to a new account, and tell the admin.");
    } finally {
      await app.unmount();
    }
  });
});
