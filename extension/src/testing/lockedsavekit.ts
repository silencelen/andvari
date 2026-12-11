// Test support for the locked-save tests (lockedsave.*.harness.test.ts). Not a test file, not bundled, not
// type-checked (tsconfig excludes src/testing). This is rig, NOT a seam: names are aligned only in lockedsaveseam.ts.
//
// The worlds here are the harness's own (testing/bgharness.ts): the real background.ts against fake storage, fake
// servers and a fake browser. What a test reads back is what the worker SENT (the server's push log, opened here with
// the vault's own key), what it SHOWED (the tab messages), and what the browser's storage holds.
import { strict as assert } from "node:assert";
import { settle, signedInWorld } from "./bgharness.ts";
import { adItem, fromB64, open, seal, toB64 } from "../crypto.ts";
import { offerIn, PENDING_READ, pendingIn, SAVED_TOAST, SHOWN_ON_PAGE, updatesLogin } from "./lockedsaveseam.ts";

export const TAB = 4;
export const SHOP = "https://shop.example.com";
export const SHOP_HOST = "shop.example.com";
/** A sibling host under the same registrable domain as SHOP. */
export const FORUM = "https://forum.example.com";
export const FORUM_HOST = "forum.example.com";
/** The worker's bound on a Save pressed while locked (background.ts APPROVED_SAVE_TTL_MS, not exported). */
export const APPROVED_TTL_MS = 10 * 60_000;

export const STORED_PW = "Stored-shop-pw-1";
export const SHOP_NOTES = "the recovery codes are in the blue folder";
/** The person's own login for the shop. Its name is not its host, so an offer that names only the item names no site. */
export const SHOP_DOC = { type: "login", name: "Example Shop", notes: SHOP_NOTES, login: { username: "alice", password: STORED_PW, uris: [`${SHOP}/`] } };

/** The second account on the same server, sharing this browser profile. */
export const BOB = { email: "bob@example.com", password: "bob horse" };
/** Bob's own login for the same shop under the same username a capture will carry ("sam"). */
export const BOB_SHOP_PW = "Bob-own-shop-pw";
export const BOB_SHOP_DOC = { type: "login", name: "Shop (Bob)", login: { username: "sam", password: BOB_SHOP_PW, uris: [`${SHOP}/`] } };

/** The answer the harness's fake server lacks: a quick unlock's refresh, answered with the account's usual pair. */
export function answerRefresh(server: any): void {
  const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json" } });
  server.override = (method: string, path: string, body: { refreshToken?: string } | undefined) =>
    method === "POST" && path === "/api/v1/auth/refresh" ? json({ accessToken: String(body?.refreshToken).replace(/^rt-/, "at-"), refreshToken: String(body?.refreshToken) }) : null;
}

/** An unlocked world whose personal vault holds SHOP_DOC; the tab is on the shop. */
export async function withShop(): Promise<any> {
  let shopId = "";
  const made: any = await signedInWorld({ setup: ({ acct }: any) => void (shopId = acct.addItem(acct.personalVaultId, SHOP_DOC)) });
  await settle(40);
  made.world.tabs.set(TAB, { id: TAB, url: `${SHOP}/login`, active: true });
  return { ...made, shopId, storedBlob: storedAtServer(made.acct, shopId) };
}

/**
 * A world whose personal vault holds SHOP_DOC, then locked, and then the browser closed and started again: its session
 * storage is gone, the known-logins digest with it, so a capture of that login while locked is offered as a NEW login
 * ("Save this login"). The worker is a new life, locked.
 */
export async function restartedWithShop(): Promise<any> {
  const made = await withShop();
  await made.w.popup({ type: "lock" });
  await settle(40);
  made.world.session.clear(); // the browser closes: its session storage goes
  const w = await made.world.start();
  await settle(40);
  assert.equal((await w.popup({ type: "status" })).unlocked, false, "rig: the vault is locked after the browser starts again");
  made.world.tabs.set(TAB, { id: TAB, url: `${SHOP}/login`, active: true });
  return { ...made, w };
}

/**
 * Two accounts on one server, sharing this browser profile: alice (the harness's account, signed in) and bob.
 * [bobHasShop]: bob's personal vault holds BOB_SHOP_DOC. [setup] runs in the harness's setup too.
 */
