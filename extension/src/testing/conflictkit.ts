// What the tests of a replaced version's late copy share (conflict-roads, conflict-check, questionatlock and secondtry, each .harness.test.ts):
// the copy rig with its page open, what the vault holds, a question and its press, answers that are lost or held back,
// other devices' saves, a lock and an unlock.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./bgharness.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, SAVED_HERE_PW, SITE, TAB, type Doc, type Mutation, type Row } from "./copyfilesrig.ts";
import { ITEM_COUNTER_KEY } from "../itemcounter.ts";
import * as offer from "../saveoffer.ts";

export const PUSH = "/api/v1/sync/push";
export const CODE = "JBSWY3DPEHPK3PXP";
export const PHONE_PW = "shop-on-a-phone";
export const HELD_PW = "shop-held-here";
export const NEXT_PW = "shop-saved-next";
/** The password pressed here is the login's, and the other device's stands as one item of its own. */
export const BOTH = { login: SAVED_HERE_PW, others: [ELSEWHERE_PW] };

export type Route = (method: string, path: string, body: any, headers: any) => Response | Promise<Response> | null;
export type CardDoc = Doc & { card?: { number: string; expMonth: string; expYear: string; cardholderName: string } };
export type Hold = { came: boolean; release: () => void };

export const live = (rig: CopyRig): Row[] => rig.rows.filter((r) => r.vaultId === rig.vaultId && !r.deleted);
export const loginDoc = (rig: CopyRig): Doc => rig.openRow(rig.rowOf(rig.x)!);
/** The password the login holds, and those of the vault's other items. */
export const holds = (rig: CopyRig) => ({
  login: rig.rowOf(rig.x) === undefined ? "(deleted)" : loginDoc(rig).login?.password,
  others: live(rig).filter((r) => r.itemId !== rig.x).map((r) => rig.openRow(r).login?.password ?? "").sort(),
});
export const cardText = (rig: CopyRig, row: Row | undefined): string => {
  const card = row === undefined ? undefined : (rig.openRow(row) as CardDoc).card;
  return `${card?.expMonth}/${card?.expYear}`;
};
export const putsOf = (rig: CopyRig, itemId: string): { id: string; from: number }[] => rig.sent.filter((m) => m.op === "put" && m.itemId === itemId).map((m) => ({ id: m.mutationId, from: m.baseItemRev }));
export const status = async (rig: CopyRig): Promise<any> => rig.w.popup({ type: "status", takeLost: true });
export const lines = async (rig: CopyRig): Promise<(string | null)[]> => ((await status(rig)).copyNotices ?? []).map((n: any) => offer.copyNoticeLine(n));
export const why = (rig: CopyRig, answer: unknown): string => `answer ${JSON.stringify(answer)}; items ${JSON.stringify(rig.namesOf(live(rig)))}; trail ${rig.trail.join(" ")}`;

/** One case with a rig of its own, its page open in the active tab. */
export const withRig = (name: string, run: (rig: CopyRig) => Promise<void>): void =>
  void test(name, async () => {
    const rig = await CopyRig.make();
    rig.made.world.tabs.set(TAB, { id: TAB, windowId: 1, url: `${SITE}/account`, active: true });
    try {
      await run(rig);
    } finally {
      rig.dispose();
    }
  });

// ---- the page ----

/** The login's Update asked on the page: the number its press carries. */
export async function ask(rig: CopyRig, password = SAVED_HERE_PW, tab = TAB): Promise<number> {
  const caught = await rig.w.page({ type: "capturedCredential", username: "alice", password }, tab, SITE);
  await settle(40);
  assert.equal(typeof caught?.pending?.offerSeq, "number", `rig: the question is asked: ${JSON.stringify(caught)}`);
  return caught.pending.offerSeq as number;
}
export async function press(rig: CopyRig, offerSeq: number, tab = TAB, site = SITE): Promise<any> {
  const answer = await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq }, tab, site);
  await settle(80);
  return answer;
}
/** The question that stands in [tab], if any. */
export const standing = async (rig: CopyRig, tab = TAB): Promise<any> => (await rig.w.page({ type: "pendingSave" }, tab, SITE))?.pending;

// ---- the server's answers ----

