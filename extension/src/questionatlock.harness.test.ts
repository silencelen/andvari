// node --test. A lock deletes every question that still stands, and says how many logins weren't saved. A login that the vault holds all
// the same isn't one of them, whoever saved it there: this browser, whose save's answer was lost, another tab or another device.
// One that the vault doesn't hold any more is, and so is one that only another login of the site, or the vault of another address,
// seems to hold. andvari judges that by the vault's items as it last read them, never by what became of a save.
// A case named "control" held before these rules too.
//
// The real background.ts, against the copy rig's server (testing/copyfilesrig.ts).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached, settle, signedInWorld } from "./testing/bgharness.ts";
import { type CopyRig, type Doc, ELSEWHERE_PW, SAVED_HERE_PW, SITE, TAB } from "./testing/copyfilesrig.ts";
import { anotherLogin, ask, BOTH, changedOnTheServer, counted, deletedOnTheServer, dropCopyPuts, holdAnswerOfAny, holdHistoryOf, holds, lock, loginDoc, NEXT_PW, PHONE_PW, press, pressedWhileLocked, PUSH, type Route, staleSaveOnTheServer, standing, status, stillAsked, toldAtLock, toldLost, unlock, why, withAnswersLost, withPutsDropped, withRig } from "./testing/conflictkit.ts";
import { ITEM_COUNTER_KEY } from "./itemcounter.ts";
import { captureWhileLocked, offerOnPage, SHOP } from "./testing/lockedsavekit.ts";
import { chooseServer, lockedWorld, OTHER, otherServer, PW, refuseTabsWrite, unlock as unlockThere } from "./testing/lockedtoldkit.ts";

// ---- a save whose answer never came, and what other devices did since ----

for (const [what, username, again] of [
  ["an Update", "alice", false],
  ["an Update, the site sends the same login once more", "alice", true],
  ["a new login, whose Save was pressed while locked", "zoe", false],
] as const) {
  // Would catch: "wasn't saved to your vault, so it was deleted" said of a login that the vault holds.
  withRig(`${username === "zoe" ? "control: " : ""}the browser stops andvari before the answer to ${what}, a pull shows that the vault holds it, and the vault locks by itself: nothing is said to be deleted unsaved`, async (rig) => {
    rig.journal = true;
    if (username === "zoe") {
      await lock(rig);
      await pressedWhileLocked(rig, username, SAVED_HERE_PW);
    }
    const asked = username === "alice" ? await ask(rig) : 0;
    let came = false;
    const inner = rig.made.server.override as Route;
    rig.made.server.override = (method: string, path: string, body: any, headers: any) => {
      const answer = inner(method, path, body, headers);
      if (came || path !== PUSH || !(body?.mutations ?? []).some((m: any) => m.op === "put")) return answer;
      came = true;
      return new Promise(() => {});
    };
    if (username === "alice") void rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: asked }, TAB, SITE);
    else await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
    await reached(() => came, "rig: the save reached the server");
    await rig.restartWorker();
    if (again) await ask(rig);
    await rig.sync(2);
    assert.ok([holds(rig).login, ...holds(rig).others].includes(SAVED_HERE_PW), "rig: the vault holds it");
    await rig.w.alarm("autolock");
    await settle(80);
    const st = await status(rig);
    assert.deepEqual([st.unlocked, st.capturesLost ?? 0], [false, 0]);
  });
}

/** The question [offerSeq] is pressed; that save [lands] or never gets there, and the browser stops andvari before its answer. A save
 *  sent under the id [but] goes through first. */
async function pressedThenStopped(rig: CopyRig, offerSeq: number, lands: boolean, but?: string): Promise<void> {
  let came = false;
  const inner = rig.made.server.override as Route;
  rig.made.server.override = (method: string, path: string, body: any, headers: any) => {
    if (came || path !== PUSH || !(body?.mutations ?? []).some((m: any) => m.op === "put" && m.mutationId !== but)) return inner(method, path, body, headers);
    came = true;
    if (lands) void inner(method, path, body, headers);
    return new Promise(() => {});
  };
  void rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq }, TAB, SITE);
  await reached(() => came, "rig: the save is on its way");
  await rig.restartWorker();
}

