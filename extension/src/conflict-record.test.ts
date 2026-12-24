// node --test. The record a save keeps of itself (sentsaves.ts). A save over an item that exists may replace a version made
// elsewhere, and its answer, which says so, can be lost, come after a lock or a sign-out, or never reach a worker the
// browser stopped. So a small sealed record of the save is at rest before it leaves, and a later unlock, sign-in or sync
// settles it from the item's history. These tests read that record and what is made of it:
// - what it holds, under whose key, and when it goes;
// - that a save never waits long for it, and that it is never counted or shown as a copy that waits;
// - that it outlives a stopped worker and a sign-out, also where the server's mark is gone meanwhile, and
//   opens for its own account only;
// - what a second press sends after a lost answer, and what is said where no copy can be made.
// conflict-copy-told.test.ts holds the roads themselves.
//
// The real background.ts, against the copy rig's server (testing/copyfilesrig.ts).
import { strict as assert } from "node:assert";
import { createHash } from "node:crypto";
import { test } from "node:test";
import { reached, settle } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, PASSPORT, PASSPORT_NAME, RECEIPT, RECEIPT_NAME, SAVED_HERE_PW, SITE, TAB, type Doc, type Mutation, type Played } from "./testing/copyfilesrig.ts";
import { conflictCopyId } from "./conflictcopy.ts";
import * as copyTexts from "./copy.ts";
import { adConflictCopy, conflictCopyKey, fromB64, open } from "./crypto.ts";
import * as errorTexts from "./errors.ts";
import { ITEM_COUNTER_KEY } from "./itemcounter.ts";
import * as offer from "./saveoffer.ts";

const PUSH = "/api/v1/sync/push";
const TRUSTED = "andvari-trusted";
const NEXT_PW = "shop-saved-next";
/** The counters of the versions other devices write: above every one this browser has seen, as after a few saves there. */
const OTHER_COUNTER = 7;
const LATER_COUNTER = 40;
const ITS_FILES = new Map([
  [PASSPORT_NAME, PASSPORT],
  [RECEIPT_NAME, RECEIPT],
]);

type Status = { unlocked?: boolean; conflictCopiesWaiting?: number; copiesWaiting?: any[]; copyNotices?: any[]; heldInMemoryOnly?: boolean };
type Route = (method: string, path: string, body: any, headers: any) => Response | Promise<Response> | null;
type Start = (rig: CopyRig) => Promise<{ saved: Promise<any>; played?: Played }>;

/** A sentence or a part of one by its name, read when a test needs it. */
const text = (name: string): string => {
  const t = (copyTexts as Record<string, unknown>)[name] ?? (errorTexts as Record<string, unknown>)[name];
  assert.equal(typeof t, "string", `the sentence ${name}`);
  return t as string;
};
const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;
const sumOf = (blob: string): string => createHash("sha256").update(blob, "utf8").digest("hex");

/** The records at rest of [userId]'s saves not settled yet, as stored, by the save's mutation id. */
function kept(rig: CopyRig, userId: string = rig.acct.userId): Map<string, string> {
  const own = `sentSave:${userId}:`;
  const out = new Map<string, string>();
  for (const [name, value] of rig.made.world.trusted() as Map<string, unknown>) {
    const at = name.indexOf(own);
    if (at >= 0) out.set(name.slice(at + own.length), String(value));
  }
  return out;
}
/** The one record at rest, opened with its account's key. */
function openedRecord(rig: CopyRig, why: string): Record<string, unknown> {
  const all = [...kept(rig)];
  assert.equal(all.length, 1, `one record of the save is at rest (${why})`);
  const [id, raw] = all[0]!;
  return JSON.parse(new TextDecoder().decode(open(conflictCopyKey(rig.vk), fromB64(raw), adConflictCopy(rig.acct.userId, id)))) as Record<string, unknown>;
}
/** The names at rest of the copies held to be sent. */
const heldNames = (rig: CopyRig): string[] => [...(rig.made.world.trusted() as Map<string, unknown>).keys()].filter((k) => k.includes("conflictCopy:"));

async function unlock(rig: CopyRig, who: { email: string; password: string } = rig.acct): Promise<void> {
  const r = await rig.w.popup({ type: "unlock", email: who.email, password: who.password });
  assert.equal(r?.ok, true, `the vault opens: ${JSON.stringify(r)}`);
  await settle(80);
}

/** The other device's version: another password, a note, and a second file. */
const otherVersion = (p: Played): Doc =>
  ({ type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [p.passport, p.receipt], [ITEM_COUNTER_KEY]: OTHER_COUNTER }) as Doc;
const clash: Start = (rig) => rig.startClash(() => {}, otherVersion);

