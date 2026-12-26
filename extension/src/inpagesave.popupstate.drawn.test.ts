// node --test. In-page Save where the engine has no IntersectionObserver v2: the state of the popup's "Captured on
// this tab" section. The worker's answer is the truth: after any press answer other than ok the kind is read again and
// drawn from that read (the offer with the red line under it, or the red line alone where nothing is held). No redraw
// happens while a press waits: a change of the switch meanwhile is drawn once the press ends. An empty answer changes
// nothing. The not-kept line stands. A lock during a press drops its answer, and the next unlock reads afresh. Each
// change is spoken once, through lines made with the section, and the focus goes to the result line after a press.
// The real popup.ts is drawn (testing/popupkit.ts) against a stand-in worker, in Firefox's engine (IntersectionObserver
// v1). Helpers are copied from inpagesave.popupfix.drawn.test.ts, not imported.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { brand, brandLabel, cardSubtitle, digitsOnly } from "./card.ts";
import * as T from "./copy.ts";
import { saveErrorCopy } from "./errors.ts";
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
/** A made-up master password for the unlock form, never real. */
const MADE_UP_PASSWORD = "made-up-unlock-words";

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

/** The card view, as the worker builds it from the held capture's number. */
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
  /** A Save of either kind is answered only once this settles. */
  gate?: Promise<void>;
  /** The answer to a login Save, in place of the stand-in's own, once the gate settles. */
  loginSave?: (w: World) => unknown;
  /** The answer to a card Save, in place of the stand-in's own, once the gate settles. */
  cardSave?: (w: World) => unknown;
  /** The answer to a read of the login capture, in place of the stand-in's own. */
  loginRead?: (w: World) => unknown;
  /** The vault is locked: status says so until the next unlock. */
  locked?: boolean;
}
const ROWS = [
  { vaultId: "v-personal", personal: true, name: T.VAULT_ROW_PERSONAL, reason: "owner" },
  { vaultId: "v-team", personal: false, name: TEAM, reason: "writer" },
];

/** A worker with an open vault (until a lock), and the active tab's captures as [w] holds them. A new login's vault is
 *  the switch's. A Save of a capture no longer held is refused as "nothing pending", as the worker's resolves are. */