export async function twoAccounts(opts: { bobHasShop?: boolean; setup?: (ctx: any) => void; signIn?: boolean } = {}): Promise<any> {
  let bob: any = null;
  const made: any = await signedInWorld({
    signIn: opts.signIn ?? true,
    setup: (ctx: any) => {
      bob = ctx.server.addAccount({ email: BOB.email, password: BOB.password });
      if (opts.bobHasShop === true) bob.shopId = bob.addItem(bob.personalVaultId, BOB_SHOP_DOC);
      opts.setup?.(ctx);
    },
  });
  await settle(40);
  made.world.tabs.set(TAB, { id: TAB, url: `${SHOP}/login`, active: true });
  return { ...made, bob };
}

/**
 * While locked: a login caught on [origin]. With [mustOffer] (the default) it is offered on the page as a NEW login (a
 * banner was drawn); without it, whether a banner is drawn while locked is left open (no account known). Returns the
 * offer the banner was drawn with, or null.
 */
export async function captureWhileLocked(w: any, origin: string, username: string, password: string, opts: { mustOffer?: boolean } = {}): Promise<any> {
  const caught = await w.page({ type: "capturedCredential", username, password }, TAB, origin);
  assert.equal(caught?.ok, true, `rig: the capture was taken: ${JSON.stringify(caught)}`);
  if (opts.mustOffer === false) return caught.pending ?? null;
  assert.ok(caught.pending, "rig: a banner was drawn for it while locked");
  assert.equal(updatesLogin(caught.pending), null, "rig: while locked it is offered as a new login");
  return caught.pending;
}

/**
 * While locked: a login caught on [origin] and the person presses Save on its banner. With [mustOffer] (the default) the
 * banner was a NEW-login offer and the press is kept ("locked"); without it, the press is sent as the page would send it
 * and its answer is left open. Returns the offer the banner was drawn with, or null.
 */
export async function pressSaveWhileLocked(w: any, origin: string, username: string, password: string, opts: { mustOffer?: boolean } = {}): Promise<any> {
  const offer = await captureWhileLocked(w, origin, username, password, opts);
  const pressed = await w.page({ type: "resolvePendingSave", action: "save", ...(offer ? { offerSeq: offer.offerSeq } : {}) }, TAB, origin);
  if (opts.mustOffer !== false) assert.equal(pressed?.code, "locked", "rig: the press is kept while locked");
  return offer;
}

/** A full sign-in by password; the work an unlock starts is let land. */
export async function unlockAs(w: any, who: { email: string; password: string }): Promise<void> {
  const r = await w.popup({ type: "unlock", email: who.email, password: who.password });
  assert.equal(r?.ok, true, `rig: ${who.email} signed in: ${JSON.stringify(r)}`);
  await settle(200);
}

/** Every item written by the pushes since push number [from], opened with the key of the vault it went to. */
export function putsSince(server: any, from: number): { itemId: string; vaultId: string; owner: string | null; doc: any }[] {
  const out: { itemId: string; vaultId: string; owner: string | null; doc: any }[] = [];
  for (const body of server.pushes.slice(from)) {
    for (const m of body.mutations ?? []) {
      const owner = server.accounts.find((a: any) => a.vaultKeys.has(m.vaultId)) ?? null;
      let doc: any = null;
      if (m.item && owner !== null) {
        const plain = open(owner.vaultKeys.get(m.vaultId), fromB64(m.item.blob), adItem(m.vaultId, m.itemId, m.item.formatVersion));
        doc = JSON.parse(new TextDecoder().decode(plain));
      }
      out.push({ itemId: m.itemId, vaultId: m.vaultId, owner: owner?.userId ?? null, doc });
    }
  }
  return out;
}

/** The stored row of [itemId] at the server, as the server serves it. */
export function storedAtServer(acct: any, itemId: string): string {
  const row = acct.items.find((i: any) => i.itemId === itemId);
  assert.ok(row, `rig: ${itemId} is stored`);
  return row.blob;
}

