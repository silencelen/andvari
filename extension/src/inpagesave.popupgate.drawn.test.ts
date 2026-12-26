// node --test. In-page Save where the engine has no IntersectionObserver v2: the popup's side of the capture road (its
// own window on every read and resolve, the Save of the offer it showed, a capture not kept), and Chrome unchanged.
// The real popup.ts is drawn (testing/popupkit.ts) against a stand-in worker, in an engine whose IntersectionObserver the
// test sets before popup.ts runs: Firefox's (v1, no trackVisibility: the guard's `supported` is false) or Chrome's (v2:
// supported). Beside it the test sets chrome.windows, whose getCurrent() answers the popup's own window, WINDOW_ID. The
// kit's tabs.query names no window, so a windowId of WINDOW_ID on a request can only come from windows.getCurrent().
// - pendingSave, pendingCardSaveView, resolvePendingSave and resolvePendingCardSave each carry that windowId.
// - A Save carries the number of the offer it showed: the login's offerSeq, the card view's seq. Where the worker
//   refuses the press as one of an older offer, nothing is saved: the popup reads the capture again and shows what it
//   gets back. The login refusal is the worker's own for a press of an older banner (background.ts commitPendingSave:
//   { ok: false, code: "failed", error: "a press of an older banner", pending }), the one content.ts re-offers from. The
//   worker refuses an older card view with the same error, and the view standing now (resolvePopupCard); the stand-in
//   answers its other refusal, { ok: false, error: "nothing pending" }, and the popup reads the card again after either.
// - Where the worker answers { pending: null, notKept }, the popup says the approved not-kept line in the "Captured on
//   this tab" place, with no Save. The stand-in says it once, as the worker drops its mark at that read, and counts no
//   capture in its status, as a worker that lost it does. The lines are looked up from copy.ts by name
//   (NOT_KEPT_WORDS), so a test whose line is missing from copy.ts fails, naming it.
// Helpers are copied from inpagesave.popup.drawn.test.ts, not imported from it.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import type { PendingSave } from "./messages.ts";
import { saveOfferCopy } from "./saveoffer.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

/** The approved popup not-kept lines, by their copy.ts names: [login, card]. */
const NOT_KEPT_WORDS = ["POPUP_LOGIN_NOT_KEPT", "POPUP_CARD_NOT_KEPT"] as const;
const [LOGIN_NOT_KEPT, CARD_NOT_KEPT] = NOT_KEPT_WORDS;

/** The approved line [name] from copy.ts; it fails, naming it, where copy.ts has no such string. */
function word(name: string): string {
  const w = (T as unknown as Record<string, unknown>)[name];
  assert.equal(typeof w, "string", `${name} is in copy.ts`);
  return w as string;
}
const wordIfAny = (name: string): string | undefined => {
  const w = (T as unknown as Record<string, unknown>)[name];
  return typeof w === "string" ? w : undefined;
};

const CAPTURED_ON_TAB = "Captured on this tab";
/** The popup's own window, as chrome.windows.getCurrent() gives it. */
const WINDOW_ID = 7;
/** The number of the login offer the stand-in holds, and of the card view. */
const LOGIN_SEQ = 41;
const CARD_SEQ = 9;

const HOST = "login.example.com"; // the kit's active tab is https://login.example.com/x
const USER = "alice@example.com";
const TEAM = "Team Ledger";

/** IntersectionObserver as Firefox has it (v1): no trackVisibility, so the guard's `supported` is false. */
const IO_V1 = "class { observe() {} unobserve() {} disconnect() {} takeRecords() { return []; } }";
/** IntersectionObserver v2, as Chrome has it: trackVisibility, asked for, reads back true. */
const IO_V2 = "class { trackVisibility: boolean; constructor(_cb: unknown, o?: { trackVisibility?: boolean }) { this.trackVisibility = o?.trackVisibility === true; } observe() {} unobserve() {} disconnect() {} takeRecords() { return []; } }";
/** chrome.windows for the popup's own window: getCurrent() answers WINDOW_ID, by promise or to a callback. */
const WINDOWS = `{ WINDOW_ID_NONE: -1, WINDOW_ID_CURRENT: -2, getCurrent: (a?: unknown, b?: unknown) => { const w = { id: ${WINDOW_ID}, focused: true, type: "normal", incognito: false }; const cb = typeof a === "function" ? a : typeof b === "function" ? b : undefined; if (cb !== undefined) { (cb as (x: unknown) => void)(w); return undefined; } return Promise.resolve(w); } }`;
/** The popup in an engine with [io]: the globals are set first, and popup.ts is evaluated only after (a deferred import). */
const inEngine = (io: string): { source: string } => ({
  source: [
    `(globalThis as unknown as { IntersectionObserver: unknown }).IntersectionObserver = ${io};`,
    `(globalThis as unknown as { chrome: Record<string, unknown> }).chrome.windows = ${WINDOWS};`,
    `void import("../popup.ts");`,
    "",
  ].join("\n"),
});