function worker(w: World): Answer {
  return async (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        if (w.locked === true) return { ...lockedStatus };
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
        if (w.loginRead !== undefined) return await w.loginRead(w);
        if (w.pending === null) return { pending: null };
        const row = ROWS.find((r) => r.vaultId === w.chosen)!;
        const vault = w.pending.updatesItemId === null ? { vaultName: row.name, vaultShared: !row.personal } : {};
        return { pending: { ...w.pending, ...vault } };
      }
      case "pendingCardSaveView":
        return { pending: w.card === null ? null : { ...w.card } };
      case "resolvePendingSave":
        if (msg.action === "dismiss") {
          w.pending = null;
          return { ok: true };
        }
        if (w.gate !== undefined) await w.gate;
        if (w.loginSave !== undefined) return w.loginSave(w);
        if (w.pending === null) return { ok: false, error: "nothing pending" };
        w.pending = null;
        return { ok: true, savedIn: T.VAULT_ROW_PERSONAL, savedShared: false };
      case "resolvePendingCardSave":
        if (msg.action === "dismiss") {
          w.card = null;
          return { ok: true };
        }
        if (w.gate !== undefined) await w.gate;
        if (w.cardSave !== undefined) return w.cardSave(w);
        if (w.card === null) return { ok: false, error: "nothing pending" };
        w.card = null;
        return { ok: true };
      case "lock":
        w.locked = true;
        return { ok: true };
      case "unlock":
        w.locked = false;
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
/** The switch's row of [vaultId] drawn now, in the switch's own list (id save-vault-rows) only. */
const vaultRow = (p: Drawn, vaultId: string): El => {
  const rows = under(p.byId("save-vault-rows")).filter((e) => (own(e, "dataset") as Record<string, unknown> | undefined)?.vaultId === vaultId);
  assert.equal(rows.length, 1, `the switch's ${vaultId} row is drawn, once`);
  return rows[0]!;
};
/** Whether [e] is a live region: its role is status or alert. */
const isLive = (e: El): boolean => {
  const get = own(e, "getAttribute") as ((n: string) => string | null) | undefined;
  const role = get === undefined ? null : get("role");
  return role === "status" || role === "alert";
};
/** Whether [text] is in the section in a node drawn in the danger color (class err). */
const inRed = (p: Drawn, text: string): boolean => scope(p).some((e) => String(own(e, "className") ?? "").split(/\s+/).includes("err") && textIn(under(e)).includes(norm(text)));
/** The element that has the focus now. */
const focused = (p: Drawn): unknown => (p.page as { active: unknown }).active;

async function drawnIn(io: string, w: World): Promise<Drawn> {
  const p = await drawPopup(worker(w), "../popup.ts", inEngine(io));
  await p.settle(200);
  assert.deepEqual(p.errors, [], "the popup loaded");
  assert.equal(p.byId("unlocked").hidden, false, "the vault is open");
  return p;
}
const loginWorld = (pending: PendingSave = newLogin()): World => ({ pending, card: null, chosen: "v-personal", captures: 1 });
const cardWorld = (card: CardView = visa()): World => ({ pending: null, card, chosen: "v-personal", captures: 1 });
const shown = (p: Drawn) => p.drawnWhen(() => box(p) !== undefined && own(box(p)!, "hidden") === false, "the captured-tab section on show");
const holds = (p: Drawn, text: string, what: string) => p.drawnWhen(() => textIn(scope(p)).includes(norm(text)), what);

const LOGIN_OFFER = fill(T.POPUP_SAVE_LOGIN_OFFER_USER_IN, HOST, USER, T.VAULT_ROW_PERSONAL);
const CARD_OFFER = fill(T.SAVE_CARD_OFFER, cardSubtitle(VISA_NUMBER));
const LOGIN_SAVED = savedToast({ savedIn: T.VAULT_ROW_PERSONAL, savedShared: false });
/** The red line of a refusal with no code ("nothing pending"), and of one with the code "network". */
const REFUSED = saveErrorCopy(undefined);
const REFUSED_NETWORK = saveErrorCopy("network" as Parameters<typeof saveErrorCopy>[0]);

test('a login Save answered "nothing pending", with nothing held at the read after it: the red line stands alone, with no Save and no Not now', async () => {
  const w: World = {
    ...loginWorld(),
    loginSave: (x) => {
      x.pending = null;
      return { ok: false, error: "nothing pending" };
    },
  };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    await click(pressesIn(scope(p), T.SAVE)[0]!);
    await holds(p, REFUSED, "the refusal line");
    await p.settle(150);
    assert.ok(inRed(p, REFUSED), "the line is in red");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 0, "no Save");
    assert.equal(pressesIn(scope(p), T.NOT_NOW).length, 0, "no Not now");
    assert.ok(!textIn(scope(p)).includes(norm(LOGIN_OFFER)), "and no offer: nothing is held");
  } finally {
    p.dispose();
  }
});

test('a card Save answered "nothing pending", with nothing held at the read after it: the red line stands, never an empty card', async () => {
  const w: World = {
    ...cardWorld(),
    cardSave: (x) => {
      x.card = null;
      return { ok: false, error: "nothing pending" };
    },
  };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, CARD_OFFER, "the card offer");
    await click(pressesIn(scope(p), T.SAVE)[0]!);
    await p.drawnWhen(() => asked(p, "resolvePendingCardSave").length === 1, "the card's Save is sent");
    await p.settle(200);
    assert.ok(textIn(scope(p)).includes(norm(REFUSED)), "the refusal line is drawn");
    assert.ok(inRed(p, REFUSED), "in red");
    assert.equal(own(box(p)!, "hidden"), false, "the section stays on show");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 0, "no Save");
    assert.equal(pressesIn(scope(p), T.NOT_NOW).length, 0, "no Not now");
    assert.ok(!textIn(scope(p)).includes(norm(CARD_OFFER)), "and no offer");
  } finally {
    p.dispose();
  }
});

/** A login Save held at the gate; during it the switch moves to the team vault; then the gate opens. */
async function switchDuringPress(w: World): Promise<{ p: Drawn; release: () => void }> {
  let release: () => void = () => undefined;
  w.gate = new Promise<void>((r) => (release = r));
  const p = await drawnIn(IO_V1, w);
  await shown(p);
  await holds(p, LOGIN_OFFER, "the login offer");
  void click(pressesIn(scope(p), T.SAVE)[0]!);
  await p.drawnWhen(() => asked(p, "resolvePendingSave").length === 1, "the Save is sent");
  const vaultReads = asked(p, "saveVaults").length;
  await click(vaultRow(p, "v-team"));
  await p.drawnWhen(() => asked(p, "saveVaults").length > vaultReads, "the switch is drawn again");
  await p.settle(120);
  release();
  return { p, release };
}

