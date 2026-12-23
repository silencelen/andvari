// node --test. In-page Save where the engine has no IntersectionObserver v2: the popup road.
// The real popup.ts is drawn (testing/popupkit.ts) against a stand-in worker, in an engine whose IntersectionObserver
// the test sets before popup.ts runs: Firefox's (v1, no trackVisibility: the guard's `supported` is false) or Chrome's
// (v2: supported, and nothing changes). The section's words are the approved wording, set by popup.ts from copy.ts;
// they are written here from that wording, with the curly quotes built from char codes.
// The stand-in worker hands the popup a made-up password, PAN and CVC beside the offer, as a worker that sent too much
// would: none of them may reach anything the popup draws.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import type { PendingSave } from "./messages.ts";
import { saveOfferCopy, savedToast } from "./saveoffer.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

const LQ = String.fromCharCode(0x201c);
const RQ = String.fromCharCode(0x201d);
const CAPTURED_ON_TAB = "Captured on this tab";
const POPUP_SAVE_LOGIN_OFFER_USER_IN = `Save this login for {0} ({1}) in ${LQ}{2}${RQ}?`;
const POPUP_SAVE_LOGIN_OFFER_USER_IN_SHARED = `Save this login for {0} ({1}) in the shared vault ${LQ}{2}${RQ}?`;
const POPUP_CARD_KEPT_UNTIL_LEAVE = "It's kept here at most until you leave or reload the page in this tab.";
const UNSAVED_SAVE_FIRST_TOOLBAR = "To keep a capture, go to the tab where it was captured and save it from andvari on the toolbar or in the Extensions menu (the puzzle piece).";

/** Made-up secrets: never real, never printed. */
const PASSWORD = "made-up-Pw-q7Zx31";
const PAN = "4111111111111111";
const CVC = "737";

const HOST = "login.example.com"; // the stand-in's active tab is https://login.example.com/x
const USER = "alice@example.com";
const TEAM = "Team Ledger";

/** IntersectionObserver as Firefox has it (v1): no trackVisibility, so the guard's `supported` is false. */
const IO_V1 = "class { observe() {} unobserve() {} disconnect() {} takeRecords() { return []; } }";
/** IntersectionObserver v2, as Chrome has it: trackVisibility, asked for, reads back true. */
const IO_V2 = "class { trackVisibility: boolean; constructor(_cb: unknown, o?: { trackVisibility?: boolean }) { this.trackVisibility = o?.trackVisibility === true; } observe() {} unobserve() {} disconnect() {} takeRecords() { return []; } }";
/** The popup in an engine with [io]: the global is set first, and popup.ts is evaluated only after (a deferred import). */
const inEngine = (io: string): { source: string } => ({
  source: `(globalThis as unknown as { IntersectionObserver: unknown }).IntersectionObserver = ${io};\nvoid import("../popup.ts");\n`,
});

const fill = (template: string, ...values: string[]): string => template.replace(/\{(\d)\}/g, (_, i: string) => values[Number(i)]!);

function newLogin(): PendingSave {
  return { host: HOST, username: USER, updatesItemId: null, updatesItemName: null, updatesItemUsername: null, vaultName: T.VAULT_ROW_PERSONAL, vaultShared: false, offerSeq: 5 };
}
function update(): PendingSave {
  return { host: HOST, username: USER, updatesItemId: "item-7", updatesItemName: "Shop sign-in", updatesItemUsername: USER, updatesItemHost: HOST, vaultName: T.VAULT_ROW_PERSONAL, vaultShared: false, updatesPersonal: true, offerSeq: 6 };
}

