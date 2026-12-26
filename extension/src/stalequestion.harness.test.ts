// An Update question left standing while another device changes the saved login or card.
//
// The question ("Update password for ...?") is asked over the version this browser holds then. It can stay on the page, or
// wait in the toolbar popup, while another device changes the same login or card and this worker pulls that change. A
// press of the question then must not put the caught value over the newer version with nothing kept: the newer version
// is still the saved one, or it stands in the vault as an item of its own. The server's history of an item does not
// count, since the extension shows none.
//
// Driven through the worker's own roads (testing/bgharness.ts, testing/copyfilesrig.ts), with a server that answers a
// put made from an older revision as a conflict and hands back the version it displaced.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached, settle } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, SAVED_HERE_PW, SITE, TAB, type Doc, type Mutation, type Row } from "./testing/copyfilesrig.ts";

const WINDOW = 1;
const PAN = "4242424242424242";
/** The saved card, the values caught on the page, and what another device makes of the card meanwhile. */
const CARD = { number: PAN, expMonth: "12", expYear: "2030", cardholderName: "CAROL C" };
const CAUGHT_CARD = { ...CARD, expYear: "2031" };
const CARD_ELSEWHERE = { ...CARD, expMonth: "08", expYear: "2035", cardholderName: "CAROL CARD" };
const NAME_ELSEWHERE = "renamed elsewhere";
type CardDoc = Doc & { card?: typeof CARD };

/** Where the question stands and is pressed: on the page's banner, or in the toolbar popup. */
type Place = "page" | "popup";
const PLACES: readonly Place[] = ["page", "popup"];
const placeName: Record<Place, string> = { page: "on the page", popup: "in the toolbar popup" };

const live = (rig: CopyRig): Row[] => rig.rows.filter((r) => r.vaultId === rig.vaultId && !r.deleted);
const putsSince = (rig: CopyRig, from: number): Mutation[] => rig.sent.slice(from).filter((m) => m.op === "put");
const loginDoc = (rig: CopyRig): Doc => rig.openRow(rig.rowOf(rig.x)!);

/** The rig with its page open in the active tab, and the card saved where [cardId] is given. */
async function make(cardId?: string): Promise<CopyRig> {
  const rig = await CopyRig.make();
  rig.made.world.tabs.set(TAB, { id: TAB, windowId: WINDOW, url: `${SITE}/account`, active: true });
  if (cardId !== undefined) {
    rig.write(cardId, { type: "card", name: "Travel card", card: CARD } as CardDoc, 1);
    await rig.sync();
  }
  return rig;
}

/** A changed password caught on the page: the question is that login's Update. Answers the number its press carries. */
async function askLogin(rig: CopyRig, place: Place): Promise<number> {
  const toolbar = place === "popup" ? { toolbarOnly: true } : {};
  const caught = await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW, ...toolbar }, TAB, SITE);
  assert.equal(caught?.pending?.updatesItemId, rig.x, `rig: the question is the saved login's Update: ${JSON.stringify(caught)}`);
  await settle(40);
  return await loginNumber(rig, place);
}
async function loginNumber(rig: CopyRig, place: Place): Promise<number> {
  const read = place === "page" ? await rig.w.page({ type: "pendingSave" }, TAB, SITE) : await rig.w.popup({ type: "pendingSave", windowId: WINDOW });
  assert.equal(typeof read?.pending?.offerSeq, "number", `rig: the question stands ${placeName[place]}: ${JSON.stringify(read)}`);
  return read.pending.offerSeq as number;
}
async function pressLogin(rig: CopyRig, place: Place, offerSeq: number): Promise<any> {
  const press = { type: "resolvePendingSave", action: "save", offerSeq };
  const answer = place === "page" ? await rig.w.page(press, TAB, SITE) : await rig.w.popup({ ...press, windowId: WINDOW });
  await landed(rig);
  return answer;
}

