// node --test. Save pressed again on a new login or a new card, after the answer to the first try was lost. That try may have
// landed, and another device may have changed or deleted the item since, while the server answers the same ids as it did then
// and stores nothing. So andvari reads the vault first, and decides from what stands there:
// - nothing of the first try: the same ids go out, and the server takes both tries as one;
// - what the first try saved: it is saved, and nothing is sent;
// - an item that was changed or deleted: the save goes out as one of its own;
// - no answer to that read in time: nobody can tell yet, and nothing is sent, whatever an earlier press was shown.
// Save pressed in a second place, while the first press has no answer yet, gets that one's answer.
// In the personal vault, and in a shared one. A case named "control" held before these rules too.
//
// The real background.ts, against the copy rig's server (testing/copyfilesrig.ts), or the harness's own for the shared vault.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { Chain, passTime, reached, settle, signedInWorld } from "./testing/bgharness.ts";
import { ask, type CardDoc, CODE, cardText, changedOnTheServer, deletedOnTheServer, holdAnswerOfAny, holdPulls, live, lock, loginDoc, loseNextAnswer, press, standing, stillAsked, toldAtLock, why, withoutPulls, withRig } from "./testing/conflictkit.ts";
import { SAVED_HERE_PW, SITE, TAB, type CopyRig, type Doc, type Row } from "./testing/copyfilesrig.ts";
import { adItem, fromB64, open } from "./crypto.ts";
import { TOTP_ADD_FAILED, totpAddErrorCopy } from "./errors.ts";
import { ITEM_COUNTER_KEY } from "./itemcounter.ts";

const NEW_CARD = { number: "5555555555554444", expMonth: "01", expYear: "2032", cardholderName: "CAROL C" };
const ON_THE_PHONE = "zoe-on-the-phone-pw";

interface Kind {
  readonly name: string;
  readonly caught: (rig: CopyRig) => Promise<unknown>;
  readonly press: (rig: CopyRig) => Promise<any>;
  /** The same press in the toolbar popup. */
  readonly inPopup: (rig: CopyRig) => Promise<any>;
  readonly rows: (rig: CopyRig) => Row[];
  readonly text: (rig: CopyRig, row: Row) => string;
  /** What the vault holds of it once it is saved as it was caught. */
  readonly saved: string;
}
const LOGIN: Kind = {
  name: "login",
  caught: (rig) => rig.w.page({ type: "capturedCredential", username: "zoe", password: SAVED_HERE_PW }, TAB, SITE),
  press: async (rig) => press(rig, await stillAsked(rig)),
  inPopup: async (rig) => rig.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: (await standing(rig))?.offerSeq }),
  rows: (rig) => live(rig).filter((r) => r.itemId !== rig.x),
  text: (rig, row) => `${rig.openRow(row).login?.username} ${rig.openRow(row).login?.password}`,
  saved: `zoe ${SAVED_HERE_PW}`,
};
const CARD: Kind = {
  name: "card",
  caught: (rig) => rig.w.page({ type: "captureCard", fields: NEW_CARD }, TAB, SITE),
  press: async (rig) => {
    const answer = await rig.w.page({ type: "resolvePendingCardSave", action: "save" }, TAB, SITE);
    await settle(80);
    return answer;
  },
  inPopup: async (rig) => rig.w.popup({ type: "resolvePendingCardSave", action: "save", seq: (await rig.w.popup({ type: "pendingCardSaveView" }))?.pending?.seq }),
  rows: (rig) => live(rig).filter((r) => (rig.openRow(r) as CardDoc).card?.number === NEW_CARD.number),
  text: cardText,
  saved: "01/2032",
};
const holds = (rig: CopyRig, kind: Kind): string[] => kind.rows(rig).map((r) => kind.text(rig, r)).sort();
/** A phone writes [what] into the item, on the server only. */
const phoneWrites = (rig: CopyRig, row: Row, what: (now: Doc & CardDoc) => Partial<Doc & CardDoc>): void => {
  const now = rig.openRow(row) as Doc & CardDoc;
  rig.write(row.itemId, { ...now, ...what(now), [ITEM_COUNTER_KEY]: 20 } as Doc, Date.now());
};
/** The first try: it [lands] and its answer is lost, or it never gets there. */
async function firstTry(rig: CopyRig, kind: Kind, lands = true): Promise<Row> {
  rig.journal = true;
  await kind.caught(rig);
  let lost = false;
  const once = (ms: { op: string }[]): boolean => !lost && ms.some((m) => m.op === "put") && (lost = true);
  if (lands) rig.loseAnswer = once;
  else rig.dropPush = once;
  const answer = await kind.press(rig);
  assert.equal(answer?.code, "cannot_tell", `rig: the first answer is lost: ${why(rig, answer)}`);
  return kind.rows(rig)[0]!;
}

