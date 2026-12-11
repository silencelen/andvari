// node --test. A login alice offered for her shared vault "Team", whose Save the shared vault refused, is never written
// for another account and never handed to its page:
// - alice's press is refused, alice signs out and bob signs in on the same browser;
// - bob presses Save on the old banner (its number from alice's offer), and on every banner the page holds after that;
// - nothing is sent to the server, alice's password is in no answer and no message bob's page gets, and when alice
//   signs in again the offer is not there for her either.
// The refusal is reached two ways: the vault is frozen before alice presses (she is still signed in when it answers),
// and alice signs out and bob signs in while her press waits (it answers under bob).
// The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { offerOnPage, offersSince, putsSince, SHOP, TAB, twoAccounts, unlockAs } from "./testing/lockedsavekit.ts";
import { PENDING_READ, pendingIn } from "./testing/lockedsaveseam.ts";
import { originKeyFor } from "./serverurl.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

/** The password alice typed on the shop page, offered for her shared vault. */
const ALICE_PW = "Team-shop-pw-3";

/** Alice signed in, with a writer shared vault "Team" that her popup's switch names, on the shop page. */
async function aliceWithTeam(): Promise<any> {
  let team = "";
  const made = await twoAccounts({
    setup: ({ acct }: any) => {
      team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[team, "Team"]]);
    },
  });
  await settle(80);
  assert.equal((await made.w.popup({ type: "setSaveVault", vaultId: team })).ok, true, "rig: alice's switch names her shared vault");
  await settle(40);
  return { ...made, team };
}

/** A login caught on the shop page, offered for Team. */
async function offerForTeam(w: any): Promise<any> {
  const caught = await w.page({ type: "capturedCredential", username: "sam", password: ALICE_PW }, TAB, SHOP);
  await settle(80);
  assert.equal(caught?.pending?.vaultName, "Team", `rig: the banner names Team: ${JSON.stringify(caught)}`);
  assert.equal(caught.pending.vaultShared, true, "rig: the banner names a shared vault");
  assert.equal(caught.pending.vaultRefused, false, "rig: the banner was drawn as one that may save into Team");
  assert.equal(typeof caught.pending.offerSeq, "number", "rig: the banner carries its number");
  return caught.pending;
}

/** Bob, signed in on the page alice's refused offer was on, presses on every banner it could draw. Returns his answers. */
async function bobPresses(w: any, oldOffer: any, refused: any): Promise<any[]> {
  const answers: any[] = [];
  const read = await w.page(PENDING_READ, TAB, SHOP);
  answers.push(read);
  answers.push(await w.page({ type: "resolvePendingSave", action: "save", offerSeq: oldOffer.offerSeq }, TAB, SHOP));
  const fresh = refused?.pending;
  if (fresh?.offerSeq !== undefined) {
    answers.push(await w.page({ type: "resolvePendingSave", action: "save", offerSeq: fresh.offerSeq }, TAB, SHOP));
    answers.push(await w.page({ type: "resolvePendingSave", action: "savePersonal", offerSeq: fresh.offerSeq }, TAB, SHOP));
  }
  const loaded = pendingIn(read);
  if (loaded?.offerSeq !== undefined) {
    answers.push(await w.page({ type: "resolvePendingSave", action: "save", offerSeq: loaded.offerSeq }, TAB, SHOP));
    answers.push(await w.page({ type: "resolvePendingSave", action: "savePersonal", offerSeq: loaded.offerSeq }, TAB, SHOP));
  }
  answers.push(await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SHOP));
  answers.push(await w.page(PENDING_READ, TAB, SHOP));
  await settle(80);
  return answers;
}

