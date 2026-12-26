// node --test. The roads on which a save made here could still leave a change with no copy and no word, or be called saved
// though the vault does not hold it. Each case plays one through the worker's own messages and then reads the vault:
// - an id sent a second time and answered as landed: the vault is read before "saved" is said;
// - a marked version that this browser keeps off for its lower counter, and one that a save here replaces unseen;
// - what a sign-out takes while a copy, or the line that there is none, still waits;
// - the same form or card sent again while its question stands;
// - a Save pressed while locked, whose own save loses its answer, also in a shared vault that the account then loses;
// - something else under a copy's id, a deleted item brought back, a save beside another one, a code added twice.
// A case named "control" held before these rules too. (The one about a pull asked for before the press stops at its own
// "rig:" step without them: the press then asks for no pull.)
//
// The real background.ts, against the copy rig's server (testing/copyfilesrig.ts), which keeps each item's earlier
// versions and answers a change sent again from its journal.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached, settle } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_PW, ITEM_NAME, SAVED_HERE_PW, SITE, TAB, type Doc, type Mutation, type Row } from "./testing/copyfilesrig.ts";
import { conflictCopyId } from "./conflictcopy.ts";
import * as copyTexts from "./copy.ts";
import { ITEM_COUNTER_KEY } from "./itemcounter.ts";
import { offerOnPage, SHOP, TAB as SHOP_TAB } from "./testing/lockedsavekit.ts";
import { pressOf } from "./testing/lockedsaveseam.ts";
import * as K from "./testing/lockedtoldkit.ts";
import { anotherLogin, ask, BOTH, type CardDoc, cardText, changedOnTheServer, CODE, counted, dropCopyPuts, HELD_PW, type Hold, holdAnswerOf, holds, lines, live, lock, loginDoc, loseNextAnswer, NEXT_PW, PHONE_PW, press, pressedWhileLocked, PUSH, putsOf, type Route, standing, status, toldLost, unlock, why, withAnswersLost, withPutsDropped, withRig } from "./testing/conflictkit.ts";

const OTHER_CODE = "GEZDGNBVGY3TQOJQ";
const LATER_PW = "shop-elsewhere-later";
const OTHER_SITE = "https://other.example";

const counterOf = (rig: CopyRig, row: Row): number => (rig.openRow(row) as Doc & { [ITEM_COUNTER_KEY]?: number })[ITEM_COUNTER_KEY] ?? 0;
/** As the real server deletes: the live version stays in the history, and the row is a deletion. */
function deletedOnTheServer(rig: CopyRig): void {
  const row = rig.rowOf(rig.x)!;
  (rig as unknown as { keepVersion: (r: Row) => void }).keepVersion(structuredClone(row));
  row.deleted = true;
  row.conflict = false;
  row.rev = ++rig.acct.rev;
}
/** The real server answers a put over a deletion as a conflict, with the deletion, and marks nothing; the rig says that it
 *  was applied. */
function answersDeletionsAsTheServer(rig: CopyRig): void {
  const inner = rig.made.server.override as Route;
  rig.made.server.override = (method: string, path: string, body: any, headers: any) => {
    const over = new Map<string, Row>();
    if (method === "POST" && path === PUSH) {
      for (const m of (body?.mutations ?? []) as Mutation[]) {
        const row = rig.rows.find((r) => r.itemId === m.itemId && r.deleted);
        if (m.op === "put" && row !== undefined) over.set(m.mutationId, structuredClone(row));
      }
    }
    const answer = inner(method, path, body, headers);
    if (over.size === 0 || answer === null) return answer;
    return Promise.resolve(answer).then(async (a) => {
      const said: any = await a.json();
      for (const r of said.results) {
        const row = over.get(r.mutationId);
        if (row === undefined || r.status !== "applied") continue;
        const { blob: _blob, ...rest } = row;
        r.status = "conflict";
        r.serverItem = { ...rest, attachmentIds: [], conflict: false };
      }
      return new Response(JSON.stringify(said), { status: 200, headers: { "content-type": "application/json" } });
    });
  };
}
/** No pull gets an answer until the function it answers is called. */
function noPulls(rig: CopyRig): () => void {
  const inner = rig.made.server.override as Route;
  rig.made.server.override = (method: string, path: string, body: any, headers: any) =>
    method === "GET" && path.startsWith("/api/v1/sync") ? Promise.reject(new TypeError("fetch failed")) : inner(method, path, body, headers);
  return () => void (rig.made.server.override = inner);
}
/** The next pull is answered as the vault stands when it is asked for, and that answer comes at [deliver]. Every pull asked
 *  for after it gets none at [end], and from then on pulls are answered as ever. */
function pullDeliveredLate(rig: CopyRig): { asked: number; deliver: () => void; end: () => void } {
  let deliver!: () => void;
  let end!: () => void;
  const delivered = new Promise<void>((r) => (deliver = r));
  const ended = new Promise<void>((r) => (end = r));
  const real = globalThis.fetch;
  const state = { asked: 0, deliver, end: () => (end(), void (globalThis.fetch = real)) };
  globalThis.fetch = (async (input: any, init?: any) => {
    const url = new URL(typeof input === "string" ? input : (input.url ?? String(input)));
    if ((init?.method ?? input.method ?? "GET") !== "GET" || url.pathname !== "/api/v1/sync") return real(input, init);
    if (++state.asked === 1) {
      const answer = await real(input, init);
      await delivered;
      return answer;
    }
    await ended;
    throw new TypeError("fetch failed");
  }) as typeof fetch;
  return state;
}

