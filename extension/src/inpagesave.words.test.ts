// node --test. In-page Save where the engine has no IntersectionObserver v2: the words.
// The approved lines are binding byte for byte: the texts below are copied from the approved wording, for the desktop
// lines and for their iOS forms. Their curly quotes are built from char codes, never typed.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { unsavedCapturesLine } from "./unsavedarm.ts";

const LQ = String.fromCharCode(0x201c);
const RQ = String.fromCharCode(0x201d);

/** The new approved lines. */
const VOICE: Record<string, string> = {
  TOOLBAR_SAVE_LOGIN_LINE: "To save this login, click andvari on the toolbar or in the Extensions menu (the puzzle piece). This browser can't confirm that nothing on the page covers andvari's buttons, so they aren't shown here.",
  TOOLBAR_UPDATE_LOGIN_LINE: "To update this password, click andvari on the toolbar or in the Extensions menu (the puzzle piece). This browser can't confirm that nothing on the page covers andvari's buttons, so they aren't shown here.",
  TOOLBAR_SAVE_CARD_LINE: "To save this card, click andvari on the toolbar or in the Extensions menu (the puzzle piece) before you leave or reload this page: once you do, andvari deletes it.",
  TOOLBAR_UPDATE_CARD_LINE: "To update this card, click andvari on the toolbar or in the Extensions menu (the puzzle piece) before you leave or reload this page: once you do, the change isn't kept.",
  CAPTURED_ON_TAB: "Captured on this tab",
  POPUP_SAVE_LOGIN_OFFER_USER_IN: `Save this login for {0} ({1}) in ${LQ}{2}${RQ}?`,
  POPUP_SAVE_LOGIN_OFFER_USER_IN_SHARED: `Save this login for {0} ({1}) in the shared vault ${LQ}{2}${RQ}?`,
  POPUP_SAVE_LOGIN_OFFER_USER_IN_SHARED_UNNAMED: "Save this login for {0} ({1}) in the shared vault you chose?",
  POPUP_CARD_KEPT_UNTIL_LEAVE: "It's kept here at most until you leave or reload the page in this tab.",
  UNSAVED_SAVE_FIRST_TOOLBAR: "To keep a capture, go to the tab where it was captured and save it from andvari on the toolbar or in the Extensions menu (the puzzle piece).",
  TOOLBAR_CAPTURE_TITLE: "andvari: a login or card captured on this tab is waiting to be saved",
  POPUP_LOGIN_NOT_KEPT: "andvari no longer has the login captured on this tab, so it wasn't saved. This can happen when the browser stops andvari while it's idle. To save it, sign in on the site again and save it from andvari right away, or add it to your vault by hand.",
  POPUP_CARD_NOT_KEPT: "andvari no longer has the card captured on this tab, so it wasn't saved. This can happen when the browser stops andvari while it's idle. To save it, add it to your vault by hand.",
  TOOLBAR_LOGIN_NOT_KEPT_LINE: "andvari no longer has this login, so it wasn't saved. To save it, sign in on the site again and save it from andvari right away, or add it to your vault by hand.",
  TOOLBAR_CARD_NOT_KEPT_LINE: "andvari no longer has this card, so it wasn't saved. To save it, add it to your vault by hand.",
};

/** The iOS forms (no card lines: Safari never captures a card). */
const SAFARI: Record<string, string> = {
  TOOLBAR_SAVE_LOGIN_LINE_SAFARI: "To save this login, tap the menu button in Safari's address bar, then andvari. Safari can't confirm that nothing on the page covers andvari's buttons, so they aren't shown here.",
  TOOLBAR_UPDATE_LOGIN_LINE_SAFARI: "To update this password, tap the menu button in Safari's address bar, then andvari. Safari can't confirm that nothing on the page covers andvari's buttons, so they aren't shown here.",
  TOOLBAR_CAPTURE_TITLE_SAFARI: "andvari: a login captured on this tab is waiting to be saved",
};

test("the Safari build's lock keeps its captures, so no save-first line exists for it: none is declared", () => {
  assert.equal(copy.UNSAVED_SAVE_FIRST_TOOLBAR_SAFARI, undefined);
});

