// node --test. Before a save goes over a version that the server marked, andvari looks after the version that one replaced; and
// a press first waits for an earlier save of the same login that has no answer yet. What can come in between, and what the
// copy of a replaced version is told apart from:
// - a pull that brings another version of the login, or nothing new, while the press reads its history;
// - a store that doesn't answer;
// - another login typed in the tab;
// - the same copy made by an app, which writes every field of an item, and a copy that the person changed since;
// - what is said of a copy that the server's mark led to: neither change has to be this browser's, or made elsewhere;
// - a version kept off here, or one that doesn't open here, over a save that still has to be settled;
// - a store that ends the write of a copy late, or refuses it, and what the copy went without.
// A case named "control" held before these rules too.
//
// The real background.ts, against the copy rig's server (testing/copyfilesrig.ts), which keeps each item's earlier
// versions and answers a change sent again from its journal.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { expireStoreBounds, reached, settle } from "./testing/bgharness.ts";
import { type CopyRig, type Doc, ELSEWHERE_PW, ITEM_NAME, PASSPORT_NAME, RECEIPT, RECEIPT_NAME, type Row, SAVED_HERE_PW, SITE, TAB } from "./testing/copyfilesrig.ts";
import { anotherLogin, ask, BOTH, type CardDoc, cardText, changedOnTheServer, CODE, committingCopyWrites, counted, dropCopyPuts, HELD_PW, holdAnswerOf, holdCopyWrites, holdHistoryOf, holdPulls, holds, lines, live, lock, loginDoc, loseNextAnswer, NEXT_PW, PHONE_PW, press, pressedWhileLocked, putsOf, type Route, staleSaveOnTheServer, standing, status, toldLost, unlock, why, withAnswersLost, withPutsDropped, withRig } from "./testing/conflictkit.ts";
import { conflictCopyId } from "./conflictcopy.ts";
import * as copyTexts from "./copy.ts";
import { ITEM_COUNTER_KEY } from "./itemcounter.ts";
import * as offer from "./saveoffer.ts";

const LAPTOP_PW = "shop-on-a-laptop";
const TABLET_PW = "shop-on-a-tablet";
const THIRD_PW = "shop-typed-third";

/** Another device changed the password, a phone's older save replaced that and is marked, and this browser has pulled it. */
async function markedHere(rig: CopyRig): Promise<void> {
  rig.journal = true;
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  staleSaveOnTheServer(rig, PHONE_PW, 8);
  await rig.sync();
}
/** The passwords of the vault's other items, each with its item's name. */
const named = (rig: CopyRig): string[] => live(rig).filter((r) => r.itemId !== rig.x).map((r) => `${rig.openRow(r).name}=${rig.openRow(r).login?.password}`).sort();

// ---- a pull while the press reads the login's history ----

for (const sent of [true, false]) {
  for (const early of [true, false]) {
    // Would catch: a history read before the version that stands now, so that the wrong password is copied under that
    // version's copy id, and the one it replaced is nowhere, with nothing said.
    withRig(`a password is asked about over a phone's marked save, and ${early ? "before the press" : "while the press reads the login's history"} a laptop saves another one, a tablet's older save replaces that, and both are pulled: each password that was replaced has its copy${sent ? "" : ", though no copy can be sent for a while"}`, async (rig) => {
      await markedHere(rig);
      const asked = await ask(rig);
      if (!sent) dropCopyPuts(rig);
      const twoMore = async (): Promise<void> => {
        changedOnTheServer(rig, LAPTOP_PW, { [ITEM_COUNTER_KEY]: 9 });
        staleSaveOnTheServer(rig, TABLET_PW, 10);
        await rig.sync();
      };
      let answer: any;
      if (early) {
        await twoMore();
        answer = await press(rig, asked);
      } else {
        const hold = holdHistoryOf(rig);
        const pressed = press(rig, asked);
        await reached(() => hold.came, "rig: the press reads the login's history");
        await twoMore();
        hold.release();
        answer = await pressed;
      }
      await rig.sync();
      rig.lift();
      await rig.sync(3);
      assert.equal(answer?.ok, true, why(rig, answer));
      // The phone's mark was gone before the press of the control: nobody looks that far down.
      const wanted = [LAPTOP_PW, TABLET_PW, ...(early ? [] : [ELSEWHERE_PW])].sort();
      assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: wanted }, why(rig, answer));
    });
  }
}

// Would catch: a check that never ends, or one that gives up and lets the save go over a version nobody looked after.
withRig("another device's marked save is pulled at each read of the login's history: the press answers that it couldn't save, with nothing sent and the question still there, and the next press keeps every password", async (rig) => {
  await markedHere(rig);
  const asked = await ask(rig);
  const inner = rig.made.server.override as Route;
  let reads = 0;
  let inside = false;
  rig.made.server.override = (method: string, path: string, body: any, headers: any) => {
    const answer = inner(method, path, body, headers);
    if (inside || method !== "GET" || path !== `/api/v1/items/${rig.x}/versions`) return answer;
    inside = true;
    const name = `busy ${++reads}`;
    staleSaveOnTheServer(rig, `shop-busy-${reads}`, 20 + reads, { name });
    // Until that save is listed here: no pull is taken in while a copy's own put is on its way.
    const listed = async (): Promise<void> => {
      for (let i = 0; i < 50 && !JSON.stringify(await rig.w.popup({ type: "allItems" })).includes(`"${name}"`); i++) await rig.sync();
    };
    return listed().then(() => ((inside = false), answer as Response));
  };
  const answer = await press(rig, asked);
  assert.deepEqual([answer?.ok, answer?.code, putsOf(rig, rig.x).length], [false, "failed", 0], why(rig, answer));
  assert.ok(reads > 1 && reads < 6, `it is read again, and not for ever: ${reads}`);
  rig.made.server.override = inner;
  const still = (await standing(rig))?.offerSeq;
  assert.equal(still, asked, "the question still stands");
  const next = await press(rig, still);
  await rig.sync(3);
  const busy = Array.from({ length: reads }, (_, i) => `shop-busy-${i + 1}`);
  assert.deepEqual([next?.ok, holds(rig)], [true, { login: SAVED_HERE_PW, others: [ELSEWHERE_PW, PHONE_PW, ...busy].sort() }], why(rig, next));
});

