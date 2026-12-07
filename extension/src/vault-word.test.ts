// node --test. The extension calls what a person keeps "your vault" in every line it shows; "hoard" stays only in the
// brand line under the name ("the keeper of the hoard"). This reads the words that ship: every text in the sources a
// build bundles (string and template texts, not names or comments, which a build drops or a person never reads) and the
// extension's pages as they are.
import { strict as assert } from "node:assert";
import { readdirSync, readFileSync } from "node:fs";
import { test } from "node:test";
import ts from "typescript";

const dir = new URL("./", import.meta.url);
const root = new URL("../", dir);
/** The sources a build ships (tests, the test helpers and the generated suffix list aside). */
const SOURCES = readdirSync(dir).filter((f) => f.endsWith(".ts") && !f.endsWith(".test.ts") && f !== "pslData.ts").sort();
/** The extension's own pages. */
const PAGES = readdirSync(root).filter((f) => f.endsWith(".html")).sort();

const BRAND_LINE = "the keeper of the hoard";
const OLD_WORD = /hoard/i;

/** A text with every brand line taken out, so only another use of the word is left to find. */
const withoutBrandLine = (text: string): string => text.split(BRAND_LINE).join("");

/** Every string and template text of one source file, with its line number. */
function textsOf(file: string): Array<{ line: number; text: string }> {
  const sf = ts.createSourceFile(file, readFileSync(new URL(file, dir), "utf-8"), ts.ScriptTarget.Latest, true);
  const out: Array<{ line: number; text: string }> = [];
  const visit = (n: ts.Node): void => {
    if (ts.isStringLiteral(n) || ts.isNoSubstitutionTemplateLiteral(n) || ts.isTemplateHead(n) || ts.isTemplateMiddle(n) || ts.isTemplateTail(n)) {
      out.push({ line: sf.getLineAndCharacterOfPosition(n.getStart(sf)).line + 1, text: n.text });
    }
    ts.forEachChild(n, visit);
  };
  visit(sf);
  return out;
}

test("no text the extension's sources ship says hoard", () => {
  assert.ok(SOURCES.includes("copy.ts"), "the walk reaches the copy");
  const found: string[] = [];
  for (const file of SOURCES) {
    for (const t of textsOf(file)) if (OLD_WORD.test(withoutBrandLine(t.text))) found.push(`${file}:${t.line} ${t.text}`);
  }
  assert.deepEqual(found, []);
});

test("the extension's pages say hoard only in the brand line", () => {
  assert.ok(PAGES.includes("popup.html"), "the walk reaches the popup");
  const found: string[] = [];
  for (const page of PAGES) {
    readFileSync(new URL(page, root), "utf-8")
      .split("\n")
      .forEach((line, i) => {
        if (OLD_WORD.test(withoutBrandLine(line))) found.push(`${page}:${i + 1} ${line.trim()}`);
      });
  }
  assert.deepEqual(found, []);
});

test("the popup still carries the brand line", () => {
  assert.ok(readFileSync(new URL("popup.html", root), "utf-8").includes(`<p>${BRAND_LINE}</p>`));
});