interface World {
  pending: PendingSave | null;
  card: { brand: string; last4: string; vaultName: string | null; update: boolean } | null;
  chosen: string;
  captures: number;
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
        if (w.pending === null) return { pending: null };
        const row = ROWS.find((r) => r.vaultId === w.chosen)!;
        const vault = w.pending.updatesItemId === null ? { vaultName: row.name, vaultShared: !row.personal } : {};
        return { pending: { ...w.pending, ...vault, password: PASSWORD } };
      }
      case "pendingCardSaveView":
        return { pending: w.card === null ? null : { ...w.card, pan: PAN, number: PAN, cvc: CVC } };
      case "resolvePendingSave":
        w.pending = null;
        return msg.action === "dismiss" ? { ok: true } : { ok: true, savedIn: T.VAULT_ROW_PERSONAL, savedShared: false };
      case "resolvePendingCardSave":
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

/** Everything the popup shows or keeps in what it drew: text, values, titles, labels, data and markup. */
function wholePopup(p: Drawn): string {
  return all(p)
    .flatMap((e) => [
      ...["textContent", "value", "title", "placeholder", "innerHTML", "outerHTML", "innerText", "ariaLabel"].map((k) => own(e, k)),
      ...["aria-label", "title", "placeholder", "aria-description", "data-value"].map((a) => (typeof e.getAttribute === "function" ? (e.getAttribute as (n: string) => unknown)(a) : undefined)),
      ...Object.values((own(e, "dataset") as Record<string, unknown> | undefined) ?? {}),
    ])
    .filter((v) => typeof v === "string")
    .join("\n");
}

/** The section: its label (own text CAPTURED_ON_TAB), and what it holds: the nearest element around the label that
 *  also holds Not now; where the page keeps no tree for it (static elements reached by id), the whole popup. */
function section(p: Drawn): { label: El | undefined; scope: El[] } {
  const els = all(p);
  const label = els.find((e) => own(e, "textContent") === CAPTURED_ON_TAB);
  if (label === undefined) return { label, scope: [] };
  const parentOf = (c: El): El | undefined => els.find((e) => kids(e).includes(c));
  let at: El | undefined = label;
  while (at !== undefined && !norm(textOf(at)).includes(norm(T.NOT_NOW))) at = parentOf(at);
  return { label, scope: at === undefined ? els : under(at) };
}
function button(scope: El[], text: string): El {
  const found = scope.filter((e) => own(e, "textContent") === text);
  assert.ok(found.length > 0, `a "${text}" button in the section`);
  return found[found.length - 1]!;
}
const click = (e: El) => (e.fire as (t: string, p?: Record<string, unknown>) => Promise<unknown>)("click", { isTrusted: true });

async function drawnIn(io: string, w: World): Promise<Drawn> {
  const p = await drawPopup(worker(w), "../popup.ts", inEngine(io));
  await p.settle(200);
  assert.deepEqual(p.errors, [], "the popup loaded");
  assert.equal(p.byId("unlocked").hidden, false, "the vault is open");
  return p;
}
const loginWorld = (pending: PendingSave = newLogin()): World => ({ pending, card: null, chosen: "v-personal", captures: 1 });
const shown = (p: Drawn) => p.drawnWhen(() => section(p).label !== undefined, `the "${CAPTURED_ON_TAB}" section`);

test("unsupported engine, vault open, a login captured on the active tab: the section names site, username and vault, offers Save and Not now, and never the password", async () => {
  const p = await drawnIn(IO_V1, loginWorld());
  try {
    await shown(p);
    const s = section(p);
    assert.match(String(own(s.label!, "className")), /\bsection-label\b/, "CAPTURED_ON_TAB is the section's label");
    const offer = fill(POPUP_SAVE_LOGIN_OFFER_USER_IN, HOST, USER, T.VAULT_ROW_PERSONAL);
    assert.ok(textIn(s.scope).includes(norm(offer)), `the offer: ${offer}`);
    assert.match(String(own(button(s.scope, T.SAVE), "className")), /\bprimary\b/, "Save is the primary press");
    assert.match(String(own(button(s.scope, T.NOT_NOW), "className")), /\bghost\b/, "Not now is the ghost");
    assert.ok(p.sent.some((m) => m.type === "pendingSave"), "the offer is the worker's capture, asked for");
    assert.ok(!p.sent.some((m) => m.type === "resolvePendingSave"), "drawing it resolves nothing");
    assert.ok(!wholePopup(p).includes(PASSWORD), "no password text anywhere in the popup, its markup included");
  } finally {
    p.dispose();
  }
});

