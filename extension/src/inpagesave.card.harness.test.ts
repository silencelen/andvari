// node --test. In-page Save of a card where the engine has no IntersectionObserver v2 (Firefox desktop): the page builds
// no Save press, so the popup reads the tab's held card through the popup-only message pendingCardSaveView and saves
// it through resolvePendingCardSave: the answer holds no card secret, the save is of the worker's held card, both are
// refused while the tab is on another origin or after a navigation ([X2-A2b]), and a page sender is refused. The real
// background.ts through testing/bgharness.ts, and the sender gate's leaf (sendergate.ts).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { putsSince } from "./testing/lockedsavekit.ts";
import { EXTENSION_ONLY, SENDER_CLASS, senderGate, senderMaySend } from "./sendergate.ts";

const SITE = "https://pay.example";
const ELSEWHERE = "https://elsewhere.example";
const TAB = 3;
// Made-up card values: a Luhn-valid number that is no real card, and the rest invented.
const PAN = "4111222233334448";
const OTHER_PAN = "4000111122223339";
const CVC = "737";
const EXP_MONTH = "11";
const EXP_YEAR = "2031";
const HOLDER = "Morgan Quill";
const POSTAL = "40404";
const FIELDS = { number: PAN, expMonth: EXP_MONTH, expYear: EXP_YEAR, cardholderName: HOLDER, postalCode: POSTAL, cvv: CVC };

/** An unlocked world; the active tab is on the payment page. */
async function cardWorld(): Promise<any> {
  const made: any = await signedInWorld();
  await settle(40);
  made.world.tabs.set(TAB, { id: TAB, url: `${SITE}/pay`, active: true });
  return made;
}

/** The page captured the card with toolbarOnly (it drew no Save press); the worker holds it. */
async function captureHere(made: any): Promise<void> {
  const r = await made.w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, TAB, SITE);
  assert.equal(r?.ok, true, "rig: the card was captured");
  assert.ok(r.pending, "rig: the worker holds it as a pending card save");
  await settle(20);
}

const view = (made: any): Promise<any> => made.w.popup({ type: "pendingCardSaveView" });
const digits = (s: unknown): string => String(s ?? "").replace(/\D/g, "");

/** Every string anywhere in [v]. */
function stringsIn(v: unknown, out: string[] = []): string[] {
  if (typeof v === "string") out.push(v);
  else if (Array.isArray(v)) for (const x of v) stringsIn(x, out);
  else if (v !== null && typeof v === "object") for (const [k, x] of Object.entries(v)) out.push(k), stringsIn(x, out);
  return out;
}

/** Nothing of the card but its brand, last four digits and vault: no PAN, CVC, expiry, holder name or postal code. */
function assertNoCardSecret(answer: unknown, what: string): void {
  // The view's number comes from the clock, so its digits can hold a short made-up value by chance: it is read by itself.
  const numbers: unknown[] = [];
  const text = JSON.stringify(answer, (k, v) => (k === "seq" ? void numbers.push(v) : v)) ?? "";
  for (const n of numbers) assert.ok(typeof n === "number" && Math.abs(Date.now() - n) < 60_000, `${what}: the view's number is the clock's`);
  for (const [name, secret] of [
    ["the PAN", PAN],
    ["the PAN's first twelve digits", PAN.slice(0, 12)],
    ["the CVC", CVC],
    ["the expiry year", EXP_YEAR],
    ["the holder name", HOLDER],
    ["the holder's surname", "Quill"],
    ["the postal code", POSTAL],
  ]) {
    assert.equal(text.includes(secret!), false, `${what}: the answer never holds ${name}`);
  }
  for (const s of stringsIn(answer)) assert.notEqual(s, EXP_MONTH, `${what}: no value is the expiry month`);
}

test("pendingCardSaveView from the popup answers only { brand, last4, vaultName, update }: no PAN, CVC, expiry or holder name", async () => {
  const made = await cardWorld();
  await captureHere(made);
  const r = await view(made);
  assert.ok(r !== null && typeof r === "object" && "pending" in r, `the popup's card read is answered { pending } (answer keys: ${r !== null && typeof r === "object" ? Object.keys(r).join(", ") : String(r)})`);
  assert.deepEqual(Object.keys(r).sort(), ["pending"], "the answer is { pending } alone");
  const p = r.pending;
  assert.ok(p, "the active tab's held card is read");
  assert.deepEqual(Object.keys(p).sort(), ["brand", "itemName", "last4", "seq", "update", "vaultName"], "only the five fields the card offer shows, and the view's seq");
  assert.equal(typeof p.brand, "string");
  assert.equal(p.last4, PAN.slice(-4));
  assert.equal(p.update, false, "no stored card has this number: a new card");
  assert.ok(p.vaultName === null || typeof p.vaultName === "string", "the vault is a name or null");
  assertNoCardSecret(r, "the popup's card read");
});

