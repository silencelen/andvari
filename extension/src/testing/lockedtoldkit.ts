// Shared by the tests of a Save pressed while andvari is locked (lockedsave.told.harness.test.ts and
// lockedsave.toldroads.harness.test.ts): the locked world, the presses, the ways a login is lost, and what is told of it.
// Every check runs the real background.ts, driven through bgharness.ts.
import { strict as assert } from "node:assert";
import * as v8 from "node:v8";
import { Chain, connect, settle } from "./bgharness.ts";
import { pressOf } from "./lockedsaveseam.ts";
import { SHOP, TAB, twoAccounts } from "./lockedsavekit.ts";

/** The names the change adds, all in one place. */
export const RECORD = "answeredSaves:"; // the record at rest: this, then the account's id
const LOST_FIELD = "heldSavesLost"; // the popup's status read: { count, tell }, or null
export const NOT_KEPT = "locked_not_kept"; // the answer to a press on a login that can't wait for the unlock
export type Lost = { count: number; tell: string };
export const dismissOf = (l: Lost): { type: string; [k: string]: unknown } => ({ type: "dismissHeldSavesLost", count: l.count, tell: l.tell });

export const MIN = 60_000;
/** Past the time a press counts by itself, and within the time a login captured while locked is held. */
export const STALE_PRESS = 15 * MIN;
export const PW = "Alice-new-shop-pw-7";
export const NEWS = "https://news.example";
export const NEWS_TAB = 5;
export const NEWS_PW = "News-new-pw-3";
/** Another server, with its own account. */
export const OTHER = "https://other.example";

// ---- the rig ----

/** Alice's vault locked on the shop's page; [setup] as the harness takes it. */
export async function lockedWorld(opts: { setup?: (ctx: any) => void; before?: (made: any) => Promise<void> } = {}): Promise<any> {
  const made = await twoAccounts(opts.setup === undefined ? {} : { setup: opts.setup });
  made.world.tabs.set(NEWS_TAB, { id: NEWS_TAB, url: `${NEWS}/login`, active: false });
  await opts.before?.(made);
  await lockAgain(made);
  return made;
}
/** While locked: a login caught on [origin] in [tab], and Save pressed on its banner; the press is kept for the unlock. */
export async function pressedWhileLocked(made: any, password = PW, tab = TAB, origin = SHOP): Promise<void> {
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password }, tab, origin);
  assert.ok(caught?.pending, `rig: a banner was drawn while locked: ${JSON.stringify(caught)}`);
  await pressKept(made, caught.pending, tab, origin);
}
export async function pressKept(made: any, offer: any, tab = TAB, origin = SHOP): Promise<void> {
  const pressed = await made.w.page(pressOf(offer), tab, origin);
  assert.equal(pressed?.code, "locked", `rig: the press is kept for the unlock: ${JSON.stringify(pressed)}`);
}
export async function unlock(made: any, who: { email: string; password: string } = made.acct): Promise<void> {
  const r = await made.w.popup({ type: "unlock", email: who.email, password: who.password });
  assert.equal(r?.ok, true, `rig: ${who.email} opened the vault: ${JSON.stringify(r)}`);
  await settle(200);
}
export async function lockAgain(made: any): Promise<void> {
  await made.w.popup({ type: "lock" });
  await settle(40);
}
export function closeTab(world: any, tab: number): void {
  world.tabs.delete(tab);
  for (const l of (globalThis as any).chrome.tabs.onRemoved.listeners) l(tab, { windowId: 1, isWindowClosing: false });
}
/** The browser stopped the worker and started it again; with [browserToo], the browser itself was closed and opened. */
export async function restart(made: any, browserToo = false): Promise<void> {
  await settle(80); // what the stopping worker was still writing is written
  if (browserToo) made.world.session.clear();
  made.w = await made.world.start();
  await settle(80);
}
/** The server takes the next save at once, or refuses it; its answer waits for [release]. */
export function holdSave(made: any, lands: boolean): { came: boolean; release: () => void } {
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  const hold = { came: false, release: () => free() };
  made.server.override = (method: string, path: string, body: unknown, headers: unknown, raw: unknown, at: unknown) => {
    if (hold.came || method !== "POST" || !path.endsWith("/sync/push")) return null;
    hold.came = true;
    const answer = lands ? made.server.handle(method, path, body, headers, raw, at) : new Response(JSON.stringify({ error: "no_grant" }), { status: 403, headers: { "content-type": "application/json" } });
    return freed.then(() => answer);
  };
  return hold;
}
/** The next save is slow to reach the server: it gets there at [release], and is answered then. */
export function holdSaveOnItsWay(made: any): { came: boolean; release: () => void } {
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  const hold = { came: false, release: () => free() };
  made.server.override = (method: string, path: string, body: unknown, headers: unknown, raw: unknown, at: unknown) => {
    if (hold.came || method !== "POST" || !path.endsWith("/sync/push")) return null;
    hold.came = true;
    return freed.then(() => made.server.handle(method, path, body, headers, raw, at));
  };
  return hold;
}
/** The next save reaches the server at [release]; the server takes it, and its answer never comes back. */
export function loseAnswer(made: any): { came: boolean; release: () => void } {
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  const hold = { came: false, release: () => free() };
  made.server.override = (method: string, path: string, body: unknown, headers: unknown, raw: unknown, at: unknown) => {
    if (hold.came || method !== "POST" || !path.endsWith("/sync/push")) return null;
    hold.came = true;
    return freed.then(async () => {
      await made.server.handle(method, path, body, headers, raw, at);
      throw new TypeError("Failed to fetch");
    });
  };
  return hold;
}
/** The next read of the vault waits for [release]. */
export function holdVaultRead(made: any): { asked: boolean; release: () => void } {
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  const hold = { asked: false, release: () => free() };
  made.server.override = (method: string, path: string, body: unknown, headers: unknown, raw: unknown, at: unknown) => {
    if (hold.asked || method !== "GET" || !path.startsWith("/api/v1/sync")) return null;
    hold.asked = true;
    return freed.then(() => made.server.handle(method, path, body, headers, raw, at));
  };
  return hold;
}
/** The server answers the next read of the vault at once, as the vault stands then; the answer takes until [release]. */
export function holdVaultAnswer(made: any): { asked: boolean; release: () => void } {
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  const hold = { asked: false, release: () => free() };
  made.server.override = (method: string, path: string, body: unknown, headers: unknown, raw: unknown, at: unknown) => {
    if (hold.asked || method !== "GET" || !path.startsWith("/api/v1/sync")) return null;
    hold.asked = true;
    return Promise.resolve(made.server.handle(method, path, body, headers, raw, at)).then((answer: unknown) => freed.then(() => answer));
  };
  return hold;
}
/** [server] keeps in [acct]'s vault what it is sent, as a real one does; by itself the stand-in answers "applied" and
 *  forgets the item. */