for (const [kind, what, meanwhile, held, before] of [
  [LOGIN, "", null, [LOGIN.saved], { pulled: true, unpulled: true }],
  [CARD, "", null, [CARD.saved], { pulled: true, unpulled: true }],
  [LOGIN, "a phone deletes it, ", (rig, row) => deletedOnTheServer(rig, row.itemId), [LOGIN.saved], { pulled: false, unpulled: false }],
  [CARD, "a phone deletes it, ", (rig, row) => deletedOnTheServer(rig, row.itemId), [CARD.saved], { pulled: false, unpulled: false }],
  [LOGIN, "a phone changes its user name, ", (rig, row) => phoneWrites(rig, row, (now) => ({ login: { ...now.login, username: "zoe@shop.example" } })), [LOGIN.saved, `zoe@shop.example ${SAVED_HERE_PW}`], { pulled: false, unpulled: false }],
  [CARD, "a phone changes its expiry, ", (rig, row) => phoneWrites(rig, row, (now) => ({ card: { ...now.card!, expMonth: "08", expYear: "2035" } })), [CARD.saved, "08/2035"], { pulled: false, unpulled: false }],
  [CARD, "a phone adds its security code, ", (rig, row) => phoneWrites(rig, row, (now) => ({ card: { ...now.card!, securityCode: "123" } as never })), [CARD.saved], { pulled: true, unpulled: true }],
] as [Kind, string, ((rig: CopyRig, row: Row) => void) | null, string[], { pulled: boolean; unpulled: boolean }][]) {
  for (const pulled of [true, false]) {
    // Would catch: "Saved" said of a login or a card that no vault holds, since the server only answered for the first try; or the item made twice.
    withRig(`${before[pulled ? "pulled" : "unpulled"] ? "control: " : ""}a new ${kind.name} lands and its answer is lost, ${what}${pulled ? "that is pulled, " : ""}and Save is pressed again: the vault holds ${held.length === 1 ? "it once" : "both"}`, async (rig) => {
      const first = await firstTry(rig, kind);
      if (pulled) await rig.sync();
      meanwhile?.(rig, first);
      if (pulled) await rig.sync();
      const answer = await kind.press(rig);
      await rig.sync(2);
      assert.deepEqual([answer?.ok, holds(rig, kind)], [true, held], why(rig, answer));
    });
  }
}

for (const pulled of [true, false]) {
  // Would catch: "Saved" said while the vault holds the phone's password only.
  withRig(`${pulled ? "control: " : ""}a new login lands and its answer is lost, a phone changes its password, ${pulled ? "that is pulled, " : ""}and Save is pressed again: the page is asked about that login's update, and its press saves the password`, async (rig) => {
    const first = await firstTry(rig, LOGIN);
    phoneWrites(rig, first, (now) => ({ login: { ...now.login, password: ON_THE_PHONE } }));
    if (pulled) await rig.sync();
    const again = await LOGIN.press(rig);
    assert.deepEqual([again?.ok, again?.pending?.updatesItemId, holds(rig, LOGIN)], [false, first.itemId, [`zoe ${ON_THE_PHONE}`]], why(rig, again));
    const answer = await press(rig, again.pending.offerSeq);
    await rig.sync(2);
    assert.deepEqual([answer?.ok, holds(rig, LOGIN)], [true, [LOGIN.saved]], why(rig, answer));
  });
}

for (const [kind, pulled] of [[LOGIN, false], [CARD, false], [LOGIN, true], [CARD, true]] as const) {
  // Would catch: a second try sent, and called saved, though nobody could read what became of the first; or "Saved" said by a list from before the deletion.
  withRig(`a new ${kind.name} lands and its answer is lost, ${pulled ? "that is pulled, " : ""}a phone deletes it, and the vault can't be read when Save is pressed again: nothing is sent, the page is told that nobody can tell, and a later press saves it`, async (rig) => {
    const first = await firstTry(rig, kind);
    if (pulled) await rig.sync();
    deletedOnTheServer(rig, first.itemId);
    const sent = rig.sent.length;
    const blind = await withoutPulls(() => kind.press(rig));
    assert.deepEqual([blind?.ok, blind?.code, rig.sent.length - sent], [false, "cannot_tell", 0], why(rig, blind));
    const answer = await kind.press(rig);
    await rig.sync(2);
    assert.deepEqual([answer?.ok, holds(rig, kind)], [true, [kind.saved]], why(rig, answer));
  });
}