for (const pulled of [true, false]) {
  // Would catch: a save noted on what the list held before that pull. The next save made here then goes out from the old
  // version, and the password just saved ends up in a copy.
  withRig(`${pulled ? "" : "control: "}a password is saved over a phone's marked save${pulled ? ", and a pull that brings nothing new comes while the press reads the login's history" : ""}: andvari holds that password, and a one-time code added next leaves it in the login`, async (rig) => {
    await markedHere(rig);
    const asked = await ask(rig);
    const hold = pulled ? holdHistoryOf(rig) : undefined;
    const pressed = press(rig, asked);
    if (hold !== undefined) {
      await reached(() => hold.came, "rig: the press reads the login's history");
      await rig.sync();
      hold.release();
    }
    const answer = await pressed;
    assert.equal(answer?.ok, true, why(rig, answer));
    await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB + 5, SITE);
    await settle(40);
    assert.equal((await standing(rig, TAB + 5)) ?? null, null, "the password just saved is not asked about again");
    const code = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
    await settle(80);
    await rig.sync(2);
    assert.equal(code?.ok, true, why(rig, code));
    assert.deepEqual([loginDoc(rig).login?.password, loginDoc(rig).login?.totp !== undefined], [SAVED_HERE_PW, true], why(rig, code));
    assert.ok(!holds(rig).others.includes(SAVED_HERE_PW), why(rig, code));
  });
}

// ---- a store that doesn't answer ----

for (const [what, holdsKey] of [
  ["the records of saves", (key: string) => key.includes("sentSave:")],
  ["the copies that wait", (key: string) => key.includes("conflictCopy:")],
  ["anything", () => true],
] as [string, (key: string) => boolean][]) {
  // Would catch: a save that never leaves, since something is written first. (With no write answered at all, the page gets no
  // answer: the login's counter is written after the save. That is so for every save.)
  withRig(`the browser's store never answers a write of ${what}: a password saved over a phone's marked save is saved all the same, and the password the phone replaced has its copy`, async (rig) => {
    await markedHere(rig);
    const asked = await ask(rig);
    rig.made.world.idbHold = (db: string, op: string, key: unknown) => (db === "andvari-trusted" && op === "put" && holdsKey(String(key)) ? new Promise(() => {}) : null);
    const bound = setInterval(expireStoreBounds, 4_000); // andvari gives such a write up after 4 seconds
    try {
      const pressed = press(rig, asked);
      const began = Date.now();
      while ((holds(rig).login !== SAVED_HERE_PW || holds(rig).others.length === 0) && Date.now() - began < 12_000) await new Promise((r) => setTimeout(r, 100));
      const answer = what === "anything" ? null : await pressed;
      if (answer !== null) assert.equal(answer.ok, true, why(rig, answer));
      assert.deepEqual(holds(rig), BOTH, why(rig, answer));
    } finally {
      clearInterval(bound);
    }
  });
}

// ---- another login typed in the tab ----

for (const place of ["page", "popup"] as const) {
  // Would catch: the slot of the tab cleared for the login that was pressed, whatever stands there by then.
  withRig(`a save loses its answer, the same login is pressed in a second tab ${place === "page" ? "on its page" : "in the toolbar popup"}, and while that press waits another password is typed there: the newer one still stands, and its press saves it`, async (rig) => {
    const second = TAB + 1;
    rig.made.world.tabs.set(TAB, { id: TAB, windowId: 1, url: `${SITE}/account`, active: place === "page" });
    rig.made.world.tabs.set(second, { id: second, windowId: 1, url: `${SITE}/account`, active: place === "popup" });
    const asked = await ask(rig, SAVED_HERE_PW, second);
    const first = await ask(rig);
    const lost = await withAnswersLost(rig, () => press(rig, first));
    assert.equal(lost?.ok, false, why(rig, lost));
    const pulls = holdPulls();
    const save = { type: "resolvePendingSave", action: "save", offerSeq: asked };
    const pressed = place === "page" ? rig.w.page(save, second, SITE) : rig.w.popup(save);
    await reached(() => pulls.came, "rig: the press waits for a pull");
    await rig.w.page({ type: "capturedCredential", username: "alice", password: NEXT_PW }, second, SITE);
    pulls.release();
    const answer = await pressed;
    await settle(80);
    assert.equal(answer?.ok, true, why(rig, answer));
    const newer = await standing(rig, second);
    assert.equal(newer?.updatesItemId, rig.x, "the newer password is still asked about");
    const next = await press(rig, newer.offerSeq, second);
    await rig.sync(2);
    assert.deepEqual([next?.ok, holds(rig)], [true, { login: NEXT_PW, others: [] }], why(rig, next));
  });
}

