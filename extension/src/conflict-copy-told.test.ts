// node --test. A save from the extension that the server answers `conflict` landed over a change another device made:
// the server keeps the replaced version in the item's history and marks the item, and the browser whose save replaced
// it makes the copy, "<name> (conflict <day>)". These tests cut that work short on each road that can: the vault locks,
// or another account signs in, while the save's answer is on its way; the vault locks while the copy is being prepared;
// this browser's own store cannot be read; the save's answer is lost; the browser stops andvari before the answer
// comes. On every one of them:
// - after the next unlock or sync, the replaced version has its copy, or the popup has something to say about it, also
//   where the item's history no longer holds that version and no copy can be made;
// - the item's next save never takes the server's mark off while that version has neither: the mark is what the phone
//   and web apps make their copy from;
// - Save pressed again never makes a copy of the version saved here in the place of the one it replaced.
// And what stays as it is:
// - an ordinary conflict makes one copy, with the save's one toast and no line in the popup;
// - a save that replaced nothing makes no copy and says nothing of one, also where it was cut short;
// - where another device made the copy first, one copy stands and nothing is said.
// No test here reads a sentence: only whether there is something to say.
//
// The real background.ts, against the copy rig's server (testing/copyfilesrig.ts), which keeps each item's earlier
// versions, serves them, and answers a change sent again from its journal, as the real server does.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached, settle } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, PASSPORT, PASSPORT_NAME, RECEIPT, RECEIPT_NAME, SAVED_HERE_PW, SITE, TAB, type Doc, type Mutation, type Played } from "./testing/copyfilesrig.ts";
import { conflictCopyId } from "./conflictcopy.ts";
import { decodeItemMarks, ITEM_COUNTER_KEY } from "./itemcounter.ts";

const PUSH = "/api/v1/sync/push";
const TRUSTED = "andvari-trusted";
/** The password saved here after the one that replaced the other device's version. */
const NEXT_PW = "shop-saved-next";
/** The per-item counter of the other device's version: above every one this browser has seen, as after a few saves there. */
const OTHER_COUNTER = 7;
/** The files the other device's version names: a copy of it holds both. */
const ITS_FILES = new Map([
  [PASSPORT_NAME, PASSPORT],
  [RECEIPT_NAME, RECEIPT],
]);

type Status = { unlocked?: boolean; conflictCopiesWaiting?: number; copiesWaiting?: unknown[]; copyNotices?: unknown[]; [name: string]: unknown };
type Route = (method: string, path: string, body: any, headers: any) => Response | Promise<Response> | null;
/** A save begun and not awaited: its press's answer to come, and what the clash made where there was one. */
type Start = (rig: CopyRig) => Promise<{ saved: Promise<any>; played?: Played }>;
type Hold = { came: boolean; release: () => void };

const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;

async function unlock(rig: CopyRig): Promise<void> {
  const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
  assert.equal(r?.ok, true, `the vault opens: ${JSON.stringify(r)}`);
  await settle(80);
}

/** Another device changes the login (its text, and a second file), then the password captured here is saved from the
 *  older revision. The other version carries a per-item counter, as every full client writes one. */
const clash: Start = (rig) =>
  rig.startClash(
    () => {},
    (p) => ({ type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [p.passport, p.receipt], [ITEM_COUNTER_KEY]: OTHER_COUNTER }) as Doc,
  );

/** The press of the offer the page shows now, not awaited. */
async function pressSave(rig: CopyRig): Promise<{ saved: Promise<any> }> {
  const offer = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  return { saved: rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE) };
}

/** The password [pw] captured on the site and its save pressed, with no change made elsewhere since the last sync. */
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

/** The server takes the login's next put at once; its answer waits for [release]. */
function holdAnswer(rig: CopyRig): Hold {
  let free!: () => void;
  const freed = new Promise<void>((r) => (free = r));
  const hold: Hold = { came: false, release: () => free() };
  onLoginPush(rig, (answer) => {
    const taken = answer();
    if (hold.came) return taken;
    hold.came = true;
    return freed.then(() => taken);
  });
  return hold;
}