test("Save sends resolvePendingSave with the existing save action, and the saved line stands in the section", async () => {
  const w = loginWorld();
  const pending = newLogin();
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    await click(button(section(p).scope, T.SAVE));
    await p.drawnWhen(() => p.sent.some((m) => m.type === "resolvePendingSave"), "resolvePendingSave sent");
    const sent = p.sent.filter((m) => m.type === "resolvePendingSave");
    assert.equal(sent.length, 1, "one press, one save");
    assert.equal(sent[0]!.action, saveOfferCopy(pending).action, "the page's own action for this offer");
    const saved = savedToast({ savedIn: T.VAULT_ROW_PERSONAL, savedShared: false });
    await p.drawnWhen(() => textIn(section(p).scope).includes(norm(saved)), `the saved line in the section: ${saved}`);
    assert.ok(!wholePopup(p).includes(PASSWORD), "still no password anywhere");
  } finally {
    p.dispose();
  }
});

test("Not now sends the existing decline", async () => {
  const p = await drawnIn(IO_V1, loginWorld());
  try {
    await shown(p);
    await click(button(section(p).scope, T.NOT_NOW));
    await p.drawnWhen(() => p.sent.some((m) => m.type === "resolvePendingSave"), "resolvePendingSave sent");
    assert.deepEqual(p.sent.filter((m) => m.type === "resolvePendingSave").map((m) => m.action), ["dismiss"]);
  } finally {
    p.dispose();
  }
});

test("an update capture shows the page's UPDATE_PASSWORD_OFFER form, naming the item, with Update", async () => {
  const pending = update();
  const p = await drawnIn(IO_V1, loginWorld(pending));
  try {
    await shown(p);
    const s = section(p);
    const copy = saveOfferCopy(pending);
    const offer = copy.parts.map((x) => x.text).join("");
    assert.ok(offer.includes("Shop sign-in"), "the page's form names the item");
    assert.ok(textIn(s.scope).includes(norm(offer)), `the offer: ${offer}`);
    assert.equal(copy.primary, T.UPDATE);
    assert.match(String(own(button(s.scope, T.UPDATE), "className")), /\bprimary\b/, "Update is the primary press");
    await click(button(s.scope, T.UPDATE));
    await p.drawnWhen(() => p.sent.some((m) => m.type === "resolvePendingSave"), "resolvePendingSave sent");
    assert.equal(p.sent.find((m) => m.type === "resolvePendingSave")!.action, copy.action);
    assert.ok(!wholePopup(p).includes(PASSWORD), "no password anywhere");
  } finally {
    p.dispose();
  }
});

test("changing the save-vault switch redraws the vault in the offer's sentence", async () => {
  const p = await drawnIn(IO_V1, loginWorld());
  try {
    await shown(p);
    const personal = norm(fill(POPUP_SAVE_LOGIN_OFFER_USER_IN, HOST, USER, T.VAULT_ROW_PERSONAL));
    assert.ok(textIn(section(p).scope).includes(personal), "first the personal vault");
    const team = all(p).filter((e) => (own(e, "dataset") as Record<string, unknown> | undefined)?.vaultId === "v-team");
    assert.ok(team.length > 0, "the switch's shared row is drawn");
    await click(team[team.length - 1]!);
    const shared = norm(fill(POPUP_SAVE_LOGIN_OFFER_USER_IN_SHARED, HOST, USER, TEAM));
    await p.drawnWhen(() => textIn(section(p).scope).includes(shared), `the sentence names ${TEAM}`);
    assert.ok(!textIn(section(p).scope).includes(personal), "the old sentence is gone");
    assert.ok(p.sent.some((m) => m.type === "setSaveVault" && m.vaultId === "v-team"), "through the existing switch");
  } finally {
    p.dispose();
  }
});