async function pressSave(rig: CopyRig): Promise<{ saved: Promise<any> }> {
  const pending = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  return { saved: rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: pending?.offerSeq }, TAB, SITE) };
}
async function startSave(rig: CopyRig, pw: string): Promise<{ saved: Promise<any> }> {
  await rig.w.page({ type: "capturedCredential", username: "alice", password: pw }, TAB, SITE);
  return pressSave(rig);
}
const plainSave: Start = (rig) => startSave(rig, SAVED_HERE_PW);

/** Every push that carries a put of the login goes through [wrap], given the server's own answer to call. */
function onLoginPush(rig: CopyRig, wrap: (answer: () => Response, puts: Mutation[]) => Response | Promise<Response>): void {
  const inner = rig.made.server.override as Route;
  rig.made.server.override = (method: string, path: string, body: any, headers: any) => {
    const puts = method === "POST" && path === PUSH ? ((body?.mutations ?? []) as Mutation[]).filter((m) => m.op === "put" && m.itemId === rig.x) : [];
    return puts.length === 0 ? inner(method, path, body, headers) : wrap(() => inner(method, path, body, headers) as Response, puts);
  };
}
const loginPuts = (rig: CopyRig): Mutation[] => rig.sent.filter((m) => m.op === "put" && m.itemId === rig.x);
/** The copies' puts never reach the server: each copy waits. */
const dropCopyPuts = (rig: CopyRig): void => void (rig.dropPush = (ms) => ms.some((m) => m.op === "put" && m.itemId !== rig.x));

/** The id every client gives the copy of the version that the save made here replaced. */
function copyIdOfClash(rig: CopyRig): string {
  const here = [...rig.earlierVersions(rig.x), rig.rowOf(rig.x)!].find((v) => rig.openRow(v).login?.password === SAVED_HERE_PW)!;
  return conflictCopyId(rig.x, here.rev);
}

/** [start]'s save lands and its answer is lost: what the press was answered. */
async function answerLost(rig: CopyRig, start: Start): Promise<{ answer: any; played?: Played }> {
  rig.journal = true;
  let lost = false;
  rig.loseAnswer = (ms) => {
    if (lost || !ms.some((m) => m.op === "put" && m.itemId === rig.x)) return false;
    lost = true;
    return true;
  };
  const { saved, played } = await start(rig);
  const answer = await saved;
  await settle(80);
  assert.ok(rig.trail.includes("answer-lost"), "the save landed and its answer never came");
  return { answer, played };
}

/** A save over the other device's version lands; before its answer comes, [then] is done, and the answer comes after it. */
async function midway(rig: CopyRig, then: "lock" | "signOut" | "stop"): Promise<{ played: Played; copyId: string }> {
  rig.journal = true;
  let free!: () => void;
  const freed = new Promise<void>((r) => (free = r));
  let came = false;
  onLoginPush(rig, (answer) => {
    const taken = answer();
    if (came) return taken;
    came = true;
    return freed.then(() => taken);
  });
  const { saved, played } = await clash(rig);
  await reached(() => came, "the save reached the server");
  if (then === "stop") await rig.restartWorker(); // the answer is never let go: the worker it was for is gone
  else {
    await rig.w.popup({ type: then });
    free();
    await saved;
    await settle(80);
  }
  assert.ok(rig.trail.includes(`put:${rig.x}:conflict`), `the save landed over the other device's version: ${rig.trail.join(" ")}`);
  return { played: played!, copyId: copyIdOfClash(rig) };
}

/** Another device saves the item as it stands, and the server takes its mark off. */
function markTakenOffElsewhere(rig: CopyRig): void {
  assert.equal(rig.marked(), true, "the server marked the item");
  rig.write(rig.x, { ...rig.openRow(rig.rowOf(rig.x)!), [ITEM_COUNTER_KEY]: LATER_COUNTER } as Doc, Date.now());
  assert.equal(rig.marked(), false, "and another device's save took the mark off");
}
const deletedElsewhere = (rig: CopyRig, itemId: string): void => {
  const row = rig.rowOf(itemId)!;
  row.deleted = true;
  row.conflict = false;
  row.rev = ++rig.acct.rev;
};

/** What stands for the replaced version just before the put that takes the server's mark off is applied. */
function watchMark(rig: CopyRig): { landed: number; held: number } | { landed: null } {
  const seen: any = { landed: null };
  onLoginPush(rig, (answer, puts) => {
    const row = rig.rowOf(rig.x);
    if (seen.landed !== null || row?.conflict !== true || !puts.some((m) => m.baseItemRev >= row.rev)) return answer();
    seen.landed = rig.others().filter((r) => rig.carriesOtherFields(rig.openRow(r))).length;
    seen.held = heldNames(rig).length;
    return answer();
  });
  return seen;
}

const withRig = (name: string, run: (rig: CopyRig) => Promise<void>): void =>
  void test(name, async () => {
    const rig = await CopyRig.make();
    try {
      await run(rig);
    } finally {
      rig.dispose();
    }
  });

// ---- the record ----

