// node --test. Lines that took their proposed words from the wording page: the fixture beside this file lists each one
// by its key, with the words the page gives it. A line is held back (and left out of the fixture) where the page gives no
// single proposal for it or its words would read wrong where the extension shows them.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as copy from "./copy.ts";
import * as errors from "./errors.ts";
import { fillApproved, sessionNotConfirmedNotice, SESSION_NOT_CONFIRMED_NOTICE_UNSAVED_MANY } from "./errors.ts";

const FILES = { "copy.ts": copy as Record<string, unknown>, "errors.ts": errors as Record<string, unknown> };

/** The fixture: one key and its words per line. */
const fixture: [string, string][] = readFileSync(new URL("./proposed-words-extension.test.tsv", import.meta.url), "utf8")
  .split("\n")
  .filter((l) => l !== "")
  .map((l) => {
    const tab = l.indexOf("\t");
    return [l.slice(0, tab), l.slice(tab + 1)];
  });

/** The source files that declare [key]. */
function declaredIn(key: string): string[] {
  return Object.entries(FILES)
    .filter(([, mod]) => Object.prototype.hasOwnProperty.call(mod, key))
    .map(([file]) => file);
}

test("the fixture names lines that exist, each once, each in one file", () => {
  assert.ok(fixture.length > 0, "the fixture lists lines");
  assert.equal(new Set(fixture.map(([k]) => k)).size, fixture.length, "no key twice");
  for (const [key, words] of fixture) {
    assert.ok(words.trim() !== "", `${key} has words`);
    assert.deepEqual(declaredIn(key).length, 1, `${key} is declared in exactly one file`);
  }
});

test("each line built from the page says the page's words, byte for byte", () => {
  for (const [key, words] of fixture) {
    const file = declaredIn(key)[0]!;
    assert.equal(FILES[file as keyof typeof FILES][key], words, key);
  }
});

test("the doc comment directly above each of those lines marks it as approved wording", () => {
  for (const [key] of fixture) {
    const file = declaredIn(key)[0]!;
    const src = readFileSync(new URL(`./${file}`, import.meta.url), "utf8");
    const at = src.indexOf(`\nexport const ${key} `);
    assert.ok(at > 0, `${key} is declared`);
    const before = src.slice(0, at);
    assert.ok(before.endsWith("*/"), `${key} has a doc comment directly above`);
    const doc = before.slice(before.lastIndexOf("/**"));
    assert.match(doc, /^\/\*\*\s*(?:\*\s*)?Approved wording/, key);
  }
});

test("every slot of those lines is filled by the one value its caller gives", () => {
  for (const [key] of fixture) {
    const file = declaredIn(key)[0]!;
    const filled = fillApproved(FILES[file as keyof typeof FILES][key] as string, "value-a");
    assert.doesNotMatch(filled, /\{\d+\}/, key);
  }
});

test("a count of one gets the one-form, never the line for several", () => {
  const one = sessionNotConfirmedNotice(1);
  assert.notEqual(one, SESSION_NOT_CONFIRMED_NOTICE_UNSAVED_MANY.replace("{0}", "1"));
  assert.doesNotMatch(one, /\blogins or cards\b/);
  for (let n = 2; n <= 4; n++) {
    const many = sessionNotConfirmedNotice(n);
    assert.equal(many, SESSION_NOT_CONFIRMED_NOTICE_UNSAVED_MANY.replace("{0}", String(n)));
    assert.ok(many.includes(`${n} logins or cards`), `${n}`);
  }
});