// ---- a line too slow for the read ----

for (const [kind, lands] of [[LOGIN, false], [LOGIN, true], [CARD, false]] as const) {
  // Would catch: a second try sent, or called saved, by a read that this press didn't ask for.
  withRig(`a new ${kind.name}'s first try ${lands ? "lands, its answer is lost" : "never gets there"}, the vault comes too late for the next press, and can't be read at the one after it: neither sends anything, and the press that the vault answers saves it`, async (rig) => {
    await firstTry(rig, kind, lands);
    const slow = holdPulls();
    const sent = rig.sent.length;
    const tooSoon = await kind.press(rig);
    assert.deepEqual([tooSoon?.code, rig.sent.length - sent], ["cannot_tell", 0], why(rig, tooSoon));
    slow.release();
    await settle(80);
    const blind = await withoutPulls(() => kind.press(rig));
    assert.deepEqual([blind?.code, rig.sent.length - sent], ["cannot_tell", 0], why(rig, blind));
    const answer = await kind.press(rig);
    await rig.sync(2);
    assert.deepEqual([answer?.ok, holds(rig, kind)], [true, [kind.saved]], why(rig, answer));
  });
}

for (const kind of [LOGIN, CARD]) {
  // Would catch: "Saved" said of what a phone deleted, by a list that an earlier press had asked for.
  withRig(`a new ${kind.name} lands and its answer is lost, the vault comes too late for the next press, then a phone deletes it, and the vault can't be read at the press after that: nobody can tell, and the press after that saves it`, async (rig) => {
    const first = await firstTry(rig, kind);
    const slow = holdPulls();
    assert.equal((await kind.press(rig))?.code, "cannot_tell", "the vault comes too late for it");
    slow.release();
    await settle(80);
    deletedOnTheServer(rig, first.itemId);
    const sent = rig.sent.length;
    const blind = await withoutPulls(() => kind.press(rig));
    assert.deepEqual([blind?.ok, blind?.code, rig.sent.length - sent], [false, "cannot_tell", 0], why(rig, blind));
    const answer = await kind.press(rig);
    await rig.sync(2);
    assert.deepEqual([answer?.ok, holds(rig, kind)], [true, [kind.saved]], why(rig, answer));
  });
}

for (const kind of [LOGIN, CARD]) {
  // Would catch: "wasn't saved" said of what the vault holds.
  withRig(`control: a new ${kind.name} lands and its answer is lost, and the vault is locked while the next press waits for the server: the page isn't told that it wasn't saved`, async (rig) => {
    await firstTry(rig, kind);
    const hold = holdPulls(true);
    const pressed = kind.press(rig);
    await reached(() => hold.came, "rig: the press waits for the server");
    await lock(rig);
    hold.release();
    const answer = await pressed;
    assert.equal(kind.rows(rig).length, 1, "rig: the vault holds it");
    assert.ok(answer?.ok === true || answer?.code === "cannot_tell", why(rig, answer));
  });
}

for (const kind of [LOGIN, CARD]) {
  // Would catch: "Saved" said of what a phone deleted, by a list from before the second try was sent.
  withRig(`a new ${kind.name}'s first try never gets there, the second one lands and its answer is lost too, a phone deletes it, and the vault can't be read at the third press: nothing is sent, the page is told that nobody can tell, and a later press saves it`, async (rig) => {
    await firstTry(rig, kind, false);
    let lost = false;
    rig.loseAnswer = (ms: { op: string }[]): boolean => !lost && ms.some((m) => m.op === "put") && (lost = true);
    assert.equal((await kind.press(rig))?.code, "cannot_tell", "rig: the second answer is lost too");
    deletedOnTheServer(rig, kind.rows(rig)[0]!.itemId);
    const sent = rig.sent.length;
    const blind = await withoutPulls(() => kind.press(rig));
    assert.deepEqual([blind?.ok, blind?.code, rig.sent.length - sent], [false, "cannot_tell", 0], why(rig, blind));
    const answer = await kind.press(rig);
    await rig.sync(2);
    assert.deepEqual([answer?.ok, holds(rig, kind)], [true, [kind.saved]], why(rig, answer));
  });
}

