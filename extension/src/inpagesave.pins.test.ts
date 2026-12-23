// node --test. In-page Save where the engine has no IntersectionObserver v2 (Firefox desktop, Safari on iOS): the
// content wiring. content-ui.ts and content.ts touch `document` and do not run under node, so, as
// content-ui.pins.test.ts does for the visibility gates, these pin the source's structure: where the guard's
// `supported` is false the page builds no press, no fill menu and no chip, and says the toolbar line. Chrome, Edge and
// Brave keep every gate they have: the last tests pin that, and that visibilityguard.ts and its tests are unchanged,
// byte for byte.
import { strict as assert } from "node:assert";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const read = (file: string): string => readFileSync(new URL(file, import.meta.url), "utf-8");
const cu = read("./content-ui.ts");
const ct = read("./content.ts");

function spanOf(src: string, from: string, to: string): string {
  const a = src.indexOf(from);
  assert.ok(a > -1, `span start missing: ${from}`);
  const b = src.indexOf(to, a);
  assert.ok(b > a, `span end missing or out of order: ${to}`);
  return src.slice(a, b);
}

/** Code lines only: the comments are free to name what they forbid. */
function code(s: string): string {
  return s
    .split("\n")
    .filter((l) => !l.trim().startsWith("//") && !l.trim().startsWith("*") && !l.trim().startsWith("/*"))
    .join("\n");
}

/** A top-level function's code, from [head] to its closing brace at the start of a line. */
function fnOf(src: string, head: string): string {
  const a = src.indexOf(head);
  assert.ok(a > -1, `function missing: ${head}`);
  const b = src.indexOf("\n}\n", a);
  assert.ok(b > a, `no end for: ${head}`);
  return code(src.slice(a, b + 2));
}