// Would catch: a save that leaves with nothing kept of it, a record in clear, one that holds a name, a password or anything
// else of the item, or one that opens for another account.
withRig("before a save over a saved login leaves, a sealed record of it is at rest: two ids, a revision and the sum of what was sent, nothing else", async (rig) => {
  const from = rig.rowOf(rig.x)!.rev;
  let atRest = new Map<string, string>();
  let put: Mutation | undefined;
  let record: Record<string, unknown> | undefined;
  onLoginPush(rig, (answer, puts) => {
    atRest = kept(rig);
    put = puts[0];
    if (atRest.size === 1) record = openedRecord(rig, "as the server gets the save");
    return answer();
  });
  const answer = await (await plainSave(rig)).saved;
  assert.equal(answer?.ok, true, `the save lands: ${JSON.stringify(answer)}`);
  assert.deepEqual([...atRest.keys()], [put!.mutationId], "one record, under the save's own id, as the server gets the save");
  assert.deepEqual(record, { itemId: rig.x, vaultId: rig.vaultId, baseRev: from, sums: [sumOf(put!.item!.blob)] });
  const raw = fromB64(atRest.get(put!.mutationId)!);
  const bytes = Buffer.from(raw).toString("latin1");
  for (const clear of [rig.x, rig.vaultId, ITEM_NAME, SAVED_HERE_PW, "alice"]) assert.ok(!bytes.includes(clear), `not in clear at rest: ${clear}`);
  assert.throws(() => open(conflictCopyKey(rig.vk), raw, adConflictCopy(crypto.randomUUID(), put!.mutationId)), "it opens for no other account");
  assert.throws(() => open(conflictCopyKey(crypto.getRandomValues(new Uint8Array(32))), raw, adConflictCopy(rig.acct.userId, put!.mutationId)), "nor under another key");
});

for (const [how, arm, ok] of [
  ["the server took it over the version it was made from", () => {}, true],
  ["the server refused the save", (rig: CopyRig) => void (rig.refuseRow = (m) => (m.itemId === rig.x ? "item_too_large" : null)), false],
  ["the server refused the whole request", (rig: CopyRig) => void (rig.refusePush = (ms) => (ms.some((m) => m.itemId === rig.x) ? [400, "bad_request"] : null)), false],
] as [string, (rig: CopyRig) => void, boolean][]) {
  // Would catch: records that pile up, each read again at every unlock.
  withRig(`the record goes once the save is settled: ${how}`, async (rig) => {
    let during = -1;
    onLoginPush(rig, (answer) => {
      during = kept(rig).size;
      return answer();
    });
    arm(rig);
    const answer = await (await plainSave(rig)).saved;
    await settle(40);
    assert.equal(answer?.ok, ok, JSON.stringify(answer));
    assert.equal(during, 1, "the record is there while the save is on its way");
    assert.equal(kept(rig).size, 0, "and gone once it is answered");
  });
}

// Would catch: the record dropped while the copy waits, or left behind once it landed; or counted as one more copy.
withRig("a conflict's record waits with the copy, which is counted once, and goes when the copy lands", async (rig) => {
  dropCopyPuts(rig);
  const { saved, played } = await clash(rig);
  assert.equal((await saved)?.ok, true);
  await settle(80);
  assert.equal(kept(rig).size, 1, "the record waits while the copy does");
  const s = await status(rig);
  assert.equal(s.conflictCopiesWaiting, 1, "one copy waits, not two");
  assert.equal(s.copiesWaiting?.length, 1);
  rig.lift();
  await rig.sync();
  rig.assertOneCopyOfTheOtherVersion(played!, copyIdOfClash(rig), ITS_FILES, "at the next sync");
  assert.equal(kept(rig).size, 0, "the record went with the copy's landing");
});

for (const [how, arm] of [
  ["refuses to keep the record", (rig: CopyRig) => void (rig.made.world.idbFault = (db: string, op: string, key: unknown) => db === TRUSTED && op === "put" && String(key).includes("sentSave:"))],
  ["never answers when the record is to be kept", (rig: CopyRig) => void (rig.made.world.idbHold = (db: string, op: string, key: unknown) => (db === TRUSTED && op === "put" && String(key).includes("sentSave:") ? new Promise(() => {}) : null))],
] as [string, (rig: CopyRig) => void][]) {
  // Would catch: a password not saved, or saved much later, because this browser's own store is full or broken.
  withRig(`this browser's store ${how}: the save goes all the same, and soon`, async (rig) => {
    arm(rig);
    const from = Date.now();
    const answer = await (await plainSave(rig)).saved;
    const took = Date.now() - from;
    assert.equal(answer?.ok, true, JSON.stringify(answer));
    assert.equal(rig.openRow(rig.rowOf(rig.x)!).login?.password, SAVED_HERE_PW, "the server has it");
    assert.ok(took < 3_000, `answered after ${took} ms`);
  });
}