test("the line for a capture on another site was dropped: the popup offers this tab's capture on any site, so none is declared", () => {
  assert.equal(copy.POPUP_CAPTURE_ON_OTHER_SITE, undefined);
});

const copy = T as unknown as Record<string, unknown>;
const copySrc = readFileSync(new URL("./copy.ts", import.meta.url), "utf8");

test("every new approved line is in copy.ts under its approved name, byte for byte", () => {
  for (const [name, words] of Object.entries(VOICE)) assert.equal(copy[name], words, name);
});

test("every iOS form of the approved lines is in copy.ts under its approved name, byte for byte", () => {
  for (const [name, words] of Object.entries(SAFARI)) assert.equal(copy[name], words, name);
});

test("each new line has the house doc comment directly above it, marking it as approved wording", () => {
  for (const name of [...Object.keys(VOICE), ...Object.keys(SAFARI)]) {
    const at = copySrc.indexOf(`\nexport const ${name} `);
    assert.ok(at > 0, `${name} is declared`);
    const before = copySrc.slice(0, at);
    assert.ok(before.endsWith("*/"), `${name} has a doc comment directly above`);
    assert.match(before.slice(before.lastIndexOf("/**")), /^\/\*\*\s*(?:\*\s*)?Approved wording/, name);
  }
});

test("no released word changes: UNSAVED_SAVE_FIRST is unchanged, byte for byte", () => {
  assert.equal(T.UNSAVED_SAVE_FIRST, "To keep them, choose Save on the page where each one was captured.");
});

// The signature, whose 4th parameter is the road: unsavedCapturesLine(act, count, canSave, road: SaveRoad = "page"),
// with `export type SaveRoad = "page" | "toolbar"`. The popup passes "toolbar" where its own engine is unsupported and
// nothing, or "page", where it is supported (Chrome: unchanged). The Safari build's lock keeps captures and counts none.
const line = unsavedCapturesLine as unknown as (act: "signout" | "lock", count: number, canSave: boolean, road?: string) => string | null;

for (const act of ["lock", "signout"] as const) {
  const one = act === "lock" ? T.LOCK_UNSAVED_ONE : T.SIGN_OUT_UNSAVED_ONE;
  const many = act === "lock" ? fillApproved(T.LOCK_UNSAVED_MANY, "3") : fillApproved(T.SIGN_OUT_UNSAVED_MANY, "3");

  test(`${act}: where the engine is unsupported, the save-first line points at the toolbar (Safari: its iOS form)`, () => {
    assert.equal(line(act, 1, true, "toolbar"), `${one} ${VOICE.UNSAVED_SAVE_FIRST_TOOLBAR}`, "one capture");
    assert.equal(line(act, 3, true, "toolbar"), `${many} ${VOICE.UNSAVED_SAVE_FIRST_TOOLBAR}`, "several");
    assert.equal(line(act, 1, false, "toolbar"), one, "no save-first line where nothing can be saved now");
    assert.equal(line(act, 0, true, "toolbar"), null, "no line for none");
  });

  test(`${act}: where the engine is supported, the line is UNSAVED_SAVE_FIRST, unchanged`, () => {
    assert.equal(line(act, 1, true), `${one} ${T.UNSAVED_SAVE_FIRST}`, "the default road is the page's");
    assert.equal(line(act, 1, true, "page"), `${one} ${T.UNSAVED_SAVE_FIRST}`);
    assert.equal(line(act, 3, true, "page"), `${many} ${T.UNSAVED_SAVE_FIRST}`);
  });
}

test("the Firefox add-on's button goes on the toolbar for a new install; Chrome's manifest names no area", () => {
  const firefox = JSON.parse(readFileSync(new URL("../manifest.firefox.json", import.meta.url), "utf8"));
  assert.equal(firefox.action.default_area, "navbar", "manifest.firefox.json action.default_area");
  const chrome = JSON.parse(readFileSync(new URL("../manifest.json", import.meta.url), "utf8"));
  assert.ok(!("default_area" in chrome.action), "manifest.json (Chrome) has no default_area: Chrome is unchanged");
});