/** This browser's write of the other version's counter, which the worker makes once the save was answered and before the
 *  copy is kept, waits for [release]. */
function holdCopyStep(rig: CopyRig): Hold {
  let free!: () => void;
  const freed = new Promise<void>((r) => (free = r));
  const hold: Hold = { came: false, release: () => free() };
  const world = rig.made.world;
  const before = world.idbHold;
  world.idbHold = (db: string, op: string, key: unknown, value: unknown) => {
    const marks = db === TRUSTED && op === "put" && String(key).includes("itemVs:") ? decodeItemMarks(value) : null;
    if (hold.came || marks?.get(rig.x)?.v !== OTHER_COUNTER) return before?.(db, op, key, value) ?? null;
    hold.came = true;
    return freed;
  };
  return hold;
}

/** What stands for the version the save replaced: its copies on the server, its copies held here to send, and how many
 *  things the popup has to say about such versions. */
type Standing = { landed: number; held: number; said: number };
async function standing(rig: CopyRig): Promise<Standing> {
  const landed = rig.others().filter((r) => rig.carriesOtherFields(rig.openRow(r))).length;
  const kept = await (rig.w as unknown as { keptCopyDocs: () => Promise<Doc[]> }).keptCopyDocs();
  const s = await status(rig);
  return { landed, held: kept.filter((d) => rig.carriesOtherFields(d)).length, said: (s.copyNotices ?? []).length };
}
const facts = (s: Standing | null, answer: unknown): string => `copies on the server ${s?.landed}, copies held here ${s?.held}, things said ${s?.said}; the save's press was answered ${JSON.stringify(answer)}`;

/** What stood for the replaced version when the server's mark on the login came off, read just before the put that takes
 *  it off is applied; null while the mark stands. */
function watchMark(rig: CopyRig): { at: Standing | null } {
  const seen: { at: Standing | null } = { at: null };
  onLoginPush(rig, (answer, puts) => {
    const row = rig.rowOf(rig.x);
    if (seen.at !== null || row?.conflict !== true || !puts.some((m) => m.baseItemRev >= row.rev)) return answer();
    return standing(rig).then((s) => {
      seen.at = s;
      return answer();
    });
  });
  return seen;
}

/** A road that cuts the copy short: [when], as the tests' names say it; [due], when the copy or the word is due. [play]
 *  runs the save that [start] begins, cuts it short this way, and answers what the save's press was answered; [back] is
 *  the next unlock and sync, or the next sync where the vault stayed open. */
type Road = { when: string; due: string; play: (rig: CopyRig, start: Start) => Promise<{ answer: unknown; played?: Played }>; back: (rig: CopyRig) => Promise<void> };

/** The save's answer held on its way while the person locks or signs out, then let go. */
async function leaveMidway(rig: CopyRig, start: Start, leave: "lock" | "signOut"): Promise<{ answer: unknown; played?: Played }> {
  const hold = holdAnswer(rig);
  const { saved, played } = await start(rig);
  await reached(() => hold.came, "the save reached the server");
  await rig.w.popup({ type: leave });
  hold.release();
  const answer = await saved;
  await settle(80);
  return { answer, played };
}
const unlockAndSync = async (rig: CopyRig): Promise<void> => {
  await unlock(rig);
  await rig.sync();
};