for (const during of ["while that press waits for a pull", "while that save is on its way"] as const) {
  // Would catch: the third password erased with the second one's save; and the person's own first save taken for another
  // device's change, since the question in hand was not in its tab any more.
  withRig(`a save loses its answer, a second password is typed and pressed, and ${during} a third is typed: the third still stands and its press saves it, and no copy is made of what was saved here`, async (rig) => {
    const first = await ask(rig);
    const lost = await withAnswersLost(rig, () => press(rig, first));
    assert.equal(lost?.ok, false, why(rig, lost));
    const asked = await ask(rig, NEXT_PW);
    let hold = holdPulls();
    if (during === "while that save is on its way") {
      hold.release();
      await rig.sync();
      hold = holdAnswerOf(rig, rig.x);
    }
    const pressed = press(rig, asked);
    await reached(() => hold.came, "rig: the press waits");
    await rig.w.page({ type: "capturedCredential", username: "alice", password: THIRD_PW }, TAB, SITE);
    hold.release();
    const answer = await pressed;
    assert.deepEqual([answer?.ok, holds(rig).login], [true, NEXT_PW], why(rig, answer));
    const third = await standing(rig);
    assert.equal(third?.updatesItemId, rig.x, "the third password is still asked about");
    const next = await press(rig, third.offerSeq);
    await rig.sync(3);
    assert.deepEqual([next?.ok, holds(rig)], [true, { login: THIRD_PW, others: [] }], why(rig, next));
  });
}

// Would catch: the same for a card.
withRig("a card's save loses its answer, a second expiry is typed and pressed, and while that press waits for a pull a third is typed: no copy is made of the card saved here first", async (rig) => {
  const card = { number: "4242424242424242", expMonth: "12", expYear: "2030", cardholderName: "CAROL C" };
  const cardId = crypto.randomUUID();
  rig.write(cardId, { type: "card", name: "Visa", card } as CardDoc);
  await rig.sync();
  const caught = async (expYear: string): Promise<void> => {
    await rig.w.page({ type: "captureCard", fields: { ...card, expYear } }, TAB, SITE);
    await new Promise((r) => setTimeout(r, 1_600)); // the worker takes the same number twice in one moment for one capture
  };
  const pressCard = (): Promise<any> => rig.w.page({ type: "resolvePendingCardSave", action: "save" }, TAB, SITE);
  await caught("2031");
  const lost = await withAnswersLost(rig, pressCard, cardId);
  assert.equal(lost?.ok, false, why(rig, lost));
  await caught("2032");
  const pulls = holdPulls();
  const pressed = pressCard();
  await reached(() => pulls.came, "rig: the press waits for a pull");
  await rig.w.page({ type: "captureCard", fields: { ...card, expYear: "2033" } }, TAB, SITE);
  pulls.release();
  const answer = await pressed;
  await settle(80);
  await rig.sync(2);
  assert.equal(answer?.ok, true, why(rig, answer));
  assert.deepEqual(live(rig).filter((r) => r.itemId !== rig.x).map((r) => cardText(rig, r)), ["12/2032"], why(rig, answer));
});

// ---- what stands under the copy's id ----

/** [doc] as the Android, iPhone and desktop apps write it: every field, the unset ones as null, false or an empty list. */
function asAnAppWrites(doc: Doc, counter: number): Doc {
  const { type, name, notes = null, favorite = false, login = null, card = null, attachments = [], dupeAck = null, check = null, [ITEM_COUNTER_KEY]: _v, ...more } = doc as any;
  const { username = null, password = null, uris = [], totp = null, passwordHistory = [], ...loginMore } = login ?? {};
  return { type, name, notes, favorite, login: login === null ? null : { username, password, uris, totp, passwordHistory, ...loginMore }, card, attachments, dupeAck, check, ...more, [ITEM_COUNTER_KEY]: counter } as unknown as Doc;
}
const asWrittenHere = (doc: Doc, counter: number): Doc => ({ ...doc, [ITEM_COUNTER_KEY]: counter }) as Doc;
const today = (): string => new Date().toISOString().slice(0, 10);
/** An app pulls the login as a save from here left it, marked: it copies the version that save replaced and takes the mark
 *  off, both written as [writes] says. Answers the copy's id. */
function anAppCopiesIt(rig: CopyRig, writes: (d: Doc, counter: number) => Doc): string {
  const row = rig.rowOf(rig.x)!;
  assert.equal(row.conflict, true, "rig: the save left a mark");
  const below = rig.earlierVersions(rig.x).filter((v) => v.rev < row.rev).sort((a, b) => b.rev - a.rev)[0]!;
  const copyId = conflictCopyId(rig.x, row.rev);
  rig.write(copyId, writes({ ...rig.openRow(below), name: `${ITEM_NAME} (conflict ${today()})` }, 1), Date.now());
  const mine = loginDoc(rig) as Doc & { [ITEM_COUNTER_KEY]?: number };
  rig.write(rig.x, writes(mine, (mine[ITEM_COUNTER_KEY] ?? 0) + 1), Date.now());
  return copyId;
}
/** The login with no file, so that an app's copy of it is whole. */
async function withoutFiles(rig: CopyRig): Promise<void> {
  rig.write(rig.x, { ...loginDoc(rig), attachments: [] } as Doc, Date.now());
  await rig.sync();
}
/** A password is saved here over another browser's change, and its answer is lost or comes after a lock. */
async function savedUnheard(rig: CopyRig, how: "its answer is lost" | "the vault locks before its answer", meanwhile: () => void): Promise<void> {
  const asked = await ask(rig);
  changedOnTheServer(rig);
  if (how === "its answer is lost") {
    loseNextAnswer(rig);
    await press(rig, asked);
    return meanwhile();
  }
  rig.journal = true;
  const hold = holdAnswerOf(rig, rig.x);
  const saving = rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: asked }, TAB, SITE);
  await reached(() => hold.came, "rig: the save reached the server");
  await lock(rig);
  hold.release();
  await saving;
  meanwhile();
  await unlock(rig);
}