export function keepsItems(server: any, acct: any): void {
  const handle = server.handle.bind(server);
  server.handle = async (method: string, path: string, body: any, headers: any, raw: any, at: any) => {
    const r = await handle(method, path, body, headers, raw, at);
    if (method !== "POST" || path !== "/api/v1/sync/push" || r.status !== 200) return r;
    for (const m of body.mutations ?? []) {
      if (!m.item) continue;
      const row = { itemId: m.itemId, vaultId: m.vaultId, rev: acct.rev, deleted: false, formatVersion: m.item.formatVersion, blob: m.item.blob };
      const i = acct.items.findIndex((x: any) => x.itemId === m.itemId);
      if (i < 0) acct.items.push(row);
      else acct.items[i] = row;
    }
    return r;
  };
}
/** The write of a press's count waits for [release]. */
export function holdCount(made: any): { hit: () => boolean; release: () => void } {
  let free: () => void = () => {};
  let hit = false;
  const freed = new Promise<void>((r) => (free = r));
  made.world.idbHold = (db: string, op: string, key: unknown) => {
    if (db !== "andvari-trusted" || op !== "put" || !String(key).includes(RECORD)) return null;
    hit = true;
    return freed;
  };
  return {
    hit: () => hit,
    release: () => {
      made.world.idbHold = null;
      free();
    },
  };
}
/** Every write of the tabs' record waits for [release]. */
export function holdTabsWrite(): { release: () => void } {
  const area = (globalThis as any).chrome.storage.session;
  const set = area.set;
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  area.set = (items: Record<string, unknown>) => ("tabs" in items ? freed.then(() => set.call(area, items)) : set.call(area, items));
  return {
    release: () => {
      area.set = set;
      free();
    },
  };
}
/** The browser's session storage refuses every write of the tabs' record until [release]. */
export function refuseTabsWrite(): { release: () => void } {
  const area = (globalThis as any).chrome.storage.session;
  const set = area.set;
  area.set = (items: Record<string, unknown>) => ("tabs" in items ? Promise.reject(new Error("QUOTA_BYTES quota exceeded")) : set.call(area, items));
  return { release: () => void (area.set = set) };
}
/** No key store answers, so a captured login is held in the worker's memory only. */
export const noKeyStore = ({ world }: any): void => {
  world.idbFault = (db: string, _op: string, key: unknown) => db === "andvari-session-seal" && key === "sealKey";
};
/** A second server with an account of its own, which the person can choose. */
export function otherServer(made: any): { server: any; acct: any } {
  const server = made.world.serve(OTHER, new Chain({ origin: OTHER }));
  return { server, acct: server.addAccount({ email: "carol@other.example", password: "carol horse" }) };
}
/** The address the first server moves to. */
export const MOVED = "https://moved.smith.example";
/** The first server moves there: both addresses are answered by the same server. */
export function serverMoves(made: any): void {
  made.world.servers.set(MOVED, made.server);
  made.chain.add({ origin: MOVED });
}
/** The server moves, and the person follows it from the popup's notice. */
export async function followMove(made: any): Promise<void> {
  serverMoves(made);
  await made.w.popup({ type: "chooseServer", choice: "own", origin: made.server.origin });
  const followed = await made.w.popup({ type: "followServerChange", hash: made.chain.newest.hash });
  assert.equal(followed?.ok, true, `rig: the move is followed: ${JSON.stringify(followed)}`);
}
export async function chooseServer(made: any, origin: string): Promise<void> {
  const r = await made.w.popup({ type: "chooseServer", choice: "own", origin });
  if (r?.gate) await connect(made.w, origin);
  else assert.equal(r?.ok, true, `rig: ${origin} is the server now: ${JSON.stringify(r)}`);
}