// Would catch: a record that counts only once it is at rest, so that a full store loses the copy although the worker still runs.
withRig("this browser's store refuses to keep the record and the save's answer is lost: this worker still makes the copy at the next sync", async (rig) => {
  rig.made.world.idbFault = (db: string, op: string, key: unknown) => db === TRUSTED && op === "put" && String(key).includes("sentSave:");
  const { played } = await answerLost(rig, clash);
  await rig.sync();
  rig.assertOneCopyOfTheOtherVersion(played!, copyIdOfClash(rig), ITS_FILES, "from this worker's memory");
});

// Would catch: the popup, or the first click of Lock and Sign out, naming a copy that does not exist.
withRig("a save not settled yet is no copy that waits: it is neither counted nor shown", async (rig) => {
  await answerLost(rig, clash);
  rig.refuseVersions = () => "offline";
  await rig.sync();
  assert.equal(kept(rig).size, 1, "the item's history did not answer, so the save is not settled");
  const s = await status(rig);
  assert.equal(s.conflictCopiesWaiting, 0);
  assert.deepEqual(s.copiesWaiting, []);
  assert.deepEqual(s.copyNotices ?? [], []);
  assert.notEqual(s.heldInMemoryOnly, true);
});

// ---- what it outlives ----

// Would catch: a record only the worker that wrote it can use. The server's mark is off, so nothing else names the version.
withRig("the browser stops andvari before a save's answer comes, and the server's mark is gone by then: the next worker makes the copy from the record", async (rig) => {
  const { played, copyId } = await midway(rig, "stop");
  markTakenOffElsewhere(rig);
  if ((await status(rig)).unlocked !== true) await unlock(rig);
  await rig.sync();
  rig.assertOneCopyOfTheOtherVersion(played, copyId, ITS_FILES, "in the next worker life");
  assert.equal(kept(rig).size, 0, "and the save is settled");
});

// Would catch: a sign-out that removes the record, or a record that names the item to whoever reads this browser's disk.
withRig("a sign-out while a save's answer is on its way keeps the record, and it holds no name", async (rig) => {
  await midway(rig, "signOut");
  assert.deepEqual(Object.keys(openedRecord(rig, "after the sign-out")).sort(), ["baseRev", "itemId", "sums", "vaultId"]);
  assert.deepEqual(heldNames(rig), [], "and no copy, which would hold the item's text");
});

// Would catch: a version lost for good, where the sign-out dropped the record and the mark was gone too.
withRig("a sign-out while a save's answer is on its way, and the server's mark is gone by then: that account's next sign-in makes the copy", async (rig) => {
  const { played, copyId } = await midway(rig, "signOut");
  markTakenOffElsewhere(rig);
  await unlock(rig);
  await rig.sync();
  rig.assertOneCopyOfTheOtherVersion(played, copyId, ITS_FILES, "after the next sign-in");
  assert.equal(kept(rig).size, 0, "and the save is settled");
});

// Would catch: the copy a sign-out deleted before it was sent, never made again.
withRig("a sign-out while the copy waits to be sent, and the server's mark is gone by then: that account's next sign-in makes the copy again", async (rig) => {
  dropCopyPuts(rig);
  const { saved, played } = await clash(rig);
  await saved;
  await settle(80);
  const copyId = copyIdOfClash(rig);
  assert.equal(heldNames(rig).length, 1, "the copy waits here");
  await rig.w.popup({ type: "signOut" });
  assert.deepEqual(heldNames(rig), [], "the sign-out deleted it");
  markTakenOffElsewhere(rig);
  rig.lift();
  await unlock(rig);
  await rig.sync();
  rig.assertOneCopyOfTheOtherVersion(played!, copyId, ITS_FILES, "after the next sign-in");
});

// Would catch: one account's save read, copied or told under another one's sign-in.
withRig("another account signs in after a sign-out during a save: nothing of the save is read, copied or told; its own account's next sign-in makes the copy", async (rig) => {
  const { played, copyId } = await midway(rig, "signOut");
  markTakenOffElsewhere(rig);
  const other = rig.made.server.addAccount({ email: "bob@example.com", password: "bob horse" });
  await unlock(rig, other);
  await rig.sync(2);
  const s = await status(rig);
  assert.deepEqual([s.conflictCopiesWaiting, s.copiesWaiting, s.copyNotices ?? []], [0, [], []], "nothing waits and nothing is told");
  assert.deepEqual((rig.made.world.dialed() as string[]).filter((l) => l.includes("/versions")), [], "no item's history is read");
  assert.deepEqual(rig.namesOf(rig.others()), [], "no copy");
  assert.equal(kept(rig).size, 1, "the record waits for its own account");
  await rig.w.popup({ type: "signOut" });
  await unlock(rig);
  await rig.sync();
  rig.assertOneCopyOfTheOtherVersion(played, copyId, ITS_FILES, "after its own account's next sign-in");
});