/** A newer expiry caught on the page: the question is that card's Update. Answers the number its press carries. */
async function askCard(rig: CopyRig, place: Place, cardId: string): Promise<number | undefined> {
  const toolbar = place === "popup" ? { toolbarOnly: true } : {};
  const caught = await rig.w.page({ type: "captureCard", fields: CAUGHT_CARD, ...toolbar }, TAB, SITE);
  assert.equal(caught?.pending?.updatesItemId, cardId, `rig: the question is the saved card's Update: ${JSON.stringify(caught)}`);
  await settle(40);
  if (place === "page") return undefined;
  const view = await rig.w.popup({ type: "pendingCardSaveView", windowId: WINDOW });
  assert.equal(typeof view?.pending?.seq, "number", `rig: the question stands in the toolbar popup: ${JSON.stringify(view)}`);
  return view.pending.seq as number;
}
async function pressCard(rig: CopyRig, place: Place, seq: number | undefined): Promise<any> {
  const press = { type: "resolvePendingCardSave", action: "save" };
  const answer = place === "page" ? await rig.w.page(press, TAB, SITE) : await rig.w.popup({ ...press, seq, windowId: WINDOW });
  await landed(rig);
  return answer;
}

/** The press's own work and whatever it left for the next pulls. */
async function landed(rig: CopyRig): Promise<void> {
  await settle(80);
  await rig.sync(2);
}

/** Another device changes the login's password, and its name so that the popup's list shows which version is held; this
 *  worker pulls that version. */
async function passwordChangedElsewhere(rig: CopyRig, password: string): Promise<void> {
  const now = loginDoc(rig);
  rig.write(rig.x, { ...now, name: NAME_ELSEWHERE, notes: ELSEWHERE_NOTES, login: { ...now.login, password } });
  await pulled(rig, "allItems", NAME_ELSEWHERE);
}
/** A resync; then the popup's list [list] names [name], so the worker holds the newer version before the press. */
async function pulled(rig: CopyRig, list: "allItems" | "cardItems", name: string): Promise<void> {
  await rig.sync();
  const read = await rig.w.popup({ type: list });
  assert.equal(JSON.stringify(read).includes(name), true, `rig: this worker holds the newer version: ${JSON.stringify(read)}`);
}

for (const place of PLACES) {
  test(`a login's Update question ${placeName[place]}, pressed after another device changed the password, keeps that device's password in the vault`, async () => {
    const rig = await make();
    try {
      const asked = await askLogin(rig, place);
      await passwordChangedElsewhere(rig, ELSEWHERE_PW);
      assert.equal(await loginNumber(rig, place), asked, "rig: it is the question asked before that change");
      const from = rig.sent.length;
      const answer = await pressLogin(rig, place, asked);
      const kept = live(rig).filter((r) => rig.openRow(r).login?.password === ELSEWHERE_PW);
      assert.equal(
        kept.length,
        1,
        `the other device's password is still in the vault, on the login or as an item of its own (answer ${JSON.stringify(answer)}; items ${JSON.stringify(rig.namesOf(live(rig)))}; puts ${putsSince(rig, from).length})`,
      );
    } finally {
      rig.dispose();
    }
  });

  test(`a card's Update question ${placeName[place]}, pressed after another device changed the card, keeps that device's card in the vault`, async () => {
    const cardId = crypto.randomUUID();
    const rig = await make(cardId);
    try {
      const asked = await askCard(rig, place, cardId);
      rig.write(cardId, { type: "card", name: NAME_ELSEWHERE, card: CARD_ELSEWHERE } as CardDoc);
      await pulled(rig, "cardItems", NAME_ELSEWHERE);
      const from = rig.sent.length;
      const answer = await pressCard(rig, place, asked);
      const kept = live(rig).filter((r) => {
        const card = (rig.openRow(r) as CardDoc).card;
        return card?.expYear === CARD_ELSEWHERE.expYear && card.expMonth === CARD_ELSEWHERE.expMonth && card.cardholderName === CARD_ELSEWHERE.cardholderName;
      });
      assert.equal(
        kept.length,
        1,
        `the other device's card is still in the vault, whole, on the card or as an item of its own (answer ${JSON.stringify(answer)}; items ${JSON.stringify(rig.namesOf(live(rig)))}; puts ${putsSince(rig, from).length})`,
      );
    } finally {
      rig.dispose();
    }
  });

  test(`control: a login's Update question ${placeName[place]} with nothing changed since makes one save and no other item`, async () => {
    const rig = await make();
    try {
      const asked = await askLogin(rig, place);
      const from = rig.sent.length;
      const answer = await pressLogin(rig, place, asked);
      assert.equal(answer?.ok, true, `the update lands: ${JSON.stringify(answer)}`);
      assert.equal(loginDoc(rig).login?.password, SAVED_HERE_PW, "the login holds the caught password");
      assert.deepEqual(rig.namesOf(live(rig)), [ITEM_NAME], "and the vault holds no other item");
      assert.equal(putsSince(rig, from).length, 1, "one save was sent");
    } finally {
      rig.dispose();
    }
  });
}