// ---- an id sent a second time ----

for (const [what, elsewhere, after] of [
  ["changes the password", (rig: CopyRig) => changedOnTheServer(rig), BOTH],
  ["deletes the login", deletedOnTheServer, { login: SAVED_HERE_PW, others: [] }],
] as [string, (rig: CopyRig) => void, object][]) {
  // Would catch: "Saved to your vault." said on the word of the server's journal, while the login holds another password or
  // is no more.
  withRig(`a login's Update lands and its answer is lost, another device ${what}, and nothing is pulled: the second press is called saved with the login holding that password`, async (rig) => {
    answersDeletionsAsTheServer(rig);
    const asked = await ask(rig);
    const first = await withAnswersLost(rig, () => press(rig, asked));
    assert.equal(first?.ok, false, why(rig, first));
    elsewhere(rig);
    const answer = await press(rig, asked);
    assert.deepEqual([answer?.ok, holds(rig).login], [true, SAVED_HERE_PW], why(rig, answer));
    assert.equal(JSON.stringify(await rig.w.popup({ type: "allItems" })).includes(ITEM_NAME), true, "and it is listed here at once");
    const top = Math.max(...rig.earlierVersions(rig.x).map((v) => counterOf(rig, v)));
    assert.ok(counterOf(rig, rig.rowOf(rig.x)!) > top, "above every version of it, so no device takes it for an older one");
    await rig.sync(2);
    assert.deepEqual(holds(rig), after, why(rig, answer));
    const puts = putsOf(rig, rig.x);
    assert.deepEqual([puts.length, puts[1]], [3, puts[0]], "the same save again, then one of its own");
    assert.notEqual(puts[2]!.id, puts[0]!.id);
    assert.deepEqual(await lines(rig), []);
  });
}

// Would catch: the first press's own copy lost where a third version came over it unseen.
withRig("the first press lands over one version made elsewhere, its answer is lost, another version is saved over it, and nothing is pulled: the second press keeps all three passwords", async (rig) => {
  const asked = await ask(rig);
  changedOnTheServer(rig);
  loseNextAnswer(rig);
  await press(rig, asked);
  changedOnTheServer(rig, LATER_PW);
  const answer = await press(rig, asked);
  assert.deepEqual([answer?.ok, holds(rig).login], [true, SAVED_HERE_PW], why(rig, answer));
  await rig.sync(3);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [ELSEWHERE_PW, LATER_PW].sort() }, why(rig, answer));
});

// Would catch: a card called saved with the other device's expiry on it.
withRig("control: a card's Update lands and its answer is lost, another device changes the card, and nothing is pulled: the second press is called saved with the card holding it", async (rig) => {
  const card = { number: "4242424242424242", expMonth: "12", expYear: "2030", cardholderName: "CAROL C" };
  const cardId = crypto.randomUUID();
  rig.write(cardId, { type: "card", name: "Visa", card } as CardDoc);
  await rig.sync();
  await rig.w.page({ type: "captureCard", fields: { ...card, expYear: "2033" } }, TAB, SITE);
  const first = await withAnswersLost(rig, () => rig.w.page({ type: "resolvePendingCardSave", action: "save" }, TAB, SITE), cardId);
  assert.equal(first?.ok, false, why(rig, first));
  rig.write(cardId, { type: "card", name: "Visa", card: { ...card, expMonth: "08", expYear: "2035" } } as CardDoc, Date.now());
  const answer = await rig.w.page({ type: "resolvePendingCardSave", action: "save" }, TAB, SITE);
  await settle(80);
  assert.deepEqual([answer?.ok, cardText(rig, rig.rowOf(cardId))], [true, "12/2033"], why(rig, answer));
  await rig.sync(2);
  assert.deepEqual(live(rig).filter((r) => r.itemId !== cardId && r.itemId !== rig.x).map((r) => cardText(rig, r)), ["08/2035"], "and the other device's card has its copy");
});

// Would catch: "saved" said where the vault could not be read; ids given up, so that a later press lands over the first; or
// something noted of an envelope that is stored nowhere, which would make the real version look like an older one.
withRig("a second press is answered as landed while the vault can't be read: andvari still can't tell, and the next press, under the same id, keeps both passwords", async (rig) => {
  const asked = await ask(rig);
  loseNextAnswer(rig);
  await press(rig, asked);
  changedOnTheServer(rig);
  const back = noPulls(rig);
  const second = await press(rig, asked);
  assert.deepEqual([second?.ok, second?.code], [false, "cannot_tell"], why(rig, second));
  back();
  await rig.sync();
  assert.deepEqual((await status(rig)).itemReplay ?? [], [], "the other device's version is taken for no older one");
  const third = await press(rig, asked);
  assert.equal(third?.ok, true, why(rig, third));
  await rig.sync(2);
  assert.deepEqual(holds(rig), BOTH, why(rig, third));
  const puts = putsOf(rig, rig.x);
  assert.deepEqual(puts[1], puts[0], "the second press went as the first");
});

