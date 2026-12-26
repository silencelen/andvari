// node --test. In-page Save where the engine has no IntersectionObserver v2 (Firefox desktop): a popup Save that is
// still writing to the server when a newer capture lands in the same tab. When that Save ends:
// - the newer capture is still held, and the popup offers it;
// - the toolbar keeps its capture mark: the "+" badge and the capture title;
// - the page is not told that its toolbar line is done, since the newer capture still waits on it.
// For a login and for a card. The real background.ts, driven through testing/bgharness.ts, with made-up values.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld, World } from "./testing/bgharness.ts";
import { adItem, fromB64, open } from "./crypto.ts";

const WINDOW = 1;
const TAB = 4;
const SITE = "https://site.example";
// Made-up logins.
const USERNAME = "wren.hollis";
const PASSWORD = "Fern-gate-pw-58";
const OTHER_USER = "ash.marlow";
const OTHER_PASSWORD = "Cove-lamp-pw-26";
// Made-up cards: Luhn-valid numbers that are no real card, and the rest invented.
const FIELDS = { number: "4111222233334448", expMonth: "07", expYear: "2034", cardholderName: "Morgan Quill", cvv: "592" };
const NEWER_FIELDS = { number: "4111111111111111", expMonth: "11", expYear: "2033", cardholderName: "Morgan Quill", cvv: "318" };
const CAPTURE_BADGE = "+";
const PUSH_PATH = "/api/v1/sync/push";

// ---- run-time patches of every worker life of this file (the harness file is unchanged) ----
// The action calls: recorders in place of the harness's stand-ins; a badge read answers the text last set.
// tabs.query honors active and windowId; windows.getCurrent and getLastFocused answer the world's window.
// The worker's next write to the server can be held (world.pushHold: that request waits for it before it is sent).
type ActionCall = { kind: "text" | "title"; tabId: number | undefined; value: unknown };
const harnessInstall = World.prototype.install;
World.prototype.install = function (this: any, life: unknown) {
  harnessInstall.call(this, life);
  const world = this;
  world.actionLog ??= [];
  const log: ActionCall[] = world.actionLog;
  const c = (globalThis as any).chrome;
  c.action.setBadgeText = async (d: any) => void log.push({ kind: "text", tabId: d?.tabId, value: d?.text });
  c.action.getBadgeText = async (d: any) => (lastOf(world, "text", d?.tabId) as string | undefined) ?? "";
  c.action.setTitle = async (d: any) => void log.push({ kind: "title", tabId: d?.tabId, value: d?.title });
  c.action.getTitle = async (d: any) => (lastOf(world, "title", d?.tabId) as string | undefined) ?? "";
  c.tabs.query = async (info: any = {}) =>
    [...world.tabs.values()].filter((t: any) => {
      if (info.active !== undefined && t.active !== info.active) return false;
      if (typeof info.windowId === "number" && info.windowId >= 0 && t.windowId !== info.windowId) return false;
      return true;
    });
  c.windows.getCurrent = async () => ({ id: WINDOW, focused: true });
  c.windows.getLastFocused = async () => ({ id: WINDOW, focused: true });
  c.windows.WINDOW_ID_CURRENT = -2;
  c.windows.WINDOW_ID_NONE = -1;
  const g = globalThis as any;
  const harnessFetch = g.fetch;
  g.fetch = async (input: any, init: any = {}) => {
    const url = typeof input === "string" ? input : String(input?.url ?? input);
    const hold = world.pushHold;
    if (hold && url.includes(PUSH_PATH)) {
      world.pushHold = null;
      world.pushReached = true;
      await hold;
    }
    return harnessFetch(input, init);
  };
};

// ---- the rig ----
async function make(): Promise<any> {
  const made: any = await signedInWorld({});
  await settle(40);
  made.world.tabs.set(TAB, { id: TAB, windowId: WINDOW, url: `${SITE}/login`, active: true });
  return made;
}
const readLogin = (w: any): Promise<any> => w.popup({ type: "pendingSave", windowId: WINDOW });
const readCard = (w: any): Promise<any> => w.popup({ type: "pendingCardSaveView", windowId: WINDOW });
const pressLogin = (w: any, action: string, offerSeq: unknown): Promise<any> => w.popup({ type: "resolvePendingSave", action, offerSeq, windowId: WINDOW });
const pressCard = (w: any, action: string, seq: unknown): Promise<any> => w.popup({ type: "resolvePendingCardSave", action, seq, windowId: WINDOW });

function lastOf(world: any, kind: "text" | "title", tabId: number | undefined): unknown {
  const log: ActionCall[] = world.actionLog ?? [];
  for (let i = log.length - 1; i >= 0; i--) if (log[i]!.kind === kind && log[i]!.tabId === tabId) return log[i]!.value;
  return undefined;
}
const messagesFrom = (world: any, from: number, type: string): [number, string][] =>
  world.tabMessages
    .slice(from)
    .filter((m: any) => m.msg?.type === type)
    .map((m: any) => [m.tabId, m.msg.kind]);