/** Another device changes the stored password of [itemId] (a new revision at the server; the next pull reads it). */
export function changedElsewhere(acct: any, itemId: string, doc: any): void {
  const row = acct.items.find((i: any) => i.itemId === itemId);
  row.rev = ++acct.rev;
  row.blob = toB64(seal(acct.vaultKeys.get(row.vaultId), new TextEncoder().encode(JSON.stringify(doc)), adItem(row.vaultId, itemId, row.formatVersion)));
}

/** The tab messages to TAB since message number [from] that draw anything about a save on the page. */
export function shownSince(world: any, from: number): any[] {
  return world.tabMessages.slice(from).filter((m: any) => m.tabId === TAB && SHOWN_ON_PAGE.includes(m.msg?.type));
}

/** The "saved" toasts sent to TAB since message number [from]. */
export function toastsSince(world: any, from: number): any[] {
  return world.tabMessages.slice(from).filter((m: any) => m.tabId === TAB && m.msg?.type === SAVED_TOAST);
}

/** The offers drawn on TAB's top frame since message number [from], in order. */
export function offersSince(world: any, from: number): any[] {
  return world.tabMessages
    .slice(from)
    .filter((m: any) => m.tabId === TAB && (m.frameId === undefined || m.frameId === 0))
    .map((m: any) => offerIn(m.msg))
    .filter((p: any) => p !== null);
}

/** The newest Update offer (by its number) of [itemId] since [from], counting one an answer carried. */
export function newestUpdateOffer(world: any, from: number, itemId: string, answer?: any): any | null {
  const all = offersSince(world, from).filter((p: any) => updatesLogin(p) === itemId);
  const carried = answer?.pending;
  if (carried && updatesLogin(carried) === itemId) all.push(carried);
  all.sort((a: any, b: any) => (a.offerSeq ?? 0) - (b.offerSeq ?? 0));
  return all.at(-1) ?? null;
}

/** The offer the page would draw if it loaded now (null: none). */
export async function offerOnPage(w: any, origin: string): Promise<any> {
  return pendingIn(await w.page(PENDING_READ, TAB, origin));
}

/**
 * Every place in the browser's storage that holds [secret] readable: chrome.storage.local, chrome.storage.sync (this
 * worker life's area), chrome.storage.session, and every IndexedDB record; keys and values, strings and bytes, as the
 * text itself or its base64, base64url or hex spelling. Sealed values hold none of these.
 */
export async function placesHolding(world: any, secret: string): Promise<string[]> {
  const bytes = new TextEncoder().encode(secret);
  const hex = [...bytes].map((b) => b.toString(16).padStart(2, "0")).join("");
  const b64 = Buffer.from(bytes).toString("base64");
  const b64url = Buffer.from(bytes).toString("base64url");
  const forms = [secret, b64, b64url, hex];
  const hits: string[] = [];
  const holds = (s: string) => forms.some((f) => s.includes(f));
  const seen = new Set<unknown>();
  const look = (where: string, v: unknown): void => {
    if (v === null || v === undefined) return;
    if (typeof v === "string") {
      if (holds(v)) hits.push(where);
      return;
    }
    if (typeof v !== "object") return;
    if (seen.has(v)) return;
    seen.add(v);
    if (v instanceof ArrayBuffer) return look(where, new Uint8Array(v));
    if (ArrayBuffer.isView(v)) {
      const u = new Uint8Array(v.buffer, v.byteOffset, v.byteLength);
      let latin = "";
      for (const b of u) latin += String.fromCharCode(b);
      if (holds(latin) || holds(new TextDecoder().decode(u))) hits.push(where);
      return;
    }
    if (v instanceof Map) {
      for (const [k, x] of v) {
        look(`${where}/${String(k)}#key`, typeof k === "string" ? k : null);
        look(`${where}/${String(k)}`, x);
      }
      return;
    }
    for (const [k, x] of Object.entries(v as Record<string, unknown>)) {
      if (holds(k)) hits.push(`${where}/${k}#key`);
      look(`${where}/${k}`, x);
    }
  };
  look("storage.local", world.local);
  look("storage.session", world.session);
  look("indexedDB", world.idb);
  const sync = await (globalThis as any).chrome.storage.sync.get(null);
  look("storage.sync", sync);
  return hits;
}