// Would catch: a pull asked for before the press, and answered before the other device's change, taken for the word on what
// the login holds now.
withRig("a pull asked for before another device's change is delivered after the second press is answered, and no later pull gets an answer: andvari still can't tell, and once a pull comes the next press keeps both passwords", async (rig) => {
  const asked = await ask(rig);
  loseNextAnswer(rig);
  await press(rig, asked);
  const early = pullDeliveredLate(rig);
  const pulling = rig.w.alarm("resync");
  await reached(() => early.asked === 1, "rig: a pull is asked for");
  changedOnTheServer(rig);
  const pressed = rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: asked }, TAB, SITE);
  await reached(() => early.asked === 2, "rig: the press asks for a pull of its own");
  early.deliver();
  await pulling;
  early.end();
  const second = await pressed;
  assert.deepEqual([second?.ok, second?.code], [false, "cannot_tell"], why(rig, second));
  await rig.sync();
  const third = await press(rig, asked);
  assert.equal(third?.ok, true, why(rig, third));
  await rig.sync(2);
  assert.deepEqual(holds(rig), BOTH, why(rig, third));
});

for (const changed of [false, true]) {
  withRig(`control: the first press never reaches the server${changed ? ", and another device changes the password, unseen here" : ""}: the second one is stored, once, and called saved`, async (rig) => {
    const asked = await ask(rig);
    const first = await withPutsDropped(rig, () => press(rig, asked));
    assert.equal(first?.ok, false, why(rig, first));
    if (changed) changedOnTheServer(rig);
    const answer = await press(rig, asked);
    assert.deepEqual([answer?.ok, putsOf(rig, rig.x).length], [true, 1], why(rig, answer));
    await rig.sync(2);
    assert.deepEqual(holds(rig), changed ? BOTH : { login: SAVED_HERE_PW, others: [] }, why(rig, answer));
  });
}

// ---- a version the server marked ----

/** This browser holds a version some saves ahead of the one a phone last saw. The phone's save lands over it, the server
 *  marks it, and the phone is gone before it makes a copy. Its counter is the lower one, so this browser keeps it off. */
async function phoneBehind(rig: CopyRig): Promise<void> {
  changedOnTheServer(rig, HELD_PW, { [ITEM_COUNTER_KEY]: 9 });
  await rig.sync();
  changedOnTheServer(rig, PHONE_PW, { [ITEM_COUNTER_KEY]: 3 });
  rig.rowOf(rig.x)!.conflict = true;
  await rig.sync();
}
for (const [road, save, login] of [
  ["a password asked about after it", async (rig: CopyRig) => press(rig, await ask(rig)), SAVED_HERE_PW],
  ["a one-time code", (rig: CopyRig) => rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE }), HELD_PW],
  ["another site", (rig: CopyRig) => rig.w.popup({ type: "linkUri", itemId: rig.x, host: "https://shop-two.example" }), HELD_PW],
] as [string, (rig: CopyRig) => Promise<any>, string][]) {
  // Would catch: a save that names the revision of a version nobody here was shown, takes the server's mark off, and leaves
  // that version nowhere but in the history. And a needless copy of the version held here, which the save was made from.
  withRig(`a phone's save, marked by the server, is kept off here for its lower counter: ${road} saved from here leaves the phone's password a copy`, async (rig) => {
    await phoneBehind(rig);
    const answer = await save(rig);
    await settle(80);
    assert.equal(answer?.ok, true, why(rig, answer));
    await rig.sync(2);
    assert.deepEqual(holds(rig), { login, others: [PHONE_PW] }, why(rig, answer));
  });
}

withRig("control: the row kept off is said once, however many pulls bring it, also in a worker started later, and once dismissed it is said no more", async (rig) => {
  await phoneBehind(rig);
  await rig.sync(3);
  await rig.restartWorker();
  await rig.sync(2);
  const told = (await status(rig)).itemReplay;
  assert.deepEqual((told ?? []).map((n: any) => [n.reason, n.count]), [["older", 1]], JSON.stringify(told));
  await rig.w.popup({ type: "dismissItemReplay", vaultId: told[0].vaultId, reason: told[0].reason, setAside: false, count: 1 });
  await rig.restartWorker();
  await rig.sync(3);
  assert.deepEqual(((await status(rig)).itemReplay ?? []).filter((n: any) => n.dismissed !== true), []);
});

/** Another device changes the password; a phone's save replaces that, is marked, and no copy is made. Nothing is pulled. */
function replacedOnAPhone(rig: CopyRig): void {
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  changedOnTheServer(rig, PHONE_PW, { [ITEM_COUNTER_KEY]: 8, notes: "saved on a phone" });
  rig.rowOf(rig.x)!.conflict = true;
}
for (const readable of [true, false]) {
  // Would catch: only the version just replaced copied, and the one under it left two versions down, where no client looks.
  withRig(`a phone's save replaced another device's password, and this browser has not pulled that: a save here leaves both a copy${readable ? "" : ", also where the item's history can't be read until later"}`, async (rig) => {
    replacedOnAPhone(rig);
    if (!readable) rig.refuseVersions = () => "offline";
    const answer = await press(rig, await ask(rig));
    assert.equal(answer?.ok, true, why(rig, answer));
    await rig.sync();
    rig.refuseVersions = null;
    await rig.sync(2);
    assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [ELSEWHERE_PW, PHONE_PW].sort() }, why(rig, answer));
    assert.deepEqual(await lines(rig), []);
  });
}