test("resolvePendingCardSave from the popup saves the worker's held card, never what the popup sends", async () => {
  const made = await cardWorld();
  await captureHere(made);
  assert.ok((await view(made))?.pending, "the popup reads the held card first");
  const n = made.server.pushes.length;

  const r = await made.w.popup({ type: "resolvePendingCardSave", action: "save", seq: (await view(made)).pending.seq, number: OTHER_PAN, fields: { number: OTHER_PAN } });
  assert.equal(r?.ok, true, "the popup's Save answered ok");
  await settle(40);
  const sent = putsSince(made.server, n);
  assert.equal(sent.length, 1, "the popup's Save writes once");
  assert.equal(sent[0]!.doc?.type, "card");
  assert.equal(digits(sent[0]!.doc?.card?.number) === PAN, true, "the saved card is the held capture, not the number the popup sent");
  assert.deepEqual(await view(made), { pending: null }, "after the save nothing is held");
});

test("the popup's card read and resolve are refused while the active tab's top-level URL has another origin", async () => {
  const made = await cardWorld();
  await captureHere(made);
  assert.ok((await view(made))?.pending, "rig: on its own origin the popup reads it");
  const n = made.server.pushes.length;

  made.world.tabs.set(TAB, { id: TAB, url: `${ELSEWHERE}/thanks`, active: true });
  assert.deepEqual(await view(made), { pending: null }, "no card is offered while the tab is on another origin");
  assert.deepEqual(await made.w.popup({ type: "resolvePendingCardSave", action: "save" }), { ok: false, error: "nothing pending" }, "a Save is refused");
  await settle(40);
  assert.deepEqual(putsSince(made.server, n), [], "nothing was written");
});

test("([X2-A2b]) after a top-level navigation the card capture is gone: the view is null and a Save finds nothing", async () => {
  const made = await cardWorld();
  await captureHere(made);
  assert.ok((await view(made))?.pending, "before the navigation the popup reads the held card");

  for (const l of (globalThis as any).chrome.tabs.onUpdated.listeners) l(TAB, { status: "loading" }, { id: TAB });
  await settle(40);
  assert.deepEqual(await view(made), { pending: null }, "after the navigation the view is null");
  assert.deepEqual(await made.w.popup({ type: "resolvePendingCardSave", action: "save" }), { ok: false, error: "nothing pending" }, "a Save finds nothing");
  assert.equal((await made.w.popup({ type: "status" })).unsavedCaptures, 0, "no capture is counted");
});

const CHROME_BASE = "chrome-extension://abcdefghijklmnopabcdefghijklmnop/";
const FIREFOX_BASE = "moz-extension://6b3f2c1e-0d4a-4e8b-9c7d-1a2b3c4d5e6f/";
/** What a content script's message carries: the WEB page's URL, a tab, a frame, the page origin. */
const contentSender = { url: "https://bank.example/login", tab: { id: 7 }, frameId: 0, origin: "https://bank.example" };

test("sendergate classifies pendingCardSaveView as extension-only: a content sender is refused with { pending: null }; the popup passes", () => {
  assert.equal((SENDER_CLASS as Record<string, string>)["pendingCardSaveView"], "extension", "classified extension-only");
  assert.equal((EXTENSION_ONLY as readonly string[]).includes("pendingCardSaveView"), true, "in the gated set");
  for (const base of [CHROME_BASE, FIREFOX_BASE]) {
    assert.equal(senderMaySend("pendingCardSaveView", contentSender, base), false, `${base}: a content sender may not send it`);
    assert.deepEqual(senderGate("pendingCardSaveView", contentSender, base), { refused: true, answer: { pending: null } }, `${base}: refused with the empty view`);
    assert.deepEqual(senderGate("pendingCardSaveView", { url: `${base}popup.html` }, base), { refused: false }, `${base}: the popup passes`);
  }
});

test("through the worker: a page sender's pendingCardSaveView, from the capturing frame of the capturing tab, is refused with { pending: null }", async () => {
  const made = await cardWorld();
  await captureHere(made);
  const r = await made.w.page({ type: "pendingCardSaveView" }, TAB, SITE);
  assert.deepEqual(r, { pending: null }, "the page is answered the empty view");
  assertNoCardSecret(r, "the page's card read");
  assert.ok((await view(made))?.pending, "the popup still reads the held card");
});