test("control: a login this browser itself changed after the question was asked is updated with no copy made of its own change", async () => {
  const rig = await make();
  try {
    const asked = await askLogin(rig, "page");
    const code = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: "JBSWY3DPEHPK3PXP" });
    assert.equal(code?.ok, true, `rig: a sign-in code is added to the login meanwhile: ${JSON.stringify(code)}`);
    await settle(80);
    const answer = await pressLogin(rig, "page", asked);
    assert.equal(answer?.ok, true, `the update lands: ${JSON.stringify(answer)}`);
    const doc = loginDoc(rig) as Doc & { login?: { totp?: string } };
    assert.equal(doc.login?.password, SAVED_HERE_PW, "the login holds the caught password");
    assert.equal(JSON.stringify(doc).includes("JBSWY3DPEHPK3PXP"), true, "and the sign-in code added meanwhile");
    assert.deepEqual(rig.namesOf(live(rig)), [ITEM_NAME], "and the vault holds no copy of this browser's own change");
  } finally {
    rig.dispose();
  }
});

test("control: the same password saved on another device meanwhile leaves nothing to write", async () => {
  const rig = await make();
  try {
    const asked = await askLogin(rig, "page");
    await passwordChangedElsewhere(rig, SAVED_HERE_PW);
    const from = rig.sent.length;
    const answer = await pressLogin(rig, "page", asked);
    assert.equal(answer?.ok, true, `the press is answered: ${JSON.stringify(answer)}`);
    assert.equal(putsSince(rig, from).length, 0, "nothing is sent");
    assert.deepEqual(rig.namesOf(live(rig)), [NAME_ELSEWHERE], "and the vault holds no other item");
  } finally {
    rig.dispose();
  }
});

test("control: a press before this browser pulled the other device's change makes one copy of that version, as today", async () => {
  const rig = await make();
  try {
    const asked = await askLogin(rig, "page");
    const now = loginDoc(rig);
    rig.write(rig.x, { ...now, notes: ELSEWHERE_NOTES, login: { ...now.login, password: ELSEWHERE_PW } });
    const answer = await pressLogin(rig, "page", asked);
    assert.equal(answer?.ok, true, `the update lands: ${JSON.stringify(answer)}`);
    assert.equal(loginDoc(rig).login?.password, SAVED_HERE_PW, "the login holds the caught password");
    const others = rig.others().map((r) => rig.openRow(r));
    assert.equal(others.length, 1, `one copy: ${JSON.stringify(others.map((d) => d.name))}`);
    assert.equal(others[0]!.login?.password, ELSEWHERE_PW, "it holds the other device's password");
  } finally {
    rig.dispose();
  }
});

// ---- the question over a lock, a stop of the worker, this browser's own saves, a lost answer and a deletion ----
//
// Each case says what the vault holds at its end: the login or card itself, and every other item beside it.

const CODE = "JBSWY3DPEHPK3PXP";
const holdsCode = (doc: Doc): boolean => JSON.stringify(doc).includes(CODE);
/** The password the login itself holds, and those of the other live items. */
const holds = (rig: CopyRig) => ({
  login: rig.rowOf(rig.x) === undefined ? "(deleted)" : loginDoc(rig).login?.password,
  others: live(rig).filter((r) => r.itemId !== rig.x).map((r) => rig.openRow(r).login?.password),
});
/** The password pressed here is the live login's, and the other device's stands as one item of its own. */
const BOTH = { login: SAVED_HERE_PW, others: [ELSEWHERE_PW] };
const cardText = (row: Row, rig: CopyRig): string => {
  const card = (rig.openRow(row) as CardDoc).card;
  return `${card?.expMonth}/${card?.expYear} ${card?.cardholderName}`;
};
/** The card's own values, and those of the other live cards. */
const holdsCards = (rig: CopyRig, cardId: string) => ({
  card: rig.rowOf(cardId) === undefined ? "(deleted)" : cardText(rig.rowOf(cardId)!, rig),
  others: live(rig).filter((r) => r.itemId !== cardId && r.itemId !== rig.x).map((r) => cardText(r, rig)),
});
const CAUGHT_TEXT = "12/2031 CAROL C";
const BOTH_CARDS = { card: CAUGHT_TEXT, others: ["08/2035 CAROL CARD"] };
const said = (rig: CopyRig, answer: unknown): string => `answer ${JSON.stringify(answer)}; items ${JSON.stringify(rig.namesOf(live(rig)))}; trail ${rig.trail.join(" ")}`;