/** The logins and cards the worker wrote to the server since push number [from], opened with the vault's key. */
function pushedDocs(made: any, from: number): any[] {
  const docs: any[] = [];
  for (const body of made.server.pushes.slice(from)) {
    for (const m of body?.mutations ?? []) {
      if (m?.op !== "put") continue;
      try {
        const vk = made.acct.vaultKeys.get(m.vaultId);
        const doc = JSON.parse(new TextDecoder().decode(open(vk, fromB64(m.item.blob), adItem(m.vaultId, m.itemId, m.item.formatVersion))));
        if (doc?.type === "login" || doc?.type === "card") docs.push(doc);
      } catch {
        /* not an item of a vault this account holds */
      }
    }
  }
  return docs;
}

/** Presses [press] with the worker's next write to the server held; once that write waits, [during] runs. Then the
 *  write goes on, and the press's answer comes back with what was seen while it waited. */
async function pressHeld(world: any, press: () => Promise<any>, during: () => Promise<any>): Promise<any> {
  let release: () => void = () => {};
  world.pushHold = new Promise<void>((r) => (release = r));
  world.pushReached = false;
  const pressed = press();
  for (let i = 0; i < 50 && world.pushReached !== true; i++) await settle(20);
  const held = world.pushReached === true;
  const newer = held ? await during() : null;
  await settle(20);
  const seen = { held, newer, badge: lastOf(world, "text", TAB), title: lastOf(world, "title", TAB), told: world.tabMessages.length };
  world.pushHold = null;
  release();
  const r = await pressed;
  await settle(40);
  return { ...seen, r };
}

// ---- a login ----
test("a popup login Save still writing when a newer toolbarOnly login lands in the same tab: when it ends, the newer login is still held and offered, with its badge, title and page line", async () => {
  const made = await make();
  const { world, w } = made;
  const caught = await w.page({ type: "capturedCredential", username: USERNAME, password: PASSWORD, toolbarOnly: true }, TAB, SITE);
  assert.ok(caught?.pending, `rig: the worker holds the login (${JSON.stringify(caught)})`);
  await settle(20);
  const offer = await readLogin(w);
  assert.equal(offer?.pending?.username, USERNAME, `rig: the popup offers the login (${JSON.stringify(offer)})`);
  const from = made.server.pushes.length;

  const seen = await pressHeld(
    world,
    () => pressLogin(w, "save", offer.pending.offerSeq),
    () => w.page({ type: "capturedCredential", username: OTHER_USER, password: OTHER_PASSWORD, toolbarOnly: true }, TAB, SITE),
  );
  assert.ok(seen.held, "rig: the Save reached its write to the server and waited there");
  assert.ok(seen.newer?.pending, `rig: the newer login was taken during the write (${JSON.stringify(seen.newer)})`);
  assert.equal(seen.badge, CAPTURE_BADGE, "rig: the newer login showed the capture badge");
  assert.equal(seen.r?.ok, true, `the Save is taken (${JSON.stringify(seen.r)})`);
  const docs = pushedDocs(made, from);
  assert.equal(docs.length, 1, "one login was written");
  assert.equal(docs[0].login.username, USERNAME, "the login written is the one the popup showed");

  const now = await readLogin(w);
  assert.equal(now?.pending?.username, OTHER_USER, `the newer login is still held and offered (${JSON.stringify(now)})`);
  assert.equal(lastOf(world, "text", TAB), CAPTURE_BADGE, "the badge keeps the capture mark");
  assert.equal(lastOf(world, "title", TAB), seen.title, "the toolbar title keeps the capture title");
  assert.deepEqual(messagesFrom(world, seen.told, "toolbarCaptureDone"), [], "the page is not told its toolbar line is done");
});

// ---- a card ----
test("a popup card Save still writing when a newer toolbarOnly card lands in the same tab: when it ends, the newer card is still held and offered, with its badge, title and page line", async () => {
  const made = await make();
  const { world, w } = made;
  const caught = await w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, TAB, SITE);
  assert.ok(caught?.pending, `rig: the worker holds the card (${JSON.stringify(caught)})`);
  await settle(20);
  const view = await readCard(w);
  assert.equal(view?.pending?.last4, "4448", `rig: the popup reads the card (${JSON.stringify(view)})`);
  const from = made.server.pushes.length;

  const seen = await pressHeld(
    world,
    () => pressCard(w, "save", view.pending.seq),
    () => w.page({ type: "captureCard", fields: NEWER_FIELDS, toolbarOnly: true }, TAB, SITE),
  );
  assert.ok(seen.held, "rig: the Save reached its write to the server and waited there");
  assert.ok(seen.newer?.pending, `rig: the newer card was taken during the write (${JSON.stringify(seen.newer)})`);
  assert.equal(seen.badge, CAPTURE_BADGE, "rig: the newer card showed the capture badge");
  assert.equal(seen.r?.ok, true, `the Save is taken (${JSON.stringify(seen.r)})`);
  const docs = pushedDocs(made, from);
  assert.equal(docs.length, 1, "one card was written");
  assert.equal(docs[0].card?.number, FIELDS.number, "the card written is the one the popup showed");

  const now = await readCard(w);
  assert.equal(now?.pending?.last4, "1111", `the newer card is still held and offered (${JSON.stringify(now)})`);
  assert.equal(lastOf(world, "text", TAB), CAPTURE_BADGE, "the badge keeps the capture mark");
  assert.equal(lastOf(world, "title", TAB), seen.title, "the toolbar title keeps the capture title");
  assert.deepEqual(messagesFrom(world, seen.told, "toolbarCaptureDone"), [], "the page is not told its toolbar line is done");
});
