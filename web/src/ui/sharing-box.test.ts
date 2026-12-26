// A shared vault's page is one box: the vault's name is the box's heading in the serif, with the owner's quiet Rename
// link at the heading row's right end; the members, and the owner's controls or a member's Leave, follow in the same box;
// "Back to vaults" stands above the box as the page's back link, in no box of its own.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { VaultInfo, VaultStore } from "../vault/store";
import { MemberPanel, MemberRosterPanel } from "./Sharing";

const src = (p: string): string => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf8");
const OWNER = "u-owner";
const BOB = "u-bob";

function storeFor(vault: VaultInfo): VaultStore {
  return new Proxy(
    {
      moveDeleteWaiting: () => false,
      memberRoster: () => ({ rows: [{ userId: OWNER, role: "owner", label: "me", self: true }, { userId: BOB, role: "writer", label: "Bob", self: false }], mayBeIncomplete: false, stale: false, verified: true }),
      movePlan: () => null,
      vaults: () => [vault],
      sharedLogs: () => null,
      pendingTransferFor: () => null,
    } as Record<string, unknown>,
    { get: (t, k) => (k in t ? t[k as string] : () => []) },
  ) as unknown as VaultStore;
}

const sheets = (html: string): number => html.split('class="sheet"').length - 1;

describe("the owner's page", () => {
  const vault: VaultInfo = { vaultId: "v-garden", type: "shared", name: "Garden", role: "owner", createdAt: 1 };
  const html = renderToStaticMarkup(
    createElement(MemberPanel, {
      vault, store: storeFor(vault), client: { listVaultMembers: async () => [] } as never, onChanged: () => {}, onBackup: () => {},
      copying: null, setCopying: () => {}, copiedNote: "", setCopiedNote: () => {}, onDeletedNote: () => {}, onMovedNote: () => {},
    }),
  );

  it("is one box whose heading row is the vault's name, then Rename", () => {
    expect(sheets(html)).toBe(1);
    expect(html.startsWith('<div class="sheet"><div class="vault-head"><h2>Garden</h2><button type="button" class="link">Rename</button></div>'), html.slice(0, 200)).toBe(true);
  });

  it("the heading is the name alone", () => {
    expect(html).not.toContain("members</h2>");
    expect(html).not.toContain("“Garden”");
  });

  it("the members and Delete vault… follow in the same box", () => {
    expect(html.indexOf("Bob")).toBeGreaterThan(html.indexOf("</h2>"));
    expect(html).toContain("Delete vault…");
  });
});

describe("a member's page", () => {
  const vault: VaultInfo = { vaultId: "v-garden", type: "shared", name: "Garden", role: "writer", createdAt: 1 };
  const html = renderToStaticMarkup(
    createElement(MemberRosterPanel, { vault, store: storeFor(vault), client: { listVaultMembers: async () => [] } as never }, createElement("button", { type: "button" }, "Leave")),
  );

  it("is one box whose heading is the vault's name, with no Rename", () => {
    expect(sheets(html)).toBe(1);
    expect(html.startsWith('<div class="sheet"><div class="vault-head"><h2>Garden</h2></div>'), html.slice(0, 200)).toBe(true);
    expect(html).not.toContain(">Rename<");
  });

  it("Leave stands at the foot of the same box, after the members", () => {
    const leave = html.indexOf(">Leave<");
    expect(leave).toBeGreaterThan(html.indexOf("Bob"));
    expect(html.slice(0, leave)).toContain('<div class="actions" style="margin-top:18px"><div class="spacer"></div>');
  });
});

describe("the page around the box", () => {
  const sharing = src("./Sharing.tsx");
  const open = sharing.slice(sharing.indexOf("{settingsVault && settingsContent !== null ? ("), sharing.indexOf('needsServer("layer"'));

  it("Back to vaults stands above the box, in no box of its own", () => {
    expect(open).toMatch(/<div className="page-back">\s*<BackLink label="Back to vaults" onClick=\{onCloseSettings\} \/>\s*<\/div>/);
    expect(open).not.toContain('className="sheet"');
    expect(open, "the name is drawn once, in the box").not.toContain("<h2");
  });

  it("a member's Leave is passed into the members box, not a box of its own", () => {
    const from = sharing.indexOf("<MemberRosterPanel key=");
    const to = sharing.indexOf("</MemberRosterPanel>", from);
    expect(from, "the members box is drawn once").toBeGreaterThan(sharing.indexOf('needsServer("layer"'));
    expect(sharing.indexOf("<MemberRosterPanel key=", from + 1), "and only once").toBe(-1);
    const roster = sharing.slice(from, to + "</MemberRosterPanel>".length);
    expect(roster).toMatch(/^<MemberRosterPanel [^>]*>\s*<LeaveControl [^>]*\/>\s*<\/MemberRosterPanel>$/);
  });

  it("the heading row: the name takes the row, Rename keeps its width at the row's end", () => {
    const css = src("./styles.css").replace(/\/\*[\s\S]*?\*\//g, "");
    expect(css).toContain(".page-back { margin-top: 16px; }");
    expect(css).toContain(".vault-head { display: flex; align-items: baseline; gap: 12px; margin: 0 0 4px; }");
    expect(css).toContain(".vault-head h2 { flex: 1; min-width: 0; margin: 0; overflow-wrap: anywhere; }");
    expect(css).toContain(".vault-head .link { flex: none; }");
  });
});