for (const [what, forget] of [
  ["Forget this server", async (rig: CopyRig) => assert.equal((await rig.w.popup({ type: "forgetServer" })).ok, true)],
  ["Forget the earlier account", async (rig: CopyRig) => {
    // The account was deleted on the server and made again under the same address.
    const { email, password } = rig.acct;
    rig.made.server.accounts.length = 0;
    rig.made.server.addAccount({ email, password });
    assert.equal((await rig.w.popup({ type: "unlock", email, password })).code, "remade_account");
    assert.deepEqual(await rig.w.popup({ type: "forgetEarlierAccount", email }), { ok: true });
  }],
] as [string, (rig: CopyRig) => Promise<void>][]) {
  // Would catch: a record left on this browser's disk by the very step that says everything of the account goes.
  withRig(`${what} removes the record`, async (rig) => {
    await midway(rig, "signOut");
    assert.equal(kept(rig).size, 1, "the sign-out kept it");
    await forget(rig);
    assert.equal(kept(rig).size, 0);
  });
}

// ---- the next press ----

// Would catch: an update with a lost answer said to have failed; or its second press sent as a new change, which lands over
// the first one: the person's own version is then the one replaced and copied.
withRig("an update's answer is lost, and it is pressed again: the first press says that andvari can't tell, the second goes under the first one's id, and the replaced version has its copy", async (rig) => {
  const { answer, played } = await answerLost(rig, clash);
  assert.deepEqual([answer?.ok, answer?.code], [false, "cannot_tell"], JSON.stringify(answer));
  assert.equal(errorTexts.saveErrorCopy(answer.code, answer.reason), text("SAVE_CANNOT_TELL_UPDATE"));
  assert.equal(answer.lost, undefined, "the page is handed no id");
  const again = await (await pressSave(rig)).saved;
  await settle(80);
  assert.equal(again?.ok, true, JSON.stringify(again));
  const puts = loginPuts(rig);
  assert.equal(puts.length, 2);
  assert.equal(puts[1]!.mutationId, puts[0]!.mutationId, "one change, sent twice");
  assert.ok(rig.trail.includes(`replayed:${rig.x}:conflict`), `and taken once: ${rig.trail.join(" ")}`);
  rig.assertOneCopyOfTheOtherVersion(played!, copyIdOfClash(rig), ITS_FILES, "after the second press");
  await rig.sync();
  assert.equal(kept(rig).size, 0, "and the save is settled");
});

// Would catch: the same for a card.
withRig("a card's update loses its answer, and it is pressed again: andvari can't tell, and the second press goes under the first one's id", async (rig) => {
  rig.journal = true;
  const card = { number: "4242424242424242", expMonth: "12", expYear: "2030", cardholderName: "CAROL C" };
  const cardId = crypto.randomUUID();
  rig.write(cardId, { type: "card", name: "Visa", card } as unknown as Doc);
  await rig.sync();
  rig.made.world.tabs.set(5, { id: 5, url: `${SITE}/pay`, active: true });
  let lost = false;
  rig.loseAnswer = (ms) => !lost && ms.some((m) => m.itemId === cardId) && (lost = true);
  const caught = await rig.w.page({ type: "captureCard", fields: { ...card, expYear: "2033" } }, 5, SITE);
  assert.equal(caught?.ok, true, JSON.stringify(caught));
  const first = await rig.w.page({ type: "resolvePendingCardSave", action: "save" }, 5, SITE);
  assert.ok(rig.trail.includes("answer-lost"), `the update landed and its answer never came: ${JSON.stringify(first)}; ${rig.trail.join(" ")}`);
  assert.deepEqual([first?.ok, first?.code], [false, "cannot_tell"], JSON.stringify(first));
  assert.equal(errorTexts.saveErrorCopy(first.code, first.reason), text("SAVE_CANNOT_TELL_UPDATE"));
  const again = await rig.w.page({ type: "resolvePendingCardSave", action: "save" }, 5, SITE);
  assert.equal(again?.ok, true, JSON.stringify(again));
  const puts = rig.sent.filter((m) => m.itemId === cardId);
  assert.equal(puts.length, 2);
  assert.equal(puts[1]!.mutationId, puts[0]!.mutationId, "one change, sent twice");
  assert.ok(rig.trail.includes(`replayed:${cardId}:applied`), `and taken once: ${rig.trail.join(" ")}`);
});

// Would catch: a new password sent under the lost save's id, which the server answers from its journal and never stores; or
// sent from the old revision, so that it lands over the person's own first save and that version is the one copied.
withRig("a save's answer is lost and another password is saved: it goes under an id of its own once the first save is settled, and the replaced version has its copy", async (rig) => {
  const { played } = await answerLost(rig, clash);
  const copyId = copyIdOfClash(rig);
  const next = await (await startSave(rig, NEXT_PW)).saved;
  await settle(80);
  assert.equal(next?.ok, true, JSON.stringify(next));
  const puts = loginPuts(rig);
  assert.equal(puts.length, 2);
  assert.notEqual(puts[1]!.mutationId, puts[0]!.mutationId);
  assert.equal(rig.openRow(rig.rowOf(rig.x)!).login?.password, NEXT_PW, "the new password is the item now");
  await rig.sync();
  rig.assertOneCopyOfTheOtherVersion(played!, copyId, ITS_FILES, "and not of the version saved here first");
});