for (const [who, writes] of [["another extension", asWrittenHere], ["a phone, writing every field,", asAnAppWrites]] as [string, (d: Doc, counter: number) => Doc][]) {
  for (const how of ["its answer is lost", "the vault locks before its answer"] as const) {
    // Would catch: the same content taken for another version, since an unset field can be written or left out.
    withRig(`control: a save here replaces another browser's version and ${how}, and ${who} makes the copy first and takes the mark off: one copy stands at the end`, async (rig) => {
      await withoutFiles(rig);
      await savedUnheard(rig, how, () => void anAppCopiesIt(rig, writes));
      await rig.sync(3);
      assert.deepEqual([holds(rig), await lines(rig)], [BOTH, []], JSON.stringify(named(rig)));
    });
  }
}

// Would catch: the same on the road where the answer is heard, and the copy made here only waits.
withRig("a save here replaces another browser's version, its copy can't be sent for a while, and a phone makes that copy meanwhile: one copy stands at the end", async (rig) => {
  rig.journal = true;
  await withoutFiles(rig);
  const asked = await ask(rig);
  changedOnTheServer(rig);
  dropCopyPuts(rig);
  const answer = await press(rig, asked);
  assert.equal(answer?.ok, true, why(rig, answer));
  anAppCopiesIt(rig, asAnAppWrites);
  rig.lift();
  await rig.sync(3);
  assert.deepEqual(holds(rig), BOTH, JSON.stringify(named(rig)));
});

for (const readable of [true, false]) {
  // Would catch: an old password written over the copy that the person put right, and their own text moved to another item.
  withRig(`control: a phone copies the replaced version and the person puts that copy right there, before this browser settles its save: it stays as they left it, and no other copy is made${readable ? "" : ", also where the copy's own history can't be read until later"}`, async (rig) => {
    await withoutFiles(rig);
    let copyId = "";
    if (!readable) rig.refuseVersions = (itemId: string) => (itemId === copyId ? "offline" : null);
    await savedUnheard(rig, "its answer is lost", () => {
      copyId = anAppCopiesIt(rig, asAnAppWrites);
      const copy = rig.openRow(rig.rowOf(copyId)!);
      rig.write(copyId, { ...copy, name: "shop, the old account", login: { ...copy.login, password: "put-right" }, [ITEM_COUNTER_KEY]: 2 } as Doc, Date.now());
    });
    await rig.sync(2);
    rig.refuseVersions = null;
    await rig.sync(2);
    assert.deepEqual([holds(rig).login, named(rig)], [SAVED_HERE_PW, ["shop, the old account=put-right"]]);
    assert.equal(rig.openRow(rig.rowOf(copyId)!).login?.password, "put-right", "and it stands where they made it");
  });
}

// Would catch: whatever stands under the copy's id taken for the copy, so that the replaced password is nowhere.
withRig("another device writes the login's own value under the copy's id, and the person changes that item: the replaced password still gets its copy, and the changed item is kept", async (rig) => {
  await withoutFiles(rig);
  await savedUnheard(rig, "the vault locks before its answer", () => {
    const copyId = conflictCopyId(rig.x, rig.rowOf(rig.x)!.rev);
    rig.writeWinnerCopy(copyId);
    const wrong = rig.openRow(rig.rowOf(copyId)!);
    rig.write(copyId, { ...wrong, name: "my shop", login: { ...wrong.login, password: "put-right" }, [ITEM_COUNTER_KEY]: 2 } as Doc, Date.now());
  });
  await rig.sync(3);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [ELSEWHERE_PW, "put-right"].sort() }, JSON.stringify(named(rig)));
});

// Would catch: a copy made of the password that the login has already.
withRig("control: two phones take the same mark off, so the login stands marked over the very same content, written with every field: a password saved here makes no copy of the login's own value", async (rig) => {
  await withoutFiles(rig);
  rig.write(rig.x, asAnAppWrites(loginDoc(rig), 5), Date.now());
  rig.rowOf(rig.x)!.conflict = true;
  await rig.sync();
  const answer = await press(rig, await ask(rig));
  await rig.sync(2);
  assert.deepEqual([answer?.ok, holds(rig)], [true, { login: SAVED_HERE_PW, others: [] }], JSON.stringify(named(rig)));
});

// ---- what is said of a copy that the server's mark led to ----

const words = (name: string): string => ((copyTexts as Record<string, unknown>)[name] as string | undefined) ?? `(no line ${name})`;
/** [whole], a line that begins "Saved. ... also changed elsewhere", as it is said of a copy that the mark led to. */
const twoPlaces = (whole: string): string => (words("COPY_TWO_PLACES") + words(whole).slice((words("COPY_LEFT_OUT_SAVED") + words("COPY_LEFT_OUT_NAMED")).length)).replace("{0}", ITEM_NAME);
const historyOf = (rig: CopyRig): Row[] => (rig as unknown as { versions: Map<string, Row[]> }).versions.get(rig.x) ?? [];