// ---- reading ----

/** What the popup of the open vault is given, as its render reads it. */
export async function told(made: any): Promise<Lost | null> {
  return ((await made.w.popup({ type: "status", takeLost: true }))?.[LOST_FIELD] ?? null) as Lost | null;
}
export const toldCount = async (made: any): Promise<number> => (await told(made))?.count ?? 0;
/** How many captured logins and cards the worker still holds. A held login is sealed in storage, so a search there for its
 *  password finds nothing while it is held too. */
export const held = async (made: any): Promise<number> => (await made.w.popup({ type: "status" }))?.unsavedCaptures;
/** How many captured logins can still be reached in this process: objects with a host, a user name, a password and an address
 *  of their own, counted in a heap snapshot (taking one collects the garbage first). */
export async function loginsInMemory(): Promise<number> {
  const parts: Buffer[] = [];
  for await (const part of v8.getHeapSnapshot()) parts.push(part as Buffer);
  const { snapshot, nodes, edges, strings } = JSON.parse(Buffer.concat(parts).toString("utf8"));
  const { node_fields: nf, node_types: nt, edge_fields: ef, edge_types: et } = snapshot.meta;
  const [type, count, node] = [nf.indexOf("type"), nf.indexOf("edge_count"), nf.length];
  const [kind, name, edge] = [ef.indexOf("type"), ef.indexOf("name_or_index"), ef.length];
  const [object, property] = [nt[type].indexOf("object"), et[kind].indexOf("property")];
  const fields = ["host", "username", "password", "uri"].map((f) => strings.indexOf(f));
  let found = 0;
  let e = 0;
  for (let i = 0; i < nodes.length; i += node) {
    const own = new Set<number>();
    for (const end = e + nodes[i + count] * edge; e < end; e += edge) if (nodes[i + type] === object && edges[e + kind] === property) own.add(edges[e + name]);
    if (fields.every((f) => f >= 0 && own.has(f))) found++;
  }
  return found;
}
/** The counts at rest, by account id. */
export function atRest(made: any): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [k, v] of made.world.trusted() as Map<string, any>) if (k.includes(RECORD)) out[k.slice(k.indexOf(RECORD) + RECORD.length)] = v?.count;
  return out;
}
/** The account is told [count]; the line stands at the next opening, and at the next unlock, until it is dismissed. */
export async function assertToldUntilDismissed(made: any, count: number, why: string): Promise<void> {
  assert.equal(await toldCount(made), count, `the account's open popup is told ${count}: ${why}`);
  assert.equal(await toldCount(made), count, "it stands at the next opening of the popup");
  await lockAgain(made);
  await unlock(made);
  const line = await told(made);
  assert.equal(line?.count, count, "and after another unlock, as nobody dismissed it");
  await made.w.popup(dismissOf(line!));
  assert.equal(await toldCount(made), 0, "dismissed, it is gone");
  assert.deepEqual(atRest(made), {}, "and nothing is left at rest");
}
export async function assertNothingTold(made: any, why: string): Promise<void> {
  assert.equal(await toldCount(made), 0, `nothing is told: ${why}`);
  assert.deepEqual(atRest(made), {}, "and nothing is left at rest");
}
