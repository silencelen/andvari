// node --test. Two more roads by which a login caught on a page could reach an account it was not caught for, both shut:
// - The remembered address is one of the sources that must agree. When it names an address whose sign-in never
//   finished on this browser (bob signed in and stopped at the one-time code), there is no agreement: a Save pressed on
//   the locked banner belongs to no one. Alice's PIN unlock writes none of it into her vault, and the password is gone.
// - A login caught while a vault is open belongs to the session open when it was caught. When that session ends during
//   the capture's own wait (alice signs out and bob signs in before it returns), the capture is dropped: bob is handed
//   no banner, his press writes nothing, and the password is gone.
// The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { answerRefresh, BOB, offerOnPage, placesHolding, pressSaveWhileLocked, putsSince, SHOP, shownSince, TAB, toastsSince, twoAccounts, unlockAs } from "./testing/lockedsavekit.ts";

const PIN = "Tq7#kw2pZ";
/** Bob's password for the shop, typed on the page while alice's vault was locked. */
const BOB_PW = "Bob-new-shop-pw-5";
/** A password typed on the page while alice's vault was open. */
const CAUGHT_PW = "Caught-shop-pw-9";

/** The server asks bob for his one-time code: his password is accepted, his sign-in stops there. */
function bobStopsAtTheCode(server: any): void {
  const before = server.override;
  server.override = (method: string, path: string, body: { email?: string } | undefined, headers: unknown) => {
    if (method === "POST" && path === "/api/v1/auth/login" && body?.email === BOB.email) {
      return new Response(JSON.stringify({ error: "totp_required", message: "totp_required" }), { status: 401, headers: { "content-type": "application/json" } });
    }
    return before?.(method, path, body, headers) ?? null;
  };
}

test("alice's vault idle-locks, bob signs in and stops at the one-time code, a Save on the locked banner, and alice's PIN opens the vault: nothing of bob's lands in her vault, the password wiped", async () => {
  const made = await twoAccounts({ setup: ({ server }: any) => answerRefresh(server) });
  const { world, server, acct, w } = made;
  assert.equal((await w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true, "rig: alice's PIN is enrolled");
  await w.alarm("autolock");
  await settle(40);
  const locked = await w.popup({ type: "status" });
  assert.equal(locked.unlocked, false, "rig: the vault idle-locked");
  assert.equal(locked.quickUnlock.armed, true, "rig: alice's PIN is armed");

  bobStopsAtTheCode(server);
  const r = await w.popup({ type: "unlock", email: BOB.email, password: BOB.password });
  assert.equal(r?.code, "totp_required", `rig: bob's sign-in stops at the one-time code: ${JSON.stringify(r)}`);
  await settle(40);
  assert.equal(world.trusted().get("lastEmail"), BOB.email, "rig: the remembered address is bob's");
  assert.equal((await w.popup({ type: "status" })).quickUnlock.armed, true, "rig: alice's PIN is still armed");

  await pressSaveWhileLocked(w, SHOP, "sam", BOB_PW, { mustOffer: false });
  const n = server.pushes.length;
  const from = world.tabMessages.length;

  assert.equal((await w.popup({ type: "unlockWithPin", pin: PIN })).ok, true, "rig: alice's PIN opens the vault");
  await settle(200);
  assert.deepEqual(putsSince(server, n), [], "nothing was written into alice's vault, or anywhere");
  assert.deepEqual(toastsSince(world, from), [], "no saved toast");
  assert.deepEqual(shownSince(world, from), [], "no banner or offer was shown to alice");
  assert.equal(await offerOnPage(w, SHOP), null, "a page load draws nothing for alice");
  assert.equal((await w.popup({ type: "status" })).unsavedCaptures, 0, "the worker holds no capture");
  assert.deepEqual(await placesHolding(world, BOB_PW), [], "bob's password is in no storage area");

  // Alice's own sign-in by password afterwards does not bring it back either.
  await w.popup({ type: "lock" });
  await unlockAs(w, acct);
  assert.deepEqual(putsSince(server, n), [], "nothing is written later either");
  assert.equal(await offerOnPage(w, SHOP), null);
});

test("a login caught while alice's vault is open, and before its wait ends alice signs out and bob signs in: bob is handed nothing, his press writes nothing, the password is gone", async () => {
  let team = "";
  const made = await twoAccounts({
    setup: ({ acct }: any) => {
      team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[team, "Team"]]);
    },
  });
  const { world, server, acct, bob, w } = made;
  await settle(80);
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: team })).ok, true, "rig: alice's switch names her shared vault");
  await settle(40);

  // The read of alice's shared vaults' standing, which a new login's banner waits on, is slow: held until released.
  let release: () => void = () => {};
  const held = new Promise<void>((r) => (release = r));
  let hits = 0;
  world.idbHold = (_db: string, op: string, key: unknown) => {
    if (op !== "get" || !String(key).includes(`accountStateMemory:${acct.userId}`)) return null;
    hits++;
    return held;
  };
  const n = server.pushes.length;
  const catching = w.page({ type: "capturedCredential", username: "sam", password: CAUGHT_PW }, TAB, SHOP);
  for (let i = 0; i < 400 && hits === 0; i++) await new Promise((r) => setTimeout(r, 5));
  assert.ok(hits > 0, "rig: the capture waits on the read of alice's shared vault");

  await w.popup({ type: "signOut" });
  await settle(40);
  await unlockAs(w, bob);
  world.idbHold = null;
  release();
  const caught = await catching;
  await settle(80);

  // Bob presses Save, as the page would, on whatever banner it was handed.
  const pressed = await w.page({ type: "resolvePendingSave", action: "save", ...(caught?.pending ? { offerSeq: caught.pending.offerSeq } : {}) }, TAB, SHOP);
  await settle(80);
  assert.deepEqual(putsSince(server, n), [], `nothing was written to any vault: ${JSON.stringify(pressed)}`);
  assert.equal(caught?.pending ?? null, null, "no banner was handed to the page");
  assert.equal(await offerOnPage(w, SHOP), null, "a page load draws nothing for bob");
  assert.equal((await w.popup({ type: "status" })).unsavedCaptures, 0, "the worker holds no capture");
  assert.deepEqual(await placesHolding(world, CAUGHT_PW), [], "the password is in no storage area");
});