// Would catch: "Your earlier change was saved" where no change of this person was saved before.
withRig("a password is saved over a phone's marked save, and the copy of the password that the phone replaced waits, then lands without its file: the lines speak of two places and of no save made here, also in a worker started later", async (rig) => {
  await markedHere(rig);
  const file = (loginDoc(rig) as Doc & { attachments: { id: string }[] }).attachments[0]!.id;
  dropCopyPuts(rig);
  const answer = await press(rig, await ask(rig));
  assert.equal(answer?.ok, true, why(rig, answer));
  const waiting = async (): Promise<string[]> => ((await status(rig)).copiesWaiting ?? []).map((c: any) => offer.copyWaitsLine(c));
  assert.deepEqual(await waiting(), [twoPlaces("COPY_WAITS")]);
  await rig.restartWorker();
  await rig.sync();
  assert.deepEqual(await waiting(), [twoPlaces("COPY_WAITS")], "in a worker started later");
  rig.lift();
  rig.withheld.add(file);
  await rig.sync(2);
  assert.deepEqual(await lines(rig), [twoPlaces("COPY_LEFT_OUT_ONE").replace("{1}", PASSPORT_NAME)]);
});

for (const [what, spoil, name] of [
  ["is gone from the login's history", (rig: CopyRig) => void historyOf(rig).splice(0), "COPY_TWO_PLACES_GONE"],
  ["doesn't open here", (rig: CopyRig) => void (historyOf(rig).at(-1)!.formatVersion = 99), "COPY_TWO_PLACES_UNOPENED"],
] as [string, (rig: CopyRig) => void, string][]) {
  // Would catch: "replaced when you saved it in this browser", where a phone's save had replaced it.
  withRig(`a password is saved over a phone's marked save, and the password that the phone replaced ${what}: the popup says that one change replaced another, until it is dismissed, also after a sign-out`, async (rig) => {
    await markedHere(rig);
    const asked = await ask(rig);
    spoil(rig);
    const answer = await press(rig, asked);
    assert.equal(answer?.ok, true, why(rig, answer));
    const said = [words(name).replace("{0}", ITEM_NAME)];
    assert.deepEqual(await lines(rig), said);
    await rig.w.popup({ type: "signOut" });
    await unlock(rig);
    await rig.sync();
    assert.deepEqual(await lines(rig), said, "and again after the next sign-in, once");
    await rig.w.popup({ type: "dismissCopyNotices", copyIds: (await status(rig)).copyNotices.map((n: any) => n.copyId) });
    await rig.sync();
    assert.deepEqual([await lines(rig), holds(rig)], [[], { login: SAVED_HERE_PW, others: [] }]);
  });
}

// Would catch: the same where the marked version is replaced unseen, and its own history is read too late.
withRig("a save here replaces a phone's marked save unseen, and by the time the login's history can be read it no longer goes back that far: the popup says that one change may have replaced another", async (rig) => {
  rig.journal = true;
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  staleSaveOnTheServer(rig, PHONE_PW, 8);
  rig.refuseVersions = () => "offline";
  const answer = await press(rig, await ask(rig));
  assert.equal(answer?.ok, true, why(rig, answer));
  const now = loginDoc(rig);
  for (let i = 0; i < 12; i++) rig.write(rig.x, { ...now, notes: `edit ${i}`, [ITEM_COUNTER_KEY]: 20 + i } as Doc, Date.now());
  rig.refuseVersions = null;
  await rig.sync(2);
  assert.deepEqual([await lines(rig), holds(rig).others], [[words("COPY_TWO_PLACES_UNKNOWN").replace("{0}", ITEM_NAME)], [PHONE_PW]], why(rig, answer));
});

// Would catch: a line with a hole in it where the item has no name to show, or one that names no item at all.
test("the lines of a copy that the server's mark led to, for an item with no name to show", () => {
  const blank = { kind: "save", itemName: " ", fileNames: [], later: "mark" };
  for (const [dropped, name] of [["replacedGone", "COPY_TWO_PLACES_GONE_BLANK"], ["replacedUnopened", "COPY_TWO_PLACES_UNOPENED_BLANK"], ["replacedUnknown", "COPY_TWO_PLACES_UNKNOWN_BLANK"]])
    assert.equal(offer.copyNoticeLine({ ...blank, dropped } as Parameters<typeof offer.copyNoticeLine>[0]), words(name!));
  const waits = offer.copyWaitsLine({ ...blank, inMemoryOnly: true } as Parameters<typeof offer.copyWaitsLine>[0]);
  assert.ok(waits.startsWith(`${words("COPY_TWO_PLACES_BLANK")}, so andvari is trying to save the other version as a copy.`), waits);
  // Every line that this beginning is put on starts with the words it takes the place of.
  for (const name of ["COPY_WAITS", "COPY_WAITS_MEMORY_ONLY", "COPY_LEFT_OUT_ONE", "COPY_LEFT_OUT_ONE_UNNAMED", "COPY_LEFT_OUT_MANY", "COPY_LEFT_OUT_MANY_UNNAMED"])
    assert.ok(words(name).startsWith(`${words("COPY_LEFT_OUT_SAVED")}${words("COPY_LEFT_OUT_NAMED")}, so andvari`), name);
});

// ---- a version that this browser doesn't take, over a save not settled yet ----

for (const [what, over] of [
  ["", () => {}],
  ["a phone's marked save, which this browser keeps off for its lower counter, comes over the version held here, ", (rig: CopyRig) => staleSaveOnTheServer(rig, PHONE_PW, 3)],
  ["a newer app's save, which doesn't open here, comes over the version held here, ", (rig: CopyRig) => {
    changedOnTheServer(rig, PHONE_PW, { [ITEM_COUNTER_KEY]: 10 });
    rig.rowOf(rig.x)!.formatVersion = 99;
  }],
] as [string, (rig: CopyRig) => void][]) {
  // Would catch: a save looked for over the version held here, and not over the one the server has: it would then wait for
  // a later pull for good.
  withRig(`control: a Save pressed while locked becomes an Update that never reaches the server, ${what}and another login takes the tab: the loss is told`, async (rig) => {
    changedOnTheServer(rig, HELD_PW, { [ITEM_COUNTER_KEY]: 9 });
    await rig.sync();
    await lock(rig);
    await pressedWhileLocked(rig, "alice", SAVED_HERE_PW);
    await unlock(rig);
    const asked = (await standing(rig))?.offerSeq;
    const answer = await withPutsDropped(rig, () => press(rig, asked));
    assert.equal(answer?.ok, false, why(rig, answer));
    over(rig);
    await rig.sync();
    await anotherLogin(rig);
    await rig.sync();
    assert.deepEqual([await toldLost(rig), counted(rig)], [1, 1], "the vault never got that password, and nothing holds it");
  });
}

