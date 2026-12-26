// node --test. A login caught while no account is known here, on a page that has no Save press of its own (Firefox on a
// computer: the page only points to the toolbar). No unlock can save that login, and no press on the page could be
// answered so. It is not held, and nothing promises a save: no line on the page, no mark and no title on the toolbar.
// Where the account of the lock screen or of the sign-in screen is known, all of them stand as before, and where the login
// goes with a forgotten server or account, the page's line goes with it. The real background.ts, driven through
// testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { passTime, settle } from "./testing/bgharness.ts";
import { offerOnPage, putsSince, SHOP, TAB, twoAccounts, unlockAs } from "./testing/lockedsavekit.ts";
import { assertNothingTold, held, lockAgain, MIN, unlock } from "./testing/lockedtoldkit.ts";

/** What the worker sets on the toolbar button of the page's tab from here on. The harness's own stand-ins keep nothing. */
function toolbarOf(): { texts: unknown[]; titles: unknown[] } {
  const seen = { texts: [] as unknown[], titles: [] as unknown[] };
  const action = (globalThis as any).chrome.action;
  action.setBadgeText = async (d: any) => void (d?.tabId === TAB && seen.texts.push(d.text));
  action.setTitle = async (d: any) => void (d?.tabId === TAB && seen.titles.push(d.title));
  return seen;
}
async function caughtForTheToolbar(made: any, password = "made-up-new-pw-7"): Promise<any> {
  const answer = await made.w.page({ type: "capturedCredential", username: "sam", password, toolbarOnly: true }, TAB, SHOP);
  await settle(60);
  return answer;
}
async function assertNothingPromised(made: any, seen: { texts: unknown[]; titles: unknown[] }, answer: any): Promise<void> {
  assert.deepEqual(answer, { ok: true }, "the page is given nothing to draw");
  assert.equal(await held(made), 0, "nothing is held");
  passTime(11 * MIN); // past the time in which a login held while locked is not offered a second time
  assert.equal(await offerOnPage(made.w, SHOP), null, "the page's later read is given nothing either");
  assert.equal(seen.texts.includes("+"), false, "no mark on the toolbar");
  assert.equal(seen.titles.includes(T.TOOLBAR_CAPTURE_TITLE), false, "and no title that speaks of a save");
}
async function assertPromised(made: any, seen: { texts: unknown[]; titles: unknown[] }, answer: any): Promise<void> {
  assert.ok(answer?.pending, "the page is given the offer to draw");
  assert.equal(await held(made), 1, "it is held");
  assert.equal(seen.texts.at(-1), "+", "the toolbar has its mark");
  assert.equal(seen.titles.at(-1), T.TOOLBAR_CAPTURE_TITLE, "and its title");
}

test("no account has signed in on this browser: nothing is held and nothing promises a save; signed in, the same login is offered", async () => {
  const made = await twoAccounts({ signIn: false });
  const seen = toolbarOf();
  await assertNothingPromised(made, seen, await caughtForTheToolbar(made));
  await unlockAs(made.w, made.acct);
  await assertPromised(made, seen, await caughtForTheToolbar(made));
});

/** A sign-in with [who]'s address that the person gives up at its one-time code: the address is remembered, and names no
 *  account that ever opened here. */
async function signInGivenUp(made: any, who: { email: string; password: string }): Promise<void> {
  made.server.override = (method: string, path: string) =>
    method === "POST" && path.endsWith("/auth/login") ? new Response(JSON.stringify({ error: "totp_required" }), { status: 401, headers: { "content-type": "application/json" } }) : null;
  const stopped = await made.w.popup({ type: "unlock", email: who.email, password: who.password });
  assert.equal(stopped?.ok, false, `rig: the sign-in stopped at the one-time code: ${JSON.stringify(stopped)}`);
  made.server.override = null;
  await made.w.popup({ type: "cancelTotp" });
  assert.equal((await made.w.popup({ type: "status" })).rememberedEmail, who.email, "rig: the address is remembered");
}

test("the remembered address names no account here (its sign-in never finished): nothing is held and nothing promises a save", async () => {
  const made = await twoAccounts({ signIn: false });
  await signInGivenUp(made, made.acct);
  const seen = toolbarOf();
  await assertNothingPromised(made, seen, await caughtForTheToolbar(made));
});

for (const [end, screen] of [["lock", "lock"], ["signOut", "sign-in"]] as const) {
  test(`control: the ${screen} screen's account is known: the login is held, the page is given its offer, and the toolbar has its mark and title`, async () => {
    const made = await twoAccounts();
    await made.w.popup({ type: end });
    await settle(40);
    const seen = toolbarOf();
    await assertPromised(made, seen, await caughtForTheToolbar(made));
  });
}

test("a mistyped password is held, then the right one is typed on that site while no account is known: the mistyped one is not offered in its place, and not saved", async () => {
  const made = await twoAccounts();
  await lockAgain(made);
  assert.ok((await caughtForTheToolbar(made, "made-up-mistyped"))?.pending, "rig: the first is held");
  await signInGivenUp(made, made.bob);
  await caughtForTheToolbar(made, "made-up-right");
  const n = made.server.pushes.length;
  await unlock(made);
  assert.equal((await made.w.popup({ type: "pendingSave" }))?.pending ?? null, null, "the open vault's popup offers nothing");
  assert.equal(await held(made), 0);
  assert.deepEqual(putsSince(made.server, n), []);
});

// Would catch: a login whose Save was pressed dropped for one that nobody can save.
test("Save pressed on a held login, then another password typed on that site while no account is known: the pressed one stays held, and its account's next unlock saves it", async () => {
  const made = await twoAccounts();
  await lockAgain(made);
  const offer = (await caughtForTheToolbar(made, "made-up-pressed"))?.pending;
  const pressed = await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq });
  assert.equal(pressed?.code, "locked", `rig: Save pressed in the popup, kept for the unlock: ${JSON.stringify(pressed)}`);
  await signInGivenUp(made, made.bob);
  await caughtForTheToolbar(made, "made-up-typed-later");
  assert.equal(await held(made), 1, "still held");
  const n = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual(putsSince(made.server, n).map((p: any) => p.doc.login.password), ["made-up-pressed"]);
  await assertNothingTold(made, "it was saved");
});

for (const how of ["forgetServer", "forgetEarlierAccount"] as const) {
  test(`${how === "forgetServer" ? "'Forget this server'" : "'Forget the earlier account'"} deletes a held login: the line about it on its page closes`, async () => {
    const made = await twoAccounts();
    await lockAgain(made);
    assert.ok((await caughtForTheToolbar(made))?.pending, "rig: the page draws its line");
    const { email, password } = made.acct;
    if (how === "forgetEarlierAccount") {
      made.server.accounts.length = 0;
      made.server.addAccount({ email, password });
      assert.equal((await made.w.popup({ type: "unlock", email, password })).code, "remade_account", "rig: the server made the account anew");
    }
    const from = made.world.tabMessages.length;
    assert.equal((await made.w.popup(how === "forgetServer" ? { type: how } : { type: how, email }))?.ok, true);
    await settle(120);
    assert.equal(await held(made), 0, "the login is gone");
    const said = made.world.tabMessages.slice(from).filter((m: any) => m.tabId === TAB).map((m: any) => ({ ...m.msg }));
    assert.deepEqual(said.filter((m: any) => m.type === "toolbarCaptureDone"), [{ type: "toolbarCaptureDone", kind: "login" }]);
  });
}