test("a refused login Save with the switch changed during it: the offer is drawn from the read after it, with its new offerSeq, live presses and the team vault", async () => {
  const next = LOGIN_SEQ + 5;
  const w: World = {
    ...loginWorld(),
    loginSave: (x) => {
      x.pending = newLogin(next);
      return { ok: false, error: "nothing pending" };
    },
  };
  const { p, release } = await switchDuringPress(w);
  try {
    await holds(p, TEAM, "the offer names the team vault");
    await holds(p, REFUSED, "the refusal line under it");
    await p.settle(150);
    assert.ok(!textIn(scope(p)).includes(norm(LOGIN_OFFER)), "the sentence of the vault chosen before is gone");
    const saves = pressesIn(scope(p), T.SAVE);
    assert.equal(saves.length, 1, "one Save");
    assert.notEqual(own(saves[0]!, "disabled"), true, "and it is live");
    await click(saves[0]!);
    await p.drawnWhen(() => asked(p, "resolvePendingSave").length === 2, "the second Save is sent");
    assert.equal(asked(p, "resolvePendingSave")[1]!.offerSeq, next, "with the offerSeq of the offer read after the refusal");
  } finally {
    release();
    p.dispose();
  }
});

test('a login Save refused with the code "network" and the switch changed during it: the sentence drawn after it names the vault the switch holds now', async () => {
  const w: World = { ...loginWorld(), loginSave: () => ({ ok: false, code: "network" }) };
  const { p, release } = await switchDuringPress(w);
  try {
    await holds(p, REFUSED_NETWORK, "the refusal line");
    await holds(p, TEAM, "the offer names the team vault");
    await p.settle(150);
    assert.ok(!textIn(scope(p)).includes(norm(LOGIN_OFFER)), "the sentence of the vault chosen before is gone");
    const saves = pressesIn(scope(p), T.SAVE);
    assert.equal(saves.length, 1, "one Save");
    assert.notEqual(own(saves[0]!, "disabled"), true, "and it is live");
  } finally {
    release();
    p.dispose();
  }
});

test("a redraw whose read of the login gets no answer leaves the drawn offer in place", async () => {
  const w = loginWorld();
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    w.loginRead = () => undefined;
    const reads = asked(p, "pendingSave").length;
    await click(vaultRow(p, "v-team"));
    await p.drawnWhen(() => asked(p, "pendingSave").length > reads, "the login is read again");
    await p.settle(150);
    assert.equal(own(box(p)!, "hidden"), false, "the section stays on show");
    assert.ok(textIn(scope(p)).includes(norm(LOGIN_OFFER)), "with the offer drawn");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 1, "and its Save");
  } finally {
    p.dispose();
  }
});

test('a read answering notKept "login" while a login Save is in flight: the not-kept line stands, and the Save\'s answer never replaces it', async () => {
  let releaseSave: () => void = () => undefined;
  let releaseRead: () => void = () => undefined;
  const readGate = new Promise<void>((r) => (releaseRead = r));
  const w: World = { ...loginWorld(), gate: new Promise<void>((r) => (releaseSave = r)) };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    w.loginRead = async () => {
      await readGate;
      return { pending: null, notKept: "login" };
    };
    const reads = asked(p, "pendingSave").length;
    await click(vaultRow(p, "v-team"));
    await p.drawnWhen(() => asked(p, "pendingSave").length > reads, "a read of the login is in flight");
    void click(pressesIn(scope(p), T.SAVE)[0]!);
    await p.drawnWhen(() => asked(p, "resolvePendingSave").length === 1, "the Save is sent");
    releaseRead();
    await holds(p, T.POPUP_LOGIN_NOT_KEPT, "the not-kept line");
    releaseSave();
    await p.settle(200);
    assert.ok(textIn(scope(p)).includes(norm(T.POPUP_LOGIN_NOT_KEPT)), "the not-kept line stands");
    assert.ok(!textIn(scope(p)).includes(norm(LOGIN_SAVED)), "and the Save's answer is not drawn over it");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 0, "with no Save");
  } finally {
    releaseRead();
    releaseSave();
    p.dispose();
  }
});

