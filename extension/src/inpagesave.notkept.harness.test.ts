// node --test. In-page Save where the engine has no IntersectionObserver v2 (Firefox desktop, Safari on iOS): a capture
// the worker holds only in memory (a card always, [X2-A1] background.ts:681-689; a login where there is no key store,
// sessionseal.ts:42-44) is gone after a stop of the background. That loss is never silent, and nothing secret survives
// to tell it. The real background.ts, driven through testing/bgharness.ts; a stop and wake is world.start() again (a
// new worker life on the same storage).
// Tests marked "(kept as before)" pin behavior the worker already had.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld, World } from "./testing/bgharness.ts";

const SITE = "https://pay.example";
const SITE_HOST = "pay.example";
const GARDEN = "https://garden.example";
const GARDEN_HOST = "garden.example";
const CARD_TAB = 3;
const LOGIN_TAB = 5;
// Made-up card values: a Luhn-valid number that is no real card, and the rest invented.
const PAN = "4111222233334448";
const CVC = "592";
const EXP_MONTH = "07";
const EXP_YEAR = "2034";
const HOLDER = "Morgan Quill";
const FIELDS = { number: PAN, expMonth: EXP_MONTH, expYear: EXP_YEAR, cardholderName: HOLDER, cvv: CVC };
// A made-up login.
const USERNAME = "wren.hollis";
const PASSWORD = "Fern-gate-pw-58";

// ---- the action calls: the harness's stand-ins keep nothing and it has no setTitle, so every worker life of this file
// gets recorders in their place (patched at run time; the harness file is unchanged). The log is the world's, so it
// outlives a worker life, as the browser's own badge does. ----
type ActionCall = { kind: "text" | "title"; tabId: number | undefined; value: unknown };
const harnessInstall = World.prototype.install;
World.prototype.install = function (this: any, life: unknown) {
  harnessInstall.call(this, life);
  this.actionLog ??= [];
  const log: ActionCall[] = this.actionLog;
  const last = (kind: "text" | "title", tabId: number | undefined): unknown => {
    for (let i = log.length - 1; i >= 0; i--) if (log[i]!.kind === kind && log[i]!.tabId === tabId) return log[i]!.value;
    return undefined;
  };
  const action = (globalThis as any).chrome.action;
  action.setBadgeText = async (d: any) => void log.push({ kind: "text", tabId: d?.tabId, value: d?.text });
  action.getBadgeText = async (d: any) => (last("text", d?.tabId) as string | undefined) ?? "";
  action.setTitle = async (d: any) => void log.push({ kind: "title", tabId: d?.tabId, value: d?.title });
  action.getTitle = async (d: any) => (last("title", d?.tabId) as string | undefined) ?? "";
};
const mark = (world: any): number => world.actionLog.length;
/** The badge texts the worker set for [tabId] since call number [from]. */
const textsSince = (world: any, from: number, tabId: number): unknown[] =>
  (world.actionLog as ActionCall[]).slice(from).filter((c) => c.kind === "text" && c.tabId === tabId).map((c) => c.value);
/** The toolbarCaptureNotKept messages the worker sent to [tabId]'s content script (the harness records tabs.sendMessage). */
const notKeptTo = (world: any, tabId: number): any[] => world.tabMessages.filter((m: any) => m.tabId === tabId && m.msg?.type === "toolbarCaptureNotKept");

async function restart(made: any): Promise<any> {
  const w = await made.world.start(); // a new worker life: module state is new, storage is not
  await settle(80);
  return w;
}

/** The key store of the session seal does not answer (Firefox "Never remember history"): the seal key record can be
 *  neither read nor written, so sessionseal.ts persists nothing secret (:42-44) and a login is held in memory only. */
function noKeyStore({ world }: any): void {
  world.idbFault = (db: string, _op: string, key: unknown) => db === "andvari-session-seal" && key === "sealKey";
}

