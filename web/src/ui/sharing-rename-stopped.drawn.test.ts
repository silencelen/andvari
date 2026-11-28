// The Sharing screen's rename of a vault, drawn, where the change was kept from leaving this browser. Kept by the stop of
// a copy after a jump of the server's counter (restorestop.ts), the panel says the stop's own line; kept by any other
// gate, the gate's line. Drawn over a stub of the store whose rename answers the refusal.
import { createElement } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { TrafficStoppedError } from "../api/client";
import { RESTORE_STOP } from "../vault/restorestop";
import type { VaultInfo, VaultStore } from "../vault/store";
import { LOG_NOT_SENT, RESTORED_NOT_ASKED } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { MemberPanel } from "./Sharing";

const OWNER = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const BOB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";

const shared: VaultInfo = { vaultId: V, type: "shared", name: "Family", role: "owner", createdAt: 1 };

/** A store that answers what the panel reads, and whose rename answers [refusal]; anything else answers an empty list. */
function storeRefusing(refusal: Error, renames: string[]): VaultStore {
  const over: Record<string, unknown> = {
    vaults: () => [shared],
    incomingTransfers: () => [],
    sharedLogs: () => null,
    quota: () => null,
    lastSyncAt: 0,
    cacheDurable: false,
    cacheDemoted: false,
    queuedMutationCount: () => 0,
    moveDeleteWaiting: () => false,
    memberRoster: () => ({ rows: [{ userId: OWNER, role: "owner", label: "me", self: true }, { userId: BOB, role: "writer", label: "Bob", self: false }], mayBeIncomplete: false, stale: false, verified: true }),
    movePlan: () => null,
    pendingTransferFor: () => null,
    renameVault: async (vaultId: string, name: string) => {
      renames.push(`${vaultId}:${name}`);
      throw refusal;
    },
  };
  return new Proxy(over, { get: (t, k) => (k in t ? t[k as string] : () => []) }) as unknown as VaultStore;
}

async function drawPanel(store: VaultStore): Promise<Drawn> {
  const screen = await draw(
    createElement(MemberPanel, {
      vault: shared,
      store,
      client: { vaultMembers: async () => [] } as never,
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
  await settle();
  return screen;
}

/** Renames the vault on [screen] to [name] as a person does: Rename, the new name, Save. */
async function rename(screen: Drawn, name: string): Promise<void> {
  await click(buttonNamed(screen.page, "Rename"));
  const input = screen.page.querySelector('input[aria-label="Rename vault"]') as HTMLInputElement;
  await type(input, name);
  await click(buttonNamed(screen.page, "Save"));
  await settle();
}

let screen: Drawn | null = null;
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("the Sharing screen's rename, kept from leaving this browser", () => {
  it("by the stop of a copy after a jump of the server's counter: the stop's own line", async () => {
    const renames: string[] = [];
    screen = await drawPanel(storeRefusing(new TrafficStoppedError(RESTORE_STOP, false), renames));
    await rename(screen, "Garden");
    expect(renames).toEqual([`${V}:Garden`]);
    expect(screen.page.textContent).toContain(RESTORED_NOT_ASKED);
    expect(screen.page.textContent).not.toContain(LOG_NOT_SENT);
  });

  it("by any other gate (the control): the gate's line, not the stop's", async () => {
    const renames: string[] = [];
    screen = await drawPanel(storeRefusing(new TrafficStoppedError("offline", false), renames));
    await rename(screen, "Garden");
    expect(renames).toEqual([`${V}:Garden`]);
    expect(screen.page.textContent).toContain(LOG_NOT_SENT);
    expect(screen.page.textContent).not.toContain(RESTORED_NOT_ASKED);
  });
});