// Would catch: a save sent over an item this browser no longer knows the state of.
withRig("a save's answer is lost and no sync can settle it: saving another password sends nothing and answers that it failed", async (rig) => {
  await answerLost(rig, clash);
  const inner = rig.made.server.override as Route;
  rig.made.server.override = (method: string, path: string, body: any, headers: any) =>
    method === "GET" && path.startsWith("/api/v1/sync") ? Promise.reject(new TypeError("fetch failed")) : inner(method, path, body, headers);
  const next = await (await startSave(rig, NEXT_PW)).saved;
  assert.deepEqual([next?.ok, next?.code], [false, "failed"], JSON.stringify(next));
  assert.equal(loginPuts(rig).length, 1, "only the first save was sent");
  rig.made.server.override = inner;
  const again = await (await pressSave(rig)).saved;
  assert.equal(again?.ok, true, `and it lands once a sync does: ${JSON.stringify(again)}`);
});

// ---- a mark that is not this browser's own ----

/** Another device's version of the login, then another device's save over it, which the server marked: no copy exists.
 *  [same]: the two hold the same. */
async function markedElsewhere(rig: CopyRig, same = false): Promise<{ played: Played; copyId: string }> {
  const played: Played = { itemId: rig.x, passport: rig.passport!, receipt: rig.file(rig.x, RECEIPT_NAME, RECEIPT) };
  const other = otherVersion(played);
  rig.write(rig.x, other);
  const over = same ? other : { ...other, notes: "saved on a phone", login: { ...other.login, password: "shop-on-a-phone" } };
  rig.write(rig.x, { ...over, [ITEM_COUNTER_KEY]: OTHER_COUNTER + 1 } as Doc);
  rig.rowOf(rig.x)!.conflict = true;
  await rig.sync();
  return { played, copyId: conflictCopyId(rig.x, rig.rowOf(rig.x)!.rev) };
}

// Would catch: a save here taking off the mark that other device still needs, with the version it names uncopied.
withRig("the server's mark is another device's save, with no copy made yet: a save here makes the copy before it takes the mark off", async (rig) => {
  const { played, copyId } = await markedElsewhere(rig);
  const mark = watchMark(rig);
  const answer = await (await startSave(rig, NEXT_PW)).saved;
  await settle(80);
  assert.equal(answer?.ok, true, JSON.stringify(answer));
  assert.equal(rig.marked(), false, "the save took the mark off");
  assert.ok(mark.landed !== null && mark.landed + mark.held > 0, `with the copy held or on the server first: ${JSON.stringify(mark)}`);
  await rig.sync();
  rig.assertOneCopyOfTheOtherVersion(played, copyId, ITS_FILES, "from the item's history");
});

// Would catch: a needless copy of a version that holds the same as the item.
withRig("the version the server's mark names holds the same as the item: a save here makes no copy of it", async (rig) => {
  await markedElsewhere(rig, true);
  const answer = await (await startSave(rig, NEXT_PW)).saved;
  await settle(80);
  await rig.sync();
  assert.equal(answer?.ok, true, JSON.stringify(answer));
  assert.equal(rig.marked(), false);
  assert.deepEqual(rig.namesOf(rig.others()), []);
  assert.deepEqual((await status(rig)).copyNotices ?? [], []);
});

const noHeldRecord = (rig: CopyRig): void => void (rig.made.world.idbFault = (db: string, op: string, key: unknown) => db === TRUSTED && op === "put" && /conflictCopy:|sentSave:/.test(String(key)));
// Would catch: the mark taken off while the only copy is in the memory of a worker the browser may stop at any time.
withRig("this browser's store keeps nothing, and the server's mark names a version with no copy: a save here sends the copy first", async (rig) => {
  const { played, copyId } = await markedElsewhere(rig);
  noHeldRecord(rig);
  const mark = watchMark(rig);
  const answer = await (await startSave(rig, NEXT_PW)).saved;
  assert.equal(answer?.ok, true, JSON.stringify(answer));
  assert.deepEqual(mark, { landed: 1, held: 0 }, "the copy is on the server before the mark comes off");
  rig.assertOneCopyOfTheOtherVersion(played, copyId, ITS_FILES, "sent before the save");
});