// ---- where nothing can be sent or read any more ----

const STOPS = {
  "the server signs this browser out": [
    "server_ended",
    (rig: CopyRig): void => {
      const inner = rig.made.server.override;
      rig.made.server.override = (method: string, path: string, body: any, headers: any) =>
        path === "/api/v1/auth/refresh" || path.startsWith("/api/v1/sync") || path.startsWith("/api/v1/account") || path.startsWith("/api/v1/usage")
          ? new Response(JSON.stringify({ error: "unauthorized", message: "refused" }), { status: 401, headers: { "content-type": "application/json" } })
          : inner(method, path, body, headers);
    },
  ],
  "another server answers at that address": ["server_fork", (rig: CopyRig): void => void (rig.made.server.chain = new (Chain as any)({ origin: rig.made.server.origin }))],
} as const;
for (const kind of [LOGIN, CARD]) {
  for (const [what, [code, stop]] of Object.entries(STOPS)) {
    // Would catch: "Saved" said by the last list of what a phone deleted since.
    withRig(`${kind === CARD ? "control: " : ""}a new ${kind.name} lands and its answer is lost, that is pulled, a phone deletes it, ${what}, and Save is pressed again: the page says why nothing is saved`, async (rig) => {
      const first = await firstTry(rig, kind);
      await rig.sync();
      deletedOnTheServer(rig, first.itemId);
      stop(rig);
      await rig.sync();
      const sent = rig.sent.length;
      const answer = await kind.press(rig);
      assert.deepEqual([answer?.ok, answer?.code, rig.sent.length - sent], [false, code, 0], why(rig, answer));
    });
  }
}
for (const [what, [code, stop]] of Object.entries(STOPS)) {
  // Would catch: "Saved" said by the last list of a password that a phone replaced since.
  withRig(`an Update lands and its answer is lost, that is pulled, a phone changes the password, ${what}, and Save is pressed again: the page says why nothing is saved`, async (rig) => {
    const seq = await ask(rig);
    loseNextAnswer(rig);
    assert.equal((await press(rig, seq))?.ok, false, "rig: the first answer is lost");
    await rig.sync();
    changedOnTheServer(rig, ON_THE_PHONE);
    stop(rig);
    await rig.sync();
    const sent = rig.sent.length;
    const answer = await press(rig, await stillAsked(rig));
    assert.deepEqual([answer?.ok, answer?.code, rig.sent.length - sent], [false, code, 0], why(rig, answer));
  });
  // Would catch: the same, said in a tab whose own Save was never pressed before.
  withRig(`a new login is asked about in two tabs, its Save in one lands and the answer is lost, that is pulled, a phone deletes it, ${what}, and Save is pressed in the other tab: the page says why nothing is saved`, async (rig) => {
    const other = 9;
    rig.made.world.tabs.set(other, { id: other, windowId: 1, url: `${SITE}/account`, active: false });
    await rig.w.page({ type: "capturedCredential", username: "zoe", password: SAVED_HERE_PW }, other, SITE);
    const first = await firstTry(rig, LOGIN);
    await rig.sync();
    deletedOnTheServer(rig, first.itemId);
    stop(rig);
    await rig.sync();
    const sent = rig.sent.length;
    const answer = await press(rig, await stillAsked(rig, other), other);
    assert.deepEqual([answer?.ok, answer?.code, rig.sent.length - sent], [false, code, 0], why(rig, answer));
  });
}
for (const [what, [, stop]] of Object.entries(STOPS)) {
  // Would catch: "One-time code added" said by the last list of a code that a phone took away since. Who believes it may delete
  // the code in the app that still has it, and is then locked out of the site.
  withRig(`a one-time code is added and its answer is lost, that is pulled, a phone takes the code away, ${what}, and the same code is added again: the popup says that it could not add it`, async (rig) => {
    const add = async (): Promise<any> => {
      const answer = await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: CODE });
      await settle(80);
      return answer;
    };
    loseNextAnswer(rig);
    assert.equal((await add())?.ok, false, "rig: the first answer is lost");
    await rig.sync();
    const { totp, ...login } = loginDoc(rig).login as { totp?: string };
    assert.ok(totp?.includes(CODE), "rig: the code landed");
    changedOnTheServer(rig, SAVED_HERE_PW, { login });
    stop(rig);
    await rig.sync();
    const sent = rig.sent.length;
    const answer = await add();
    assert.deepEqual([answer?.ok, answer?.ok === true ? "" : totpAddErrorCopy(answer?.code), rig.sent.length - sent], [false, TOTP_ADD_FAILED, 0], why(rig, answer));
  });
}