/** The next put of [itemId] lands, and its answer never comes. */
export function loseNextAnswer(rig: CopyRig, itemId = rig.x): void {
  rig.journal = true;
  let done = false;
  rig.loseAnswer = (ms) => !done && ms.some((m) => m.op === "put" && m.itemId === itemId) && (done = true);
}
/** [run], with every answer to a put of [itemId] lost: each one lands. */
export async function withAnswersLost<T>(rig: CopyRig, run: () => Promise<T>, itemId = rig.x): Promise<T> {
  rig.journal = true;
  rig.loseAnswer = (ms) => ms.some((m) => m.op === "put" && m.itemId === itemId);
  const answer = await run();
  assert.ok(rig.trail.includes("answer-lost"), "rig: it landed, and its answer was lost");
  rig.loseAnswer = null;
  return answer;
}
/** [run], with no put of the login reaching the server, and none answered. */
export async function withPutsDropped<T>(rig: CopyRig, run: () => Promise<T>): Promise<T> {
  rig.journal = true;
  rig.dropPush = (ms) => ms.some((m) => m.op === "put" && m.itemId === rig.x);
  const answer = await run();
  assert.ok(rig.trail.includes("push-dropped"), "rig: it never reached the server");
  rig.dropPush = null;
  return answer;
}
/** The puts of every other item never reach the server: each copy waits. */
export const dropCopyPuts = (rig: CopyRig): void => void (rig.dropPush = (ms) => ms.some((m) => m.op === "put" && m.itemId !== rig.x));
/** The next answer that [picks] names is the server's answer of that moment; it comes at [release]. */
function holdAnswer(rig: CopyRig, picks: (method: string, path: string, body: any) => boolean): Hold {
  let free!: () => void;
  const freed = new Promise<void>((r) => (free = r));
  const hold: Hold = { came: false, release: () => free() };
  const inner = rig.made.server.override as Route;
  rig.made.server.override = (method: string, path: string, body: any, headers: any) => {
    const answer = inner(method, path, body, headers);
    if (hold.came || !picks(method, path, body)) return answer;
    hold.came = true;
    return freed.then(() => answer as Response);
  };
  return hold;
}
/** The server takes the next put of [itemId] at once; its answer waits for [release]. */
export const holdAnswerOf = (rig: CopyRig, itemId: string): Hold =>
  holdAnswer(rig, (_method, path, body) => path === PUSH && ((body?.mutations ?? []) as Mutation[]).some((m) => m.op === "put" && m.itemId === itemId));
/** The server takes the next save at once, whatever it saves; its answer waits for [release]. */
export const holdAnswerOfAny = (rig: CopyRig): Hold => holdAnswer(rig, (_method, path) => path === PUSH);
/** The next read of the history of [itemId] is answered as it stands when it is asked for; that answer waits for [release]. */
export const holdHistoryOf = (rig: CopyRig, itemId = rig.x): Hold => holdAnswer(rig, (method, path) => method === "GET" && path === `/api/v1/items/${itemId}/versions`);
/** The browser's store takes the writes of copies' records one by one, each only when [end] is called with its number (from 1);
 *  [asked] says how many have been asked for. After [free], writes are taken at once again. */
export function holdCopyWrites(rig: CopyRig): { asked: () => number; end: (n: number) => void; free: () => void } {
  const ends: (() => void)[] = [];
  const freed: Promise<void>[] = [];
  const at = (n: number): Promise<void> => (freed[n - 1] ??= new Promise<void>((r) => (ends[n - 1] = r)));
  let asked = 0;
  rig.made.world.idbHold = (db: string, op: string, key: unknown) => (db === "andvari-trusted" && op === "put" && String(key).includes("conflictCopy:") ? at(++asked) : null);
  return {
    asked: () => asked,
    end: (n) => (void at(n), ends[n - 1]!()),
    free: () => void (rig.made.world.idbHold = null),
  };
}
/** From now on, until the next worker life, a write of a copy's record can't be taken back once it was asked for: the browser is
 *  committing it, and its abort() throws, as IndexedDB's does then. The harness's own store lets a held write be aborted. */
export function committingCopyWrites(): void {
  const real = (globalThis as any).indexedDB;
  const passed = (from: any, onsuccess: (outer: any) => void): any => {
    const outer: any = {};
    from.onupgradeneeded = () => ((outer.result = from.result), outer.onupgradeneeded?.());
    from.onerror = () => ((outer.error = from.error), outer.onerror?.());
    from.onsuccess = () => onsuccess(outer);
    return outer;
  };
  (globalThis as any).indexedDB = {
    open(name: string, version?: number) {
      const asked = real.open(name, version);
      if (name !== "andvari-trusted") return asked;
      return passed(asked, (outer) => {
        const db = asked.result;
        const begin = db.transaction.bind(db);
        db.transaction = (storeName: string, mode: string) => {
          const tx = begin(storeName, mode);
          const [abort, storeOf] = [tx.abort.bind(tx), tx.objectStore.bind(tx)];
          let committing = false;
          tx.abort = () => {
            if (committing) throw new DOMException("the transaction is already committing", "InvalidStateError");
            abort();
          };
          tx.objectStore = (s: string) => {
            const store = storeOf(s);
            const put = store.put;
            store.put = (v: unknown, k: string) => ((committing ||= String(k).includes("conflictCopy:")), put(v, k));
            return store;
          };
          return tx;
        };
        outer.result = db;
        outer.onsuccess?.();
      });
    },
  };
}
/** Every pull asked for from now on, and every save where [savesToo], waits for [release], and is then answered as the vault stands. */
export function holdPulls(savesToo = false): Hold {
  let free!: () => void;
  const freed = new Promise<void>((r) => (free = r));
  const real = globalThis.fetch;
  const hold: Hold = { came: false, release: () => ((globalThis.fetch = real), free()) };
  globalThis.fetch = (async (input: any, init?: any) => {
    const url = new URL(typeof input === "string" ? input : (input.url ?? String(input)));
    const method = init?.method ?? input.method ?? "GET";
    if (!(method === "GET" && url.pathname === "/api/v1/sync") && !(savesToo && method === "POST" && url.pathname === PUSH)) return real(input, init);
    hold.came = true;
    await freed;
    return real(input, init);
  }) as typeof fetch;
  return hold;
}

