import ts from "typescript";
import { PUBLIC_INSTANCE } from "./publicinstance.ts";

/**
 * A release fact the code depends on (design 2026-11-15-onboarding-trust §0.3, `spec/public-instance.json`): a store
 * build bakes the public instance's `instanceId` and `card0Hash`, which exist only once card 0 is signed at the
 * cut-over. While any baked value is still a `PLACEHOLDER:`, the "andvari" choice cannot pin anything (bakedRoot is
 * null) and a store build MUST refuse to ship.
 *
 * package.mjs (the release packaging step) refuses to package then. The check is not in verify.sh or `--check` on
 * purpose: until the cut-over the tree carries the placeholders, and that is only wrong once it is packaged for release.
 *
 * Returns why this tree cannot be released, or null.
 */
export function publicInstanceReleaseProblem(): string | null {
  const placeholders = Object.entries(PUBLIC_INSTANCE).filter(([, v]) => typeof v === "string" && v.startsWith("PLACEHOLDER:")).map(([k]) => k);
  if (placeholders.length === 0) return null;
  return (
    `the public instance's ${placeholders.join(" and ")} ${placeholders.length === 1 ? "is" : "are"} still a placeholder ` +
    "(src/publicinstance.ts, from spec/public-instance.json): a store build must not ship until card 0 is signed and recorded."
  );
}

/** The mark that opens a placeholder's gloss (U+27E6), written by its code point so this file holds none. */
const WORDING_MARK = String.fromCodePoint(0x27e6);
/** Folders and file names of tests and their helpers: never shipped, never counted. */
const TEST_FOLDERS = new Set(["testing", "journeys", "e2e", "__tests__", "test", "tests", "test-pages", "node_modules"]);
const TEST_FILE = /\.(test|spec|testkit|testserver)\./;
const SCRIPT_FILE = /\.(ts|tsx|js|jsx|mjs|cjs|mts|cts)$/;
/** A page, a style sheet, a resource, a manifest or a note: a line of it that holds the mark is a placeholder. */
const TEXT_FILE = /\.(html|htm|css|txt|json|webmanifest|xml|svg|properties|yml|yaml)$/;
/** The files directly in the extension's folder that build.mjs copies into every package. */
const PACKAGED_ROOT_FILE = /\.(html|css|js|txt)$|^manifest[a-z.]*\.json$/;

/** A line a person reads that still waits for its approved words: its file (from the folder scanned), line and name. */
export interface WordingPlaceholder {
  file: string;
  line: number;
  name: string;
}

/** A file of the folder scanned: its path from that folder, with "/", and its text. */
export interface SourceFile {
  file: string;
  text: string;
}

/** Whether [file] (a path with "/") is neither a test file nor in a test folder. */
function outsideTests(file: string): boolean {
  const parts = file.split("/");
  return !TEST_FILE.test(parts[parts.length - 1]) && !parts.slice(0, -1).some((p) => TEST_FOLDERS.has(p));
}

/** Whether [file] (a path with "/") is a script a build ships: no test file, nothing in a test folder. */
export function isShippedSource(file: string): boolean {
  return SCRIPT_FILE.test(file) && outsideTests(file);
}

/** Whether [file] (a path with "/") is a page, a style sheet, a manifest or a note a build ships, outside the tests. */
export function isShippedText(file: string): boolean {
  return !SCRIPT_FILE.test(file) && TEXT_FILE.test(file) && outsideTests(file);
}

/** Whether [name], a file directly in the extension's folder, is one build.mjs copies into every package. */
export function isPackagedRootFile(name: string): boolean {
  return PACKAGED_ROOT_FILE.test(name);
}

/**
 * The files of the extension's folder that the wording check reads, as paths from that folder with "/": every entry of
 * [srcEntries] (the paths under src) and those of [rootEntries] (the names directly in the folder) that a package carries.
 * package.mjs lists both and keeps the files among them.
 */
export function packagedFiles(srcEntries: readonly string[], rootEntries: readonly string[]): string[] {
  return [...srcEntries.map((f) => `src/${f}`), ...rootEntries.filter(isPackagedRootFile)];
}

/** The name of the innermost declaration that holds [node], or "-". */
function declarationName(node: ts.Node): string {
  for (let n: ts.Node | undefined = node.parent; n !== undefined; n = n.parent) {
    if ((ts.isVariableDeclaration(n) || ts.isFunctionDeclaration(n) || ts.isClassDeclaration(n)) && n.name !== undefined && ts.isIdentifier(n.name)) {
      return n.name.text;
    }
  }
  return "-";
}

/**
 * Every line a person reads in the shipped ones of [sources] (the extension's files, as package.mjs reads them) that still
 * waits for its approved words: in a script, a string, a template or a page's text whose words (escapes read) hold the
 * mark; in a page, a style sheet, a manifest or a note, a line that holds the mark (named "text"). Comments and patterns
 * of a script are not lines; test files are never read. The same rule as the build's checkReleaseWording
 * (gradle/release-wording.gradle.kts) for this folder.
 */
export function releaseWordingPlaceholders(sources: readonly SourceFile[]): WordingPlaceholder[] {
  const out: WordingPlaceholder[] = [];
  const sorted = [...sources].sort((a, b) => (a.file < b.file ? -1 : a.file > b.file ? 1 : 0));
  for (const { file, text } of sorted) {
    if (isShippedText(file)) {
      text.split("\n").forEach((l, n) => {
        if (l.includes(WORDING_MARK)) out.push({ file, line: n + 1, name: "text" });
      });
      continue;
    }
    if (!isShippedSource(file)) continue;
    const sf = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true);
    const found = (node: ts.Node): void => {
      out.push({ file, line: sf.getLineAndCharacterOfPosition(node.getStart(sf)).line + 1, name: declarationName(node) });
    };
    const visit = (node: ts.Node): void => {
      if (ts.isTemplateExpression(node)) {
        if ((node.head.text + node.templateSpans.map((s) => s.literal.text).join("")).includes(WORDING_MARK)) found(node);
        for (const span of node.templateSpans) visit(span.expression);
        return;
      }
      if ((ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node) || ts.isJsxText(node)) && node.text.includes(WORDING_MARK)) found(node);
      ts.forEachChild(node, visit);
    };
    visit(sf);
  }
  return out;
}

/**
 * Why this tree cannot be released while any line a person reads still waits for its approved words (the first 50 named,
 * then the count), or null. package.mjs refuses to package then; not under `--check`, as the tree carries placeholders
 * until the wording tool writes the approved words in.
 */
export function releaseWordingProblem(sources: readonly SourceFile[]): string | null {
  const found = releaseWordingPlaceholders(sources);
  if (found.length === 0) return null;
  const more = found.length > 50 ? `\n  ... and ${found.length - 50} more, ${found.length} in all` : "";
  return (
    `${found.length} line(s) a person reads still wait for their approved words: a store build must not ship while the source ` +
    "holds one, and the wording tool writes the approved words in:\n" +
    found.slice(0, 50).map((p) => `  ${p.file}:${p.line} ${p.name}`).join("\n") +
    more
  );
}