// Would catch: a password not saved because a copy could be neither kept nor sent; or that said nowhere.
withRig("this browser's store keeps nothing and the copy can't be sent either: the save goes, and the popup says that the copy may be lost", async (rig) => {
  await markedElsewhere(rig);
  noHeldRecord(rig);
  dropCopyPuts(rig);
  const answer = await (await startSave(rig, NEXT_PW)).saved;
  assert.equal(answer?.ok, true, JSON.stringify(answer));
  const s = await status(rig);
  assert.equal(s.heldInMemoryOnly, true);
  assert.deepEqual(s.copiesWaiting?.map((c) => c.inMemoryOnly), [true]);
  assert.ok(offer.copyWaitsLine(s.copiesWaiting![0]).includes(text("COPY_WAITS_MEMORY_ONLY").slice(text("COPY_WAITS_MEMORY_ONLY").indexOf("so it may be lost"))));
});

// ---- what is said ----

const saidLines = async (rig: CopyRig): Promise<(string | null)[]> => ((await status(rig)).copyNotices ?? []).map((n) => offer.copyNoticeLine(n));
/** The popup has one thing to say, and it is the sentence [name], naming the item. */
async function assertSays(rig: CopyRig, name: string, why: string): Promise<void> {
  const lines = await saidLines(rig);
  assert.equal(lines.length, 1, `one thing is said (${why}): ${JSON.stringify(lines)}`);
  assert.equal(lines[0], text(name).replace("{0}", ITEM_NAME), why);
}

// Would catch: nothing said where nobody can tell any more; or the line said again at every unlock.
withRig("a save's answer is lost and the item's history no longer goes back that far: the popup says once that a change may have been replaced", async (rig) => {
  await answerLost(rig, clash);
  const live = rig.openRow(rig.rowOf(rig.x)!);
  for (let i = 0; i < 12; i++) rig.write(rig.x, { ...live, notes: `edit ${i}`, [ITEM_COUNTER_KEY]: LATER_COUNTER + i } as Doc, Date.now());
  await rig.sync();
  await assertSays(rig, "COPY_REPLACED_UNKNOWN", "at the next sync");
  assert.equal(kept(rig).size, 1, "the record waits with the line: a sign-out deletes the line alone");
  await rig.w.popup({ type: "lock" });
  await unlock(rig);
  await assertSays(rig, "COPY_REPLACED_UNKNOWN", "kept at rest until it was shown");
  await rig.w.popup({ type: "dismissCopyNotices", copyIds: (await status(rig)).copyNotices!.map((n) => n.copyId) });
  assert.equal(kept(rig).size, 0, "dismissed, the save is settled");
  await rig.w.popup({ type: "lock" });
  await unlock(rig);
  assert.deepEqual(await saidLines(rig), [], "and said once");
});

// Would catch: a version gone from the history said as one that may still be there.
withRig("a save replaced a version that the item's history no longer holds: the popup says that it was replaced and is gone", async (rig) => {
  await midway(rig, "lock");
  (rig as unknown as { versions: Map<string, unknown> }).versions.delete(rig.x);
  await unlock(rig);
  await rig.sync();
  await assertSays(rig, "COPY_REPLACED_GONE", "after the next unlock");
  assert.deepEqual(rig.namesOf(rig.others()), []);
});

// Would catch: nothing said, or the web's history promised for a version the web may not show.
withRig("a save replaced a version that doesn't open here: the popup says so, and where to look", async (rig) => {
  const { saved } = await rig.startClash(() => void (rig.rowOf(rig.x)!.formatVersion = 99), otherVersion);
  assert.equal((await saved)?.ok, true);
  await rig.sync();
  await assertSays(rig, "COPY_REPLACED_UNOPENED", "at the next sync");
  assert.deepEqual(rig.namesOf(rig.others()), []);
  assert.equal(kept(rig).size, 1, "the record waits with the line");
  await rig.w.popup({ type: "dismissCopyNotices", copyIds: (await status(rig)).copyNotices!.map((n) => n.copyId) });
  assert.equal(kept(rig).size, 0, "dismissed, the save is settled");
});

// Would catch: "Saved." said of a save that was made before a lock, or a "It" that names nothing.
withRig("a copy made after its save was answered says that an earlier change was saved, while it waits and once a file was left out", async (rig) => {
  const { played } = await midway(rig, "lock");
  dropCopyPuts(rig);
  await unlock(rig);
  const waiting = (await status(rig)).copiesWaiting ?? [];
  assert.equal(waiting.length, 1, "the copy made at the unlock waits");
  const later = (whole: string): string => (text("COPY_LATER_SAVED") + text(whole).slice(text("COPY_LEFT_OUT_SAVED").length)).replace("{0}", ITEM_NAME);
  assert.equal(offer.copyWaitsLine(waiting[0]), later("COPY_WAITS"));
  rig.lift();
  rig.withheld.add(played.receipt.id);
  await rig.sync();
  assert.deepEqual(await saidLines(rig), [later("COPY_LEFT_OUT_ONE").replace("{1}", RECEIPT_NAME)]);
  const unnamed = offer.copyWaitsLine({ kind: "totp", itemName: "", inMemoryOnly: false, later: "answer" } as Parameters<typeof offer.copyWaitsLine>[0]);
  assert.ok(unnamed.startsWith(text("COPY_LATER_SAVED") + text("COPY_LATER_BLANK")), unnamed);
});

