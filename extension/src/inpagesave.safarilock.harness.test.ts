// node --test. In-page Save on Safari on iOS where andvari cannot take the press: the page builds no Save press and the
// worker holds the login it captured with `toolbarOnly`. This build's lock (appVaultDispatch "lock") closes the andvari
// app's vault and keeps the captures, so after the lock and the app's unlock the popup still reads the capture and can
// still save it through the app. The status keeps counting it (the popup's lock line leaves it out on this build). The
// real background.ts built for Safari, through testing/bgharness.ts, with made-up values.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import nacl from "tweetnacl";
import { Chain, settle, World } from "./testing/bgharness.ts";
import { toB64 } from "./crypto.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const HOME = "https://home.example";
const SHOP = "https://shop.example";
const TAB = 4;
// A made-up password.
const PW = "Shop-locked-pw-7";

/** A Safari world whose app handler answers its server, a save key and every queueSave as queued; the active tab is on
 *  the shop. */
async function safariWorld(): Promise<{ world: any; w: any }> {
  const world: any = new World();
  const key = JSON.stringify({ v: 2, origin: HOME, userId: "app-user-1", identityPub: toB64(nacl.box.keyPair().publicKey) });
  world.native = async (msg: { type: string }) =>
    msg.type === "appServer"
      ? { ok: true, type: "appServer", url: HOME, nativeSave: false }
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

const queueCalls = (world: any, from: number): string[] => world.nativeLog.slice(from).map((m: any) => m?.type).filter((t: unknown) => t === "saveKey" || t === "queueSave");

test("Safari: a toolbarOnly login outlives the popup's lock and the app's unlock: the popup still reads it, the status still counts it, and its Save still goes to the app", async () => {
  const { world, w } = await safariWorld();
  const caught = await w.page({ type: "capturedCredential", username: "alice", password: PW, toolbarOnly: true }, TAB, SHOP);
  assert.equal(caught?.ok, true, "rig: the capture was taken");
  assert.ok(caught.pending, "rig: the worker holds it as a pending save");
  await settle(20);
  assert.equal((await w.popup({ type: "pendingSave" }))?.pending?.username, "alice", "rig: the popup reads it before the lock");

  const locked = await w.popup({ type: "lock" });
  assert.equal(locked?.ok, true, `the lock closes the app's vault: ${JSON.stringify(locked)}`);
  await settle(20);
  await w.popup({ type: "appUnlock" });
  await settle(20);

  const p = (await w.popup({ type: "pendingSave" }))?.pending ?? null;
  assert.ok(p, "after the lock and the app's unlock the popup still reads the capture");
  assert.equal(p.username, "alice");
  assert.equal(p.toolbarOnly, true, "it is still the page's toolbar capture");
  assert.equal(JSON.stringify(p).includes(PW), false, "never the password");
  assert.equal((await w.popup({ type: "status" })).unsavedCaptures, 1, "the status still counts the capture held here");

  const from = world.nativeLog.length;
  const r = await w.popup({ type: "resolvePendingSave", action: "save", offerSeq: p.offerSeq });
  assert.deepEqual(r, { ok: true, viaApp: true }, "the popup's Save goes to the app's queue");
  assert.deepEqual(queueCalls(world, from), ["saveKey", "queueSave"], "the native sender saw saveKey, then queueSave");
  assert.equal((await w.popup({ type: "status" })).unsavedCaptures, 0, "queued to the app: no longer counted");
});