/** The early return where the engine cannot prove visibility: an `if` whose test holds !inPageActivationSupported(). */
const UNSUPPORTED_RETURN = /if\s*\([^;{}]*!\s*inPageActivationSupported\(\)[^;{}]*\)\s*\{?\s*return\b/;

test("content-ui.ts exports inPageActivationSupported(), which answers the one lazy guard's `supported`", () => {
  // assert.ok on .test(), not assert.match, so a failure does not print the whole source file.
  assert.ok(/export function inPageActivationSupported\(\)\s*:\s*boolean\s*\{/.test(cu), "exported, returning a boolean");
  assert.match(fnOf(cu, "export function inPageActivationSupported("), /return\s+guard\(\)\.supported\b/, "the guard's own answer");
  assert.equal(code(cu).split("createVisibilityGuard(").length - 1, 1, "still one guard: no second observer is built to answer it");
});

test("showToolbarLine() draws the banner shell with no primary press: the line, and Not now ungated", () => {
  assert.ok(/export function showToolbarLine\(\s*kind\s*:/.test(cu), "exported, taking the kind of the capture first");
  const line = fnOf(cu, "export function showToolbarLine(");
  assert.ok(line.includes("bannerShell()"), "the existing banner shell");
  assert.ok(!line.includes("offerBanner("), "not the offer banner, which builds the primary press");
  assert.ok(!line.includes('"primary"') && !/className\s*=\s*["'`][^"'`]*\bprimary\b/.test(line), "no primary press is built");
  assert.ok(line.includes('"ghost"'), "the ghost button");
  assert.ok(line.includes("T.NOT_NOW"), "labelled Not now");
  assert.ok(!line.includes("activationAllowed"), "declining is always safe: the way out is never gated, and nothing else is pressable");
  assert.ok(line.includes("announceLive("), "announced through the live region, as offers are");
  assert.ok(line.includes("isTrusted"), "Not now answers a real click only, as the banner's ghost does");
  for (const name of ["TOOLBAR_SAVE_LOGIN_LINE", "TOOLBAR_UPDATE_LOGIN_LINE", "TOOLBAR_SAVE_CARD_LINE", "TOOLBAR_UPDATE_CARD_LINE", "TOOLBAR_SAVE_LOGIN_LINE_SAFARI", "TOOLBAR_UPDATE_LOGIN_LINE_SAFARI"]) {
    assert.match(code(cu), new RegExp(`\\bT\\.${name}\\b`), `the approved ${name} is the line it draws`);
  }
});

test("content.ts builds no fill menu and no card chip where the engine cannot prove visibility", () => {
  const end = ct.indexOf('} from "./content-ui"');
  assert.ok(end > -1, "content.ts imports content-ui.ts");
  const imports = ct.slice(ct.lastIndexOf("import", end), end);
  assert.match(imports, /\binPageActivationSupported\b/, "imports the engine test");
  assert.match(imports, /\bshowToolbarLine\b/, "imports the toolbar line");
  const open = fnOf(ct, "function maybeOpen(");
  const menu = UNSUPPORTED_RETURN.exec(open);
  assert.ok(menu, "maybeOpen returns where the engine is unsupported");
  assert.ok(menu.index > open.indexOf("formFor("), "only once the focus has a login form, so a focus with no form builds no guard");
  assert.ok(menu.index < open.indexOf("cardMisreadAsLogin"), "and before anything of the menu is decided or built");
  const chip = fnOf(ct, "async function maybeCardChip(");
  const chipped = UNSUPPORTED_RETURN.exec(chip);
  assert.ok(chipped, "maybeCardChip returns where the engine is unsupported");
  assert.ok(chip.indexOf("showCardChip(") > -1 && chipped.index < chip.indexOf("showCardChip("), "before the chip is built");
});

test("the login offer and its re-offers draw the toolbar line with the existing decline, before any banner with a press", () => {
  const offer = fnOf(ct, "function offerBanner(");
  const unsupported = offer.search(/!\s*inPageActivationSupported\(\)/);
  assert.ok(unsupported > -1, "the login offer asks the engine test");
  const line = offer.indexOf("showToolbarLine(");
  assert.ok(line > unsupported, "and, where unsupported, draws the toolbar line");
  const firstBanner = offer.indexOf("showSaveBanner(");
  assert.ok(firstBanner > line, "before any save banner (whose primary press the guard would refuse) is built");
  assert.ok(offer.includes('"login-save"') && offer.includes('"login-update"'), "a new login and an update each say their own line");
  assert.match(offer.slice(0, firstBanner), /resolvePendingSave[^;]*"dismiss"/, "Not now is the existing decline");
  // Every re-offer comes through offerBanner, so it takes the same road: the worker's push and the poll after a navigation.
  const pushed = ct.split("\n").find((l) => l.includes('"offerPendingSave"'));
  assert.ok(pushed?.includes("offerBanner("), "the worker's re-offer goes through offerBanner");
  assert.match(ct, /type:\s*"pendingSave"\s*\}\)[\s\S]{0,160}offerBanner\(/, "the poll after a navigation goes through offerBanner");
});

test("the card offer draws the toolbar line with the existing card decline, before any banner with a press", () => {
  const offer = fnOf(ct, "function offerCardBanner(");
  const unsupported = offer.search(/!\s*inPageActivationSupported\(\)/);
  assert.ok(unsupported > -1, "the card offer asks the engine test");
  const line = offer.indexOf("showToolbarLine(");
  assert.ok(line > unsupported, "and, where unsupported, draws the toolbar line");
  const banner = offer.indexOf("showCardSaveBanner(");
  assert.ok(banner > line, "before the card banner is built");
  assert.ok(offer.includes('"card-save"') && offer.includes('"card-update"'), "a new card and an update each say their own line");
  assert.match(offer.slice(0, banner), /resolvePendingCardSave[^;]*"dismiss"/, "Not now is the existing card decline");
});

test("capturedCredential and captureCard carry toolbarOnly, from the engine test", () => {
  for (const type of ["capturedCredential", "captureCard"]) {
    const at = ct.indexOf(`type: "${type}"`);
    assert.ok(at > -1, `content.ts sends ${type}`);
    assert.match(ct.slice(at, ct.indexOf("}", at)), /\btoolbarOnly\b/, `${type} carries toolbarOnly`);
  }
  assert.match(code(ct), /toolbarOnly[^;\n]*inPageActivationSupported\(\)/, "toolbarOnly is the engine test's answer, not a constant");
});

// Chrome, Edge and Brave: unchanged. These held before the toolbar road was added, and must still hold.

test("the existing gates stay: the banner's primary, the chip, its chord and the menu rows still ask activationAllowed", () => {
  const offer = code(spanOf(cu, "function offerBanner(", "export function showSaveBanner("));
  const primary = spanOf(offer, 'primary.addEventListener("click"', 'ghost.addEventListener("click"');
  assert.ok(primary.indexOf("if (!activationAllowed(bar)) return;") > primary.indexOf("if (!e.isTrusted) return;"), "the primary press is gated");
  assert.ok(code(spanOf(cu, "export function showCardChip(", "export function repositionCardChip(")).includes("if (!activationAllowed(chip)) return;"), "the chip is gated");
  assert.ok(code(spanOf(cu, "a11y-webext--12: the chip's keyboard activation", "if (!dropdownEl) return; // a lone chip")).includes("activationAllowed(chipEl)"), "the chip's chord is gated");
  assert.ok(code(spanOf(cu, "function bindRowActivation(", "function matchRow(")).includes("if (!activationAllowed(dropdownEl)) return;"), "the menu rows are gated");
  assert.ok(code(spanOf(cu, 'else if (e.key === "Enter")', 'else if (e.key === "Tab")')).includes("if (!activationAllowed(dropdownEl)) return;"), "Enter on a row is gated");
});

test("visibilityguard.ts and its tests are unchanged, byte for byte", () => {
  const sha = (file: string) => createHash("sha256").update(readFileSync(new URL(file, import.meta.url))).digest("hex");
  // The sha256 of visibilityguard.ts and of its test from before the toolbar road was added.
  assert.equal(sha("./visibilityguard.ts"), "64e104d876bd846c4aa939cf79985f1cd100733588a6477b66f2000011cbb895");
  assert.equal(sha("./visibilityguard.test.ts"), "bcab84435535b10ab1c34045e1daf8b02e78a98612332c0fffb1f050fe795101");
});