test("a card capture (pendingCardSaveView) shows the card offer and POPUP_CARD_KEPT_UNTIL_LEAVE, never a PAN, and saves", async () => {
  const w: World = { pending: null, card: { brand: "Visa", last4: "4242", vaultName: T.VAULT_ROW_PERSONAL, update: false }, chosen: "v-personal", captures: 1 };
  const p = await drawnIn(IO_V1, w);
  try {
    await shown(p);
    assert.ok(p.sent.some((m) => m.type === "pendingCardSaveView"), "the new card-read message");
    const s = section(p);
    const text = textIn(s.scope);
    const [before, after] = T.SAVE_CARD_OFFER.split("{0}");
    assert.ok(text.includes(norm(before!)) && text.includes(norm(after!)), `SAVE_CARD_OFFER: ${T.SAVE_CARD_OFFER}`);
    assert.ok(text.indexOf("Visa") > text.indexOf(norm(before!)) && text.includes("4242"), "naming the brand and the last digits");
    assert.ok(text.includes(norm(POPUP_CARD_KEPT_UNTIL_LEAVE)), "and that it is kept only until the page is left");
    const whole = wholePopup(p);
    assert.ok(!whole.includes(PAN) && !whole.includes(PAN.slice(0, 12)), "never the PAN");
    await click(button(s.scope, T.SAVE));
    await p.drawnWhen(() => p.sent.some((m) => m.type === "resolvePendingCardSave"), "resolvePendingCardSave sent");
    assert.deepEqual(p.sent.filter((m) => m.type === "resolvePendingCardSave").map((m) => m.action), ["save"]);
    await p.drawnWhen(() => textIn(section(p).scope).includes(norm(T.CARD_SAVED)), "the card's saved line stands");
  } finally {
    p.dispose();
  }
});

test("with IntersectionObserver v2 (Chrome), the section is never built, though the tab holds a capture (kept as before)", async () => {
  const w: World = { pending: newLogin(), card: { brand: "Visa", last4: "4242", vaultName: null, update: false }, chosen: "v-personal", captures: 2 };
  const p = await drawnIn(IO_V2, w);
  try {
    await p.settle(300);
    assert.equal(section(p).label, undefined, "no section");
    assert.ok(!norm(wholePopup(p)).includes(norm("Save this login for")), "no offer");
    assert.ok(!p.sent.some((m) => m.type === "pendingSave" || m.type === "pendingCardSaveView"), "and nothing new is asked");
  } finally {
    p.dispose();
  }
});

for (const [engine, io, words] of [
  ["unsupported (Firefox)", IO_V1, UNSAVED_SAVE_FIRST_TOOLBAR],
  ["supported (Chrome), unchanged", IO_V2, T.UNSAVED_SAVE_FIRST],
] as const) {
  test(`the lock's first click over a capture, ${engine}: the save-first line`, async () => {
    const p = await drawnIn(io, loginWorld());
    try {
      await click(p.byId("lock"));
      await p.settle(60);
      assert.equal(p.sent.filter((m) => m.type === "lock").length, 0, "armed, nothing locked");
      const whole = norm(wholePopup(p));
      assert.ok(whole.includes(norm(`${T.LOCK_UNSAVED_ONE} ${words}`)), words);
      const other = words === T.UNSAVED_SAVE_FIRST ? UNSAVED_SAVE_FIRST_TOOLBAR : T.UNSAVED_SAVE_FIRST;
      assert.ok(!whole.includes(norm(other)), "and not the other road's line");
    } finally {
      p.dispose();
    }
  });
}
