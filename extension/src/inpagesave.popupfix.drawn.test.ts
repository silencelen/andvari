// node --test. In-page Save where the engine has no IntersectionObserver v2: the popup's "Captured on this tab"
// section. A press in flight keeps every press disabled through a redraw, and its saved line stands. A tab holding a
// login and a card offers both, the login first, each with its own presses and result. A Not now the worker does not
// answer reads the tab again. The card's line names the card exactly as the page's banner does (card.ts cardSubtitle).
// The real popup.ts is drawn (testing/popupkit.ts) against a stand-in worker, in an engine whose IntersectionObserver
// the test sets before popup.ts runs: Firefox's (v1, no trackVisibility: the guard's `supported` is false).
// Helpers are copied from inpagesave.popupgate.drawn.test.ts and inpagesave.popup.drawn.test.ts, not imported.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { brand, brandLabel, cardSubtitle, digitsOnly } from "./card.ts";
import * as T from "./copy.ts";
import type { PendingSave } from "./messages.ts";
import { savedToast } from "./saveoffer.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

/** The popup's own window, as chrome.windows.getCurrent() gives it. */
const WINDOW_ID = 7;
/** The number of the login offer the stand-in holds, and of the card view. */
const LOGIN_SEQ = 41;
const CARD_SEQ = 9;

const HOST = "login.example.com"; // the kit's active tab is https://login.example.com/x
const USER = "alice@example.com";
const TEAM = "Team Ledger";
/** A made-up card number of the Visa range, never real. */
const VISA_NUMBER = "4242424242424242";

/** IntersectionObserver as Firefox has it (v1): no trackVisibility, so the guard's `supported` is false. */
const IO_V1 = "class { observe() {} unobserve() {} disconnect() {} takeRecords() { return []; } }";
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

const fill = (template: string, ...values: string[]): string => template.replace(/\{(\d)\}/g, (_, i: string) => values[Number(i)]!);

function newLogin(offerSeq = LOGIN_SEQ): PendingSave {
  return { host: HOST, username: USER, updatesItemId: null, updatesItemName: null, updatesItemUsername: null, vaultName: T.VAULT_ROW_PERSONAL, vaultShared: false, offerSeq };
}

/** The card view, as the worker builds it from the held capture's number: the brand's label (empty where the range is
 *  unknown) and the last four digits, with the seq of the capture. */
interface CardView {
  brand: string;
  itemName: string | null;
  last4: string;
  vaultName: string | null;
  update: boolean;
  seq: number;
}
const viewOf = (number: string): CardView => ({ brand: brandLabel(brand(number)) ?? "", itemName: null, last4: digitsOnly(number).slice(-4), vaultName: T.VAULT_ROW_PERSONAL, update: false, seq: CARD_SEQ });
const visa = (): CardView => viewOf(VISA_NUMBER);

interface World {
  pending: PendingSave | null;
  card: CardView | null;
  chosen: string;
  captures: number;
  /** The capture the worker lost in a stop: its next read of that kind answers notKept, once. */
  notKept?: "login" | "card";
  /** A Save of either kind is answered only once this settles. */
  gate?: Promise<void>;
  /** A Not now of either kind gets no answer (undefined), and the capture stays held. */
  silentDismiss?: boolean;
}
const ROWS = [
  { vaultId: "v-personal", personal: true, name: T.VAULT_ROW_PERSONAL, reason: "owner" },
  { vaultId: "v-team", personal: false, name: TEAM, reason: "writer" },
];

/** A worker with an open vault, and the active tab's captures as [w] holds them. A new login's vault is the switch's.
 *  A Save of a capture no longer held is refused as "nothing pending", as the worker's resolves are. */