const LOCK_ON_THE_WAY: Road = {
  when: "the vault locks while a save's answer is on its way",
  due: "after the next unlock",
  play: (rig, start) => leaveMidway(rig, start, "lock"),
  back: unlockAndSync,
};
const LOCK_WHILE_PREPARING: Road = {
  when: "the vault locks while the copy is being prepared",
  due: "after the next unlock",
  play: async (rig, start) => {
    const hold = holdCopyStep(rig);
    const { saved, played } = await start(rig);
    await reached(() => hold.came, "the save was answered, and its copy is being prepared");
    await rig.w.popup({ type: "lock" });
    hold.release();
    const answer = await saved;
    await settle(80);
    return { answer, played };
  },
  back: unlockAndSync,
};
const STORE_UNREAD: Road = {
  when: "this browser's store can't be read when a copy is to be kept",
  due: "after the next sync that can read it",
  play: async (rig, start) => {
    await rig.w.popup({ type: "lock" });
    rig.made.world.idbFault = (db: string, op: string) => db === TRUSTED && op === "getAll";
    await unlock(rig);
    const { saved, played } = await start(rig);
    const answer = await saved;
    await settle(80);
    return { answer, played };
  },
  back: async (rig) => {
    rig.made.world.idbFault = null;
    await rig.sync();
  },
};
const ANSWER_LOST: Road = {
  when: "a save's answer is lost",
  due: "after the next sync",
  play: async (rig, start) => {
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
  },
  back: (rig) => rig.sync(),
};
const STOPPED: Road = {
  when: "the browser stops andvari while a save's answer is on its way",
  due: "after the next sync",
  play: async (rig, start) => {
    const hold = holdAnswer(rig);
    const { played } = await start(rig);
    await reached(() => hold.came, "the save reached the server");
    await rig.restartWorker(); // the answer is never let go: the worker it was for is gone
    return { answer: "never", played };
  },
  back: async (rig) => {
    if ((await status(rig)).unlocked !== true) await unlock(rig);
    await rig.sync();
  },
};
const SIGNED_OUT: Road = {
  when: "a sign-out while a save's answer is on its way",
  due: "after the next sign-in",
  play: (rig, start) => leaveMidway(rig, start, "signOut"),
  back: unlockAndSync,
};

const ACCOUNT_SWITCHED: Road = {
  when: "another account signs in while a save's answer is on its way",
  due: "after the first account's next unlock",
  play: async (rig, start) => {
    const other = rig.made.server.addAccount({ email: "bob@example.com", password: "bob horse" });
    const hold = holdAnswer(rig);
    const { saved, played } = await start(rig);
    await reached(() => hold.came, "the save reached the server");
    await rig.w.popup({ type: "lock" });
    const r = await rig.w.popup({ type: "unlock", email: other.email, password: other.password });
    assert.equal(r?.ok, true, `the other account opens: ${JSON.stringify(r)}`);
    hold.release();
    const answer = await saved;
    await settle(80);
    assert.equal((await standing(rig)).said, 0, "nothing of the first account's item is said to the other one");
    return { answer, played };
  },
  back: async (rig) => {
    await rig.w.popup({ type: "lock" });
    await unlockAndSync(rig);
  },
};
const ROADS = [LOCK_ON_THE_WAY, ACCOUNT_SWITCHED, LOCK_WHILE_PREPARING, STORE_UNREAD, ANSWER_LOST, STOPPED];

/** [road] played over a change another device made. [copyId]: the id every client gives the copy of the version that the
 *  save made here replaced. */
async function cutShort(rig: CopyRig, road: Road): Promise<{ played: Played; answer: unknown; copyId: string }> {
  rig.journal = true;
  const { played, answer } = await road.play(rig, clash);
  assert.ok(rig.trail.includes(`put:${rig.x}:conflict`), `the save landed over the other device's version: ${rig.trail.join(" ")}`);
  const here = [...rig.earlierVersions(rig.x), rig.rowOf(rig.x)!].find((v) => rig.openRow(v).login?.password === SAVED_HERE_PW)!;
  return { played: played!, answer, copyId: conflictCopyId(rig.x, here.rev) };
}