type Case = {
  kind: "card" | "login";
  what: string;
  tab: number;
  make: () => Promise<any>;
  capture: (made: any) => Promise<void>;
  read: (w: any) => Promise<any>;
  save: (made: any) => Promise<void>;
  dismiss: (made: any) => Promise<void>;
  /** [name, made-up value, how it is looked for]: "sub" anywhere in a text, "run" as a whole run of digits, "whole" as a
   *  whole text (a two-digit month is too short to look for inside other texts). */
  values: [string, string, "sub" | "run" | "whole"][];
};

const cardSeq = (v: any): unknown => (typeof v?.pending?.seq === "number" ? v.pending.seq : v?.seq);
const CARD: Case = {
  kind: "card",
  what: "card",
  tab: CARD_TAB,
  make: async () => {
    const made: any = await signedInWorld();
    await settle(40);
    made.world.tabs.set(CARD_TAB, { id: CARD_TAB, url: `${SITE}/pay`, active: true });
    return made;
  },
  capture: async (made) => {
    const r = await made.w.page({ type: "captureCard", fields: FIELDS, toolbarOnly: true }, CARD_TAB, SITE);
    assert.equal(r?.ok, true, "rig: the card was captured");
    assert.ok(r.pending, "rig: the worker holds it as a pending card save");
    await settle(40);
  },
  read: (w) => w.popup({ type: "pendingCardSaveView" }),
  save: async (made) => {
    const seq = cardSeq(await made.w.popup({ type: "pendingCardSaveView" }));
    const r = await made.w.popup({ type: "resolvePendingCardSave", action: "save", ...(typeof seq === "number" ? { seq } : {}) });
    assert.equal(r?.ok, true, `rig: the popup's card Save: ${JSON.stringify(r)}`);
  },
  dismiss: async (made) => {
    const seq = cardSeq(await made.w.popup({ type: "pendingCardSaveView" }));
    const r = await made.w.popup({ type: "resolvePendingCardSave", action: "dismiss", ...(typeof seq === "number" ? { seq } : {}) });
    assert.equal(r?.ok, true, `rig: the popup's card Not now: ${JSON.stringify(r)}`);
  },
  values: [
    ["the PAN", PAN, "sub"],
    ["the PAN as grouped digits", "4111 2222 3333 4448", "sub"],
    ["the PAN's first twelve digits", PAN.slice(0, 12), "sub"],
    ["the CVC", CVC, "run"],
    ["the expiry year", EXP_YEAR, "run"],
    ["the expiry month", EXP_MONTH, "whole"],
    ["the expiry", `${EXP_MONTH}/${EXP_YEAR.slice(2)}`, "sub"],
    ["the holder name", HOLDER, "sub"],
    ["the holder's surname", "Quill", "sub"],
    ["the site's host", SITE_HOST, "sub"],
  ],
};

function loginCase(keyStore: boolean): Case {
  return {
    kind: "login",
    what: keyStore ? "login with a key store" : "login with no key store",
    tab: LOGIN_TAB,
    make: async () => {
      const made: any = await signedInWorld(keyStore ? {} : { setup: noKeyStore });
      await settle(40);
      made.world.tabs.set(LOGIN_TAB, { id: LOGIN_TAB, url: `${GARDEN}/login`, active: true });
      return made;
    },
    capture: async (made) => {
      const r = await made.w.page({ type: "capturedCredential", username: USERNAME, password: PASSWORD, toolbarOnly: true }, LOGIN_TAB, GARDEN);
      assert.equal(r?.ok, true, "rig: the login was captured");
      assert.ok(r.pending, "rig: the worker holds it as a pending save");
      await settle(40);
      if (!keyStore) assert.equal(made.world.session.has("tabs"), false, "rig: with no key store no tab record is written (sessionseal.ts:42-45)");
    },
    read: (w) => w.popup({ type: "pendingSave" }),
    save: async (made) => {
      const p = (await made.w.popup({ type: "pendingSave" }))?.pending;
      const r = await made.w.popup({ type: "resolvePendingSave", action: "save", ...(typeof p?.offerSeq === "number" ? { offerSeq: p.offerSeq } : {}) });
      assert.equal(r?.ok, true, `rig: the popup's Save: ${JSON.stringify(r)}`);
    },
    dismiss: async (made) => {
      const p = (await made.w.popup({ type: "pendingSave" }))?.pending;
      const r = await made.w.popup({ type: "resolvePendingSave", action: "dismiss", ...(typeof p?.offerSeq === "number" ? { offerSeq: p.offerSeq } : {}) });
      assert.equal(r?.ok, true, `rig: the popup's Not now: ${JSON.stringify(r)}`);
    },
    values: [
      ["the username", USERNAME, "sub"],
      ["the password", PASSWORD, "sub"],
      ["the site's host", GARDEN_HOST, "sub"],
    ],
  };
}
const LOGIN_NO_STORE = loginCase(false);
const LOGIN_WITH_STORE = loginCase(true);