// Would catch: the record of the phone's save taken for a change made here, so that an older question goes on past it.
withRig("a question stands, a phone's marked save is pulled, and a save made here before the press never reaches the server: after a stop of the worker the press keeps the phone's password", async (rig) => {
  changedOnTheServer(rig, HELD_PW, { [ITEM_COUNTER_KEY]: 7 });
  await rig.sync();
  await ask(rig);
  changedOnTheServer(rig, PHONE_PW, { [ITEM_COUNTER_KEY]: 8 });
  rig.rowOf(rig.x)!.conflict = true;
  await rig.sync();
  rig.dropPush = () => true;
  await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
  await settle(80);
  await rig.restartWorker();
  rig.lift();
  await rig.sync(2);
  const again = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  const answer = await press(rig, again?.offerSeq);
  await rig.sync(2);
  assert.equal(answer?.ok, true, why(rig, answer));
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [HELD_PW, PHONE_PW].sort() }, why(rig, answer));
});

// ---- what a sign-out takes ----

// Would catch: the only copy deleted by a sign-out nobody asked about, with the mark that names the version gone already.
withRig("a save here takes another device's mark off, the copy it held for that waits, and a sign-out comes: that account's next sign-in makes the copy again", async (rig) => {
  replacedOnAPhone(rig);
  await rig.sync();
  dropCopyPuts(rig);
  const answer = await press(rig, await ask(rig));
  assert.deepEqual([answer?.ok, rig.marked()], [true, false], why(rig, answer));
  await rig.w.popup({ type: "signOut" });
  rig.lift();
  await unlock(rig);
  await rig.sync(2);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [ELSEWHERE_PW] }, why(rig, answer));
});

const GONE = (copyTexts.COPY_REPLACED_GONE ?? "(no such line)").replace("{0}", ITEM_NAME);
/** A save's answer comes after a lock, and the server no longer holds the version it replaced: the popup says so. */
async function saidGone(rig: CopyRig): Promise<void> {
  rig.journal = true;
  const hold = holdAnswerOf(rig, rig.x);
  changedOnTheServer(rig);
  const asked = await ask(rig);
  const saved = rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: asked }, TAB, SITE);
  await reached(() => hold.came, "rig: the save reached the server");
  await rig.w.popup({ type: "lock" });
  hold.release();
  await saved;
  (rig as unknown as { versions: Map<string, unknown> }).versions.delete(rig.x);
  await unlock(rig);
  await rig.sync();
  assert.deepEqual(await lines(rig), [GONE], "it is said after the unlock");
}
const dismissLines = async (rig: CopyRig): Promise<void> => void (await rig.w.popup({ type: "dismissCopyNotices", copyIds: (await status(rig)).copyNotices.map((n: any) => n.copyId) }));

// Would catch: a version gone for good, and the one line that says so deleted unread.
withRig("the line that a replaced version is gone stands unread when a sign-out comes: that account's next sign-in says it again, until it is dismissed", async (rig) => {
  await saidGone(rig);
  await rig.w.popup({ type: "signOut" });
  await unlock(rig);
  await rig.sync(2);
  assert.deepEqual(await lines(rig), [GONE], "and again after the next sign-in, once");
  await dismissLines(rig);
  await rig.w.popup({ type: "signOut" });
  await unlock(rig);
  await rig.sync(2);
  assert.deepEqual(await lines(rig), [], "dismissed, it is said no more");
});

// Would catch: a dismissed line said again by each worker the browser starts later.
withRig("that line is dismissed in a worker started later, and the browser stops that worker before any pull: it is said no more", async (rig) => {
  await saidGone(rig);
  await rig.restartWorker();
  assert.deepEqual(await lines(rig), [GONE], "rig: it still stands");
  await dismissLines(rig);
  await rig.restartWorker();
  await rig.sync(2);
  assert.deepEqual(await lines(rig), []);
});

// ---- the same form or card sent again ----

// Would catch: the person's own first save taken for another device's change.
withRig("a question is pressed over a newer version, its answer is lost, and the form is sent again: the other device's password has its copy, and the first save made here has none", async (rig) => {
  const asked = await ask(rig);
  changedOnTheServer(rig);
  await rig.sync();
  loseNextAnswer(rig);
  await press(rig, asked);
  const answer = await press(rig, await ask(rig));
  await rig.sync(3);
  assert.deepEqual(holds(rig), BOTH, why(rig, answer));
  const puts = putsOf(rig, rig.x);
  assert.deepEqual(puts, [puts[0], puts[0]], "one save, sent twice");
});

// Would catch: a card's question moved to the newest version by the page's own second try.
withRig("a card's question stands, another device changes the card, and the same card is sent again: the press keeps both", async (rig) => {
  const card = { number: "4242424242424242", expMonth: "12", expYear: "2030", cardholderName: "CAROL C" };
  const cardId = crypto.randomUUID();
  rig.write(cardId, { type: "card", name: "Visa", card } as CardDoc);
  await rig.sync();
  const caught = { type: "captureCard", fields: { ...card, expYear: "2033" } };
  await rig.w.page(caught, TAB, SITE);
  rig.write(cardId, { type: "card", name: "Visa", card: { ...card, expMonth: "08", expYear: "2035" } } as CardDoc, Date.now());
  await rig.sync();
  await new Promise((r) => setTimeout(r, 1_600)); // the worker takes the same number twice in one moment for one capture
  await rig.w.page(caught, TAB, SITE);
  const answer = await rig.w.page({ type: "resolvePendingCardSave", action: "save" }, TAB, SITE);
  await settle(80);
  await rig.sync(2);
  assert.deepEqual([cardText(rig, rig.rowOf(cardId)), ...rig.others().filter((r) => r.itemId !== cardId).map((r) => cardText(rig, r))], ["12/2033", "08/2035"], why(rig, answer));
});

