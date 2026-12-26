// node --test. In-page Save on Safari on iOS where andvari cannot take the press (below 26.2, or not the AutoFill
// provider): the page builds no Save press, the worker holds the login it captured with `toolbarOnly`, and the popup's
// Save of it goes to the andvari app's queue (saveThroughApp: saveKey, then queueSave), and the Safari status counts
// the held capture until it is queued. The real background.ts built for Safari, through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import nacl from "tweetnacl";
import { Chain, settle, World } from "./testing/bgharness.ts";
import { toB64 } from "./crypto.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const HOME = "https://home.example";
const SHOP = "https://shop.example";
const ELSEWHERE = "https://elsewhere.example";
const TAB = 4;
// A made-up password.
const PW = "Shop-typed-pw-5";

/**
 * A Safari world: the andvari app's handler answers its server ([nativeSave]: whether the system saves passwords
 * itself), its save key (a made-up account and a fresh public key) and every queueSave as queued. The active tab is on
 * the shop.
 */
async function safariWorld(nativeSave: boolean): Promise<{ world: any; w: any }> {
  const world: any = new World();
  const key = JSON.stringify({ v: 2, origin: HOME, userId: "app-user-1", identityPub: toB64(nacl.box.keyPair().publicKey) });
  world.native = async (msg: { type: string }) =>
    msg.type === "appServer"
      ? { ok: true, type: "appServer", url: HOME, nativeSave }
      : msg.type === "saveKey"
        ? { ok: true, type: "saveKey", key }
        : msg.type === "queueSave"
          ? { ok: true, type: "queueSave", queued: true }
          : { ok: true, type: msg.type };
  world.serve(HOME, new Chain({ origin: HOME }));
  const w = await world.start();
  await settle(40);
  world.tabs.set(TAB, { id: TAB, url: `${SHOP}/login`, active: true });
  return { world, w };
}

/** The page captured a login with toolbarOnly (no Save press drawn). */
const capture = (w: any): Promise<any> => w.page({ type: "capturedCredential", username: "alice", password: PW, toolbarOnly: true }, TAB, SHOP);
/** The app-queue messages sent to the app's handler since message number [from], in order. */
const queueCalls = (world: any, from: number): string[] => world.nativeLog.slice(from).map((m: any) => m?.type).filter((t: unknown) => t === "saveKey" || t === "queueSave");
const unsaved = async (w: any): Promise<unknown> => (await w.popup({ type: "status" })).unsavedCaptures;

test("Safari: the popup's resolvePendingSave of a pending login goes through saveThroughApp: saveKey, then queueSave (kept as before)", async () => {
  const { world, w } = await safariWorld(false);
  const caught = await capture(w);
  assert.equal(caught?.ok, true, "rig: the capture was taken");
  assert.ok(caught.pending, "rig: the worker holds it as a pending save");
  await settle(20);
  const from = world.nativeLog.length;

  const r = await w.popup({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq });
  assert.deepEqual(r, { ok: true, viaApp: true }, "the popup's Save went to the app's queue");
  assert.deepEqual(queueCalls(world, from), ["saveKey", "queueSave"], "the native sender saw saveKey, then queueSave");
  const queued = world.nativeLog.slice(from).find((m: any) => m?.type === "queueSave");
  assert.equal(typeof queued.entry, "string", "a queued entry");
  assert.equal(queued.entry.includes(PW), false, "the entry is sealed: the password is not in it in clear");
  assert.deepEqual(await w.popup({ type: "resolvePendingSave", action: "save" }), { ok: false, error: "nothing pending" }, "the queued capture is no longer held");
});

test("Safari: the popup reads the active tab's pending login, with toolbarOnly, to show it (the worker never has its own session here)", async () => {
  const { w } = await safariWorld(false);
  assert.equal((await capture(w))?.ok, true, "rig: the capture was taken");
  await settle(20);
  const p = (await w.popup({ type: "pendingSave" }))?.pending ?? null;
  assert.ok(p, "the popup reads the capture");
  assert.equal(p.username, "alice");
  assert.equal(JSON.stringify(p).includes(PW), false, "never the password");
  assert.equal(p.toolbarOnly, true, "the pending carries toolbarOnly");
});

