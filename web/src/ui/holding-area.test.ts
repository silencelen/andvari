import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { VaultStore } from "../vault/store";
import * as C from "./copy";
import { REMOVE_FROM_THIS_DEVICE } from "./copy";
import { fmtDay } from "./format";
import { RecentlyRemoved } from "./Sharing";
import { noticeBody } from "./Vault";

/**
 * Design §3.8, spec 02 §10.6: what the holding area tells the person names the day the copy leaves this device (30 days
 * from the verification), never the vault's purge time; and every held copy offers "Remove from this device".
 */

const DAY = 86_400_000;
const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";

function storeWith(h: { reason: string; verified: boolean; purgeAt?: number; expungeAt: number }): VaultStore {
  return {
    heldVaults: () => [{ vaultId: V, name: "Family", itemCount: 0, canCopyOut: false, ...h }],
  } as unknown as VaultStore;
}

describe("the holding area's words", () => {
  const purgeAt = Date.UTC(2026, 10, 20, 12);
  const expungeAt = Date.UTC(2026, 11, 13, 12);

  it("a deleted vault's line names the day its copy leaves, not the purge", () => {
    const html = renderToStaticMarkup(createElement(RecentlyRemoved, { store: storeWith({ reason: "deleted", verified: true, purgeAt, expungeAt }), hide: [] }));
    expect(html).toContain(`kept sealed until ${fmtDay(expungeAt)}`);
    expect(html).not.toContain(fmtDay(purgeAt));
    expect(html).toContain(REMOVE_FROM_THIS_DEVICE);
  });

  it("the notice after a verified delete names the same day", () => {
    const { body } = noticeBody({ id: "n", vaultId: V, vaultName: "Family", kind: "deleted", purgeAt, keptUntil: expungeAt });
    expect(body).toContain(fmtDay(expungeAt));
    expect(body).not.toContain(fmtDay(purgeAt));
  });

  it("every other reason's line names its own day too", () => {
    for (const reason of ["left", "removed"]) {
      const html = renderToStaticMarkup(createElement(RecentlyRemoved, { store: storeWith({ reason, verified: true, expungeAt: expungeAt + DAY }), hide: [] }));
      expect(html).toContain(fmtDay(expungeAt + DAY));
    }
  });
});

/** The intro as the web holds it; read through the module so that a missing key reads as a failed case. */
const introText = (): string => (C as Record<string, unknown>).HELD_INTRO as string;

/** [s] as the drawn markup holds a text node: the five characters React escapes. */
const asText = (s: string): string => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#x27;");

describe("the intro of \"Recently removed\" (decided on 24 November 2026)", () => {
  const expungeAt = Date.UTC(2026, 11, 13, 12);
  const html = (): string => renderToStaticMarkup(createElement(RecentlyRemoved, { store: storeWith({ reason: "removed", verified: true, expungeAt }), hide: [] }));

  it("the owner's words, word for word", () => {
    expect(introText()).toBe(
      "Vaults this account lost access to. A sealed copy is kept on this device for a while in case of a mistake. If the vault is restored, or you are added again and accept, its items come back with your unsynced edits; an item deleted or moved in the vault meanwhile can stay out.",
    );
  });

  it("the paragraph under the heading is the constant's whole text, and the old words are drawn nowhere", () => {
    const drawn = /<h2>Recently removed<\/h2><p[^>]*>([^<]*)<\/p>/.exec(html())?.[1];
    expect(drawn).toBe(asText(introText()));
    for (const old of ["comes back on its own", "re-added", "everything (including", "in case of a mistake —"]) expect(html(), old).not.toContain(asText(old));
  });
});