for (const road of ROADS) {
  // Would catch: the replaced version left in the item's history alone, with no copy and no word that it is there.
  test(`${road.when}: ${road.due}, the version the save replaced has its copy, or the popup has something to say about it`, async () => {
    const rig = await CopyRig.make();
    try {
      const { played, answer, copyId } = await cutShort(rig, road);
      await road.back(rig);
      const now = await standing(rig);
      assert.ok(now.landed > 0 || now.said > 0, `the version the save replaced has no copy, and nothing is said about it: ${facts(now, answer)}`);
      // A copy made later is the one every client would make: the whole version, once, under the id they all derive.
      if (now.landed > 0) rig.assertOneCopyOfTheOtherVersion(played, copyId, ITS_FILES, road.when);
    } finally {
      rig.dispose();
    }
  });
}

for (const road of [...ROADS, SIGNED_OUT]) {
  // Would catch: the next save taking off the mark the phone and web apps look for, with the copy still owed. The item's
  // history does not answer while the vault comes back, so a copy made from it is owed still when that save is pressed.
  test(`${road.when}: the item's next save never takes the server's mark off while the version replaced has no copy and nothing is said about it`, async () => {
    const rig = await CopyRig.make();
    try {
      const { answer } = await cutShort(rig, road);
      rig.refuseVersions = () => "offline";
      await road.back(rig);
      rig.refuseVersions = null;
      const mark = watchMark(rig);
      const next = await (await startSave(rig, NEXT_PW)).saved;
      await settle(80);
      assert.equal(next?.ok, true, `the next save lands: ${JSON.stringify(next)}`);
      assert.equal(rig.openRow(rig.rowOf(rig.x)!).login?.password, NEXT_PW, "and it is the item now");
      assert.ok(mark.at === null || mark.at.landed > 0 || mark.at.held > 0 || mark.at.said > 0, `the server's mark came off while the version replaced had no copy and no word: ${facts(mark.at, answer)}`);
      await rig.sync();
      const now = await standing(rig);
      assert.ok(rig.marked() || now.landed > 0 || now.said > 0, `with the mark off, that version has its copy or a word: ${facts(now, answer)}`);
    } finally {
      rig.dispose();
    }
  });
}

for (const road of [ANSWER_LOST, STOPPED]) {
  // Would catch: the second press sent as a new change from the old revision. It lands over the first press's own save,
  // and that version, saved here, is then the one that gets a copy; the server's mark then points at it too.
  test(`${road.when}, and Save is pressed again: the version saved here is never copied in the place of the one it replaced, which has its copy or a word`, async () => {
    const rig = await CopyRig.make();
    try {
      const { answer } = await cutShort(rig, road);
      const again = await (await pressSave(rig)).saved;
      await settle(80);
      await rig.sync();
      const ours = rig.others().filter((r) => rig.openRow(r).login?.password === SAVED_HERE_PW).length;
      const puts = rig.sent.filter((m) => m.op === "put" && m.itemId === rig.x).length;
      assert.equal(ours, 0, `the version saved here was copied in the place of the one it replaced; the second press was answered ${JSON.stringify(again)}, puts of the login ${puts}`);
      const now = await standing(rig);
      assert.ok(now.landed > 0 || now.said > 0, `the version the save replaced has no copy, and nothing is said about it: ${facts(now, answer)}`);
    } finally {
      rig.dispose();
    }
  });
}

// Would catch: a copy that can no longer be made given up without a word.
test("the vault locks while a save's answer is on its way, and the item's history no longer holds the version replaced: the popup has something to say about it", async () => {
  const rig = await CopyRig.make();
  try {
    const { answer } = await cutShort(rig, LOCK_ON_THE_WAY);
    // The server keeps no earlier version of the item any more, as after a change of the vault's key.
    (rig as unknown as { versions: Map<string, unknown> }).versions.delete(rig.x);
    await LOCK_ON_THE_WAY.back(rig);
    const now = await standing(rig);
    assert.ok(now.landed > 0 || now.said > 0, `no copy of the version replaced can be made any more, and nothing is said about it: ${facts(now, answer)}`);
  } finally {
    rig.dispose();
  }
});