const withRig = (name: string, run: (rig: CopyRig, cardId: string) => Promise<void>, card = false): void =>
  void test(name, async () => {
    const cardId = crypto.randomUUID();
    const rig = await make(card ? cardId : undefined);
    try {
      await run(rig, cardId);
    } finally {
      rig.dispose();
    }
  });
const withCard = (name: string, run: (rig: CopyRig, cardId: string) => Promise<void>): void => withRig(name, run, true);

/** Another device's change of the password, on the server only: this worker has not pulled it. */
function changedOnTheServer(rig: CopyRig): void {
  const now = loginDoc(rig);
  rig.write(rig.x, { ...now, name: NAME_ELSEWHERE, notes: ELSEWHERE_NOTES, login: { ...now.login, password: ELSEWHERE_PW } });
}
async function cardChangedElsewhere(rig: CopyRig, cardId: string, card = CARD_ELSEWHERE): Promise<void> {
  rig.write(cardId, { ...rig.openRow(rig.rowOf(cardId)!), name: NAME_ELSEWHERE, card } as CardDoc);
  await pulled(rig, "cardItems", NAME_ELSEWHERE);
}
function deletedElsewhere(rig: CopyRig, itemId: string): void {
  const row = rig.rowOf(itemId)!;
  row.deleted = true;
  row.rev = ++rig.acct.rev;
}
async function unlock(rig: CopyRig): Promise<void> {
  const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
  assert.equal(r?.ok, true, `rig: the vault opens: ${JSON.stringify(r)}`);
  await settle(80);
}
const standing = async (rig: CopyRig): Promise<any> => (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending ?? null;

/** The next put of [itemId] lands, and its answer never comes. */
function loseNextAnswer(rig: CopyRig, itemId: string): void {
  rig.journal = true;
  let done = false;
  rig.loseAnswer = (ms) => !done && ms.some((m) => m.op === "put" && m.itemId === itemId) && (done = true);
}
/** The next put of [itemId] that [which] takes never reaches the server, and gets no answer: the put it was. */
function dropNextPut(rig: CopyRig, itemId: string, which: (m: Mutation) => boolean = () => true): Mutation[] {
  rig.journal = true;
  const dropped: Mutation[] = [];
  rig.dropPush = (ms) => {
    const put = ms.find((m) => m.op === "put" && m.itemId === itemId && which(m));
    return put !== undefined && dropped.length === 0 && dropped.push(structuredClone(put)) === 1;
  };
  return dropped;
}
const putsOf = (rig: CopyRig, itemId: string): Mutation[] => rig.sent.filter((m) => m.op === "put" && m.itemId === itemId);
/** What a put is known by to the server: its id, and the revision it names. */
const under = (m: Mutation | undefined) => ({ id: m?.mutationId, from: m?.baseItemRev });
/** One press on the page, with no pull after it. */
async function pressOnly(rig: CopyRig, offerSeq: number): Promise<any> {
  const answer = await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq }, TAB, SITE);
  await settle(80);
  return answer;
}

// ---- a lock ----

async function caughtWhileLocked(rig: CopyRig): Promise<void> {
  await rig.w.popup({ type: "lock" });
  await settle(40);
  const caught = await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
  assert.equal(caught?.ok, true, `rig: the login is caught while locked: ${JSON.stringify(caught)}`);
}

for (const pressed of [false, true]) {
  withRig(`a login caught while andvari was locked${pressed ? ", its Save pressed then too," : ""} is offered as an Update at the unlock, and another device then changes the password: the question offered again keeps both passwords`, async (rig) => {
    await caughtWhileLocked(rig);
    if (pressed) assert.equal((await pressOnly(rig, 1))?.code, "locked", "rig: the Save pressed while locked is kept for the unlock");
    await unlock(rig);
    assert.equal((await standing(rig))?.updatesItemId, rig.x, "rig: the unlock offers that login's Update");
    const asked = await loginNumber(rig, "page");
    await passwordChangedElsewhere(rig, ELSEWHERE_PW);
    assert.equal(await loginNumber(rig, "page"), asked, "rig: the page loads again and is offered the same question");
    const answer = await pressLogin(rig, "page", asked);
    assert.deepEqual(holds(rig), BOTH, said(rig, answer));
  });
}

