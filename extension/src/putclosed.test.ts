import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

// The one function that seals and sends an item refuses a closed form (itemclosed.ts) before it seals anything, as the
// web's sealer does: a closed form stands for an item without its hidden fields, and sealing it would overwrite them.
test("putItem refuses a closed form before the seal", () => {
  const bg = readFileSync(new URL("./background.ts", import.meta.url), "utf8");
  const start = bg.indexOf("async function putItem(");
  assert.ok(start >= 0, "putItem is where it was");
  const body = bg.slice(start, bg.indexOf("\n}\n", start));
  const refusal = body.search(/if \(isClosedDoc\(doc\)\) throw /);
  const sealAt = body.indexOf("seal(vk,");
  assert.ok(refusal >= 0, "putItem refuses a closed form");
  assert.ok(sealAt > refusal, "the refusal comes before the seal");
});