// ---- what the worker persists, as text ----
/** Ciphertext, keys and ids: base64 of 40 or more characters, or hex / a uuid of 32 or more. Sealed records are opaque
 *  by the seal's own rule; a plain value of the capture is never one of these shapes. */
const OPAQUE = [/^[A-Za-z0-9+/=_-]{40,}$/, /^[0-9a-fA-F-]{32,}$/];
/** Every text in [v] that is not opaque: the keys and values of maps, objects and arrays, all the way down. */
function plainTexts(v: unknown, out: string[] = [], seen: Set<unknown> = new Set()): string[] {
  if (typeof v === "string") {
    if (!OPAQUE.some((re) => re.test(v))) out.push(v);
    return out;
  }
  if (v === null || typeof v !== "object" || seen.has(v) || ArrayBuffer.isView(v) || v instanceof ArrayBuffer) return out;
  seen.add(v);
  const entries: [unknown, unknown][] = v instanceof Map ? [...v] : Object.entries(v);
  for (const [k, x] of entries) plainTexts(k, out, seen), plainTexts(x, out, seen);
  return out;
}
/** Everything the worker persists in the harness's world: storage.session, storage.local, IndexedDB, the alarms. */
function persisted(world: any): string[] {
  return plainTexts([world.session, world.local, world.idb, world.alarms]);
}
function assertNothingPlain(world: any, values: Case["values"], when: string): void {
  const texts = persisted(world);
  for (const [name, value, how] of values) {
    const hit = texts.find((t) => (how === "sub" ? t.includes(value) : how === "whole" ? t === value : (t.match(/[0-9]+/g) ?? []).includes(value)));
    assert.equal(hit, undefined, `${when}: no stored text holds ${name} (found in ${JSON.stringify(hit)?.slice(0, 120)})`);
  }
}
/** The plain per-tab mark: storage.session key "toolbarMarks", or that key under an origin's namespace. */
function marksOf(world: any): any {
  for (const [k, v] of world.session as Map<string, unknown>) if (k === "toolbarMarks" || k.endsWith(".toolbarMarks")) return v;
  return undefined;
}

// ---- the proof: a restart between the capture and the popup's read ----
for (const c of [CARD, LOGIN_NO_STORE]) {
  test(`a toolbarOnly ${c.what} lost in a worker restart: the wake clears its "+" and tells the page; the popup's read answers notKept "${c.kind}" once`, async () => {
    const made = await c.make();
    const { world } = made;
    await c.capture(made);
    const heldText = textsSince(world, 0, c.tab);
    const atWake = mark(world);
    const toldBefore = notKeptTo(world, c.tab).length;

    const w2 = await restart(made);
    const setAtWake = textsSince(world, atWake, c.tab); // read now, before the popup's read can set anything
    // The not-kept message first, so a failure names its own reason; the badge (its "+", then its clearing at the wake) last.
    const told = notKeptTo(world, c.tab).slice(toldBefore);
    assert.ok(told.length >= 1, "the wake told the tab's content script the capture was not kept");
    for (const m of told) assert.deepEqual(m.msg, { type: "toolbarCaptureNotKept", kind: c.kind }, "the message carries only its type and kind");

    const toldAtRead = notKeptTo(world, c.tab).length;
    assert.deepEqual(await c.read(w2), { pending: null, notKept: c.kind }, "the popup's first read says the capture was not kept");
    await settle(20);
    assert.ok(notKeptTo(world, c.tab).length > toldAtRead, "the content script is told again when the popup says it");
    for (const m of notKeptTo(world, c.tab)) assert.deepEqual(m.msg, { type: "toolbarCaptureNotKept", kind: c.kind });
    assert.deepEqual(await c.read(w2), { pending: null }, "a second read answers no notKept: the mark is dropped once said");

    assert.equal(heldText.at(-1), "+", `before the restart the tab's badge was "+" (texts set: ${JSON.stringify(heldText)})`);
    assert.ok(setAtWake.length > 0, "the wake set the tab's badge (refreshCaptureBadge from the lost mark)");
    assert.notEqual(setAtWake.at(-1), "+", `the wake cleared the "+" (texts set: ${JSON.stringify(setAtWake)})`);
  });
}