test("a lock during a login Save: the late answer draws nothing, and after an unlock in the same popup the section reads afresh with no old saved line", async () => {
  let release: () => void = () => undefined;
  const w: World = { ...loginWorld(), captures: 0, gate: new Promise<void>((r) => (release = r)) };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    void click(pressesIn(scope(p), T.SAVE)[0]!);
    await p.drawnWhen(() => asked(p, "resolvePendingSave").length === 1, "the Save is sent");
    await click(p.byId("lock") as unknown as El);
    if (asked(p, "lock").length === 0) await click(p.byId("lock") as unknown as El);
    await p.drawnWhen(() => asked(p, "lock").length === 1, "the lock is sent");
    await p.drawnWhen(() => p.byId("unlocked").hidden === true, "the popup shows the locked view");
    release();
    await p.settle(200);
    assert.ok(!textIn(scope(p)).includes(norm(LOGIN_SAVED)), "the late answer draws no saved line");
    w.pending = newLogin(LOGIN_SEQ + 1);
    const reads = asked(p, "pendingSave").length;
    (p.byId("email") as unknown as El).value = USER;
    (p.byId("password") as unknown as El).value = MADE_UP_PASSWORD;
    await click(p.byId("unlock") as unknown as El);
    await p.drawnWhen(() => p.byId("unlocked").hidden === false, "the vault is open again");
    await p.drawnWhen(() => asked(p, "pendingSave").length > reads, "the login is read afresh");
    await holds(p, LOGIN_OFFER, "the offer held now");
    await p.settle(150);
    assert.ok(!textIn(scope(p)).includes(norm(LOGIN_SAVED)), "no old saved line shows");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 1, "the offer's Save");
  } finally {
    release();
    p.dispose();
  }
});

test("a refused Save is spoken once, through a line made before the press: no live paragraph is made already filled, and the sentence is not written again", async () => {
  const w: World = { ...loginWorld(), loginSave: () => ({ ok: false, code: "network" }) };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    const sentence = scope(p).find((e) => isLive(e) && textIn(under(e)).includes(norm(LOGIN_OFFER)));
    assert.ok(sentence !== undefined, "the offer's sentence is a live line");
    const sentenceKids = kids(sentence);
    const made = p.created().length;
    await click(pressesIn(scope(p), T.SAVE)[0]!);
    await holds(p, REFUSED_NETWORK, "the refusal line");
    await p.settle(150);
    const live = scope(p).filter(isLive);
    const before = new Set(p.created().slice(0, made));
    for (const e of live) assert.ok(before.has(e), "every live line in the section was made before the press");
    assert.equal(live.filter((e) => textIn(under(e)).includes(norm(REFUSED_NETWORK))).length, 1, "the refusal is in one live line");
    assert.ok(scope(p).includes(sentence), "the sentence is still drawn");
    assert.deepEqual(kids(sentence), sentenceKids, "and its words were not written again");
  } finally {
    p.dispose();
  }
});

test("after a refused press the focus is on the section's result line, focusable with tabindex -1", async () => {
  const w: World = { ...loginWorld(), loginSave: () => ({ ok: false, code: "network" }) };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    await click(pressesIn(scope(p), T.SAVE)[0]!);
    await holds(p, REFUSED_NETWORK, "the refusal line");
    await p.settle(150);
    const line = scope(p).find((e) => isLive(e) && textIn(under(e)).includes(norm(REFUSED_NETWORK)));
    assert.ok(line !== undefined, "the result line is drawn");
    assert.equal(focused(p), line, "the focus is on it");
    assert.equal(own(line, "tabIndex"), -1, "and it takes the focus by script only");
  } finally {
    p.dispose();
  }
});

/** A live line in the section, on show, whose words are not written yet. */
const emptyLive = (p: Drawn): El | undefined => scope(p).find((e) => isLive(e) && own(e, "hidden") === false && textIn(under(e)) === "");

test("a live line of the section is in the document, on show and with its role, before its words are written", async () => {
  const w: World = { ...loginWorld(), loginSave: () => ({ ok: false, code: "network" }) };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    const got: { result?: El; sentence?: El } = {};
    void click(pressesIn(scope(p), T.SAVE)[0]!);
    await p.drawnWhen(() => (got.result = emptyLive(p)) !== undefined, "the result line in the section, live and still empty");
    await holds(p, REFUSED_NETWORK, "the refusal line");
    assert.ok(textIn(under(got.result!)).includes(norm(REFUSED_NETWORK)), "the refusal is then written into that same line");
    void click(vaultRow(p, "v-team"));
    await p.drawnWhen(() => (got.sentence = emptyLive(p)) !== undefined, "the offer's sentence in the section, live and still empty");
    await holds(p, TEAM, "the sentence names the team vault");
    assert.ok(textIn(under(got.sentence!)).includes(norm(TEAM)), "the new sentence is then written into that same line");
  } finally {
    p.dispose();
  }
});

