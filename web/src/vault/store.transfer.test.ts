// Handing a vault to a new owner, through the real VaultStore, SharedLogSession and VaultLogStore against the shared
// fake server: the owner's offer (14 days) and its cancel, the member's accept and its refusals, and the member's
// decline, which the owner is told of.
import "fake-indexeddb/auto";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, contact, FakeSyncServer, freshDb, person } from "./fakesyncserver.testkit";

const DAY = 86_400_000;

/** Alice owns "Family" with bob as a writer, who has taken the invitation; both browsers are synced. */
async function family() {
  freshDb();
  const server = new FakeSyncServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")]);
  const old = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(old, BOB, "writer");
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await alice.store.sync();
  return { server, alice, bob, old };
}

/** Alice's offer of the vault to bob, bob's browser having seen it. */
async function offered() {
  const f = await family();
  await f.alice.store.offerTransfer(f.old, BOB);
  await f.bob.store.sync();
  const offer = f.bob.store.incomingTransfers()[0]!;
  return { ...f, offer };
}

describe("handing a vault to a new owner", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  it("the owner's offer lasts 14 days and shows to the member; cancelling it takes it back from both", async () => {
    const { server, alice, bob, old } = await family();
    const before = Date.now();
    const mark = server.writes.length;
    await alice.store.offerTransfer(old, BOB);
    const p = alice.store.pendingTransferFor(old)!;
    expect(p.toUserId).toBe(BOB);
    expect(p.expiresAt - before).toBeGreaterThan(14 * DAY - 60_000);
    expect(p.expiresAt - before).toBeLessThan(14 * DAY + 60_000);
    expect(server.writes.slice(mark)).toContain(`log-offer:${old}`);
    await bob.store.sync();
    expect(bob.store.incomingTransfers().map((t) => [t.vaultId, t.offerId])).toEqual([[old, p.offerId]]);

    await alice.store.cancelTransfer(old);
    expect(alice.store.pendingTransferFor(old)).toBeNull();
    expect(server.writes).toContain(`log-cancel:${old}`);
    await bob.store.sync();
    expect(bob.store.incomingTransfers()).toEqual([]);
  });

  it("the member accepts: they own the vault, the old owner is a member, and the offer is gone", async () => {
    const { server, alice, bob, old, offer } = await offered();
    expect(bob.store.ownsVault(old)).toBe(false);
    const mark = server.writes.length;
    await bob.store.acceptTransfer(old, offer.offerId);
    expect(server.writes.slice(mark)).toContain(`log-accept:${old}`);
    expect(bob.store.ownsVault(old)).toBe(true);
    expect(bob.store.incomingTransfers()).toEqual([]);
    await alice.store.sync();
    expect(alice.store.ownsVault(old)).toBe(false);
    expect(alice.store.vaults().some((v) => v.vaultId === old)).toBe(true);
    expect(alice.store.incomingTransfers()).toEqual([]);
  });

  it("an accept of another offer, of an expired offer, or of one the owner took back is refused and the vault stays with its owner", async () => {
    const { server, alice, bob, old, offer } = await offered();
    const mark = server.writes.length;
    await expect(bob.store.acceptTransfer(old, "not-the-offer")).rejects.toMatchObject({ outcome: { kind: "not_allowed", reason: "no_offer" } });

    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(offer.expiresAt + 1000);
    await expect(bob.store.acceptTransfer(old, offer.offerId)).rejects.toMatchObject({ outcome: { kind: "not_allowed", reason: "no_offer" } });
    vi.useRealTimers();
    expect(server.writes.slice(mark).filter((w) => w.startsWith("log-accept"))).toEqual([]);

    await alice.store.cancelTransfer(old);
    // Before bob's browser has heard of the cancel the signed log refuses the accept; after, the offer is not there.
    await expect(bob.store.acceptTransfer(old, offer.offerId)).rejects.toThrow();
    await bob.store.sync();
    await expect(bob.store.acceptTransfer(old, offer.offerId)).rejects.toMatchObject({ outcome: { kind: "not_allowed", reason: "no_offer" } });
    expect(bob.store.ownsVault(old)).toBe(false);
    await alice.store.sync();
    expect(alice.store.ownsVault(old)).toBe(true);
  });

  it("the member declines: the offer is gone and the owner is told who refused, until they dismiss it", async () => {
    const { alice, bob, old } = await offered();
    expect(alice.shared.logs.refusedOffer(old)).toBeNull();
    await bob.store.cancelTransfer(old);
    expect(bob.store.incomingTransfers()).toEqual([]);
    expect(bob.store.ownsVault(old)).toBe(false);
    await alice.store.sync();
    expect(alice.store.pendingTransferFor(old)).toBeNull();
    expect(alice.shared.logs.refusedOffer(old)?.by).toBe(BOB);
    alice.shared.logs.dismissRefusedOffer(old);
    expect(alice.shared.logs.refusedOffer(old)).toBeNull();
  });
});