for (const again of [false, true]) {
  // Would catch: a question that a pull once found saved taken for saved after its next press too, so that a lock deletes the login with no word.
  withRig(`control: an Update lands and the browser stops andvari before the answer${again ? ", the site sends the same login again" : ""}, a phone changes the password, and Update is pressed again but that save never gets out: the lock that deletes the login says so`, async (rig) => {
    rig.journal = true;
    await pressedThenStopped(rig, await ask(rig), true);
    if (again) await ask(rig);
    changedOnTheServer(rig, PHONE_PW, { [ITEM_COUNTER_KEY]: 20 });
    await rig.sync();
    const stands = await standing(rig);
    assert.equal(typeof stands?.offerSeq, "number", "rig: the question still stands");
    await pressedThenStopped(rig, stands.offerSeq, false);
    await rig.sync(2);
    assert.equal(holds(rig).login, PHONE_PW, "rig: the vault holds the phone's password");
    await rig.w.alarm("autolock");
    await settle(80);
    const st = await status(rig);
    assert.deepEqual([st.unlocked, st.capturesLost ?? 0], [false, 1]);
  });
}

const phoneChanges = (rig: CopyRig): void => changedOnTheServer(rig, PHONE_PW, { [ITEM_COUNTER_KEY]: 20 });
const renamedOnTheServer = (rig: CopyRig): void => {
  const now = loginDoc(rig);
  changedOnTheServer(rig, PHONE_PW, { login: { ...now.login, username: "alice-on-the-phone", password: PHONE_PW }, [ITEM_COUNTER_KEY]: 20 });
};
/** The puts of the login from here that go under another id than the first one's never reach the server. */
const dropAfterTheFirst = (rig: CopyRig): void => {
  const first = rig.sent.find((m) => m.op === "put" && m.itemId === rig.x)!.mutationId;
  rig.dropPush = (ms) => ms.some((m) => m.op === "put" && m.itemId === rig.x && m.mutationId !== first);
};

// Would catch: an earlier save, which a pull found or the server answered for, taken for the login's state now, so that a lock deletes the login with no word.
for (const [what, clash, again, heldBefore = true] of [
  ["a phone changes the password, and a pull finds the first save once more after the second press, which never gets there", true, async (rig: CopyRig) => {
    dropCopyPuts(rig); // the first save's record stands until its copy has landed
    await rig.sync(2);
    phoneChanges(rig);
    await rig.sync();
    await pressedThenStopped(rig, await stillAsked(rig), false);
  }],
  ["a phone changes the password, the server answers the next press for the first save, and what that press then sends of its own never gets there", false, async (rig: CopyRig) => {
    phoneChanges(rig);
    dropAfterTheFirst(rig);
    const answer = await press(rig, await stillAsked(rig));
    assert.ok(rig.trail.includes("push-dropped") && answer?.ok === false, why(rig, answer));
  }],
  ["a phone changes the password, the server answers the next press for the first save, and the browser stops andvari while that press sends a save of its own", false, async (rig: CopyRig) => {
    phoneChanges(rig);
    const first = rig.sent.find((m) => m.op === "put" && m.itemId === rig.x)!.mutationId;
    await pressedThenStopped(rig, await stillAsked(rig), false, first);
  }],
  ["a phone deletes the login, and the browser stops andvari while the next press saves it anew", false, async (rig: CopyRig) => {
    await rig.sync();
    deletedOnTheServer(rig);
    await rig.sync();
    await pressedThenStopped(rig, await stillAsked(rig), false);
  }],
  ["a phone gives the login another user name, and the browser stops andvari while the next press saves it anew", false, async (rig: CopyRig) => {
    await rig.sync();
    renamedOnTheServer(rig);
    await rig.sync();
    await pressedThenStopped(rig, await stillAsked(rig), false);
  }],
  ["a phone deletes the login, and the next press, which saves it anew, never gets there", false, async (rig: CopyRig) => {
    await rig.sync();
    deletedOnTheServer(rig);
    await rig.sync();
    rig.dropPush = () => true;
    const answer = await press(rig, await stillAsked(rig));
    assert.equal(answer?.code, "cannot_tell", why(rig, answer));
  }],
  ["a phone deletes the login, and the next press only asks about the copy of another version", true, async (rig: CopyRig) => {
    await rig.sync();
    deletedOnTheServer(rig);
    await rig.sync();
    const answer = await press(rig, await stillAsked(rig));
    assert.ok(answer?.ok === false && answer?.pending?.updatesItemId !== rig.x, why(rig, answer));
  }, false],
  ["and a phone changes the password", false, async (rig: CopyRig) => {
    await rig.sync();
    phoneChanges(rig);
    await rig.sync();
  }],
] as [string, boolean, (rig: CopyRig) => Promise<void>, boolean?][]) {
  withRig(`${heldBefore ? "control: " : ""}an Update lands and its answer is lost, ${what}: the vault doesn't hold the login that is still asked about, and the lock that deletes it says so`, async (rig) => {
    const asked = await ask(rig);
    if (clash) changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
    await withAnswersLost(rig, () => press(rig, asked));
    await again(rig);
    rig.dropPush = null;
    await rig.sync(2);
    assert.ok(![holds(rig).login, ...holds(rig).others].includes(SAVED_HERE_PW), `rig: no login in the vault has that password: ${JSON.stringify(holds(rig))}`);
    assert.equal(await toldAtLock(rig), 1);
  });
}

