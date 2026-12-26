// node --test. What a page says after Save is pressed while andvari is locked. Where the login waits for the unlock, the
// line names the time it has, in the minutes the worker holds it. Where it can't wait, the line says so and how to save it:
// no unlock screen opens over it, since no unlock can finish that save, and it stays long enough to be read, since nothing
// else tells of it. The words, and content.ts's and content-ui.ts's own call sites (a leaf test stays green when its call
// site goes).
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import * as E from "./errors.ts";
import { LOCKED_PENDING_TTL_MS } from "./knownlogins.ts";

const read = (p: string): string => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf8");

test("the approved words, byte for byte", () => {
  assert.equal(E.SAVE_UNLOCK_PROMPTED, "Unlock andvari within 30 minutes of signing in here to finish saving.");
  assert.equal(E.SAVE_UNLOCK_TOOLBAR, "Open andvari from the toolbar and unlock it within 30 minutes of signing in here to finish saving.");
  assert.equal(E.SAVE_NEEDS_UNLOCK_FIRST, "This login wasn't saved, and andvari can't save it after you unlock. Open andvari from the toolbar first, then sign in here again and press Save.");
});

test("both waiting lines name the minutes a login captured while locked is held", () => {
  for (const line of [E.SAVE_UNLOCK_PROMPTED, E.SAVE_UNLOCK_TOOLBAR]) assert.ok(line.includes(`within ${LOCKED_PENDING_TTL_MS / 60_000} minutes of signing in here`), line);
});

test("a login that can't wait for the unlock has its own line, never the one that sends the person to unlock or to try again", () => {
  assert.notEqual(E.SAVE_NEEDS_UNLOCK_FIRST, undefined, "the line stands");
  assert.equal(E.saveErrorCopy("locked_not_kept"), E.SAVE_NEEDS_UNLOCK_FIRST);
  for (const other of ["locked", "failed", undefined] as const) assert.notEqual(E.saveErrorCopy(other), E.SAVE_NEEDS_UNLOCK_FIRST);
});

test("control: the page opens the unlock screen for a login that waits, and for no other answer", () => {
  const content = read("./content.ts");
  const from = content.indexOf("function offerBanner(");
  const waits = content.indexOf('if (r?.code === "locked") {', from);
  assert.ok(from > -1 && waits > from && waits < content.indexOf("\n}\n", from), "the save banner's code, and its waiting answer");
  const opens = [...content.matchAll(/type: "openPopupForSave"/g)].map((m) => m.index);
  assert.equal(opens.length, 1, "one place opens it");
  assert.ok(opens[0]! > waits && opens[0]! < content.indexOf("\n      }\n", waits), "under the waiting answer, and nowhere past it");
});

test("the line of a login that can't wait: the code asks for 20 seconds and gives Escape the way to close it; every other answer keeps the banner's own time", () => {
  assert.ok(read("./content.ts").includes('...(r?.code === "locked_not_kept" ? { stayMs: 20_000 } : {})'), "the page asks for the time");
  assert.ok(read("./content-ui.ts").includes("window.setTimeout(() => closeBanner(bar), r.stayMs ?? (r.ok ? spec.okMs : spec.errMs));"), "and the banner keeps to it");
  assert.ok(read("./content-ui.ts").includes("if (r.stayMs !== undefined && bannerEl === bar) bannerDecline = () => closeBanner(bar);"), "what Escape runs closes that line, while no newer banner stands, and declines nothing");
});