// ---- a version that this browser can't read ----

for (const pulled of [true, false]) {
  // Would catch: "Saved" said while the vault holds only the newer app's password.
  withRig(`a new login lands and its answer is lost, ${pulled ? "that is pulled, " : ""}a newer app changes its password in a format that this browser can't read, and Save is pressed again: the vault holds what was saved`, async (rig) => {
    const first = await firstTry(rig, LOGIN);
    if (pulled) await rig.sync();
    phoneWrites(rig, first, (now) => ({ login: { ...now.login, password: ON_THE_PHONE } }));
    rig.rowOf(first.itemId)!.formatVersion = 99;
    if (pulled) await rig.sync();
    const answer = await LOGIN.press(rig);
    await rig.sync(2);
    const readable = LOGIN.rows(rig).filter((r) => r.itemId !== first.itemId).map((r) => LOGIN.text(rig, r));
    assert.deepEqual([answer?.ok, readable], [true, [LOGIN.saved]], why(rig, answer));
  });
}

// ---- Save pressed on the page and in the toolbar popup ----

for (const [kind, again] of [[LOGIN, false], [CARD, false], [LOGIN, true], [CARD, true]] as const) {
  // Would catch: the item made twice, by two presses of which neither knew of the other.
  withRig(`a new ${kind.name} ${again ? "lands and its answer is lost, a phone deletes it, and Save is pressed again" : "is saved"} on the page, and in the toolbar popup before that press is answered: both get one answer, and the vault holds it once`, async (rig) => {
    if (again) deletedOnTheServer(rig, (await firstTry(rig, kind)).itemId);
    else await kind.caught(rig);
    const hold = again ? holdPulls(true) : holdAnswerOfAny(rig);
    const onPage = kind.press(rig);
    await reached(() => hold.came, "rig: the press on the page waits for the server");
    const inPopup = kind.inPopup(rig);
    await settle(60);
    hold.release();
    const answers = await Promise.all([onPage, inPopup]);
    await rig.sync(2);
    assert.deepEqual([answers.map((a) => a?.ok), holds(rig, kind)], [[true, true], [kind.saved]], JSON.stringify(answers));
  });
}

// ---- another card typed on the page while the first one's Save has no answer ----

const OTHER_CARD = { number: "4111111111111111", expMonth: "09", expYear: "2031", cardholderName: "CAROL C" };
const cardsInVault = (rig: CopyRig): string[] => live(rig).map((r) => (rig.openRow(r) as CardDoc).card?.number ?? "").filter((n) => n !== "").sort();
/** The first card's Save is on its way, its answer waits, and the site sends [then]; the answer comes. */
async function anotherWhileSaving(rig: CopyRig, then: typeof NEW_CARD): Promise<void> {
  await CARD.caught(rig);
  const hold = holdAnswerOfAny(rig);
  const first = CARD.press(rig);
  await reached(() => hold.came, "rig: the first card's Save waits for the server");
  passTime(10_000); // the same number within a few seconds is one gesture, heard twice
  assert.ok((await rig.w.page({ type: "captureCard", fields: then }, TAB, SITE))?.pending, "rig: the site sends a card");
  hold.release();
  assert.equal((await first)?.ok, true, "rig: the first card is saved");
}
// Would catch: a card that nobody saved, gone with the one that was.
withRig("another card is typed on the page while the first one's Save has no answer yet: the first one is saved, and Save on the other one saves that too", async (rig) => {
  await anotherWhileSaving(rig, OTHER_CARD);
  const answer = await CARD.press(rig);
  await rig.sync(2);
  assert.deepEqual([answer?.ok, cardsInVault(rig)], [true, [OTHER_CARD.number, NEW_CARD.number]], why(rig, answer));
});
withRig("another card is typed on the page while the first one's Save has no answer yet, and andvari locks: the locked popup counts the other one as deleted unsaved", async (rig) => {
  await anotherWhileSaving(rig, OTHER_CARD);
  assert.equal(await toldAtLock(rig), 1);
});
withRig("control: the site sends the same card again while its Save has no answer yet: the vault holds it once, and a lock counts nothing", async (rig) => {
  await anotherWhileSaving(rig, NEW_CARD);
  await rig.sync(2);
  assert.deepEqual([cardsInVault(rig), await toldAtLock(rig)], [[NEW_CARD.number], 0]);
});
// Would catch: the correction lost with the card that was saved.
withRig("a card's expiry is corrected on the page while its Save has no answer yet, and Save is pressed again: the vault holds the card as corrected", async (rig) => {
  await anotherWhileSaving(rig, { ...NEW_CARD, expYear: "2033" });
  const answer = await CARD.press(rig);
  await rig.sync(2);
  assert.ok(answer?.ok === true && holds(rig, CARD).includes("01/2033"), why(rig, answer));
});