// ---- nothing secret survives to tell it ----
for (const c of [CARD, LOGIN_NO_STORE, LOGIN_WITH_STORE]) {
  test(`a toolbarOnly ${c.what}: no made-up value of it is in storage in plain text, after the capture and after a restart; the mark holds only its kind's time`, async () => {
    const made = await c.make();
    await c.capture(made);
    assertNothingPlain(made.world, c.values, "after the capture");
    const marks = structuredClone(marksOf(made.world));
    const keys = [...made.world.session.keys()].join(", ");
    await restart(made);
    assertNothingPlain(made.world, c.values, "after the restart");
    // The mark as it stood while the capture was held (after the wake a lost mark may say so).
    assert.ok(marks !== null && typeof marks === "object", `a plain "toolbarMarks" record is in storage.session (keys: ${keys})`);
    assert.deepEqual(Object.keys(marks), [String(c.tab)], "one mark, for the capture's tab only");
    assert.deepEqual(Object.keys(marks[String(c.tab)]), [c.kind], "the mark holds its kind's time, nothing else");
    assert.equal(typeof marks[String(c.tab)][c.kind], "number");
  });
}

// ---- what leaves no mark ----
const lock = async (made: any): Promise<void> => void (await made.w.popup({ type: "lock" }));
for (const c of [CARD, LOGIN_NO_STORE]) {
  for (const [what, drop] of [
    ["a Save", c.save],
    ["a Not now", c.dismiss],
    ["a lock", lock],
  ] as const) {
    test(`${what} of a toolbarOnly ${c.what} before a restart leaves no mark: after it the popup's read answers { pending: null }, no notKept, and the page is not told${c.kind === "login" ? " (kept as before)" : ""}`, async () => {
      const made = await c.make();
      const { world } = made;
      await c.capture(made);
      await drop(made);
      await settle(40);
      const toldBefore = notKeptTo(world, c.tab).length;
      const w2 = await restart(made);
      assert.equal(notKeptTo(world, c.tab).length, toldBefore, "the wake told the page nothing");
      assert.deepEqual(await c.read(w2), { pending: null }, "the popup's read: nothing pending, no notKept");
      await settle(20);
      assert.equal(notKeptTo(world, c.tab).length, toldBefore, "the popup's read told the page nothing");
    });
  }
}

test("a toolbarOnly login WITH a key store is still offered after a restart, with no notKept (kept as before)", async () => {
  const made = await LOGIN_WITH_STORE.make();
  await LOGIN_WITH_STORE.capture(made);
  const toldBefore = notKeptTo(made.world, LOGIN_TAB).length;
  const w2 = await restart(made);
  const r = await LOGIN_WITH_STORE.read(w2);
  assert.equal(r?.pending?.username, USERNAME, `the sealed tab record brought it back: ${JSON.stringify(r)}`);
  assert.equal(r !== null && typeof r === "object" && "notKept" in r, false, "no notKept");
  assert.equal(notKeptTo(made.world, LOGIN_TAB).length, toldBefore, "the page is not told it was lost");
});