function newLogin(offerSeq = LOGIN_SEQ): PendingSave {
  return { host: HOST, username: USER, updatesItemId: null, updatesItemName: null, updatesItemUsername: null, vaultName: T.VAULT_ROW_PERSONAL, vaultShared: false, offerSeq };
}
function update(itemId: string, itemName: string, offerSeq: number): PendingSave {
  return { host: HOST, username: USER, updatesItemId: itemId, updatesItemName: itemName, updatesItemUsername: USER, updatesItemHost: HOST, vaultName: T.VAULT_ROW_PERSONAL, vaultShared: false, updatesPersonal: true, offerSeq };
}

/** The card view, with its seq: the number of the card it shows, sent back with its Save. */
interface CardView {
  brand: string;
  last4: string;
  vaultName: string | null;
  update: boolean;
  seq: number;
}
const visa = (): CardView => ({ brand: "Visa", last4: "4242", vaultName: T.VAULT_ROW_PERSONAL, update: false, seq: CARD_SEQ });

interface World {
  pending: PendingSave | null;
  card: CardView | null;
  chosen: string;
  captures: number;
  /** The capture the worker lost in a stop: its next read of that kind answers notKept, once. */
  notKept?: "login" | "card";
  /** At the next login Save: refused as a press of an older banner, and this offer held in its place. */
  staleLogin?: PendingSave;
  /** At the next card Save: refused, and this card held in its place. */
  staleCard?: CardView;
}
const ROWS = [
  { vaultId: "v-personal", personal: true, name: T.VAULT_ROW_PERSONAL, reason: "owner" },
  { vaultId: "v-team", personal: false, name: TEAM, reason: "writer" },
];