// ---- what stays unsaid and unmade ----

// Would catch: a copy, or a line, for an item the person deleted.
withRig("a save's answer is lost and the item is deleted elsewhere: no copy is made and nothing is said", async (rig) => {
  await answerLost(rig, clash);
  deletedElsewhere(rig, rig.x);
  await rig.sync(2);
  assert.deepEqual(rig.namesOf(rig.others()), []);
  assert.deepEqual(await saidLines(rig), []);
  assert.equal(kept(rig).size, 0, "nothing is left to settle");
});

// Would catch: a copy the person already deleted, back again.
withRig("the vault locks while a save's answer is on its way, and the copy another device made is deleted there: it is not made again", async (rig) => {
  const { copyId } = await midway(rig, "lock");
  rig.writeFullCopy(copyId);
  deletedElsewhere(rig, copyId);
  await unlock(rig);
  await rig.sync();
  assert.deepEqual(rig.namesOf(rig.others()), []);
  assert.deepEqual(await saidLines(rig), []);
  assert.equal(kept(rig).size, 0, "nothing is left to settle");
});

// ---- how a save is found ----

// Would catch: a save taken for settled while the history read is newer than the pull; for one that landed when it did not;
// or a version it did not replace taken for the one it did.
test("what became of a save, from the item's row and its history", async () => {
  const { BASE_UNKNOWN, readSentSave, sentSaveEnd } = await import("./sentsaves.ts");
  const save = { itemId: crypto.randomUUID(), vaultId: crypto.randomUUID(), baseRev: 5, sums: [sumOf("sent first"), sumOf("sent")] };
  const v = (rev: number, blob: string) => ({ rev, blob, formatVersion: 1, archivedAt: 0 });
  const row = (rev: number, blob: string, marked = false) => ({ rev, blob, marked });
  const theirs = v(7, "theirs");
  const base = v(5, "base");
  assert.equal(sentSaveEnd(save, row(8, "sent"), null), "nothing", "it is the item, with no mark");
  assert.equal(sentSaveEnd(save, row(8, "sent", true), null), "waits", "it is the item, marked: the history says over what");
  assert.deepEqual(sentSaveEnd(save, row(8, "sent", true), [theirs, base]), { rev: 8, below: theirs });
  assert.deepEqual(sentSaveEnd(save, row(8, "sent first", true), [base, theirs]), { rev: 8, below: theirs }, "either envelope, in any order");
  assert.deepEqual(sentSaveEnd(save, row(8, "sent", true), [base]), { rev: 8, below: undefined }, "the version it replaced is gone");
  assert.deepEqual(sentSaveEnd(save, row(9, "later"), [v(8, "sent"), theirs, base]), { rev: 8, below: theirs }, "found below a later save, whatever the mark");
  assert.equal(sentSaveEnd(save, row(9, "later", true), [v(8, "sent"), base]), "nothing", "it stands right over the version it was made from");
  assert.equal(sentSaveEnd(save, row(20, "later"), [v(19, "x"), v(8, "sent")]), "unknown", "nothing is left below it");
  assert.equal(sentSaveEnd(save, row(20, "later"), [v(19, "x"), v(18, "y")]), "unknown", "nor of it");
  const marked = { ...save, baseRev: BASE_UNKNOWN, marked: true } as const;
  assert.deepEqual(sentSaveEnd(marked, row(20, "later"), [v(19, "x"), v(8, "sent")]), { rev: 8, below: undefined }, "the server said that it replaced a version, and that one is gone");
  assert.equal(sentSaveEnd(save, row(9, "later"), [theirs, base]), "nothing", "it never landed");
  assert.equal(sentSaveEnd(save, row(5, "base"), []), "nothing", "nor here");
  assert.equal(sentSaveEnd(save, row(5, "base"), [theirs, base]), "waits", "the history is newer than the row");
  assert.equal(sentSaveEnd(save, undefined, [theirs, base]), "waits", "no row to tell by");
  assert.deepEqual(sentSaveEnd(save, undefined, [v(8, "sent"), theirs]), { rev: 8, below: theirs });
  assert.deepEqual(readSentSave({ ...save, name: "shop" }), save, "only what a record holds is read");
  assert.deepEqual(readSentSave({ ...save, marked: true }), { ...save, marked: true }, "another device's save");
  for (const not of [null, "x", {}, { ...save, itemId: "x" }, { ...save, baseRev: "5" }, { ...save, sums: [] }, { ...save, sums: ["x"] }, { ...save, marked: "yes" }]) assert.equal(readSentSave(not), null, JSON.stringify(not));
});