// ---- a Save pressed while locked, and its save's answer lost ----

for (const how of ["a newer login is caught in that tab", "the vault locks"] as const) {
  // Would catch: a login that the vault holds said to be deleted unsaved, in the open popup or in the locked one.
  withRig(`a Save pressed while locked becomes an Update, it lands and its answer is lost, a pull finds it, and ${how}: nothing is said to be lost`, async (rig) => {
    await lock(rig);
    await pressedWhileLocked(rig, "alice", SAVED_HERE_PW);
    await unlock(rig);
    const asked = (await standing(rig))?.offerSeq;
    const first = await withAnswersLost(rig, () => press(rig, asked));
    assert.equal(first?.ok, false, why(rig, first));
    await rig.sync(2);
    if (how === "the vault locks") {
      await lock(rig);
      assert.equal((await status(rig)).capturesLost, 0, "the locked popup names no login lost");
      await unlock(rig);
    } else await anotherLogin(rig);
    await rig.sync();
    assert.equal(await toldLost(rig), 0, `the login holds ${holds(rig).login}, and it is said not to be saved`);
    assert.equal(counted(rig), 0, "and the count is settled");
  });
}

// Would catch: the same for a new login, which leaves no version behind and so had no record.
withRig("a new login's Save pressed while locked lands at the unlock and its answer is lost, and the vault locks: nothing is said to be lost, and the login is there once", async (rig) => {
  await lock(rig);
  await pressedWhileLocked(rig, "zoe", "zoe-pw");
  rig.journal = true;
  let done = false;
  rig.loseAnswer = (ms) => !done && ms.some((m) => m.op === "put" && m.itemId !== rig.x) && (done = true);
  await unlock(rig);
  assert.equal(done, true, "rig: it landed, and its answer is lost");
  await lock(rig);
  await unlock(rig);
  assert.equal(await toldLost(rig), 0, "the vault holds that login, and it is said not to be saved");
  await rig.sync();
  assert.deepEqual([await toldLost(rig), counted(rig), holds(rig).others], [0, 0, ["zoe-pw"]]);
  assert.deepEqual(await lines(rig), [], "and nothing is said of a version replaced");
});

// Would catch: a loss told while nobody can tell yet.
withRig("the save of a Save pressed while locked has no answer, another device changes the login, and its history can't be read: nothing is told until it can, and then the count is settled", async (rig) => {
  await lock(rig);
  await pressedWhileLocked(rig, "alice", SAVED_HERE_PW);
  await unlock(rig);
  loseNextAnswer(rig);
  await press(rig, (await standing(rig))?.offerSeq);
  changedOnTheServer(rig);
  rig.refuseVersions = () => "offline";
  await anotherLogin(rig);
  await rig.sync();
  assert.deepEqual([await toldLost(rig), counted(rig)], [0, 1], "it may have landed: nothing is told, and it is still counted");
  rig.refuseVersions = null;
  await rig.sync();
  assert.deepEqual([await toldLost(rig), counted(rig)], [0, 0], "it had landed");
});

for (const [what, username] of [["an Update", "alice"], ["a new login", "zoe"]] as const) {
  withRig(`control: a Save pressed while locked becomes ${what} that never reaches the server, and another login takes its tab: its loss is told`, async (rig) => {
    await lock(rig);
    await pressedWhileLocked(rig, username, SAVED_HERE_PW);
    rig.dropPush = () => true;
    await unlock(rig);
    if (username === "alice") await press(rig, (await standing(rig))?.offerSeq);
    rig.lift();
    await rig.sync();
    await anotherLogin(rig);
    await rig.sync();
    assert.deepEqual([await toldLost(rig), counted(rig)], [1, 1]);
  });
}

/** Two Saves pressed while locked: the login's new password, and another login that is lost before the unlock. */
async function twoPressedOneLost(rig: CopyRig): Promise<void> {
  await lock(rig);
  await pressedWhileLocked(rig, "alice", SAVED_HERE_PW);
  await pressedWhileLocked(rig, "zoe", "zoe-pw", TAB + 1);
  await anotherLogin(rig, TAB + 1);
  await unlock(rig);
  assert.deepEqual([await toldLost(rig), counted(rig)], [1, 2], "rig: one is lost, and one waits for its press");
}
// Would catch: one Save settled twice, by a pull and by the record a later worker reads, so that the other login's loss goes
// untold.
withRig("two Saves pressed while locked, one login lost: the other one's save loses its answer, a pull finds it, its copy waits, and the browser stops andvari: one loss is told, before and after", async (rig) => {
  await twoPressedOneLost(rig);
  changedOnTheServer(rig);
  dropCopyPuts(rig);
  loseNextAnswer(rig);
  await press(rig, (await standing(rig))?.offerSeq);
  await rig.sync();
  await anotherLogin(rig);
  assert.deepEqual([await toldLost(rig), counted(rig)], [1, 1], "the one that landed is settled");
  await rig.restartWorker();
  await rig.sync();
  assert.deepEqual([await toldLost(rig), counted(rig)], [1, 1], "once");
  rig.lift();
  await rig.sync();
  assert.deepEqual([await toldLost(rig), counted(rig), holds(rig).others], [1, 1, [ELSEWHERE_PW]]);
});