// ---- a file replaced by another one of the same name and size ----

for (const name of [ITEM_NAME, `${ITEM_NAME} (conflict 2026-11-30)`]) {
  // Would catch: a file lost with no word, since the versions of a login that is itself named like a copy were compared by their files' names and sizes.
  withRig(`a phone's marked save replaced one file of the login "${name}" by another one of the same name and size, and a password is saved here: the older file is kept in a copy`, async (rig) => {
    const older = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
    const newer = rig.file(rig.x, RECEIPT_NAME, RECEIPT.map((byte) => byte ^ 0xff));
    rig.write(rig.x, { ...loginDoc(rig), name, attachments: [older], [ITEM_COUNTER_KEY]: 7 } as Doc, Date.now());
    rig.write(rig.x, { ...loginDoc(rig), attachments: [newer], [ITEM_COUNTER_KEY]: 8 } as Doc, Date.now());
    rig.rowOf(rig.x)!.conflict = true;
    await rig.sync();
    const answer = await press(rig, await ask(rig));
    await rig.sync(2);
    const files = live(rig).filter((r) => r.itemId !== rig.x).map((r) => (rig.openRow(r).attachments ?? []).map((a) => rig.plainOf(a)));
    assert.deepEqual([answer?.ok, files], [true, [[RECEIPT]]], why(rig, answer));
  });
}

// ---- a store that ends the write of a copy late ----

for (const fileGone of [false, true]) {
  // Would catch: a copy's record left at rest as it was before the copy's first run, which the browser then starts from: the server refuses the
  // copy's file at every later try, or nobody hears of the file that the copy went without.
  withRig(`control: the browser's store ends the write of a copy late, and the copy goes out after it, ${fileGone ? "without a file the server no longer holds, and its answer is lost" : "but only its file arrived"}; then the browser stops andvari: ${fileGone ? "the file left out is named" : "the copy lands at the next pull"}`, async (rig) => {
    rig.journal = true;
    const asked = await ask(rig);
    changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
    if (fileGone) {
      rig.withheld.add(rig.passport!.id);
      rig.loseNextCopyPutAnswer();
    } else dropCopyPuts(rig);
    const store = holdCopyWrites(rig);
    const pressed = press(rig, asked);
    await reached(() => store.asked() === 1, "rig: the copy's record is being written");
    await Promise.race([pressed, new Promise((r) => setTimeout(r, 2_500))]); // the save doesn't wait for it that long, and its copy does
    store.free();
    store.end(1);
    const answer = await pressed;
    assert.equal(answer?.ok, true, why(rig, answer));
    await settle(80);
    await rig.restartWorker();
    if (!fileGone) rig.lift();
    await rig.sync(2);
    assert.deepEqual([holds(rig), (await status(rig)).copiesWaiting], [BOTH, []], why(rig, answer));
    if (fileGone) assert.ok((await lines(rig)).some((l) => l !== null && l.includes(PASSPORT_NAME)), JSON.stringify(await lines(rig)));
  });
}

for (const [what, then] of [
  // Would catch: the copy's file sent while nobody knows yet whether its record will be at rest.
  ["the vault is locked before that write ends", async (rig: CopyRig, store: ReturnType<typeof holdCopyWrites>) => {
    await lock(rig);
    store.free();
    store.end(1);
    await settle(80);
    rig.lift();
    await unlock(rig);
  }],
  // Would catch: the copy's file sent though the record of what it is sealed under could not be written.
  ["the store refuses the next write of it, then the browser stops andvari", async (rig: CopyRig, store: ReturnType<typeof holdCopyWrites>) => {
    let n = 0;
    rig.made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "put" && String(key).includes("conflictCopy:") && ++n === 2; // the held one is the first
    store.free();
    store.end(1);
    await settle(80);
    await rig.sync(2);
    assert.ok(n > 1, "rig: a write was refused");
    rig.made.world.idbFault = null;
    await rig.restartWorker();
    rig.lift();
  }],
] as const) {
  withRig(`control: the browser's store ends the write of a copy late, and ${what}: the copy lands, with its file`, async (rig) => {
    rig.journal = true;
    const asked = await ask(rig);
    changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
    dropCopyPuts(rig);
    const store = holdCopyWrites(rig);
    const pressed = press(rig, asked);
    await reached(() => store.asked() === 1, "rig: the copy's record is being written");
    await Promise.race([pressed, new Promise((r) => setTimeout(r, 2_500))]); // the save doesn't wait for it that long
    await then(rig, store);
    const answer = await pressed;
    await rig.sync(3);
    assert.deepEqual([holds(rig), (await status(rig)).copiesWaiting], [BOTH, []], why(rig, answer));
  });
}