function worker(w: World): Answer {
  return async (msg) => {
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
        if (msg.action === "dismiss") {
          if (w.silentDismiss === true) return undefined;
          w.pending = null;
          return { ok: true };
        }
        if (w.gate !== undefined) await w.gate;
        if (w.pending === null) return { ok: false, error: "nothing pending" };
        w.pending = null;
        return { ok: true, savedIn: T.VAULT_ROW_PERSONAL, savedShared: false };
      case "resolvePendingCardSave":
        if (msg.action === "dismiss") {
          if (w.silentDismiss === true) return undefined;
          w.card = null;
          return { ok: true };
        }
        if (w.gate !== undefined) await w.gate;
        if (w.card === null) return { ok: false, error: "nothing pending" };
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

/** The section's box (id captured-tab), and only what it holds now: nothing drawn earlier and since replaced. */
const box = (p: Drawn): El | undefined => all(p).find((e) => own(e, "id") === "captured-tab");
const scope = (p: Drawn): El[] => {
  const b = box(p);
  return b === undefined ? [] : under(b);
};
/** Every press in [els] whose text is [text], in the order drawn. */
const pressesIn = (els: El[], text: string): El[] => els.filter((e) => own(e, "textContent") === text);
const click = (e: El) => (e.fire as (t: string, p?: Record<string, unknown>) => Promise<unknown>)("click", { isTrusted: true });
const asked = (p: Drawn, type: string) => p.sent.filter((m) => m.type === type);
/** The switch's row of [vaultId] drawn now, in the switch's own list (id save-vault-rows). Every draw of the switch
 *  makes new rows, and each row's press compares with the vault chosen when it was drawn, so a row of an earlier draw,
 *  no longer in the list, would read its own vault as still chosen and pick nothing. */
const vaultRow = (p: Drawn, vaultId: string): El => {
  const rows = under(p.byId("save-vault-rows")).filter((e) => (own(e, "dataset") as Record<string, unknown> | undefined)?.vaultId === vaultId);
  assert.equal(rows.length, 1, `the switch's ${vaultId} row is drawn, once`);
  return rows[0]!;
};

async function drawnIn(io: string, w: World): Promise<Drawn> {
  const p = await drawPopup(worker(w), "../popup.ts", inEngine(io));
  await p.settle(200);
  assert.deepEqual(p.errors, [], "the popup loaded");
  assert.equal(p.byId("unlocked").hidden, false, "the vault is open");
  return p;
}
const loginWorld = (pending: PendingSave = newLogin()): World => ({ pending, card: null, chosen: "v-personal", captures: 1 });
const cardWorld = (card: CardView = visa()): World => ({ pending: null, card, chosen: "v-personal", captures: 1 });
const bothWorld = (): World => ({ pending: newLogin(), card: visa(), chosen: "v-personal", captures: 2 });
const shown = (p: Drawn) => p.drawnWhen(() => box(p) !== undefined && own(box(p)!, "hidden") === false, "the captured-tab section on show");
const holds = (p: Drawn, text: string, what: string) => p.drawnWhen(() => textIn(scope(p)).includes(norm(text)), what);

const LOGIN_OFFER = fill(T.POPUP_SAVE_LOGIN_OFFER_USER_IN, HOST, USER, T.VAULT_ROW_PERSONAL);
const CARD_OFFER = fill(T.SAVE_CARD_OFFER, cardSubtitle(VISA_NUMBER));
const LOGIN_SAVED = savedToast({ savedIn: T.VAULT_ROW_PERSONAL, savedShared: false });

test("a login Save in flight: a redraw of the switch leaves every press disabled, a second press sends nothing, and the saved line stands", async () => {
  let release: () => void = () => undefined;
  const w: World = { ...loginWorld(), gate: new Promise<void>((r) => (release = r)) };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    const first = pressesIn(scope(p), T.SAVE);
    assert.equal(first.length, 1, "one Save");
    void click(first[0]!);
    await p.drawnWhen(() => asked(p, "resolvePendingSave").length === 1, "the Save is sent");
    const vaultReads = asked(p, "saveVaults").length;
    await click(vaultRow(p, "v-team"));
    await p.drawnWhen(() => asked(p, "saveVaults").length > vaultReads, "the switch is drawn again");
    await p.settle(150);
    const live = [...pressesIn(scope(p), T.SAVE), ...pressesIn(scope(p), T.NOT_NOW)];
    assert.ok(live.length > 0, "the presses are on show");
    for (const b of live) assert.equal(own(b, "disabled"), true, "every press stays disabled while the Save waits for its answer");
    for (const b of pressesIn(scope(p), T.SAVE)) void click(b);
    await p.settle(80);
    release();
    await holds(p, LOGIN_SAVED, `the saved line: ${LOGIN_SAVED}`);
    await p.settle(150);
    assert.equal(asked(p, "resolvePendingSave").length, 1, "one capture, one resolve");
    assert.ok(textIn(scope(p)).includes(norm(LOGIN_SAVED)), "the saved line stands after every answer");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 0, "and no Save is offered again");
    const reads = asked(p, "saveVaults").length;
    await click(vaultRow(p, "v-personal"));
    await p.drawnWhen(() => asked(p, "saveVaults").length > reads, "the switch is drawn again");
    await p.settle(150);
    assert.ok(textIn(scope(p)).includes(norm(LOGIN_SAVED)), "a later redraw, with nothing held, leaves the saved line standing");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 0, "with no Save");
  } finally {
    release();
    p.dispose();
  }
});

test("a tab holding a login and a card: the section offers both, the login first, each with its own Save and Not now", async () => {
  const p = await drawnIn(IO_V1, bothWorld());
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    await holds(p, CARD_OFFER, "the card offer");
    const text = textIn(scope(p));
    assert.ok(text.indexOf(norm(LOGIN_OFFER)) < text.indexOf(norm(CARD_OFFER)), "the login first, then the card");
    assert.ok(text.includes(norm(T.POPUP_CARD_KEPT_UNTIL_LEAVE)), "the card's kept line");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 2, "a Save for each");
    assert.equal(pressesIn(scope(p), T.NOT_NOW).length, 2, "a Not now for each");
  } finally {
    p.dispose();
  }
});

