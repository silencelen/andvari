import { act, createElement, useState } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import type { RecoveryRequestList, RecoveryRequestSummary } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import type { SettingsSession } from "../vault/settingsflow";
import { closePage, draw, openPage, settle } from "./dom.testkit";
import { HOLD_MS } from "./recoveryalert";
import { RecoveryAlert } from "./RecoveryAlert";

/**
 * The alert of a reset request drawn alone, over a session whose reads of the account's list the case counts: a copy
 * stopped after a jump of the server's counter reads the list at the opening only (it runs no sync, so a completed sync
 * never reaches it; if one did, it would still read nothing), and its twin that is not stopped reads again after a sync
 * whose count differs.
 */
const U = "11111111-2222-3333-4444-555555555555";
const A = "AAECAwQFBgcICQoLDA0ODw";
const NOW = Date.now();
const row = (requestId: string): RecoveryRequestSummary => ({
  requestId, state: "holding", createdAt: NOW - 3_600_000, verifiedAt: NOW - 3_000_000, holdEndsAt: NOW - 3_000_000 + HOLD_MS, platform: "android",
});

beforeAll(async () => {
  await initSodium();
  openPage();
});
afterAll(async () => {
  await closePage();
});

/** The alert drawn with [stopped], one request listed at the opening; [sync] raises the count of completed syncs. */
async function drawn(stopped: boolean): Promise<{ reads: () => number; sync: (counted: number) => Promise<void>; unmount: () => Promise<void> }> {
  let reads = 0;
  const wire = {
    recoveryRequests: async (): Promise<RecoveryRequestList> => {
      reads += 1;
      return { rows: [row(A)], unreadable: 0 };
    },
  };
  const settings = { wire, opened: { userId: U } } as unknown as SettingsSession;
  let counted = 1;
  let raise: (() => void) | null = null;
  function Harness() {
    const [syncs, setSyncs] = useState(0);
    raise = () => setSyncs((n) => n + 1);
    return createElement(RecoveryAlert, { settings, userId: U, stopped, mayAsk: () => true, syncs, counted: () => counted });
  }
  const page = await draw(createElement(Harness));
  await settle();
  return {
    reads: () => reads,
    sync: async (c) => {
      counted = c;
      await act(async () => raise!());
      await settle();
    },
    unmount: () => page.unmount(),
  };
}

describe("the alert's reads of the list after a sync", () => {
  it("a stopped copy: a sync whose count differs from the list read reads nothing; only the opening's read was made", async () => {
    const a = await drawn(true);
    try {
      expect(a.reads(), "the opening's read").toBe(1);
      await a.sync(3);
      expect(a.reads(), "a stopped copy reads nothing after a sync").toBe(1);
    } finally {
      await a.unmount();
    }
  });

  it("its twin, not stopped: the same sync reads the list a second time", async () => {
    const a = await drawn(false);
    try {
      expect(a.reads(), "the opening's read").toBe(1);
      await a.sync(3);
      expect(a.reads(), "the count differs: read again").toBe(2);
    } finally {
      await a.unmount();
    }
  });
});