/** A worker with an open vault, and the active tab's capture as [w] holds it. A new login's vault is the switch's. */
function worker(w: World): Answer {
  return (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return { ...lockedStatus, unlocked: true, count: 1, email: USER, unsavedCaptures: w.captures };
      case "matches":
        return { locked: false, matches: [] };
      case "allItems":
      case "cardItems":
        return { locked: false, items: [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "saveVaults":
        return { locked: false, offered: true, rows: ROWS, chosen: w.chosen, defaultId: "v-personal", refused: null, listed: [] };
      case "setSaveVault":
        w.chosen = String(msg.vaultId);
        return { ok: true };
      case "pendingSave": {
        if (w.pending === null) {
          if (w.notKept !== "login") return { pending: null };
          w.notKept = undefined;
          return { pending: null, notKept: "login" };
        }
        const row = ROWS.find((r) => r.vaultId === w.chosen)!;
        const vault = w.pending.updatesItemId === null ? { vaultName: row.name, vaultShared: !row.personal } : {};
        return { pending: { ...w.pending, ...vault } };
      }
      case "pendingCardSaveView": {
        if (w.card === null) {
          if (w.notKept !== "card") return { pending: null };
          w.notKept = undefined;
          return { pending: null, notKept: "card" };
        }
        return { pending: { ...w.card } };
      }
      case "resolvePendingSave":
        if (msg.action !== "dismiss" && w.staleLogin !== undefined) {
          w.pending = w.staleLogin;
          w.staleLogin = undefined;
          return { ok: false, code: "failed", error: "a press of an older banner", pending: { ...w.pending } };
        }
        w.pending = null;
        return msg.action === "dismiss" ? { ok: true } : { ok: true, savedIn: T.VAULT_ROW_PERSONAL, savedShared: false };
      case "resolvePendingCardSave":
        if (msg.action !== "dismiss" && w.staleCard !== undefined) {
          w.card = w.staleCard;
          w.staleCard = undefined;
          return { ok: false, error: "nothing pending" };
        }
        w.card = null;
        return { ok: true };
      case "lock":
        return { ok: true };
      default:
        return undefined;
    }
  };
}

type El = Record<string, unknown>;
type Drawn = Awaited<ReturnType<typeof drawPopup>>;
/** What is put in [e]: elements, and a text appended as a string, taken as a text node. */
const kids = (e: El): El[] => ((e.children as unknown[] | undefined) ?? []).map((k) => (typeof k === "string" ? { textContent: k } : (k as El)));
const own = (e: El, k: string): unknown => (k in e ? e[k] : undefined);

/** Every element the popup made or reached, and everything put in them, depth first. */
function all(p: Drawn): El[] {
  const seen = new Set<El>();
  const out: El[] = [];
  const walk = (e: El): void => {
    if (seen.has(e)) return;
    seen.add(e);
    out.push(e);
    for (const k of kids(e)) walk(k);
  };
  for (const e of [...p.reached().map((id) => p.byId(id)), ...p.created(), ...p.placed()]) walk(e);
  return out;
}
const under = (e: El): El[] => [e, ...kids(e).flatMap(under)];
const norm = (s: string): string => s.replace(/\s+/g, "");
const textIn = (els: El[]): string => norm(els.map((e) => String(own(e, "textContent") ?? "")).join(""));

/** The section: its label (own text CAPTURED_ON_TAB), and what it holds: the nearest element around the label that
 *  also holds [holds] (Not now, or a not-kept line); where the page keeps no tree for it (static elements reached by
 *  id), the whole popup. */
function section(p: Drawn, holds: string = T.NOT_NOW): { label: El | undefined; scope: El[] } {
  const els = all(p);
  const label = els.find((e) => own(e, "textContent") === CAPTURED_ON_TAB);
  if (label === undefined) return { label, scope: [] };
  const parentOf = (c: El): El | undefined => els.find((e) => kids(e).includes(c));
  let at: El | undefined = label;
  while (at !== undefined && !norm(textOf(at)).includes(norm(holds))) at = parentOf(at);
  return { label, scope: at === undefined ? els : under(at) };
}
function button(scope: El[], text: string): El {
  const found = scope.filter((e) => own(e, "textContent") === text);
  assert.ok(found.length > 0, `a "${text}" button in the section`);
  return found[found.length - 1]!;
}
const click = (e: El) => (e.fire as (t: string, p?: Record<string, unknown>) => Promise<unknown>)("click", { isTrusted: true });
const asked = (p: Drawn, type: string) => p.sent.filter((m) => m.type === type);
const offerText = (pending: PendingSave): string => saveOfferCopy(pending).parts.map((x) => x.text).join("");

async function drawnIn(io: string, w: World): Promise<Drawn> {
  const p = await drawPopup(worker(w), "../popup.ts", inEngine(io));
  await p.settle(200);
  assert.deepEqual(p.errors, [], "the popup loaded");
  assert.equal(p.byId("unlocked").hidden, false, "the vault is open");
  return p;
}
const loginWorld = (pending: PendingSave = newLogin()): World => ({ pending, card: null, chosen: "v-personal", captures: 1 });
const cardWorld = (card: CardView = visa()): World => ({ pending: null, card, chosen: "v-personal", captures: 1 });
const shown = (p: Drawn) => p.drawnWhen(() => section(p).label !== undefined, `the "${CAPTURED_ON_TAB}" section`);

/** Every request of [type] the popup sent carries the popup's own window, and there is at least one. */
function eachCarriesWindow(p: Drawn, type: string): void {
  const sent = asked(p, type);
  assert.ok(sent.length > 0, `the popup sent ${type}`);
  for (const m of sent) assert.equal(m.windowId, WINDOW_ID, `${type} carries windowId ${WINDOW_ID}, the popup's own window (chrome.windows.getCurrent())`);
}

// The popup names its own window on every read and resolve of the active tab's capture.

for (const [type, world] of [
  ["pendingSave", loginWorld],
  ["pendingCardSaveView", cardWorld],
] as const) {
  test(`unsupported engine: ${type} carries the popup's own windowId (${WINDOW_ID})`, async () => {
    const p = await drawnIn(IO_V1, world());
    try {
      await p.drawnWhen(() => asked(p, type).length > 0, `the popup reads the tab's capture (${type})`);
      await p.settle(100);
      eachCarriesWindow(p, type);
    } finally {
      p.dispose();
    }
  });
}

for (const [type, world, press] of [
  ["resolvePendingSave", loginWorld, T.SAVE],
  ["resolvePendingCardSave", cardWorld, T.SAVE],
  ["resolvePendingSave", loginWorld, T.NOT_NOW],
  ["resolvePendingCardSave", cardWorld, T.NOT_NOW],
] as const) {
  test(`unsupported engine: ${press} sends ${type} with the popup's own windowId (${WINDOW_ID})`, async () => {
    const p = await drawnIn(IO_V1, world());
    try {
      await shown(p);
      await click(button(section(p).scope, press));
      await p.drawnWhen(() => asked(p, type).length > 0, `${type} sent`);
      eachCarriesWindow(p, type);
    } finally {
      p.dispose();
    }
  });
}

// What the popup shows is what it saves.

test(`the Save of a shown login offer carries that offer's offerSeq (${LOGIN_SEQ})`, async () => {
  const p = await drawnIn(IO_V1, loginWorld(newLogin(LOGIN_SEQ)));
  try {
    await shown(p);
    await click(button(section(p).scope, T.SAVE));
    await p.drawnWhen(() => asked(p, "resolvePendingSave").length > 0, "resolvePendingSave sent");
    assert.deepEqual(asked(p, "resolvePendingSave").map((m) => m.offerSeq), [LOGIN_SEQ], "the number of the offer it showed");
  } finally {
    p.dispose();
  }
});

test(`the card view's seq (${CARD_SEQ}) comes back with the card Save`, async () => {
  const p = await drawnIn(IO_V1, cardWorld(visa()));
  try {
    await shown(p);
    await click(button(section(p).scope, T.SAVE));
    await p.drawnWhen(() => asked(p, "resolvePendingCardSave").length > 0, "resolvePendingCardSave sent");
    assert.deepEqual(asked(p, "resolvePendingCardSave").map((m) => m.seq), [CARD_SEQ], "the seq of the card it showed");
  } finally {
    p.dispose();
  }
});

test("a login press refused as one of an older offer saves nothing: the popup reads again (a second pendingSave) and shows the offer it gets back", async () => {
  const first = update("item-7", "Shop sign-in", LOGIN_SEQ);
  const now = update("item-9", "Shop admin", LOGIN_SEQ + 1);
  const w = loginWorld(first);
  w.staleLogin = now;
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await p.drawnWhen(() => textIn(section(p).scope).includes(norm(offerText(first))), `the first offer: ${offerText(first)}`);
    await click(button(section(p).scope, T.UPDATE));
    await p.drawnWhen(() => asked(p, "resolvePendingSave").length > 0, "resolvePendingSave sent");
    const pressed = p.sent.findIndex((m) => m.type === "resolvePendingSave");
    assert.equal(p.sent[pressed]!.offerSeq, LOGIN_SEQ, "the press carried the shown offer's number");
    await p.drawnWhen(() => p.sent.slice(pressed + 1).some((m) => m.type === "pendingSave"), "a second pendingSave, after the refusal");
    await p.drawnWhen(() => textIn(section(p).scope).includes(norm(offerText(now))), `the offer it got back: ${offerText(now)}`);
    assert.ok(!textIn(section(p).scope).includes(norm(offerText(first))), "the older offer is gone");
    await click(button(section(p).scope, T.UPDATE));
    await p.drawnWhen(() => asked(p, "resolvePendingSave").length > 1, "the press of the offer shown now");
    assert.equal(asked(p, "resolvePendingSave")[1]!.offerSeq, LOGIN_SEQ + 1, "it carries the number of the offer shown now");
  } finally {
    p.dispose();
  }
});