test("saving the login leaves the card's offer live: its Save works and its own saved line stands beside the login's", async () => {
  const p = await drawnIn(IO_V1, bothWorld());
  try {
    await shown(p);
    await holds(p, CARD_OFFER, "the card offer");
    const saves = pressesIn(scope(p), T.SAVE);
    assert.equal(saves.length, 2, "two Saves");
    await click(saves[0]!);
    await holds(p, LOGIN_SAVED, "the login's saved line");
    await p.settle(80);
    assert.ok(textIn(scope(p)).includes(norm(CARD_OFFER)), "the card's offer is still there");
    const left = pressesIn(scope(p), T.SAVE);
    assert.equal(left.length, 1, "one Save left: the card's");
    assert.notEqual(own(left[0]!, "disabled"), true, "and it is live");
    assert.equal(asked(p, "resolvePendingSave").length, 1, "the login's Save sent one resolve");
    assert.equal(asked(p, "resolvePendingCardSave").length, 0, "and none for the card");
    await click(left[0]!);
    await p.drawnWhen(() => asked(p, "resolvePendingCardSave").length === 1, "the card's Save is sent");
    const sent = asked(p, "resolvePendingCardSave")[0]!;
    assert.equal(sent.action, "save");
    assert.equal(sent.seq, CARD_SEQ, "with the card view's seq");
    await holds(p, T.CARD_SAVED, "the card's saved line");
    assert.ok(textIn(scope(p)).includes(norm(LOGIN_SAVED)), "beside the login's saved line");
  } finally {
    p.dispose();
  }
});

test('a lost login (notKept "login") does not hide a held card: the lost line and the card offer are both drawn', async () => {
  const p = await drawnIn(IO_V1, { ...cardWorld(), notKept: "login" });
  try {
    await shown(p);
    await holds(p, T.POPUP_LOGIN_NOT_KEPT, "the login's lost line");
    await holds(p, CARD_OFFER, "the held card's offer");
    const text = textIn(scope(p));
    assert.ok(text.indexOf(norm(T.POPUP_LOGIN_NOT_KEPT)) < text.indexOf(norm(CARD_OFFER)), "the login's line first");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 1, "the card's Save");
    assert.equal(pressesIn(scope(p), T.NOT_NOW).length, 1, "the card's Not now");
  } finally {
    p.dispose();
  }
});

for (const kind of ["login", "card"] as const) {
  test(`a Not now of the ${kind} with no answer from the worker reads the tab again and still shows the capture held`, async () => {
    const w: World = { ...(kind === "login" ? loginWorld() : cardWorld()), silentDismiss: true };
    const read = kind === "login" ? "pendingSave" : "pendingCardSaveView";
    const resolve = kind === "login" ? "resolvePendingSave" : "resolvePendingCardSave";
    const offer = kind === "login" ? LOGIN_OFFER : CARD_OFFER;
    const p = await drawnIn(IO_V1, w);
    try {
      await shown(p);
      await holds(p, offer, "the offer");
      const reads = asked(p, read).length;
      await click(pressesIn(scope(p), T.NOT_NOW)[0]!);
      await p.drawnWhen(() => asked(p, resolve).length === 1, "the Not now is sent");
      await p.drawnWhen(() => asked(p, read).length > reads, "the tab's capture is read again");
      await p.settle(120);
      assert.equal(own(box(p)!, "hidden"), false, "the section stays on show");
      assert.ok(textIn(scope(p)).includes(norm(offer)), "with the capture still held");
      assert.equal(pressesIn(scope(p), T.NOT_NOW).length, 1, "and its presses");
    } finally {
      p.dispose();
    }
  });
}

/** Made-up numbers of a few ranges, and one of no known range: never real. */
const CARD_NUMBERS = [VISA_NUMBER, "5555555555554444", "378282246310005", "9999999999999995"];
for (const number of CARD_NUMBERS) {
  test(`the popup's card line for the card ending ${number.slice(-4)} is the page's own masked identity, cardSubtitle`, async () => {
    const p = await drawnIn(IO_V1, cardWorld(viewOf(number)));
    try {
      await shown(p);
      const words = fill(T.SAVE_CARD_OFFER, cardSubtitle(number));
      await holds(p, words, `the card offer: ${words}`);
    } finally {
      p.dispose();
    }
  });
}

test("the card view's fields are the ones the popup's line is built from: the brand's label and the last four digits", () => {
  const worker = readFileSync(new URL("./background.ts", import.meta.url), "utf8");
  assert.match(worker, /brand: brandLabel\(brand\((\w+)\.number\)\) \?\? ""/, "the view's brand is brandLabel(brand(number)), empty where unknown");
  assert.match(worker, /last4: digitsOnly\((\w+)\.number\)\.slice\(-4\)/, "the view's last4 is the number's last four digits");
});