/** What follows the refusal, the same for both ways of reaching it. */
async function nothingForBobNorAlice(made: any, n: number, fromBob: number, oldOffer: any, refused: any): Promise<void> {
  const { world, server, acct, bob, w } = made;
  assert.equal((await w.popup({ type: "status" })).email, bob.email, "rig: bob is signed in");
  const answers = await bobPresses(w, oldOffer, refused);

  assert.deepEqual(putsSince(server, n), [], `nothing was written to the server, for bob or anyone: ${JSON.stringify(answers)}`);
  const handed = [refused, ...answers].map((a) => JSON.stringify(a ?? null));
  assert.deepEqual(handed.filter((s) => s.includes(ALICE_PW)), [], "no answer bob's page got carries alice's password");
  const sent = world.tabMessages.slice(fromBob).filter((m: any) => m.tabId === TAB).map((m: any) => JSON.stringify(m.msg ?? null));
  assert.deepEqual(sent.filter((s: string) => s.includes(ALICE_PW)), [], "no message sent to bob's page carries alice's password");

  // Alice signs in again: the offer is not there for her, and nothing is written for her either.
  await w.popup({ type: "signOut" });
  await settle(40);
  const fromAlice = world.tabMessages.length;
  await unlockAs(w, acct);
  assert.equal((await w.popup({ type: "status" })).email, acct.email, "rig: alice is signed in again");
  assert.equal(await offerOnPage(w, SHOP), null, "a page load draws no offer for alice");
  assert.deepEqual(offersSince(world, fromAlice), [], "no offer was sent to the page at alice's sign-in");
  assert.deepEqual(putsSince(server, n), [], "nothing was written after alice signed in again");
}

test("alice's Save on her offer for a frozen shared vault is refused, she signs out and bob signs in: bob's presses write nothing and get nothing of hers, and the offer is gone for alice", async () => {
  const made = await aliceWithTeam();
  const { world, server, acct, w, team } = made;
  const oldOffer = await offerForTeam(w);

  // The vault's held log is now read as frozen: the write gate refuses a new login there.
  const name = vaultLogRecordName(originKeyFor(server.origin), acct.userId, team);
  const rec = world.trusted().get(name) as Record<string, unknown> | undefined;
  assert.ok(rec !== undefined, "rig: Team's log is held");
  world.trusted().set(name, { ...rec, flag: "frozen:2" });

  const n = server.pushes.length;
  const refused = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: oldOffer.offerSeq }, TAB, SHOP);
  await settle(80);
  assert.equal(refused?.code, "shared_vault", `rig: alice's press is refused by the shared vault: ${JSON.stringify(refused)}`);
  assert.equal((await w.popup({ type: "status" })).email, acct.email, "rig: alice was signed in when it was refused");
  assert.deepEqual(putsSince(server, n), [], "rig: nothing was written at alice's press");

  await w.popup({ type: "signOut" });
  await settle(40);
  const fromBob = world.tabMessages.length;
  await unlockAs(w, made.bob);
  await nothingForBobNorAlice(made, n, fromBob, oldOffer, refused);
});

test("alice's Save on her offer for her shared vault waits, she signs out and bob signs in, and it is refused: bob's presses write nothing and get nothing of hers, and the offer is gone for alice", async () => {
  const made = await aliceWithTeam();
  const { world, server, acct, w } = made;
  const oldOffer = await offerForTeam(w);

  // The read of alice's shared vaults' standing, which the press waits on, is slow: held until released.
  let release: () => void = () => {};
  const held = new Promise<void>((r) => (release = r));
  let hits = 0;
  world.idbHold = (_db: string, op: string, key: unknown) => {
    if (op !== "get" || !String(key).includes(`accountStateMemory:${acct.userId}`)) return null;
    hits++;
    return held;
  };
  const n = server.pushes.length;
  const pressing = w.page({ type: "resolvePendingSave", action: "save", offerSeq: oldOffer.offerSeq }, TAB, SHOP);
  for (let i = 0; i < 400 && hits === 0; i++) await new Promise((r) => setTimeout(r, 5));
  assert.ok(hits > 0, "rig: alice's press waits on the read of her shared vault");

  await w.popup({ type: "signOut" });
  await settle(40);
  const fromBob = world.tabMessages.length;
  await unlockAs(w, made.bob);
  world.idbHold = null;
  release();
  const refused = await pressing;
  await settle(80);
  assert.equal(refused?.code, "shared_vault", `rig: alice's press is refused by the shared vault: ${JSON.stringify(refused)}`);
  await nothingForBobNorAlice(made, n, fromBob, oldOffer, refused);
});