test("a card press refused (the card changed) saves nothing: the popup reads again (a second pendingCardSaveView) and shows the card it gets back", async () => {
  const w = cardWorld(visa());
  w.staleCard = { brand: "Mastercard", last4: "5454", vaultName: T.VAULT_ROW_PERSONAL, update: false, seq: CARD_SEQ + 1 };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await p.drawnWhen(() => textIn(section(p).scope).includes("4242"), "the first card");
    await click(button(section(p).scope, T.SAVE));
    await p.drawnWhen(() => asked(p, "resolvePendingCardSave").length > 0, "resolvePendingCardSave sent");
    const pressed = p.sent.findIndex((m) => m.type === "resolvePendingCardSave");
    assert.equal(p.sent[pressed]!.seq, CARD_SEQ, "the press carried the shown card's seq");
    await p.drawnWhen(() => p.sent.slice(pressed + 1).some((m) => m.type === "pendingCardSaveView"), "a second pendingCardSaveView, after the refusal");
    await p.drawnWhen(() => textIn(section(p).scope).includes("5454"), "the card it got back");
    assert.ok(!textIn(section(p).scope).includes("4242"), "the older card is gone");
    await click(button(section(p).scope, T.SAVE));
    await p.drawnWhen(() => asked(p, "resolvePendingCardSave").length > 1, "the press of the card shown now");
    assert.equal(asked(p, "resolvePendingCardSave")[1]!.seq, CARD_SEQ + 1, "it carries the seq of the card shown now");
  } finally {
    p.dispose();
  }
});