// Would catch: one Save settled twice, as the first save lands (for the login caught again) and from the record a later
// worker reads, so that the other login's loss goes untold.
for (const again of [false, true]) withRig(`two Saves pressed while locked, one login lost: the vault locks while the other one's save is on its way over another device's version, ${again ? "the site sends that login again, " : ""}and the browser stops andvari after the answer: one loss is told`, async (rig) => {
  await twoPressedOneLost(rig);
  rig.journal = true;
  changedOnTheServer(rig);
  const hold = holdAnswerOf(rig, rig.x);
  const saving = rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await standing(rig))?.offerSeq }, TAB, SITE);
  await reached(() => hold.came, "rig: the save reached the server");
  await lock(rig);
  if (again) await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
  assert.equal((await rig.w.popup({ type: "status" }))?.unsavedCaptures, again ? 1 : 0, "rig: held again while locked, or not");
  hold.release();
  await saving;
  await settle(80);
  await rig.restartWorker();
  await unlock(rig);
  assert.equal(await toldLost(rig), 1, "as the popup opens after the unlock");
  await rig.sync();
  assert.deepEqual([await toldLost(rig), counted(rig), holds(rig).others], [1, 1, [ELSEWHERE_PW]]);
});

// ---- a Save pressed while locked goes to a shared vault, and the account loses that vault before anyone can tell whether it landed ----

/** Saves go to a shared vault, which holds the shop's login with an old password if [update]. Save is pressed while locked, then
 *  again on the banner that asks for that vault. That save reaches the server if [lands], and its answer never comes back. The
 *  browser is started again before the first press, so the banner drawn then doesn't know the old login. */
async function savedIntoTheTeamVault({ update = false, lands = false } = {}): Promise<{ made: any; team: string }> {
  let team = "";
  const made = await K.lockedWorld({
    setup: ({ acct }: any) => {
      team = acct.addSharedVault({});
      if (update) acct.addItem(team, { type: "login", name: "Shop", login: { username: "sam", password: "Shop-old-pw-1", uris: [`${SHOP}/`] } });
    },
  });
  K.keepsItems(made.server, made.acct);
  await K.unlock(made);
  assert.equal((await made.w.popup({ type: "setSaveVault", vaultId: team, asDefault: true }))?.ok, true, "rig: the vault for new logins");
  await K.lockAgain(made);
  await K.restart(made, true);
  await K.pressedWhileLocked(made);
  await K.unlock(made);
  // The Update of a login in a shared vault is asked where the site sends that login in the open vault: it takes over the Save pressed before.
  if (update) await made.w.page({ type: "capturedCredential", username: "sam", password: K.PW }, SHOP_TAB, SHOP);
  const offer = await offerOnPage(made.w, SHOP);
  assert.equal(typeof offer?.updatesItemId === "string", update, `rig: asked again, for the shared vault: ${JSON.stringify(offer)}`);
  let came = false;
  made.server.override = (method: string, path: string, body: unknown, headers: unknown, raw: unknown, at: unknown) => {
    if (came || method !== "POST" || !path.endsWith("/sync/push")) return null;
    came = true;
    return Promise.resolve(lands ? made.server.handle(method, path, body, headers, raw, at) : null).then(() => {
      throw new TypeError("Failed to fetch");
    });
  };
  const pressed = await made.w.page(pressOf(offer), SHOP_TAB, SHOP);
  assert.deepEqual([came, pressed?.ok], [true, false], `rig: its answer is lost: ${JSON.stringify(pressed)}`);
  // As the real server answers for an item that the account doesn't have.
  made.server.override = (method: string, path: string) =>
    method === "GET" && path.endsWith("/versions") && !made.acct.items.some((i: any) => path.includes(i.itemId))
      ? new Response(JSON.stringify({ error: "no_grant", message: "no_grant" }), { status: 403, headers: { "content-type": "application/json" } })
      : null;
  return { made, team };
}
/** The account no longer has [team]: its owner took it off, or deleted the vault. */
function loseTheVault(made: any, team: string, how: "remove" | "delete" = "remove"): void {
  made.acct.addLogEntry(team, how);
  made.acct.grants = made.acct.grants.filter((g: any) => g.vaultId !== team);
  made.acct.items = made.acct.items.filter((i: any) => i.vaultId !== team);
}
const syncs = async (made: any): Promise<void> => {
  await made.w.alarm("resync");
  await settle(120);
};
const recordsAtRest = (made: any): number => [...(made.world.trusted() as Map<string, unknown>).keys()].filter((k) => k.includes("sentSave:")).length;
/** What the popup says is lost: as it opens, after a lock and an unlock, and in a worker started anew. */
async function lossTold(made: any): Promise<number[]> {
  const told = [await K.toldCount(made)];
  await K.lockAgain(made);
  await K.unlock(made);
  told.push(await K.toldCount(made));
  await K.restart(made);
  told.push(await K.toldCount(made));
  return told;
}