test("a refused login Save with a redraw noted during the read after it: the red line stays under the held offer, with the focus on it", async () => {
  let releaseRead: () => void = () => undefined;
  const readGate = new Promise<void>((r) => (releaseRead = r));
  const w: World = {
    ...loginWorld(),
    loginSave: (x) => {
      x.loginRead = async () => {
        await readGate;
        return { pending: newLogin() };
      };
      return { ok: false, code: "network" };
    },
  };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    const reads = asked(p, "pendingSave").length;
    void click(pressesIn(scope(p), T.SAVE)[0]!);
    await p.drawnWhen(() => asked(p, "pendingSave").length > reads, "the login is read again after the refusal");
    const vaultReads = asked(p, "saveVaults").length;
    await click(vaultRow(p, "v-team"));
    await p.drawnWhen(() => asked(p, "saveVaults").length > vaultReads, "the switch is drawn again during that read");
    releaseRead();
    await holds(p, REFUSED_NETWORK, "the refusal line");
    await p.drawnWhen(() => asked(p, "pendingSave").length > reads + 1, "the noted redraw reads the login");
    await p.settle(200);
    const line = scope(p).find((e) => isLive(e) && own(e, "hidden") === false && textIn(under(e)).includes(norm(REFUSED_NETWORK)));
    assert.ok(line !== undefined, "the red line is still drawn");
    assert.ok(inRed(p, REFUSED_NETWORK), "in red");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 1, "under the held offer, with its Save");
    assert.equal(focused(p), line, "and the focus is on it");
  } finally {
    releaseRead();
    p.dispose();
  }
});

test('a login Save answered "locked": the popup takes its relock road, with the lock message and the focus on the unlock field', async () => {
  const w: World = {
    ...loginWorld(),
    loginSave: (x) => {
      x.locked = true;
      return { ok: false, code: "locked" };
    },
  };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    await click(pressesIn(scope(p), T.SAVE)[0]!);
    await p.drawnWhen(() => p.byId("unlocked").hidden === true, "the popup shows the locked view");
    await p.settle(150);
    assert.ok(textIn(under(p.byId("msg") as unknown as El)).includes(norm(T.SESSION_LOCKED)), "the lock message is said");
    assert.equal(focused(p), p.byId("email"), "the focus is on the unlock field");
    assert.ok(!textIn(scope(p)).includes(norm(LOGIN_OFFER)), "and the section holds no offer");
  } finally {
    p.dispose();
  }
});

test("after a not-kept line, a read finding a login capture with an offerSeq never shown draws its offer, and an offer already shown never replaces the line", async () => {
  const w = loginWorld();
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await holds(p, LOGIN_OFFER, "the login offer");
    w.loginRead = () => ({ pending: null, notKept: "login" });
    await click(vaultRow(p, "v-team"));
    await holds(p, T.POPUP_LOGIN_NOT_KEPT, "the not-kept line");
    w.loginRead = () => ({ pending: newLogin(LOGIN_SEQ) });
    const vaultReads = asked(p, "saveVaults").length;
    await click(vaultRow(p, "v-personal"));
    await p.drawnWhen(() => asked(p, "saveVaults").length > vaultReads, "the switch is drawn again");
    await p.settle(150);
    assert.ok(textIn(scope(p)).includes(norm(T.POPUP_LOGIN_NOT_KEPT)), "an offer already shown leaves the not-kept line standing");
    assert.equal(pressesIn(scope(p), T.SAVE).length, 0, "with no Save");
    const next = LOGIN_SEQ + 50;
    w.loginRead = () => ({ pending: newLogin(next) });
    await click(vaultRow(p, "v-team"));
    await holds(p, LOGIN_OFFER, "the new capture's offer");
    await p.settle(150);
    assert.ok(!textIn(scope(p)).includes(norm(T.POPUP_LOGIN_NOT_KEPT)), "the not-kept line goes");
    const saves = pressesIn(scope(p), T.SAVE);
    assert.equal(saves.length, 1, "one Save");
    await click(saves[0]!);
    await p.drawnWhen(() => asked(p, "resolvePendingSave").length === 1, "the Save is sent");
    assert.equal(asked(p, "resolvePendingSave")[0]!.offerSeq, next, "with the new capture's offerSeq");
  } finally {
    p.dispose();
  }
});
