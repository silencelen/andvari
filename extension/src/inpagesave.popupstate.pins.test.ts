// node --test. In-page Save where the engine has no IntersectionObserver v2: pins of the page side, read from the
// sources. The shared-vault notice is the login's line on show, so the worker's word that the login was saved or
// declined from the popup closes it (and its Not now is then never sent), while a not-kept line still replaces only a
// line that waits on a capture. In the payment frame's chip path the engine test comes after the cheap checks.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const source = (file: string): string => readFileSync(new URL(`./${file}`, import.meta.url), "utf8");
/** The text of the declaration [decl] in [text]: from it to the first line that is a lone closing brace. */
function bodyOf(text: string, decl: string): string {
  const at = text.indexOf(decl);
  assert.ok(at >= 0, `${decl} is in the source`);
  const end = text.indexOf("\n}\n", at);
  assert.ok(end > at, `${decl} ends`);
  return text.slice(at, end);
}

test("the shared-vault notice is kept as the login's line on show, so toolbarCaptureDone for the login closes it", () => {
  const ui = source("content-ui.ts");
  const show = bodyOf(ui, "export function showToolbarLine(");
  assert.doesNotMatch(show, /kind === "shared-notice" \? null/, "the notice is not left out of the line on show");
  assert.match(show, /toolbarLine = notKept \? null : \{ bar, capture, waits: kind !== "shared-notice" \};/, "the notice is kept, marked as not waiting on a capture");
  assert.match(
    show,
    /if \(notKept && \(toolbarLine === null \|\| toolbarLine\.bar !== bannerEl \|\| toolbarLine\.capture !== capture \|\| !toolbarLine\.waits\)\) return;/,
    "a not-kept line replaces only a line that waits on a capture, never the notice",
  );
  const close = bodyOf(ui, "export function closeToolbarLine(");
  assert.match(close, /toolbarLine\.capture !== kind/, "done closes the line of its own kind");
  assert.doesNotMatch(close, /waits/, "the notice included");
  const page = source("content.ts");
  assert.match(page, /if \(msg\.type === "toolbarCaptureDone"\) closeToolbarLine\(msg\.kind\);/, "the page hands the word to closeToolbarLine");
});

test("the payment frame's chip path tests the engine only after the cheap checks", () => {
  const chip = bodyOf(source("content.ts"), "async function maybeCardChip(");
  const engine = chip.indexOf("if (!inPageActivationSupported()) return;");
  assert.ok(engine >= 0, "the engine test is in the chip path");
  for (const cheap of ['target.type === "radio") return;', "now - lastChip.t < 400) return;", "if (cardFormForInput(target) === null) return;"]) {
    const at = chip.indexOf(cheap);
    assert.ok(at >= 0, `${cheap} is in the chip path`);
    assert.ok(at < engine, `${cheap} comes before the engine test`);
  }
});