for (const late of [true, false]) {
  // Would catch: a copy sent without one of its files while no record says so: with its answer lost and the browser stopping andvari, nobody names that file.
  withRig(`the browser's store ${late ? "ends the first write of a copy late, and " : ""}refuses the one that says which file the copy goes without; the copy's answer is lost, and the browser stops andvari: the file left out is named`, async (rig) => {
    rig.journal = true;
    const asked = await ask(rig);
    changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
    rig.withheld.add(rig.passport!.id);
    rig.loseNextCopyPutAnswer();
    let n = 0;
    rig.made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "put" && String(key).includes("conflictCopy:") && ++n === 2;
    const store = late ? holdCopyWrites(rig) : null;
    const pressed = press(rig, asked);
    if (store !== null) {
      await reached(() => store.asked() === 1, "rig: the copy's record is being written");
      await Promise.race([pressed, new Promise((r) => setTimeout(r, 2_500))]); // the save doesn't wait for it that long
      store.free();
      store.end(1);
    }
    const answer = await pressed;
    await settle(80);
    assert.ok(n > 1, "rig: a write was refused");
    await rig.restartWorker();
    rig.made.world.idbFault = null;
    await rig.sync(3);
    assert.deepEqual([holds(rig), (await status(rig)).copiesWaiting], [BOTH, []], why(rig, answer));
    assert.ok((await lines(rig)).some((l) => l !== null && l.includes(PASSPORT_NAME)), JSON.stringify(await lines(rig)));
  });
}

// Would catch: a record that the store was taken to have refused and that lands after that. It lacks what the copy's file went up under, so the next worker
// seals the file anew under the same id, and the server refuses that at every later try.
withRig("the browser's store is given up on while it writes a copy, and ends that write later, when the copy's file has gone out; then the browser stops andvari: the copy lands, with its file", async (rig) => {
  committingCopyWrites();
  rig.journal = true;
  const asked = await ask(rig);
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  dropCopyPuts(rig);
  const store = holdCopyWrites(rig);
  const pressed = press(rig, asked);
  await reached(() => store.asked() === 1, "rig: the copy's record is being written");
  await new Promise((r) => setTimeout(r, 1_500)); // the save has stopped waiting for it
  expireStoreBounds();
  await reached(() => rig.trail.includes("push-dropped"), "rig: the copy goes out");
  store.free();
  store.end(1);
  const answer = await pressed;
  await settle(80);
  await rig.restartWorker();
  rig.lift();
  await rig.sync(4);
  assert.deepEqual([holds(rig), (await status(rig)).copiesWaiting], [BOTH, []], why(rig, answer));
  const files = rig.openRow(live(rig).find((r) => r.itemId !== rig.x)!).attachments ?? [];
  assert.deepEqual(files.map((f) => f.name), [PASSPORT_NAME]);
  assert.deepEqual(rig.plainOf(files[0]!), rig.plainOf(rig.passport!), "it opens to the other version's file");
});

for (const late of [true, false]) {
  // Would catch: a mark that the copy gets while the first write of its record is out, and that no record holds after it.
  withRig(`control: a copy with no file is refused because the storage is full${late ? ", while the browser's store still writes its record" : ""}; the browser stops andvari: the popup still says that the storage is full`, async (rig) => {
    rig.write(rig.x, { ...loginDoc(rig), attachments: [] } as Doc, Date.now());
    await rig.sync();
    rig.journal = true;
    const asked = await ask(rig);
    changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
    rig.refuseRow = (m) => (m.op === "put" && m.itemId !== rig.x ? "quota_exceeded" : null);
    const store = late ? holdCopyWrites(rig) : null;
    const pressed = press(rig, asked);
    if (store !== null) {
      await reached(() => store.asked() === 1, "rig: the copy's record is being written");
      await Promise.race([pressed, new Promise((r) => setTimeout(r, 2_500))]); // the save doesn't wait for it that long, and its copy is refused
      store.free();
      store.end(1);
    }
    await pressed;
    await settle(80);
    const full = async (): Promise<unknown[]> => ((await status(rig)).copiesWaiting ?? []).map((c: any) => c.storageFull ?? null);
    assert.deepEqual(await full(), ["yours"], "rig: the popup says so");
    await rig.restartWorker();
    assert.deepEqual(await full(), ["yours"]);
  });
}

for (const [what, then] of [
  ["the browser stops andvari", (rig) => rig.restartWorker()],
  ["the vault is locked and opened again", async (rig) => {
    await lock(rig);
    await unlock(rig);
  }],
] as [string, (rig: CopyRig) => Promise<void>][]) {
  // Would catch: a copy that no record told of, made once more from its save's record and answered for by the server, with nobody naming the file it went without.
  withRig(`the browser's store refuses a copy's first record, and the copy goes out without a file the server no longer holds, with its answer lost; then ${what}: the file left out is named`, async (rig) => {
    rig.journal = true;
    const asked = await ask(rig);
    changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
    rig.withheld.add(rig.passport!.id);
    rig.loseNextCopyPutAnswer();
    let n = 0;
    rig.made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "put" && String(key).includes("conflictCopy:") && ++n === 1;
    const answer = await press(rig, asked);
    await settle(80);
    assert.ok(n >= 1 && rig.trail.includes("answer-lost"), `rig: the record was refused, and the copy's answer lost: ${why(rig, answer)}`);
    rig.made.world.idbFault = null;
    await then(rig);
    await rig.sync(4);
    assert.deepEqual([holds(rig), (await status(rig)).copiesWaiting], [BOTH, []], why(rig, answer));
    assert.ok((await lines(rig)).some((l) => l !== null && l.includes(PASSPORT_NAME)), JSON.stringify(await lines(rig)));
  });
}

