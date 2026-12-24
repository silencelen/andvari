import { createElement } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it } from "vitest";
import { ApiClient, ApiError } from "../api/client";
import type { VaultStore } from "../vault/store";
import { buttonNamed, click, closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { fmtDay } from "./format";
import { friendlyError, MemberPanel } from "./Sharing";

/**
 * The owner of a shared vault presses "Delete vault…". How long a deleted vault can be restored is the server's own
 * setting, and this page doesn't know it before the deletion. So the question names no day and no period.
 *
 * The note after the deletion names the server's own day, from its answer. That stays, and other tests pin it.
 */
const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const ME = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const DAY_MS = 86_400_000;

/** A word for a day or a period of time. It doesn't look for numbers: the cases compare the texts themselves. */
const NAMES_A_TIME = /\b(hours?|days?|weeks?|months?|until|tomorrow)\b/i;

/** The store as the panel reads it: the vault's owner, and one item for each number in [files], with so many files. */
function fakeStore(files: number[]): VaultStore {
  const known = {
    memberRoster: () => ({ rows: [{ userId: ME, role: "owner", label: null, self: true }], mayBeIncomplete: false, stale: false }),
    sharedLogs: () => ({ contacts: { list: () => [] }, logs: { verifiedState: () => null, refusedOffer: () => null, dismissRefusedOffer: () => {} } }),
    pendingTransferFor: () => null,
    moveDeleteWaiting: () => false,
    movePlan: () => null,
    heldChangeFor: () => null,
    list: () => files.map((n, i) => ({ itemId: `item-${i}`, vaultId: V, doc: { attachments: Array.from({ length: n }, () => ({})) } })),
  };
  // Every other question the panel's parts ask of the store has no answer here.
  return new Proxy(known, { get: (t, k) => (k in t ? t[k as keyof typeof t] : () => null) }) as unknown as VaultStore;
}

describe("the question before a shared vault is deleted", () => {
  let drawn: Drawn | null = null;
  beforeAll(() => {
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });
  afterEach(async () => {
    await drawn?.unmount();
    drawn = null;
  });

  /** The panel with its question open. */
  async function asked(files: number[]): Promise<HTMLElement> {
    drawn = await draw(
      createElement(MemberPanel, {
        vault: { vaultId: V, type: "shared", name: "Family", role: "owner" },
        store: fakeStore(files),
        client: { vaultMembers: async () => [] } as unknown as ApiClient,
        onChanged: () => {},
        onBackup: () => {},
        copying: null,
        setCopying: () => {},
        copiedNote: "",
        setCopiedNote: () => {},
        onDeletedNote: () => {},
        onMovedNote: () => {},
      }),
    );
    await click(buttonNamed(drawn.page, "Delete vault…"));
    return drawn.page;
  }

  /** The text of the smallest part of the page that begins with [start]. */
  function part(page: HTMLElement, start: string): string {
    const texts = [...page.querySelectorAll("p, div")].map((e) => (e.textContent ?? "").trim()).filter((t) => t.startsWith(start));
    expect(texts.length, `rig: the page has a part that begins with "${start}"`).toBeGreaterThan(0);
    return texts.reduce((a, b) => (b.length < a.length ? b : a));
  }

  it("names no day and no period, because only the server knows how long the vault can be restored", async () => {
    const question = part(await asked([2, 0, 0]), "This removes the vault from everyone's andvari now.");
    expect(question, "the question promises no time for a restore").not.toMatch(NAMES_A_TIME);
    expect(question, "the question names no day that this page worked out itself").not.toContain(fmtDay(Date.now() + 7 * DAY_MS));
    expect(question).toBe(
      "This removes the vault from everyone's andvari now. You may be able to restore it for a while, depending on this server's settings. " +
        "After that, the server erases the vault's 3 items and 2 attachments for good. Want to keep some of these?",
    );
  });

  it("counts one item without attachments as one item", async () => {
    const question = part(await asked([0]), "This removes the vault from everyone's andvari now.");
    expect(question).toContain("the server erases the vault's 1 item for good. Want to keep some of these?");
  });

  it("still says that a deletion can't take back copies, and that the backups are the operator's", async () => {
    const line = part(await asked([0]), "Deleting can't take back what people already saw:");
    expect(line, "rig: the line about the copies stays").toContain("anyone who had access may have kept copies of items or the vault key,");
    expect(line, "rig: the line says what helps").toContain("If a password really matters, change it at the website too.");
    expect(line, "the line promises no time for the server's backups").not.toMatch(NAMES_A_TIME);
    expect(line).toContain("and this server's backups may hold the vault for as long as its operator keeps them.");
  });

  it("the refusal for a vault that was deleted promises no days either", () => {
    const line = friendlyError(new ApiError(410, "vault_deleted", "gone"));
    expect(line, "rig: the refusal says what happened").toContain("This vault was deleted.");
    expect(line, "the refusal promises no time for a restore").not.toMatch(NAMES_A_TIME);
    expect(line).toBe("This vault was deleted. If you want it back, restore it now: this server erases deleted vaults after a while.");
  });
});