test("Safari: a toolbarOnly login caught on the sign-on site, its tab then on the app's site (elsewhere.example): the popup offers it for the sign-on host, and its Save goes to the app's queue for that host's address", async () => {
  const IDP = "https://idp.example";
  const { world, w } = await safariWorld(false);
  // The app's save key, with its secret half kept here so the queued entry can be opened as the app opens it.
  const appKey = nacl.box.keyPair();
  const answer = world.native;
  world.native = async (msg: { type: string }) =>
    msg.type === "saveKey" ? { ok: true, type: "saveKey", key: JSON.stringify({ v: 2, origin: HOME, userId: "app-user-1", identityPub: toB64(appKey.publicKey) }) } : answer(msg);
  world.tabs.set(TAB, { id: TAB, url: `${IDP}/signin`, active: true });
  const caught = await w.page({ type: "capturedCredential", username: "alice", password: PW, toolbarOnly: true }, TAB, IDP);
  assert.ok(caught?.pending, "rig: the worker holds it as a pending save");
  await settle(20);
  world.tabs.set(TAB, { id: TAB, url: `${ELSEWHERE}/home`, active: true });
  for (const status of ["loading", "complete"]) {
    for (const l of (globalThis as any).chrome.tabs.onUpdated.listeners) l(TAB, { status }, world.tabs.get(TAB));
    await settle(20);
  }

  const offer = await w.popup({ type: "pendingSave" });
  assert.equal(offer?.pending?.host, "idp.example", `the popup offers the login for the host it was caught on (${JSON.stringify(offer)})`);
  const from = world.nativeLog.length;
  const r = await w.popup({ type: "resolvePendingSave", action: "save", offerSeq: offer.pending.offerSeq });
  assert.deepEqual(r, { ok: true, viaApp: true }, "the popup's Save went to the app's queue");
  assert.deepEqual(queueCalls(world, from), ["saveKey", "queueSave"], "the native sender saw saveKey, then queueSave");
  const queued = world.nativeLog.slice(from).find((m: any) => m?.type === "queueSave");
  // libsodium's crypto_box_seal_open, as the app runs it on a queued save.
  const { blake2b } = await import("@noble/hashes/blake2.js");
  const { fromB64 } = await import("./crypto.ts");
  const sealed = fromB64(JSON.parse(queued.entry).sealed);
  const epk = sealed.subarray(0, 32);
  const inside = nacl.box.open(sealed.subarray(32), blake2b(new Uint8Array([...epk, ...appKey.publicKey]), { dkLen: 24 }), epk, appKey.secretKey);
  assert.ok(inside, "the queued entry opens with the app's key");
  assert.equal(JSON.parse(new TextDecoder().decode(inside)).site, IDP, "the login is queued for the sign-on site's address, never the app's");
});

test("Safari: the status (appVaultDispatch) reports unsavedCaptures as the real pending count: 0, then 1 with one capture, then 0 once queued", async () => {
  const { w } = await safariWorld(false);
  assert.equal(await unsaved(w), 0, "nothing captured yet");
  const caught = await capture(w);
  assert.ok(caught?.pending, "rig: the worker holds it as a pending save");
  await settle(20);
  assert.equal(await unsaved(w), 1, "one capture held, one counted");
  const r = await w.popup({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq });
  assert.equal(r?.ok, true, "rig: queued to the app");
  assert.equal(await unsaved(w), 0, "queued to the app: no longer counted");
});

test("Safari: where systemSavesPasswords is true nothing is captured, counted or offered (kept as before)", async () => {
  const { world, w } = await safariWorld(true);
  const caught = await capture(w);
  assert.equal(caught?.ok, true, "the page is answered ok");
  assert.equal(caught.pending, undefined, "no pending save is held");
  await settle(20);
  const from = world.nativeLog.length;
  assert.equal(await unsaved(w), 0, "nothing counted");
  assert.equal((await w.popup({ type: "pendingSave" }))?.pending ?? null, null, "nothing offered to the popup");
  assert.deepEqual(await w.popup({ type: "resolvePendingSave", action: "save" }), { ok: false, error: "nothing pending" });
  assert.deepEqual(queueCalls(world, from), [], "nothing was sent to the app's queue");
});