// A capture lost in a stop of the background is said in the popup.

for (const [kind, name, other] of [
  ["login", LOGIN_NOT_KEPT, CARD_NOT_KEPT],
  ["card", CARD_NOT_KEPT, LOGIN_NOT_KEPT],
] as const) {
  const read = kind === "login" ? "pendingSave" : "pendingCardSaveView";
  test(`${read} answers { pending: null, notKept: "${kind}" }: the popup says ${name} in the "${CAPTURED_ON_TAB}" place, with no Save`, async () => {
    const line = word(name);
    const w: World = { pending: null, card: null, chosen: "v-personal", captures: 0, notKept: kind };
    const p = await drawnIn(IO_V1, w);
    try {
      await p.drawnWhen(() => asked(p, read).length > 0, `the popup reads the tab's capture (${read})`);
      await p.drawnWhen(() => section(p, line).label !== undefined && textIn(section(p, line).scope).includes(norm(line)), `${name} under "${CAPTURED_ON_TAB}"`);
      await p.settle(300);
      const s = section(p, line);
      assert.ok(textIn(s.scope).includes(norm(line)), "it still stands once the worker has dropped its mark (its next read answers no capture)");
      for (const press of [T.SAVE, T.UPDATE]) assert.ok(!s.scope.some((e) => own(e, "textContent") === press), `no ${press} press`);
      const theOther = wordIfAny(other);
      if (theOther !== undefined) assert.ok(!textIn(s.scope).includes(norm(theOther)), `not ${other}`);
      assert.ok(!p.sent.some((m) => m.type === "resolvePendingSave" || m.type === "resolvePendingCardSave"), "nothing is resolved");
    } finally {
      p.dispose();
    }
  });
}

// Chrome, Edge and Brave: unchanged, as before.

for (const [what, world] of [
  ["a login and a card captured", (): World => ({ pending: newLogin(), card: visa(), chosen: "v-personal", captures: 2 })],
  ["a login capture not kept", (): World => ({ pending: null, card: null, chosen: "v-personal", captures: 0, notKept: "login" })],
] as const) {
  test(`with IntersectionObserver v2 (Chrome), ${what}: none of the capture's reads or resolves is sent, and no section (kept as before)`, async () => {
    const p = await drawnIn(IO_V2, world());
    try {
      await p.settle(300);
      for (const type of ["pendingSave", "pendingCardSaveView", "resolvePendingSave", "resolvePendingCardSave"]) {
        assert.equal(asked(p, type).length, 0, `no ${type}`);
      }
      assert.equal(section(p).label, undefined, "no section");
      for (const name of NOT_KEPT_WORDS) {
        const line = wordIfAny(name);
        if (line !== undefined) assert.ok(!norm(all(p).map((e) => String(own(e, "textContent") ?? "")).join("")).includes(norm(line)), `no ${name}`);
      }
    } finally {
      p.dispose();
    }
  });
}