/** [run], while the vault can't be read: every pull asked for is left without an answer. */
export async function withoutPulls<T>(run: () => Promise<T>): Promise<T> {
  const real = globalThis.fetch;
  globalThis.fetch = (async (input: any, init?: any) => {
    const url = new URL(typeof input === "string" ? input : (input.url ?? String(input)));
    if ((init?.method ?? input.method ?? "GET") !== "GET" || url.pathname !== "/api/v1/sync") return real(input, init);
    throw new TypeError("fetch failed");
  }) as typeof fetch;
  try {
    return await run();
  } finally {
    globalThis.fetch = real;
  }
}

// ---- other devices ----

/** Another device's change of the login, on the server only. */
export function changedOnTheServer(rig: CopyRig, password = ELSEWHERE_PW, more: Record<string, unknown> = {}): void {
  const now = loginDoc(rig);
  rig.write(rig.x, { ...now, notes: ELSEWHERE_NOTES, login: { ...now.login, password }, ...more } as Doc, Date.now());
}
/** Another device deletes the login, on the server only. */
export function deletedOnTheServer(rig: CopyRig, itemId = rig.x): void {
  const row = rig.rowOf(itemId)!;
  row.deleted = true;
  row.rev = ++rig.acct.rev;
}
/** Another device's save made from an older version, with [counter]: the server takes it and marks the row, and that device
 *  makes no copy of what it replaced. */
export function staleSaveOnTheServer(rig: CopyRig, password: string, counter: number, more: Record<string, unknown> = {}): void {
  changedOnTheServer(rig, password, { [ITEM_COUNTER_KEY]: counter, ...more });
  rig.rowOf(rig.x)!.conflict = true;
}

// ---- a lock, and a Save pressed while locked ----

export async function lock(rig: CopyRig): Promise<void> {
  await rig.w.popup({ type: "lock" });
  await settle(40);
}
export async function unlock(rig: CopyRig): Promise<void> {
  const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
  assert.equal(r?.ok, true, `rig: the vault opens: ${JSON.stringify(r)}`);
  await settle(80);
}
/** How many Saves pressed while locked are still counted at rest. */
export const counted = (rig: CopyRig): number => [...(rig.made.world.trusted() as Map<string, any>)].reduce((n, [k, v]) => n + (k.includes("answeredSaves:") ? (v?.count ?? 0) : 0), 0);
export const toldLost = async (rig: CopyRig): Promise<number> => (await status(rig)).heldSavesLost?.count ?? 0;
export async function pressedWhileLocked(rig: CopyRig, username: string, password: string, tab = TAB): Promise<void> {
  const before = counted(rig);
  await rig.w.page({ type: "capturedCredential", username, password }, tab, SITE);
  const answer = await press(rig, 1, tab);
  assert.deepEqual([answer?.code, counted(rig)], ["locked", before + 1], `rig: the Save waits for the unlock: ${JSON.stringify(answer)}`);
}
/** A login caught in [tab] takes the place of the one that stood there. */
export const anotherLogin = async (rig: CopyRig, tab = TAB): Promise<void> => {
  await rig.w.page({ type: "capturedCredential", username: "kim", password: "kim-pw" }, tab, SITE);
  await settle(40);
};

// ---- a lock, and the question that stood ----

/** How many logins the lock that comes by itself then says were deleted unsaved. */
export async function toldAtLock(rig: CopyRig): Promise<number> {
  await rig.w.alarm("autolock");
  await settle(80);
  const st = await status(rig);
  assert.equal(st.unlocked, false, "rig: locked");
  return st.capturesLost ?? 0;
}
/** The number of the question that still stands in [tab]. */
export async function stillAsked(rig: CopyRig, tab = TAB): Promise<number> {
  const seq = (await standing(rig, tab))?.offerSeq;
  assert.equal(typeof seq, "number", "rig: the question still stands");
  return seq;
}