withRig("control: another device changes the password while andvari is locked: the question is first built at the unlock, over that version, and its press is an ordinary update", async (rig) => {
  await caughtWhileLocked(rig);
  changedOnTheServer(rig);
  await unlock(rig);
  const answer = await pressLogin(rig, "page", await loginNumber(rig, "page"));
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [] }, said(rig, answer));
});

withRig("control: a question that stands when andvari locks goes with the lock: after the unlock its press writes nothing, and the login holds the other device's password", async (rig) => {
  const asked = await askLogin(rig, "page");
  await rig.w.popup({ type: "lock" });
  changedOnTheServer(rig);
  await unlock(rig);
  assert.equal(await standing(rig), null, "nothing is offered after the unlock");
  const from = rig.sent.length;
  const answer = await pressLogin(rig, "page", asked);
  assert.equal(putsSince(rig, from).length, 0, said(rig, answer));
  assert.deepEqual(holds(rig), { login: ELSEWHERE_PW, others: [] });
});

// ---- a stop of the worker ----

for (const place of PLACES) {
  withRig(`the browser stops andvari between a login's question ${placeName[place]} and its press, and another device changes the password meanwhile: both passwords are kept`, async (rig) => {
    await askLogin(rig, place);
    changedOnTheServer(rig);
    await rig.restartWorker();
    assert.equal((await rig.w.popup({ type: "status" }))?.unlocked, true, "rig: the next worker opens the session it finds");
    await pulled(rig, "allItems", NAME_ELSEWHERE);
    const answer = await pressLogin(rig, place, await loginNumber(rig, place));
    assert.deepEqual(holds(rig), BOTH, said(rig, answer));
  });
}

// ---- this browser's own saves ----

/** This browser adds a sign-in code to the login: the save lands, and its answer is lost. */
async function codeAddedAnswerLost(rig: CopyRig): Promise<void> {
  loseNextAnswer(rig, rig.x);
  await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
  await settle(80);
  assert.deepEqual([rig.trail.includes("answer-lost"), holdsCode(loginDoc(rig))], [true, true], `rig: the code landed and no answer came: ${rig.trail.join(" ")}`);
}

withRig("control: this browser's own save of the login lands after the question and its answer is lost: once a pull finds it, the press makes no copy of it", async (rig) => {
  const asked = await askLogin(rig, "page");
  await codeAddedAnswerLost(rig);
  await rig.sync();
  const answer = await pressLogin(rig, "page", asked);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [] }, said(rig, answer));
  assert.equal(holdsCode(loginDoc(rig)), true, "and the login holds the code");
});

withRig("this browser's own save lands after the question, its answer is lost, and the question is pressed before any pull: no copy is made of that save", async (rig) => {
  const asked = await askLogin(rig, "page");
  await codeAddedAnswerLost(rig);
  const answer = await pressLogin(rig, "page", asked);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [] }, said(rig, answer));
  assert.equal(holdsCode(loginDoc(rig)), true, "and the login holds the code");
});

withRig("this browser's own save lands after the question, its answer is lost, and another device then changes the password: that password is kept, and no copy is made of this browser's own save", async (rig) => {
  const asked = await askLogin(rig, "page");
  await codeAddedAnswerLost(rig);
  await passwordChangedElsewhere(rig, ELSEWHERE_PW);
  const answer = await pressLogin(rig, "page", asked);
  assert.deepEqual(holds(rig), BOTH, said(rig, answer));
});

withRig("another device changes the password after the question, and this browser then adds a sign-in code over that version: the press keeps both passwords, each with the code", async (rig) => {
  const asked = await askLogin(rig, "page");
  await passwordChangedElsewhere(rig, ELSEWHERE_PW);
  const code = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
  assert.equal(code?.ok, true, `rig: the code is added: ${JSON.stringify(code)}`);
  await settle(80);
  const answer = await pressLogin(rig, "page", asked);
  assert.deepEqual(holds(rig), BOTH, said(rig, answer));
  assert.deepEqual(live(rig).map((r) => holdsCode(rig.openRow(r))), [true, true]);
});

withRig("control: two questions for one login stand in two tabs: the press of the second makes no copy of what the first one saved", async (rig) => {
  const asked = await askLogin(rig, "page");
  const other = await rig.w.page({ type: "capturedCredential", username: "alice", password: "shop-second-tab" }, TAB + 1, SITE);
  const first = await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: other?.pending?.offerSeq }, TAB + 1, SITE);
  assert.equal(first?.ok, true, `rig: the second tab's save lands: ${JSON.stringify(first)}`);
  const answer = await pressLogin(rig, "page", asked);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [] }, said(rig, answer));
});

