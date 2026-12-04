import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import * as D from "./account-delete";
import * as C from "./copy";
import { fill } from "./copy";
import { confirmLines } from "./ForgetEarlier";
import { lostChangesLine } from "./sessionend";

/**
 * The web's lines that waited for their words now say the words they were given, byte for byte, each under the
 * "Approved wording:" mark. The fixture beside this file lists every such line by its exported name.
 */

const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const fixture: [string, string][] = readFileSync(here("./proposed-words-3.test.tsv"), "utf8")
  .split("\n")
  .filter((l) => l !== "")
  .map((l) => {
    const tab = l.indexOf("\t");
    return [l.slice(0, tab), l.slice(tab + 1)];
  });
const sources = { copy: readFileSync(here("./copy.ts"), "utf8"), accountDelete: readFileSync(here("./account-delete.ts"), "utf8") };
const lines = { ...(C as Record<string, unknown>), ...(D as Record<string, unknown>) };

/** The source file that declares [name], and the doc comment directly above its declaration ("" when none). */
function docAbove(name: string): string {
  const src = [sources.copy, sources.accountDelete].find((s) => s.includes(`\nexport const ${name} =`));
  expect(src, name).toBeDefined();
  const at = src!.indexOf(`\nexport const ${name} =`);
  const before = src!.slice(0, at);
  const open = before.lastIndexOf("/**");
  const close = before.lastIndexOf("*/");
  return open > -1 && close > open && before.slice(close + 2).trim() === "" ? before.slice(open, close + 2) : "";
}

describe("the web's lines given their words", () => {
  it("the fixture names lines that exist, each once", () => {
    expect(fixture.length).toBe(75);
    expect(new Set(fixture.map(([n]) => n)).size).toBe(fixture.length);
    for (const [name] of fixture) expect(typeof lines[name], name).toBe("string");
  });

  it("each line says its words byte for byte", () => {
    for (const [name, words] of fixture) expect(lines[name], name).toBe(words);
  });

  it("each line holds no waiting mark and sits under the approved-wording mark", () => {
    for (const [name] of fixture) {
      const value = lines[name] as string;
      expect(value.includes("⟦") || value.includes("⟧"), name).toBe(false);
      const doc = docAbove(name);
      expect(doc, name).toMatch(/^\/\*\*(?: |\n \* )Approved wording: /);
      expect(doc, name).not.toContain("PLACEHOLDER");
    }
  });

  it("every slot a line names is one its words fill, and no slot is left over", () => {
    for (const [name, words] of fixture) {
      const filled = fill(words, "A", "B", "C");
      expect(filled, name).not.toMatch(/\{\d+\}/);
    }
  });

  it("a count of one is never said with a plural noun", () => {
    expect(lostChangesLine("unconfirmed", undefined, 1)).toBe(C.UNSENT_LOST_NOT_CONFIRMED_ONE);
    expect(lostChangesLine("unconfirmed", undefined, 2)).toBe(fill(C.UNSENT_LOST_NOT_CONFIRMED, "2"));
    expect(lostChangesLine("unconfirmed", undefined, 1)).not.toMatch(/\b1 changes\b/);
    const email = "bea@example.org";
    expect(confirmLines(email, { kept: true, unsent: 1, held: 0 })).toContain(C.REMADE_ACCOUNT_CONFIRM_COPY_ONE_UNSENT);
    expect(confirmLines(email, { kept: true, unsent: 2, held: 1 })).toContain(fill(C.REMADE_ACCOUNT_CONFIRM_COPY_UNSENT, email, "3"));
    expect(confirmLines(email, { kept: false, unsent: null, held: 1 })).toContain(C.REMADE_ACCOUNT_CONFIRM_HELD_ONE_UNSENT);
    expect(confirmLines(email, { kept: false, unsent: null, held: 2 })).toContain(fill(C.REMADE_ACCOUNT_CONFIRM_HELD_UNSENT, email, "2"));
    for (const l of [...confirmLines(email, { kept: true, unsent: 1, held: 0 }), ...confirmLines(email, { kept: false, unsent: null, held: 1 })]) {
      expect(l).not.toMatch(/\b1 changes\b/);
    }
  });
});