// ---- a shared vault ----

/** A signed-in world with a shared vault that the account may write, which the popup's switch names. Its server takes each change once,
 *  and answers one sent again as it did the first time. */
async function sharedRig() {
  let team = "";
  const made: any = await signedInWorld({
    setup: ({ acct }: any) => {
      team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[team, "Team"]]);
    },
  });
  await settle(80);
  const { acct, server, w, world } = made;
  world.tabs.set(TAB, { id: TAB, windowId: 1, url: `${SITE}/account`, active: true });
  const journal = new Map<string, any>();
  const state = { lose: false, stored: 0 };
  server.override = (method: string, path: string, body: any) => {
    if (method !== "POST" || path !== "/api/v1/sync/push") return null;
    const results = body.mutations.map((m: any) => {
      const done = journal.get(m.mutationId);
      if (done !== undefined) return done;
      const rev = ++acct.rev;
      const at = acct.items.findIndex((i: any) => i.itemId === m.itemId);
      const row = { itemId: m.itemId, vaultId: m.vaultId, rev, deleted: false, formatVersion: m.item.formatVersion, blob: m.item.blob };
      if (at >= 0) acct.items.splice(at, 1, row);
      else acct.items.push(row);
      state.stored++;
      const r = { mutationId: m.mutationId, status: "applied", newItemRev: rev };
      journal.set(m.mutationId, r);
      return r;
    });
    if (state.lose) {
      state.lose = false;
      return Promise.reject(new TypeError("fetch failed"));
    }
    return new Response(JSON.stringify({ rev: acct.rev, results }), { status: 200, headers: { "content-type": "application/json" } });
  };
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: team })).ok, true, "rig: the switch names Team");
  const inTeam = (): string[] =>
    acct.items
      .filter((i: any) => i.vaultId === team && !i.deleted)
      .map((i: any) => JSON.parse(new TextDecoder().decode(open(acct.vaultKeys.get(team), fromB64(i.blob), adItem(team, i.itemId, i.formatVersion)))).login)
      .map((l: any) => `${l?.username} ${l?.password}`)
      .sort();
  const pressed = async (): Promise<any> => {
    const asked = (await w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
    assert.ok(asked, "rig: the question stands");
    const answer = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: asked.offerSeq }, TAB, SITE);
    await settle(60);
    return answer;
  };
  const pull = async (): Promise<void> => {
    await w.alarm("resync");
    await settle(60);
  };
  return { acct, w, state, inTeam, pressed, pull };
}

for (const [what, pulled, deleted] of [
  ["that is pulled, ", true, false],
  ["", false, false],
  ["a phone deletes it, ", false, true],
] as const) {
  // Would catch: the login stored twice for every member of the vault, or called saved while nobody holds it.
  test(`${deleted ? "" : "control: "}a new login goes to a shared vault, its answer is lost, ${what}and Save is pressed again: that vault holds it once`, async () => {
    const r = await sharedRig();
    await r.w.page({ type: "capturedCredential", username: "zoe", password: SAVED_HERE_PW }, TAB, SITE);
    r.state.lose = true;
    const first = await r.pressed();
    assert.equal(first?.code, "cannot_tell", `rig: the first answer is lost: ${JSON.stringify(first)}`);
    if (pulled) await r.pull();
    if (deleted) Object.assign(r.acct.items.find((i: any) => !i.deleted && i.rev === r.acct.rev), { deleted: true, rev: ++r.acct.rev });
    const answer = await r.pressed();
    assert.deepEqual([answer?.ok, answer?.savedIn, r.inTeam(), r.state.stored], [true, "Team", [LOGIN.saved], deleted ? 2 : 1], JSON.stringify(answer));
  });
}
