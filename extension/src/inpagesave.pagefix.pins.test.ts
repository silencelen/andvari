// node --test. In-page Save where the engine has no IntersectionObserver v2: source pins of the page's half.
// The fill menu asks the engine only once a focus has a login form, so a focus with no form builds no visibility
// guard. The worker's word that a toolbar capture was saved or declined from the popup (toolbarCaptureDone) closes a
// waiting toolbar line of that kind, and nothing else: not an offer banner, not the shared-vault notice.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const src = (name: string): string => readFileSync(new URL(`./${name}`, import.meta.url), "utf8");
const content = src("content.ts");
const ui = src("content-ui.ts");
const messages = src("messages.ts");

/** The text of [text] from [head] to the first closing brace at the start of a line after it. */
function body(text: string, head: string): string {
  const at = text.indexOf(head);
  assert.ok(at >= 0, `${head} is in the source`);
  const end = text.indexOf("\n}\n", at);
  assert.ok(end > at, `${head} ends`);
  return text.slice(at, end + 2);
}

test("maybeOpen asks the engine only after the login form check: a focus with no form builds no guard", () => {
  const b = body(content, "function maybeOpen(");
  const form = b.indexOf("const f = formFor(target);");
  const noForm = b.indexOf("if (!f) return;");
  const engine = b.indexOf("inPageActivationSupported()");
  assert.ok(form >= 0 && noForm > form, "the form is read, and a focus with none returns");
  assert.ok(engine > noForm, "the engine test comes after the form check");
  assert.equal(b.split("inPageActivationSupported()").length - 1, 1, "and is asked once");
  assert.ok(!b.slice(0, noForm).includes("guard("), "nothing before the form check builds a guard");
});

test("the page declares toolbarCaptureDone with its kind, login or card", () => {
  const decl = /type:\s*"toolbarCaptureDone";\s*kind:\s*"login"\s*\|\s*"card"/;
  assert.ok(decl.test(content) || decl.test(messages), "a message type { type: \"toolbarCaptureDone\"; kind: \"login\" | \"card\" }");
});

test("the page's listener takes toolbarCaptureDone and only closes the waiting toolbar line of that kind", () => {
  const listener = body(content, "chrome.runtime.onMessage.addListener(");
  const lines = listener.split("\n").filter((l) => l.includes('"toolbarCaptureDone"'));
  assert.equal(lines.length, 1, "one branch of the listener takes it");
  const line = lines[0]!;
  assert.match(line, /if \(msg\.type === "toolbarCaptureDone"\) closeToolbarLine\(msg\.kind\);/);
  for (const other of ["showToolbarLine", "offerBanner", "showSaveBanner", "showCardSaveBanner", "closeBanner", "safeSend", "sendResponse", "showToast"]) {
    assert.ok(!line.includes(other), `the branch does nothing else (${other})`);
  }
  assert.match(content, /closeToolbarLine,/, "closeToolbarLine is the content UI's");
});

test("closeToolbarLine closes only a waiting line of that kind still on show, and says and declines nothing", () => {
  const b = body(ui, "export function closeToolbarLine(");
  assert.match(b, /closeToolbarLine\(kind: "login" \| "card"\): void/);
  assert.match(b, /toolbarLine === null/, "no waiting line: nothing");
  assert.match(b, /toolbarLine\.capture !== kind/, "a line of the other kind stays");
  assert.match(b, /toolbarLine\.bar !== bannerEl/, "a line already replaced by another banner (an offer, a notice) is not that banner");
  assert.match(b, /closeBanner\(/, "the line closes as its idle close does");
  for (const other of ["announceLive", "onDismiss", "bannerDecline", "showToolbarLine(", "showToast(", "safeSend"]) {
    assert.ok(!b.includes(other), `closing says and declines nothing (${other})`);
  }
});

test("a not-kept line is never a toolbar line; the shared-vault notice is one that does not wait, so a not-kept line never replaces it", () => {
  assert.match(ui, /toolbarLine = notKept \? null : \{ bar, capture, waits: kind !== "shared-notice" \};/);
  assert.match(ui, /toolbarLine\.capture !== capture \|\| !toolbarLine\.waits\)\) return;/);
});
