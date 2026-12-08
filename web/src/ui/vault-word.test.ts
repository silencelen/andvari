// The web vault calls what a person keeps "your vault" in every line it shows; "hoard" stays only in the brand line
// ("the keeper of the hoard") wherever the brand is drawn. This reads the words that ship: every text in the app's
// modules (string, template and JSX texts, not names or comments, which the build drops or a person never reads) and
// the page the browser loads first.
import { readdirSync, readFileSync, statSync } from "node:fs";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import ts from "typescript";
import { describe, expect, it } from "vitest";

const web = join(dirname(fileURLToPath(import.meta.url)), "..", "..");
const src = join(web, "src");

const BRAND_LINE = "the keeper of the hoard";
const OLD_WORD = /hoard/i;

/** A text with every brand line taken out, so only another use of the word is left to find. */
const withoutBrandLine = (text: string): string => text.split(BRAND_LINE).join("");

/** The app's modules under web/src: tests, test kits, the journeys and the browser runs aside. */
function modules(): string[] {
  const out: string[] = [];
  const walk = (d: string): void => {
    for (const e of readdirSync(d)) {
      const p = join(d, e);
      if (statSync(p).isDirectory()) walk(p);
      else out.push(relative(src, p).split("\\").join("/"));
    }
  };
  walk(src);
  return out
    .filter((r) => /\.(ts|tsx)$/.test(r) && !/\.test\.tsx?$|\.testkit\.tsx?$/.test(r) && !r.startsWith("journeys/") && !r.startsWith("e2e/"))
    .sort();
}

/** Every string, template and JSX text of one module, with its line number. */
function textsOf(rel: string): Array<{ line: number; text: string }> {
  const kind = rel.endsWith(".tsx") ? ts.ScriptKind.TSX : ts.ScriptKind.TS;
  const sf = ts.createSourceFile(rel, readFileSync(join(src, rel), "utf8"), ts.ScriptTarget.Latest, true, kind);
  const out: Array<{ line: number; text: string }> = [];
  const visit = (n: ts.Node): void => {
    if (ts.isStringLiteral(n) || ts.isNoSubstitutionTemplateLiteral(n) || ts.isTemplateHead(n) || ts.isTemplateMiddle(n) || ts.isTemplateTail(n) || ts.isJsxText(n)) {
      out.push({ line: sf.getLineAndCharacterOfPosition(n.getStart(sf)).line + 1, text: n.text });
    }
    ts.forEachChild(n, visit);
  };
  visit(sf);
  return out;
}

describe("the web vault says your vault, not the hoard", () => {
  // The walk parses every app module: about 2 s alone, up to about 9 s beside the whole suite, so its own budget is
  // well above that rather than the 5 s default.
  it("no text of the app's modules says hoard", () => {
    const mods = modules();
    expect(mods).toContain("ui/Vault.tsx");
    const found: string[] = [];
    for (const rel of mods) {
      for (const t of textsOf(rel)) if (OLD_WORD.test(withoutBrandLine(t.text))) found.push(`${rel}:${t.line} ${t.text.trim()}`);
    }
    expect(found).toEqual([]);
  }, 60_000);

  it("the page the browser loads first says hoard nowhere but the brand line", () => {
    const found: string[] = [];
    readFileSync(join(web, "index.html"), "utf8")
      .split("\n")
      .forEach((line, i) => {
        if (OLD_WORD.test(withoutBrandLine(line))) found.push(`index.html:${i + 1} ${line.trim()}`);
      });
    expect(found).toEqual([]);
  });
});