// ---- the second press after a lost answer ----

for (const place of PLACES) {
  withRig(`a login's Update ${placeName[place]} never reaches the server and gets no answer, and another device changes the password: the second press goes under the same id from the same revision, and both passwords are kept`, async (rig) => {
    const first = dropNextPut(rig, rig.x);
    const none = await pressLogin(rig, place, await askLogin(rig, place));
    assert.deepEqual([none?.ok === true, first.length], [false, 1], `rig: the first press got no answer: ${JSON.stringify(none)}`);
    await passwordChangedElsewhere(rig, ELSEWHERE_PW);
    const answer = await pressLogin(rig, place, await loginNumber(rig, place));
    assert.deepEqual(holds(rig), BOTH, said(rig, answer));
    assert.deepEqual(putsOf(rig, rig.x).map(under), [under(first[0])], "one save of the login, under the first press's id and from its revision");
  });
}

withRig("control: a login's Update never reaches the server, and this browser then adds a sign-in code: the second press makes no copy of that save", async (rig) => {
  const asked = await askLogin(rig, "page");
  dropNextPut(rig, rig.x);
  await pressOnly(rig, asked);
  const code = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
  assert.equal(code?.ok, true, `rig: the code is added: ${JSON.stringify(code)}`);
  await settle(80);
  const answer = await pressLogin(rig, "page", asked);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [] }, said(rig, answer));
  assert.equal(holdsCode(loginDoc(rig)), true, "and the login holds the code");
});

withRig("a login's Update lands and its answer is lost: the second press goes under the same id from the same revision, and the vault holds that login once", async (rig) => {
  const asked = await askLogin(rig, "page");
  loseNextAnswer(rig, rig.x);
  await pressOnly(rig, asked);
  const answer = await pressLogin(rig, "page", asked);
  assert.deepEqual(holds(rig), { login: SAVED_HERE_PW, others: [] }, said(rig, answer));
  const puts = putsOf(rig, rig.x).map(under);
  assert.deepEqual(puts, [puts[0], puts[0]], "the same save, sent twice");
});

/** The first press lands and its answer is lost; another device changes the password over it, and when this worker pulls
 *  that, the login's history can't be read: nothing here says yet that the first press landed. */
async function landedUnseenThenChanged(rig: CopyRig): Promise<number> {
  const asked = await askLogin(rig, "page");
  loseNextAnswer(rig, rig.x);
  await pressOnly(rig, asked);
  rig.refuseVersions = () => "offline";
  await passwordChangedElsewhere(rig, ELSEWHERE_PW);
  return await loginNumber(rig, "page");
}

withRig("a login's Update lands, its answer is lost and another device changes the password over it: the second press is not called saved while that password stands, and both are kept", async (rig) => {
  const answer = await pressLogin(rig, "page", await landedUnseenThenChanged(rig));
  assert.deepEqual(holds(rig), BOTH, said(rig, answer));
  assert.equal(answer?.ok, true, JSON.stringify(answer));
  const puts = putsOf(rig, rig.x).map(under);
  assert.deepEqual([puts.length, puts[1]], [3, puts[0]], "the second press goes under the first one's id and revision, then once as a save of its own");
});

withRig("the first press lands over one version made elsewhere, its answer is lost, and another version is then saved over it there: the second press keeps all three passwords", async (rig) => {
  const asked = await askLogin(rig, "page");
  changedOnTheServer(rig);
  loseNextAnswer(rig, rig.x);
  await pressOnly(rig, asked);
  rig.refuseVersions = () => "offline";
  await passwordChangedElsewhere(rig, "shop-elsewhere-later");
  const answer = await pressLogin(rig, "page", await loginNumber(rig, "page"));
  assert.equal(answer?.ok, true, JSON.stringify(answer));
  rig.refuseVersions = null;
  await rig.sync(2);
  const { login, others } = holds(rig);
  assert.deepEqual({ login, others: others.sort() }, { login: SAVED_HERE_PW, others: [ELSEWHERE_PW, "shop-elsewhere-later"] }, said(rig, answer));
});