for (const [what, how, update] of [
  ["the account is taken off that vault", "remove", false],
  ["that vault is deleted", "delete", false],
  ["the account is taken off that vault", "remove", true],
] as const) {
  // Would catch: a login that no vault of the account holds, never told, since its save's record waits for a vault that doesn't come back.
  test(`control: ${update ? "an Update of a login in a shared vault" : "a new login's save to a shared vault"}, from a Save pressed while locked, never reaches the server, its answer is lost, and ${what}: once its tab is closed it is told, until the line is dismissed`, async () => {
    const { made, team } = await savedIntoTheTeamVault({ update });
    loseTheVault(made, team, how);
    await syncs(made);
    assert.equal(await K.toldCount(made), 0, "a tab still holds it");
    K.closeTab(made.world, SHOP_TAB);
    await settle(40);
    assert.deepEqual(await lossTold(made), [1, 1, 1], "no vault of the account holds it");
    await made.w.popup(K.dismissOf((await K.told(made))!));
    assert.deepEqual(await lossTold(made), [0, 0, 0], "it was dismissed");
    assert.ok(recordsAtRest(made) <= (update ? 1 : 0), "only what can still owe a copy of the password it replaced waits for that vault");
  });
}

const QUICK_PIN = "Tq7#kw2pZ";
const A_CODE = "123456";
const opened = async (made: any, msg: object): Promise<void> => {
  const r = await made.w.popup(msg);
  assert.equal(r?.ok, true, `rig: the vault opens: ${JSON.stringify(r)}`);
  await settle(200);
};
for (const [how, shut, opens, open] of [
  ["andvari locks", async (made: any) => K.lockAgain(made), "as the vault opens", async (made: any) => K.unlock(made)],
  ["the browser stops andvari", async (made: any) => K.restart(made, true), "as the vault opens", async (made: any) => K.unlock(made)],
  ["the person signs out", async (made: any) => void (await made.w.popup({ type: "signOut" })), "as the vault opens", async (made: any) => K.unlock(made)],
  [
    "andvari locks",
    async (made: any) => {
      await opened(made, { type: "enrollQuickUnlock", pin: QUICK_PIN });
      await K.lockAgain(made);
      const inner = made.server.override; // the harness's server has no refresh of its own, which a PIN asks for
      made.server.override = (method: string, path: string, body: any, ...more: unknown[]) =>
        path === "/api/v1/auth/refresh" ? new Response(JSON.stringify({ accessToken: body.refreshToken.replace(/^rt-/, "at-"), refreshToken: body.refreshToken }), { status: 200, headers: { "content-type": "application/json" } }) : inner(method, path, body, ...more);
    },
    "as a PIN opens the vault",
    async (made: any) => opened(made, { type: "unlockWithPin", pin: QUICK_PIN }),
  ],
  [
    "andvari locks",
    async (made: any) => K.lockAgain(made),
    "as the vault opens with a one-time code",
    async (made: any) => {
      made.acct.totp = A_CODE;
      assert.equal((await made.w.popup({ type: "unlock", email: made.acct.email, password: made.acct.password }))?.code, "totp_required", "rig: a code is asked for");
      await opened(made, { type: "unlockTotp", code: A_CODE });
    },
  ],
] as const) {
  // Would catch: a login that is told only once a sync comes. Where nothing but the five-minute one does, someone who opens the vault for less than that is never told.
  test(`control: a new login's save to a shared vault, from a Save pressed while locked, never reaches the server, its answer is lost, ${how} before any sync, and the account is taken off that vault: it is told ${opens}, with no further sync`, async () => {
    const { made, team } = await savedIntoTheTeamVault();
    K.closeTab(made.world, SHOP_TAB);
    await settle(40);
    await shut(made);
    loseTheVault(made, team);
    await open(made);
    assert.equal(await K.toldCount(made), 1);
  });
}

for (const [what, lands, count] of [
  ["lands in a shared vault and its answer is lost, and the account keeps that vault: nothing is told", true, 0],
  ["to a shared vault never reaches the server and its answer is lost, and the account keeps that vault: it is told", false, 1],
] as const) {
  test(`${lands ? "" : "control: "}a new login's save, from a Save pressed while locked, ${what}`, async () => {
    const { made } = await savedIntoTheTeamVault({ lands });
    K.closeTab(made.world, SHOP_TAB);
    await settle(40);
    await syncs(made);
    assert.deepEqual(await lossTold(made), [count, count, count], lands ? "that vault holds it" : "no vault holds it");
  });
}

// Would catch: a loss told while the record of that save still names its Save at rest. A later worker counts it as waiting from there, and another
// login's loss goes untold.
test("control: such a vault is lost while the browser's store takes no record of a save: the loss is told once the store has taken it, and another login lost after it is told too", async () => {
  const { made, team } = await savedIntoTheTeamVault({ update: true });
  loseTheVault(made, team);
  K.closeTab(made.world, SHOP_TAB);
  await settle(40);
  made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "put" && String(key).includes("sentSave:");
  await syncs(made);
  const refused = await K.toldCount(made);
  made.world.idbFault = null;
  await syncs(made);
  const line = await K.told(made);
  assert.equal(await K.toldCount(made), 1, `told once the store took it (while it refused: ${refused})`);
  await made.w.popup(K.dismissOf(line!));
  await K.lockAgain(made);
  made.world.tabs.set(SHOP_TAB, { id: SHOP_TAB, url: `${SHOP}/login`, active: true });
  await K.pressedWhileLocked(made, "Another-pw-9");
  K.closeTab(made.world, SHOP_TAB);
  await K.unlock(made);
  await K.restart(made);
  await syncs(made);
  assert.equal(await K.toldCount(made), 1, "the login lost after it");
});