/** A press whose copy goes out with no record of it at rest, lands, and has its answer lost. */
async function pressedWithNoRecord(rig: CopyRig, asked: number): Promise<void> {
  rig.loseNextCopyPutAnswer();
  let n = 0;
  rig.made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "put" && String(key).includes("conflictCopy:") && ++n === 1;
  const answer = await press(rig, asked);
  await settle(80);
  assert.ok(n >= 1 && rig.trail.includes("answer-lost"), `rig: the record was refused, and the copy's answer lost: ${why(rig, answer)}`);
  rig.made.world.idbFault = null;
}
const filesOfTheCopy = (rig: CopyRig): unknown[] => (rig.openRow(live(rig).find((r) => r.itemId !== rig.x)!).attachments ?? []).map((a) => a.name);
/** Which of the login's two files the popup's lines name. */
const filesSaid = async (rig: CopyRig): Promise<string[]> => {
  const said = (await lines(rig)).filter((l) => l !== null).join("\n");
  return [PASSPORT_NAME, RECEIPT_NAME].filter((f) => said.includes(f));
};

for (const gone of [true, false]) {
  // Would catch: a file named that the copy has, since the run after the stop would leave it out.
  withRig(`a copy lands with one of its two files, its answer is lost and no record tells of it; the browser stops andvari${gone ? ", and by then the server no longer holds the other file's source either" : ""}: the line names the file that the copy lacks, and that one alone`, async (rig) => {
    rig.journal = true;
    const asked = await ask(rig);
    const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
    changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7, attachments: [...(loginDoc(rig).attachments ?? []), receipt] });
    rig.withheld.add(receipt.id);
    await pressedWithNoRecord(rig, asked);
    assert.deepEqual(filesOfTheCopy(rig), [PASSPORT_NAME], "rig: the copy stands with its first file");
    if (gone) rig.withheld.add(rig.passport!.id);
    await rig.restartWorker();
    await rig.sync(4);
    assert.deepEqual(await filesSaid(rig), [RECEIPT_NAME]);
  });
}

// Would catch: a file that the copy lacks passed over once the person has written to that copy.
withRig("a copy lands with one of its two files, its answer is lost and no record tells of it; the browser stops andvari, and the person renames the copy on a phone: the line still names the file that the copy lacks, and that one alone", async (rig) => {
  rig.journal = true;
  const asked = await ask(rig);
  const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7, attachments: [...(loginDoc(rig).attachments ?? []), receipt] });
  rig.withheld.add(receipt.id);
  await pressedWithNoRecord(rig, asked);
  const copy = live(rig).find((r) => r.itemId !== rig.x)!;
  rig.write(copy.itemId, { ...rig.openRow(copy), name: "shop, the older password", [ITEM_COUNTER_KEY]: 9 }, Date.now());
  await rig.restartWorker();
  await rig.sync(4);
  assert.deepEqual(await filesSaid(rig), [RECEIPT_NAME]);
});

// Would catch: a file that the copy lacks passed over, since the run after the stop could have copied it.
withRig("a copy lands without its file, its answer is lost and no record tells of it; the browser stops andvari, and by then the server serves that file again: the file that the copy lacks is named", async (rig) => {
  rig.journal = true;
  const asked = await ask(rig);
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  rig.withheld.add(rig.passport!.id);
  await pressedWithNoRecord(rig, asked);
  assert.deepEqual(filesOfTheCopy(rig), [], "rig: the copy stands without it");
  rig.withheld.clear();
  await rig.restartWorker();
  await rig.sync(4);
  assert.deepEqual(await filesSaid(rig), [PASSPORT_NAME]);
});

// Would catch: a file named that the copy has, since a later send, which the server only answered for, went without it.
withRig("a copy lands with its file and its answer is lost; the server then no longer holds that file's source, and the next answer is lost too: no file is named", async (rig) => {
  rig.journal = true;
  const asked = await ask(rig);
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  rig.loseNextCopyPutAnswer();
  const answer = await press(rig, asked);
  assert.ok(rig.trail.includes("answer-lost"), `rig: the first answer was lost: ${why(rig, answer)}`);
  assert.deepEqual(filesOfTheCopy(rig), [PASSPORT_NAME], "rig: the copy stands with its file");
  rig.withheld.add(rig.passport!.id);
  rig.loseNextCopyPutAnswer();
  await rig.sync(4);
  assert.deepEqual(await filesSaid(rig), []);
});

// Would catch: the same, where the store was given up on and wrote the copy's record after all, as it was before the copy went out.
withRig("the browser's store is given up on while it writes a copy, the copy goes out without a file the server no longer holds, with its answer lost, and the store ends that write; then the browser stops andvari: the file left out is named", async (rig) => {
  committingCopyWrites();
  rig.journal = true;
  const asked = await ask(rig);
  changedOnTheServer(rig, ELSEWHERE_PW, { [ITEM_COUNTER_KEY]: 7 });
  rig.withheld.add(rig.passport!.id);
  rig.loseNextCopyPutAnswer();
  const store = holdCopyWrites(rig);
  const pressed = press(rig, asked);
  await reached(() => store.asked() === 1, "rig: the copy's record is being written");
  await new Promise((r) => setTimeout(r, 1_500)); // the save has stopped waiting for it
  expireStoreBounds();
  await reached(() => rig.trail.includes("answer-lost"), "rig: the copy landed, and its answer was lost");
  store.free();
  store.end(1);
  const answer = await pressed;
  await settle(80);
  await rig.restartWorker();
  await rig.sync(4);
  assert.deepEqual([holds(rig), (await status(rig)).copiesWaiting], [BOTH, []], why(rig, answer));
  assert.ok((await lines(rig)).some((l) => l !== null && l.includes(PASSPORT_NAME)), JSON.stringify(await lines(rig)));
});