// Would catch: the first save, found once more after the second one was, taking that one's mark away: "deleted unsaved" said of a login that the vault holds.
withRig("an Update lands and its answer is lost, its copy waits, a phone changes the password, a second press lands and the browser stops andvari before the answer: the vault holds the login, and the lock says nothing", async (rig) => {
  const asked = await ask(rig);
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  await withAnswersLost(rig, () => press(rig, asked));
  dropCopyPuts(rig);
  await rig.sync(2);
  phoneChanges(rig);
  await rig.sync();
  await pressedThenStopped(rig, await stillAsked(rig), true);
  await rig.sync(3);
  assert.equal(holds(rig).login, SAVED_HERE_PW, "rig: the vault holds it");
  assert.equal(await toldAtLock(rig), 0);
});

// Would catch: "deleted unsaved" said of a login that the vault holds, whoever saved it there.
withRig("an Update is asked about, a phone saves that very password, and the vault locks by itself after a pull: nothing is said to be deleted unsaved", async (rig) => {
  await ask(rig);
  changedOnTheServer(rig, SAVED_HERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  await rig.sync();
  await stillAsked(rig);
  assert.equal(await toldAtLock(rig), 0);
});
withRig("the same Update is asked about in two tabs and saved from one of them, and the vault locks by itself: nothing is said to be deleted unsaved", async (rig) => {
  const [asked] = [await ask(rig), await ask(rig, SAVED_HERE_PW, TAB + 1)];
  const answer = await press(rig, asked);
  assert.equal(answer?.ok, true, why(rig, answer));
  assert.equal(typeof (await standing(rig, TAB + 1))?.offerSeq, "number", "rig: the other tab still asks");
  assert.equal(await toldAtLock(rig), 0);
});

// ---- a login that only seems to be held, and one that another device renamed ----

for (const same of [true, false]) {
  // Would catch: another login's password taken for this one's, so that a lock deletes the login with no word.
  withRig(`control: a page with no user name field asks to update alice's login, and bob's login of that site is saved from another tab with ${same ? "the same new" : "another"} password: alice's login still has the old one, and the lock that deletes the question says so`, async (rig) => {
    const caught = await rig.w.page({ type: "capturedCredential", username: "", password: NEXT_PW }, TAB, SITE);
    await settle(40);
    assert.equal(caught?.pending?.updatesItemId, rig.x, `rig: the question names alice's login: ${JSON.stringify(caught)}`);
    await rig.w.page({ type: "capturedCredential", username: "bob", password: same ? NEXT_PW : "bobs-own-pw" }, TAB + 1, SITE);
    await settle(40);
    const answer = await press(rig, await stillAsked(rig, TAB + 1), TAB + 1);
    assert.equal(answer?.ok, true, why(rig, answer));
    await rig.sync(2);
    assert.equal((await standing(rig))?.updatesItemId, rig.x, "rig: the question about alice's login still stands");
    assert.notEqual(loginDoc(rig).login?.password, NEXT_PW, "rig: alice's login has the old password");
    assert.equal(await toldAtLock(rig), 1);
  });
}

for (const username of ["", "alice"]) {
  // Would catch: "deleted unsaved" said of a password that the vault holds for this very login, in the copy of its version.
  withRig(`a page with ${username === "" ? "no" : "a"} user name field asks to update alice's login, that Update lands with its answer lost, another device replaces it and keeps it in a copy, and that is pulled: nothing is said to be deleted unsaved`, async (rig) => {
    const caught = await rig.w.page({ type: "capturedCredential", username, password: NEXT_PW }, TAB, SITE);
    await settle(40);
    assert.equal(caught?.pending?.updatesItemId, rig.x, `rig: the question names alice's login: ${JSON.stringify(caught)}`);
    await withAnswersLost(rig, () => press(rig, caught.pending.offerSeq));
    const ours = loginDoc(rig);
    phoneChanges(rig);
    rig.write(crypto.randomUUID(), { ...ours, name: `${ours.name} (conflict 2026-11-30)`, attachments: [], [ITEM_COUNTER_KEY]: 1 }, Date.now());
    await rig.sync(2);
    assert.deepEqual(holds(rig), { login: PHONE_PW, others: [NEXT_PW] }, "rig: the vault holds it in the copy");
    await stillAsked(rig);
    assert.equal(await toldAtLock(rig), 0);
  });
}

// Would catch: another login's password taken for this one's once this one is gone.
withRig("control: a page with no user name field asks to update alice's login, bob's login of that site gets the same new password, and a phone deletes alice's: the lock that deletes alice's new password says so", async (rig) => {
  const caught = await rig.w.page({ type: "capturedCredential", username: "", password: NEXT_PW }, TAB, SITE);
  await settle(40);
  assert.equal(caught?.pending?.updatesItemId, rig.x, `rig: the question names alice's login: ${JSON.stringify(caught)}`);
  await rig.w.page({ type: "capturedCredential", username: "bob", password: NEXT_PW }, TAB + 1, SITE);
  await settle(40);
  const answer = await press(rig, await stillAsked(rig, TAB + 1), TAB + 1);
  assert.equal(answer?.ok, true, why(rig, answer));
  await rig.sync(2);
  deletedOnTheServer(rig);
  await rig.sync(2);
  await stillAsked(rig);
  assert.equal(await toldAtLock(rig), 1);
});

for (const [what, counter, formatVersion] of [
  ["a phone's backup puts an older version in its place, which this browser doesn't take", 3, 1],
  ["a newer app changes it, in a format that this browser can't read", 20, 99],
] as [string, number, number][]) {
  // Would catch: the version held here taken for what the vault holds, though the server serves another one.
  withRig(`control: a phone saves the password asked about, that is pulled, ${what}, and that is pulled: the lock that deletes the login says so`, async (rig) => {
    await ask(rig);
    changedOnTheServer(rig, SAVED_HERE_PW, { [ITEM_COUNTER_KEY]: 9 });
    await rig.sync();
    changedOnTheServer(rig, PHONE_PW, { [ITEM_COUNTER_KEY]: counter });
    rig.rowOf(rig.x)!.formatVersion = formatVersion;
    await rig.sync(2);
    await stillAsked(rig);
    assert.equal(await toldAtLock(rig), 1);
  });
}

for (const [what, change] of [
  ["user name", (login) => ({ ...login, username: "alice@shop.example" })],
  ["address", (login) => ({ ...login, uris: ["https://accounts.another-shop.example"] })],
] as [string, (login: NonNullable<Doc["login"]>) => Doc["login"]][]) {
  // Would catch: "deleted unsaved" said of a login that the vault holds under what another device made of it.
  withRig(`a phone changes the ${what} of a login that is asked about, that is pulled, and its Update lands with the answer lost: once a pull shows the password there, nothing is said to be deleted unsaved`, async (rig) => {
    await ask(rig);
    const now = loginDoc(rig);
    changedOnTheServer(rig, now.login?.password, { login: change(now.login!), [ITEM_COUNTER_KEY]: 20 });
    await rig.sync();
    await withAnswersLost(rig, async () => press(rig, await stillAsked(rig)));
    await rig.sync(2);
    assert.equal(loginDoc(rig).login?.password, SAVED_HERE_PW, "rig: the login that the question names has the password");
    assert.equal(await toldAtLock(rig), 0);
  });
}

// Would catch: a login judged only at the pulls: this one is asked about after the last of them.
withRig("the vault keeps a phone's password in the copy of its version, and the site is signed in to with that very password after the last pull: nothing is said to be deleted unsaved", async (rig) => {
  const asked = await ask(rig);
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  const answer = await press(rig, asked);
  assert.equal(answer?.ok, true, why(rig, answer));
  await rig.sync(2);
  assert.deepEqual(holds(rig), BOTH, "rig: the vault holds it in the copy");
  await ask(rig, ELSEWHERE_PW);
  assert.equal(await toldAtLock(rig), 0);
});

// Would catch: "1 login isn't saved" said beside the Lock button of a login that the vault holds, and a second press asked for it.
withRig("a phone saves the very password that is asked about: after a pull the popup counts no login that a Lock would lose", async (rig) => {
  await ask(rig);
  assert.equal((await status(rig)).unsavedCaptures, 1, "rig: counted before");
  changedOnTheServer(rig, SAVED_HERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  await rig.sync();
  await stillAsked(rig);
  assert.equal((await status(rig)).unsavedCaptures, 0);
});

// ---- a Save pressed while locked, whose login another device saves ----

for (const [what, then, told] of [
  ["", async () => {}, 0],
  ["; the browser stops andvari", (rig) => rig.restartWorker(), 0],
  // Would catch: the count of that Save taken away at the first pull, and the lock leaving the login to a count that is gone.
  ["; then the phone changes it again, and that is pulled", async (rig) => {
    changedOnTheServer(rig, PHONE_PW, { [ITEM_COUNTER_KEY]: 30 });
    await rig.sync();
  }, 1],
] as [string, (rig: CopyRig) => Promise<void>, number][]) {
  // Would catch: "wasn't saved" told at the next unlock of a login that the vault holds.
  withRig(`a Save pressed while locked becomes an Update that never gets out, a phone saves that very password, and that is pulled${what}: ${told === 0 ? "neither the lock nor the next unlock says that it was lost" : "the lock says that it was lost, and the next unlock says it no second time"}`, async (rig) => {
    await lock(rig);
    await pressedWhileLocked(rig, "alice", SAVED_HERE_PW);
    await unlock(rig);
    const answer = await withPutsDropped(rig, async () => press(rig, await stillAsked(rig)));
    assert.equal(answer?.ok, false, why(rig, answer));
    changedOnTheServer(rig, SAVED_HERE_PW, { [ITEM_COUNTER_KEY]: 20 });
    await rig.sync(2);
    assert.equal(holds(rig).login, SAVED_HERE_PW, "rig: the vault holds it");
    await then(rig);
    const atLock = await toldAtLock(rig);
    await unlock(rig);
    await rig.sync();
    assert.deepEqual([atLock, await toldLost(rig)], [told, 0]);
  });
}

/** Saves pressed while locked on [username]'s login and on bob's, whose tab then takes another login: bob's is lost. */
async function twoPressedOneLost(rig: CopyRig, username: string): Promise<void> {
  await lock(rig);
  await pressedWhileLocked(rig, username, SAVED_HERE_PW);
  await pressedWhileLocked(rig, "bob", "bobs-own-pw", TAB + 1);
  await anotherLogin(rig, TAB + 1);
}
/** The next save lands, and the browser stops andvari before its answer. */
function nextSaveThenStop(rig: CopyRig): { stop: () => Promise<void> } {
  const save = holdAnswerOfAny(rig);
  return { stop: async () => (await reached(() => save.came, "rig: the save reached the server"), rig.restartWorker()) };
}

// Would catch: one Save counted off twice, by the pull that found its login and by the record of what was sent after it, so that bob's loss goes untold.
withRig("bob's Save, pressed while locked, is lost; alice's becomes an Update, and while it reads the login's history a phone saves that very password and that is pulled: hers is settled then; the browser stops andvari before the Update's answer: bob's loss is still told", async (rig) => {
  rig.journal = true;
  staleSaveOnTheServer(rig, PHONE_PW, 8);
  await rig.sync();
  await twoPressedOneLost(rig, "alice");
  await unlock(rig);
  const history = holdHistoryOf(rig);
  void press(rig, await stillAsked(rig));
  await reached(() => history.came, "rig: the Update reads the login's history");
  changedOnTheServer(rig, SAVED_HERE_PW, { [ITEM_COUNTER_KEY]: 20 });
  await rig.sync();
  const atThatPull = counted(rig);
  const { stop } = nextSaveThenStop(rig);
  history.release();
  await stop();
  await rig.sync(3);
  assert.deepEqual([atThatPull, await toldLost(rig)], [1, 1]);
});

// Would catch: the same, by Not now and by the record of a save that landed, which a lock kept andvari from reading.
withRig("control: bob's Save, pressed while locked, is lost; zoe's lands and its answer is lost; the browser stops andvari, Not now is pressed on zoe's login, and the vault locks before andvari has read its records: bob's loss is still told by the next worker", async (rig) => {
  rig.journal = true;
  await twoPressedOneLost(rig, "zoe");
  let lost = false;
  rig.loseAnswer = (ms) => !lost && ms.some((m) => m.op === "put") && (lost = true);
  await unlock(rig);
  assert.deepEqual([lost, counted(rig)], [true, 2], "rig: zoe's login landed, and both Saves are counted");
  await rig.restartWorker();
  const asked = await stillAsked(rig);
  let read = false;
  let free!: () => void;
  const freed = new Promise<void>((r) => (free = r));
  rig.made.world.idbHold = (db: string, op: string) => (db === "andvari-trusted" && op.startsWith("get") && !read ? ((read = true), freed) : null);
  void rig.w.page({ type: "resolvePendingSave", action: "dismiss", offerSeq: asked }, TAB, SITE);
  await reached(() => read, "rig: andvari reads its records");
  void rig.w.popup({ type: "lock" });
  await settle(40);
  free();
  await settle(40);
  rig.made.world.idbHold = null;
  await rig.restartWorker();
  await unlock(rig);
  await rig.sync(2);
  assert.equal(await toldLost(rig), 1);
});

// ---- the mark, and what is written beside it ----

/** A phone saves the password that is asked about, that is pulled, and the phone changes it again. */
async function heldThenChanged(rig: CopyRig): Promise<void> {
  await ask(rig);
  changedOnTheServer(rig, SAVED_HERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  await rig.sync();
  phoneChanges(rig);
}
for (const refused of [true, false]) {
  // Would catch: the older mark read back by a worker started later, and believed.
  withRig(`control: a phone saves the password asked about, that is pulled, and the phone changes it again${refused ? "; the browser takes the vault's newer items, not the record of the tabs, and stops andvari" : ""}: the lock says that the login was lost`, async (rig) => {
    await heldThenChanged(rig);
    const store = refused ? refuseTabsWrite() : null;
    await rig.sync();
    store?.release();
    await stillAsked(rig);
    if (refused) await rig.restartWorker();
    assert.equal(await toldAtLock(rig), 1);
  });
}
/** The vault's newer items don't get into the browser's session storage until [release]: their writes never end, or, where there is
 *  no [room], end with nothing written. */
function itemsNotWritten(room: boolean): { release: () => void } {
  const area = (globalThis as any).chrome.storage.session;
  const set = area.set;
  area.set = (items: Record<string, unknown>) => (!("session" in items) ? set.call(area, items) : room ? new Promise(() => {}) : Promise.resolve());
  return { release: () => void (area.set = set) };
}
for (const room of [true, false]) {
  // Would catch: the question marked once more, from items older than its mark, so that the lock leaves its login out.
  withRig(`control: a phone saves the password asked about, that is pulled, the phone changes it again, that is pulled, and the browser ${room ? "stops andvari before it writes those newer items" : "has no room for those newer items, and stops andvari"}: the lock says that the login was lost`, async (rig) => {
    await heldThenChanged(rig);
    const store = itemsNotWritten(room);
    await rig.sync();
    store.release();
    await stillAsked(rig);
    await rig.restartWorker();
    await stillAsked(rig);
    assert.equal(await toldAtLock(rig), 1);
  });
}
// Would catch: the same of a login that was asked about only after that.
withRig("control: a phone saves a password, that is pulled, it changes it again, that is pulled, and the browser has no room for the newer items; the site is signed in to with the older password, and the browser stops andvari: the lock says that the login was lost", async (rig) => {
  changedOnTheServer(rig, SAVED_HERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  await rig.sync();
  phoneChanges(rig);
  const store = itemsNotWritten(false);
  await rig.sync();
  await ask(rig);
  store.release();
  await rig.restartWorker();
  await stillAsked(rig);
  assert.equal(await toldAtLock(rig), 1);
});
// Would catch: a stop of the browser between the two writes that leaves the mark beside items which don't bear it out.
withRig("the vault no longer holds a login that is asked about: the record of the tabs, which says so, is written before the vault's items are", async (rig) => {
  await heldThenChanged(rig);
  const area = (globalThis as any).chrome.storage.session;
  const set = area.set;
  const written: string[] = [];
  area.set = (items: Record<string, unknown>) => (written.push(...Object.keys(items).filter((k) => k === "tabs" || k === "session")), set.call(area, items));
  await rig.sync();
  area.set = set;
  assert.deepEqual(written.slice(0, 2), ["tabs", "session"]);
  assert.equal(await toldAtLock(rig), 1);
});

// ---- a shared vault, and the vault of another address ----

for (const gone of [true, false]) {
  // Would catch: the mark kept after the shared vault that bore it out went from this account.
  test(`${gone ? "control: " : ""}a login is asked about, a teammate saves it in a shared vault, and that is pulled${gone ? "; the vault's log then says that this account was removed: the lock that deletes the login says so" : ": nothing is said to be deleted unsaved"}`, async () => {
    let team = "";
    const made: any = await signedInWorld({
      setup: ({ acct }: any) => {
        team = acct.addSharedVault({ role: "writer" });
        acct.vaultNames = new Map([[team, "Team"]]);
      },
    });
    await settle(80);
    const { acct, w, world } = made;
    world.tabs.set(TAB, { id: TAB, windowId: 1, url: `${SITE}/account`, active: true });
    const caught = await w.page({ type: "capturedCredential", username: "zoe", password: SAVED_HERE_PW }, TAB, SITE);
    assert.ok(caught?.pending, "rig: asked");
    acct.addItem(team, { type: "login", name: "shop", login: { username: "zoe", password: SAVED_HERE_PW, uris: [SITE] } });
    await w.alarm("resync");
    await settle(80);
    const listed = async (): Promise<number> => ((await w.popup({ type: "allItems" }))?.items ?? []).filter((i: any) => i.username === "zoe").length;
    assert.equal(await listed(), 1, "rig: the vault holds it");
    if (gone) {
      acct.addLogEntry(team, "remove");
      await w.alarm("resync");
      await settle(80);
      assert.equal(await listed(), 0, "rig: this account holds it no more");
    }
    assert.ok((await w.page({ type: "pendingSave" }, TAB, SITE))?.pending, "rig: the question still stands");
    await w.alarm("autolock");
    await settle(80);
    const st = await w.popup({ type: "status", takeLost: true });
    assert.deepEqual([st.unlocked, st.capturesLost ?? 0], [false, gone ? 1 : 0]);
  });
}

for (const there of [true, false]) {
  // Would catch: the vault of another address taken for the login's own, so that nobody says that its own lacks it.
  test(`control: a login is caught while locked at its own server, and the same account is opened at a copy of that server${there ? ", whose vault gets the login from another device" : ""}: the lock there says that the login was deleted`, async () => {
    const made = await lockedWorld();
    await captureWhileLocked(made.w, SHOP, "sam", PW);
    const copy = otherServer(made).server;
    const acct = copy.addAccount({ email: made.acct.email, password: made.acct.password });
    acct.userId = made.acct.userId;
    await chooseServer(made, OTHER);
    await unlockThere(made, acct);
    if (there) acct.addItem(acct.personalVaultId, { type: "login", name: "Shop", login: { username: "sam", password: PW, uris: [`${SHOP}/`] } });
    await made.w.alarm("resync");
    await settle(80);
    assert.ok(await offerOnPage(made.w, SHOP), "rig: the question stands there");
    await made.w.alarm("autolock");
    await settle(80);
    const st = await made.w.popup({ type: "status", takeLost: true });
    assert.deepEqual([st?.unlocked, st?.capturesLost ?? 0], [false, 1]);
  });
}