// ---- something else under the copy's id, and a deleted item brought back ----

// Would catch: the item's own value under the copy's id, written by a device that never had the replaced version, taken for
// that version's copy.
withRig("the vault locks while a save's answer is on its way, and another device writes the login's own value under the copy's id: the replaced password still gets its copy", async (rig) => {
  rig.journal = true;
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  const asked = await ask(rig);
  const hold = holdAnswerOf(rig, rig.x);
  const saved = rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: asked }, TAB, SITE);
  await reached(() => hold.came, "rig: the save reached the server");
  await lock(rig);
  hold.release();
  await saved;
  rig.writeWinnerCopy(conflictCopyId(rig.x, rig.rowOf(rig.x)!.rev));
  await unlock(rig);
  await rig.sync(2);
  assert.deepEqual(holds(rig), BOTH, why(rig, null));
});

// Would catch: this browser's own mark on an item the server did not mark, so that the next save copies the version from
// before the deletion.
withRig("control: a save brings back a login that was deleted elsewhere, and a one-time code is added before any pull: no copy is made, since nobody else changed the login", async (rig) => {
  answersDeletionsAsTheServer(rig);
  const asked = await ask(rig);
  deletedOnTheServer(rig);
  const answer = await press(rig, asked);
  const code = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
  assert.deepEqual([answer?.ok, code?.ok], [true, true], why(rig, code));
  await rig.sync(2);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [] }, why(rig, answer));
});

// ---- a save beside another one ----

for (const [what, first] of [
  ["another login's save is on its way", async (rig: CopyRig): Promise<{ hold: Hold; saving: Promise<any> }> => {
    const other = crypto.randomUUID();
    rig.write(other, { type: "login", name: "other", login: { username: "carol", password: "o1", uris: [OTHER_SITE] } });
    await rig.sync();
    loseNextAnswer(rig);
    await press(rig, await ask(rig));
    const caught = await rig.w.page({ type: "capturedCredential", username: "carol", password: "o2" }, TAB + 1, OTHER_SITE);
    const hold = holdAnswerOf(rig, other);
    return { hold, saving: rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught?.pending?.offerSeq }, TAB + 1, OTHER_SITE) };
  }],
  ["another tab's save of the same login is on its way", async (rig: CopyRig): Promise<{ hold: Hold; saving: Promise<any> }> => {
    const asked = await ask(rig, SAVED_HERE_PW, TAB + 1);
    const hold = holdAnswerOf(rig, rig.x);
    return { hold, saving: rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: asked }, TAB + 1, SITE) };
  }],
] as [string, (rig: CopyRig) => Promise<{ hold: Hold; saving: Promise<any> }>][]) {
  // Would catch: a press that fails at once for a save that is over a moment later.
  withRig(`${what}, and a login with a save not settled yet is saved: the press waits for it, then lands`, async (rig) => {
    const { hold, saving } = await first(rig);
    await reached(() => hold.came, "rig: that save reached the server");
    const next = await ask(rig, NEXT_PW);
    const pressed = rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: next }, TAB, SITE);
    await settle(300);
    hold.release();
    assert.equal((await saving)?.ok, true, "rig: that save lands");
    const answer = await pressed;
    assert.equal(answer?.ok, true, why(rig, answer));
    await rig.sync(2);
    assert.equal(holds(rig).login, NEXT_PW);
    assert.ok(!holds(rig).others.includes(SAVED_HERE_PW), "and no copy is made of the save made here before it");
  });
}

// ---- a code added twice ----

// Would catch: "This login already has a one-time code" said to the person whose own code it is.
withRig("a one-time code's answer is lost and the same code is added again: it is answered as added, with nothing sent; another code is still refused", async (rig) => {
  loseNextAnswer(rig);
  const first = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
  assert.equal(first?.ok, false, "rig: its answer is lost");
  await settle(80);
  const again = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
  assert.equal(again?.ok, true, why(rig, again));
  assert.equal(putsOf(rig, rig.x).length, 1);
  const other = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: OTHER_CODE });
  assert.deepEqual([other?.ok, other?.code], [false, "exists"]);
});

// ---- the record itself ----

// Would catch: a new login's save said to have replaced a version, or judged from a history it does not have.
test("the record of a new login's save: it replaced nothing, it waits while its item isn't listed, and it holds the mark of its Save", async () => {
  const { readSentSave, sentSaveEnd } = await import("./sentsaves.ts");
  const record = { itemId: crypto.randomUUID(), vaultId: crypto.randomUUID(), baseRev: 0, sums: ["a".repeat(64)], counted: crypto.randomUUID() };
  const version = { rev: 3, blob: "x", formatVersion: 1, archivedAt: 0 };
  assert.equal(sentSaveEnd(record, { rev: 9, blob: "later", marked: true }, null), "nothing", "its item is there");
  assert.equal(sentSaveEnd(record, undefined, [version]), "waits");
  assert.deepEqual(readSentSave({ ...record }), record);
  assert.equal(readSentSave({ ...record, counted: "shop" }), null);
});
