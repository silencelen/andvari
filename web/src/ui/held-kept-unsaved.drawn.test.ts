// "Recently removed" and the items set aside, for a copy that holds changes not saved elsewhere. Such a copy is not
// removed at its date, so its row names no date: it draws the line HELD_KEPT_UNSAVED in place of the "kept until" line.
// A copy with nothing unsaved keeps its line and its date as before. Drawn over a stub of the store.
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { VaultStore } from "../vault/store";
import * as C from "./copy";
import { fill, ITEMS_SET_ASIDE_LINE } from "./copy";
import { fmtDay } from "./format";
import { ItemsSetAside, RecentlyRemoved } from "./Sharing";

const DAY = 86_400_000;
const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const expungeAt = Date.UTC(2026, 11, 13, 12);

/** The line as the web holds it; read through the module so that a missing key reads as a failed case. */
const keptUnsaved = (): string => {
  const line = (C as Record<string, unknown>).HELD_KEPT_UNSAVED;
  expect(typeof line, "HELD_KEPT_UNSAVED").toBe("string");
  return line as string;
};

/** [s] as the drawn markup holds a text node: the five characters React escapes. */
const asText = (s: string): string => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#x27;");

type Row = { vaultId: string; name: string; reason: string; verified: boolean; byMe: boolean; expungeAt: number; itemCount: number; canCopyOut: boolean; addedAgain: boolean; invitationName?: string; keepsUnsaved?: boolean };

const row = (r: Partial<Row> = {}): Row => ({ vaultId: V, name: "(vault)", reason: "removed", verified: true, byMe: false, expungeAt, itemCount: 1, canCopyOut: true, addedAgain: false, ...r });

const drawHeld = (...rows: Row[]): string => renderToStaticMarkup(createElement(RecentlyRemoved, { store: { heldVaults: () => rows } as unknown as VaultStore, hide: [] }));

type SetRow = { vaultId: string; name: string; personal: boolean; itemCount: number; expungeAt: number; canCopyOut: boolean; keepsUnsaved?: boolean };

const drawSetAside = (...rows: SetRow[]): string => renderToStaticMarkup(createElement(ItemsSetAside, { store: { itemsSetAside: () => rows } as unknown as VaultStore }));

describe("a held copy with unsaved changes names no date", () => {
  it("each kind of held row: with unsaved changes the line is HELD_KEPT_UNSAVED and no day is drawn; without, its day as before", () => {
    const kinds: Partial<Row>[] = [
      { reason: "removed", verified: true },
      { reason: "removed", verified: false },
      { reason: "left", verified: true },
      { reason: "deleted", verified: true },
      { reason: "deleted", verified: true, byMe: true },
      { addedAgain: true, invitationName: "Family", canCopyOut: false },
    ];
    for (const k of kinds) {
      const kept = drawHeld(row({ ...k, keepsUnsaved: true }));
      expect(kept, JSON.stringify(k)).toContain(asText(keptUnsaved()));
      expect(kept, JSON.stringify(k)).not.toContain(fmtDay(expungeAt));
      const plain = drawHeld(row({ ...k, keepsUnsaved: false }));
      expect(plain, JSON.stringify(k)).toContain(fmtDay(expungeAt));
      expect(plain, JSON.stringify(k)).not.toContain(asText(keptUnsaved()));
    }
  });

  it("two rows side by side: only the one without unsaved changes names its day", () => {
    const other = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
    const later = expungeAt + 3 * DAY;
    const html = drawHeld(row({ keepsUnsaved: true }), row({ vaultId: other, name: "Work", expungeAt: later }));
    const rows = html.split('<div class="field"').slice(1);
    expect(rows).toHaveLength(2);
    expect(rows[0]).toContain(asText(keptUnsaved()));
    expect(rows[0]).not.toContain(fmtDay(expungeAt));
    expect(rows[1]).toContain(asText(`access removed · kept until ${fmtDay(later)}`));
  });

  it("items set aside: with unsaved changes the line is HELD_KEPT_UNSAVED and no day; without, their line and day as before", () => {
    const set = (keepsUnsaved: boolean): SetRow => ({ vaultId: V, name: "Family", personal: false, itemCount: 2, expungeAt, canCopyOut: true, keepsUnsaved });
    const kept = drawSetAside(set(true));
    expect(kept).toContain(asText(keptUnsaved()));
    expect(kept).not.toContain(fmtDay(expungeAt));
    const plain = drawSetAside(set(false));
    expect(plain).toContain(asText(fill(ITEMS_SET_ASIDE_LINE, "2 items", fmtDay(expungeAt))));
    expect(plain).not.toContain(asText(keptUnsaved()));
  });
});
