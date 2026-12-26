// An item's detail buttons in the popup are written in sentence case, as every other button in the popup: Copy, Show,
// Hide and Add. They are approved wording of their own now, no longer the released extension's words.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import * as T from "./copy.ts";

const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf-8");

const BUTTONS = [
  ["BTN_COPY", "Copy"],
  ["BTN_SHOW", "Show"],
  ["BTN_HIDE", "Hide"],
  ["BTN_ADD", "Add"],
] as const;

test("an item's detail buttons say Copy, Show, Hide and Add, byte for byte", () => {
  for (const [name, words] of BUTTONS) assert.equal((T as Record<string, unknown>)[name], words, name);
});

test("the new words are marked as approved wording, and are no longer listed as the released extension's own", () => {
  const listed = (JSON.parse(read("./testing/released-wording.json")) as { lines: Record<string, unknown> }).lines;
  const text = read("./copy.ts");
  for (const [name] of BUTTONS) {
    const at = text.indexOf(`export const ${name} = `);
    assert.ok(at > 0, name);
    const before = text.slice(0, at).trimEnd();
    const open = before.lastIndexOf("/**");
    assert.ok(open >= 0 && before.endsWith("*/"), `${name}: a doc comment directly above it`);
    const doc = before.slice(open);
    assert.match(doc, /^\/\*\* Approved wording: /, `${name}: marked as approved wording`);
    assert.ok(!doc.includes("released extension's own words"), `${name}: no longer the released extension's words`);
    assert.equal(listed[name], undefined, `${name} has left the released list`);
  }
});
