// The Sharing screen's presses for handing a vault to a new owner, drawn over a stub of the store that records what
// each press calls: the member's card (Become the owner, Decline) and the owner's side (confirm an offer, Cancel offer).
import { createElement } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { IncomingTransfer, VaultInfo, VaultStore } from "../vault/store";
import { fill, OFFER_IN_ACCEPT, OFFER_IN_DECLINE, OFFER_IN_TITLE, OWNERSHIP_OFFER_ASK } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { MemberPanel, Sharing } from "./Sharing";

const OWNER = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const BOB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const OFFER = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";

const shared: VaultInfo = { vaultId: V, type: "shared", name: "Family", role: "owner", createdAt: 1 };
const offerIn: IncomingTransfer = { vaultId: V, vaultName: "Family", offerId: OFFER, seq: 3, expiresAt: Date.UTC(2026, 11, 20) };

/** A store that answers what the screens read, [over] on top, and records every call of a transfer into [calls]. */
function stubStore(calls: string[], over: Record<string, unknown>): VaultStore {
  const base: Record<string, unknown> = {
    vaults: () => [],
    incomingTransfers: () => [],
    sharedLogs: () => null,
    quota: () => null,
    lastSyncAt: 0,
    cacheDurable: false,
    cacheDemoted: false,
    queuedMutationCount: () => 0,
    moveDeleteWaiting: () => false,
    memberRoster: () => null,
    movePlan: () => null,
    pendingTransferFor: () => null,
    acceptTransfer: async (v: string, o: string) => void calls.push(`accept:${v}:${o}`),
    cancelTransfer: async (v: string) => void calls.push(`cancel:${v}`),
    offerTransfer: async (v: string, to: string) => void calls.push(`offer:${v}:${to}`),
    ...over,
  };
  return new Proxy(base, { get: (t, k) => (k in t ? t[k as string] : () => []) }) as unknown as VaultStore;
}

const client = { vaultMembers: async () => [] } as never;
const roster = { rows: [{ userId: OWNER, role: "owner", label: "me", self: true }, { userId: BOB, role: "writer", label: "Bob", self: false }], mayBeIncomplete: false, stale: false, verified: true };

let screen: Drawn | null = null;
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

async function drawSharing(store: VaultStore): Promise<Drawn> {
  const s = await draw(createElement(Sharing, { account: {} as never, store, client, onSynced: () => {}, onBackup: () => {}, settingsVaultId: null, onOpenSettings: () => {}, onCloseSettings: () => {} }));
  await settle();
  return s;
}

async function drawPanel(store: VaultStore): Promise<Drawn> {
  const s = await draw(
    createElement(MemberPanel, {
      vault: shared,
      store,
      client,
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
  return s;
}

describe("the Sharing screen, handing a vault to a new owner", () => {
  it("the member's card names the vault; Become the owner accepts that offer, Decline cancels it", async () => {
    const calls: string[] = [];
    screen = await drawSharing(stubStore(calls, { incomingTransfers: () => [offerIn] }));
    expect(screen.page.textContent).toContain(fill(OFFER_IN_TITLE, "Family"));
    await click(buttonNamed(screen.page, OFFER_IN_ACCEPT));
    expect(calls).toEqual([`accept:${V}:${OFFER}`]);
    // A press that went through leaves the card waiting for the list to redraw, so Decline is pressed on a fresh card.
    await screen.unmount();
    screen = await drawSharing(stubStore(calls, { incomingTransfers: () => [offerIn] }));
    await click(buttonNamed(screen.page, OFFER_IN_DECLINE));
    expect(calls).toEqual([`accept:${V}:${OFFER}`, `cancel:${V}`]);
  });

  it("the owner picks a member and confirms the offer; with an offer open, Cancel offer cancels it", async () => {
    const calls: string[] = [];
    screen = await drawPanel(stubStore(calls, { memberRoster: () => roster }));
    const pick = screen.page.querySelector('select[aria-label="Make someone else the owner"]') as HTMLSelectElement;
    const { act } = await import("react");
    await act(async () => {
      const set = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(pick), "value")?.set;
      set?.call(pick, BOB);
      pick.dispatchEvent(new (pick.ownerDocument.defaultView as unknown as { Event: typeof Event }).Event("change", { bubbles: true }));
    });
    await click(buttonNamed(screen.page, "Transfer ownership…"));
    await click(buttonNamed(screen.page, fill(OWNERSHIP_OFFER_ASK, "Bob")));
    expect(calls).toEqual([`offer:${V}:${BOB}`]);
    await screen.unmount();

    const open = { toUserId: BOB, offerId: OFFER, proof: "", expiresAt: Date.UTC(2026, 11, 20), seq: 0 };
    screen = await drawPanel(stubStore(calls, { memberRoster: () => roster, pendingTransferFor: () => open }));
    await click(buttonNamed(screen.page, "Cancel offer"));
    expect(calls).toEqual([`offer:${V}:${BOB}`, `cancel:${V}`]);
  });
});