// Would catch: a second copy, a second toast, or a line in the popup for a conflict that ended as it should.
test("an ordinary conflict makes one copy of the version it replaced, with the save's one toast and no line in the popup; the next save takes the mark off after that copy landed", async () => {
  const rig = await CopyRig.make();
  try {
    rig.journal = true;
    const { saved, played } = await clash(rig);
    const answer = await saved;
    await settle(80);
    assert.equal(answer?.ok, true, `the save lands: ${JSON.stringify(answer)}`);
    assert.equal(answer?.copyToast, undefined, "its toast is the plain one: the copy landed with it");
    assert.equal(rig.made.world.tabMessages.filter((t: { msg?: { type?: string } }) => t.msg?.type === "pendingSaveCommitted").length, 0, "and no second toast is sent to the page");
    const copyId = conflictCopyId(rig.x, rig.rowOf(rig.x)!.rev);
    rig.assertOneCopyOfTheOtherVersion(played!, copyId, ITS_FILES, "at the save");
    await rig.sync();
    assert.deepEqual(await standing(rig), { landed: 1, held: 0, said: 0 }, "one copy, none waiting, nothing said");
    assert.deepEqual((await status(rig)).copiesWaiting, [], "and no waiting line");
    const mark = watchMark(rig);
    const next = await (await startSave(rig, NEXT_PW)).saved;
    await settle(80);
    assert.equal(next?.ok, true, `the next save lands: ${JSON.stringify(next)}`);
    assert.equal(rig.marked(), false, "and takes the mark off");
    assert.equal(mark.at?.landed, 1, "with the copy on the server before it");
    await rig.sync();
    rig.assertOneCopyOfTheOtherVersion(played!, copyId, ITS_FILES, "after the next save");
    assert.deepEqual(await standing(rig), { landed: 1, held: 0, said: 0 }, "still one copy, and nothing said");
  } finally {
    rig.dispose();
  }
});

for (const road of [LOCK_ON_THE_WAY, ANSWER_LOST, STOPPED]) {
  // Would catch: a save cut short taken for one that replaced something, and a copy or a line made of nothing.
  test(`${road.when}, and the save replaced nothing: no copy is made and nothing is said`, async () => {
    const rig = await CopyRig.make();
    try {
      rig.journal = true;
      const { answer } = await road.play(rig, plainSave);
      assert.ok(rig.trail.includes(`put:${rig.x}:applied`), `the save landed over the version it was made from: ${rig.trail.join(" ")}`);
      await road.back(rig);
      await rig.sync();
      assert.deepEqual(rig.namesOf(rig.others()), [], `no copy (${JSON.stringify(answer)})`);
      const s = await status(rig);
      assert.equal((await standing(rig)).said, 0, "nothing said");
      assert.equal(s.conflictCopiesWaiting, 0, "nothing waits");
      assert.deepEqual(s.copiesWaiting, [], "and no waiting line");
    } finally {
      rig.dispose();
    }
  });
}

// Would catch: a second copy beside the one a phone or the web vault made from the server's mark while this vault was locked.
test("the vault locks while a save's answer is on its way, and another device makes the copy first: that one copy stands, and nothing is said", async () => {
  const rig = await CopyRig.make();
  try {
    const { played, copyId } = await cutShort(rig, LOCK_ON_THE_WAY);
    rig.writeFullCopy(copyId);
    await LOCK_ON_THE_WAY.back(rig);
    await rig.sync();
    rig.assertOneCopyOfTheOtherVersion(played, copyId, ITS_FILES, "made by another device");
    assert.deepEqual(await standing(rig), { landed: 1, held: 0, said: 0 }, "nothing waits and nothing is said");
  } finally {
    rig.dispose();
  }
});