withRig("a login's Update lands, its answer is lost, another device changes the password over it, and the second press's own save never reaches the server: it is not called saved, and the third press keeps both passwords", async (rig) => {
  const asked = await landedUnseenThenChanged(rig);
  const first = putsOf(rig, rig.x)[0]!.mutationId;
  const dropped = dropNextPut(rig, rig.x, (m) => m.mutationId !== first);
  const second = await pressLogin(rig, "page", asked);
  assert.deepEqual([second?.ok === true, dropped.length], [false, 1], `rig: the save got no answer: ${JSON.stringify(second)}`);
  const answer = await pressLogin(rig, "page", await loginNumber(rig, "page"));
  assert.deepEqual(holds(rig), BOTH, said(rig, answer));
  assert.deepEqual(under(putsOf(rig, rig.x).at(-1)), under(dropped[0]), "the third press goes under that save's id and revision");
});

withRig("control: the second press's own save never reaches the server, and andvari is locked and opened again: the login is listed as the other device left it", async (rig) => {
  const asked = await landedUnseenThenChanged(rig);
  const first = putsOf(rig, rig.x)[0]!.mutationId;
  dropNextPut(rig, rig.x, (m) => m.mutationId !== first);
  await pressLogin(rig, "page", asked);
  await rig.w.popup({ type: "lock" });
  await unlock(rig);
  assert.equal(JSON.stringify(await rig.w.popup({ type: "allItems" })).includes(NAME_ELSEWHERE), true, "no version of it is taken for an older one and left out");
  assert.deepEqual(holds(rig), { login: ELSEWHERE_PW, others: [] });
});

// ---- cards ----

withCard("a card's Update never reaches the server and gets no answer, and another device changes the card: the second press goes under the same id from the same revision, and both are kept", async (rig, cardId) => {
  const first = dropNextPut(rig, cardId);
  await askCard(rig, "page", cardId);
  const none = await pressCard(rig, "page", undefined);
  assert.deepEqual([none?.ok === true, first.length], [false, 1], `rig: the first press got no answer: ${JSON.stringify(none)}`);
  await cardChangedElsewhere(rig, cardId);
  const answer = await pressCard(rig, "page", undefined);
  assert.deepEqual(holdsCards(rig, cardId), BOTH_CARDS, said(rig, answer));
  assert.deepEqual(putsOf(rig, cardId).map(under), [under(first[0])], "one save of the card, under the first press's id and from its revision");
});

for (const changed of [true, false]) {
  const then = changed ? "and another device then changes the card: that device's card is kept, and no copy is made of this browser's own save" : "and a pull finds it: the press makes no copy of it";
  withCard(`${changed ? "" : "control: "}another tab's save of the card lands after the question, its answer is lost, ${then}`, async (rig, cardId) => {
    await askCard(rig, "page", cardId);
    rig.made.world.tabs.set(TAB + 1, { id: TAB + 1, windowId: WINDOW + 1, url: `${SITE}/pay`, active: true });
    const other = await rig.w.page({ type: "captureCard", fields: { ...CARD, expYear: "2033" } }, TAB + 1, SITE);
    assert.equal(other?.pending?.updatesItemId, cardId, `rig: the other tab asks over the same card: ${JSON.stringify(other)}`);
    loseNextAnswer(rig, cardId);
    await rig.w.page({ type: "resolvePendingCardSave", action: "save" }, TAB + 1, SITE);
    await settle(80);
    assert.equal(holdsCards(rig, cardId).card, "12/2033 CAROL C", "rig: that save landed");
    if (changed) await cardChangedElsewhere(rig, cardId);
    else await rig.sync();
    const answer = await pressCard(rig, "page", undefined);
    assert.deepEqual(holdsCards(rig, cardId), changed ? BOTH_CARDS : { card: CAUGHT_TEXT, others: [] }, said(rig, answer));
  });
}

withCard("control: another device saves the very values the card's question holds: the press makes no copy of them", async (rig, cardId) => {
  await askCard(rig, "page", cardId);
  await cardChangedElsewhere(rig, cardId, CAUGHT_CARD);
  const answer = await pressCard(rig, "page", undefined);
  assert.deepEqual(holdsCards(rig, cardId), { card: CAUGHT_TEXT, others: [] }, said(rig, answer));
});

withRig("a toolbar card caught while the same new card was being saved becomes that card's Update, and another device then changes the card: both are kept", async (rig) => {
  const fresh = { number: "5555555555554444", expMonth: "01", expYear: "2032", cardholderName: "CAROL C" };
  const view = async (): Promise<any> => (await rig.w.popup({ type: "pendingCardSaveView", windowId: WINDOW }))?.pending;
  const press = async (seq: number): Promise<any> => rig.w.popup({ type: "resolvePendingCardSave", action: "save", seq, windowId: WINDOW });
  await rig.w.page({ type: "captureCard", fields: fresh, toolbarOnly: true }, TAB, SITE);
  let came = false;
  let release!: () => void;
  const released = new Promise<void>((r) => (release = r));
  const inner = rig.made.server.override;
  rig.made.server.override = (method: string, path: string, body: any, headers: any) => {
    const answer = inner(method, path, body, headers);
    if (came || path !== "/api/v1/sync/push") return answer;
    came = true;
    return released.then(() => answer);
  };
  const saving = press((await view()).seq);
  await reached(() => came, "rig: the new card's save reached the server");
  await new Promise((r) => setTimeout(r, 1_600)); // the worker takes the same number twice in one moment for one capture
  await rig.w.page({ type: "captureCard", fields: { ...fresh, expYear: "2036" }, toolbarOnly: true }, TAB, SITE);
  assert.equal((await view())?.update, false, "rig: it was caught before the card was in the vault here");
  release();
  assert.equal((await saving)?.ok, true, "rig: the new card is saved");
  const cardId = live(rig).find((r) => (rig.openRow(r) as CardDoc).card?.number === fresh.number)!.itemId;
  const aimed = await view();
  assert.equal(aimed?.update, true, `rig: the newer capture is that card's Update now: ${JSON.stringify(aimed)}`);
  await cardChangedElsewhere(rig, cardId, { ...CARD_ELSEWHERE, number: fresh.number });
  const answer = await press(aimed.seq);
  await landed(rig);
  assert.deepEqual(holdsCards(rig, cardId), { card: "01/2036 CAROL C", others: ["08/2035 CAROL CARD"] }, said(rig, answer));
});

// ---- a deletion, a question drawn or built again, and what a page is told ----

withRig("control: the login is deleted elsewhere after the question: the press saves a new login, and the deleted one stays deleted", async (rig) => {
  const asked = await askLogin(rig, "page");
  deletedElsewhere(rig, rig.x);
  await rig.sync();
  const answer = await pressLogin(rig, "page", asked);
  assert.deepEqual(holds(rig), { login: "(deleted)", others: [SAVED_HERE_PW] }, said(rig, answer));
});

withCard("control: the card is deleted elsewhere after the question: the press saves a new card, and the deleted one stays deleted", async (rig, cardId) => {
  await askCard(rig, "page", cardId);
  deletedElsewhere(rig, cardId);
  await rig.sync();
  const answer = await pressCard(rig, "page", undefined);
  assert.deepEqual(holdsCards(rig, cardId), { card: "(deleted)", others: [CAUGHT_TEXT] }, said(rig, answer));
});

withRig("another device changes the password, and a banner drawn earlier for the same question is pressed: the question is drawn again, and its press keeps both passwords", async (rig) => {
  const asked = await askLogin(rig, "page");
  await passwordChangedElsewhere(rig, ELSEWHERE_PW);
  const older = await pressOnly(rig, asked - 1);
  assert.deepEqual([older?.ok, older?.pending?.updatesItemId], [false, rig.x], `rig: nothing is written and the question is handed back: ${JSON.stringify(older)}`);
  const answer = await pressLogin(rig, "page", older.pending.offerSeq);
  assert.deepEqual(holds(rig), BOTH, said(rig, answer));
});

withRig("the form is sent again after another device changed the password: it is the same question, over the version it was first asked about, and its press keeps both passwords", async (rig) => {
  await askLogin(rig, "page");
  await passwordChangedElsewhere(rig, ELSEWHERE_PW);
  const answer = await pressLogin(rig, "page", await askLogin(rig, "page"));
  assert.deepEqual(holds(rig), BOTH, said(rig, answer));
});

withCard("control: neither a page nor the popup is told a revision", async (rig, cardId) => {
  const told: unknown[] = [];
  told.push(await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW, toolbarOnly: true }, TAB, SITE));
  told.push(await standing(rig), await rig.w.popup({ type: "pendingSave", windowId: WINDOW }), await pressOnly(rig, 1));
  told.push(await rig.w.page({ type: "captureCard", fields: CAUGHT_CARD, toolbarOnly: true }, TAB, SITE), await rig.w.popup({ type: "pendingCardSaveView", windowId: WINDOW }));
  told.push(rig.made.world.tabMessages);
  const text = JSON.stringify(told);
  assert.deepEqual([text.includes(rig.x), text.includes(cardId)], [true, true], "rig: both questions were asked");
  assert.doesNotMatch(text, /"[A-Za-z]*rev"/i);
});
