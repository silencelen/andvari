// node --test. A store package refuses while any line a person reads in the extension still waits for its approved
// words: a string, a template or a page's text in a shipped source that holds the mark. Test files never count.
import { strict as assert } from "node:assert";
import { readdirSync, readFileSync, statSync } from "node:fs";
import { sep } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { isPackagedRootFile, isShippedSource, isShippedText, packagedFiles, releaseWordingPlaceholders, releaseWordingProblem } from "./releasegate.ts";

const MARK = String.fromCodePoint(0x27e6);
const END = String.fromCodePoint(0x27e7);

test("a marked constant in a shipped source is found, by file, line and name, in every form", () => {
  const text = [
    `/** A doc comment that holds ${MARK} is no line. */`,
    `export const DONE = "Words.";`,
    `export const MARKED = "${MARK}gloss${END}";`,
    `export const SPREAD =`,
    `  "${MARK}gloss over lines${END}";`,
    "export const TEMPLATED = `" + MARK + "gloss for ${\"{0}\"}" + END + "`;",
    `const QUOTES = /["'\`]/g; // a pattern with quotes in it`,
    `export const AFTER_PATTERN = '${MARK}after a pattern${END}';`,
    `export const ESCAPED = "\\u27E6by its escape\\u27E7";`,
    `export function strip(s: string): string { return s.replace(/${MARK}|${END}/g, "").replace(QUOTES, ""); }`,
    "",
  ].join("\n");
  const found = releaseWordingPlaceholders([{ file: "errors.ts", text }]).map((p) => `${p.file}:${p.line} ${p.name}`);
  assert.deepEqual(found, ["errors.ts:3 MARKED", "errors.ts:5 SPREAD", "errors.ts:6 TEMPLATED", "errors.ts:8 AFTER_PATTERN", "errors.ts:9 ESCAPED"]);
  const problem = releaseWordingProblem([{ file: "errors.ts", text }]);
  assert.ok(problem !== null);
  assert.match(problem, /^5 line\(s\) a person reads/);
  assert.ok(problem.includes("errors.ts:3 MARKED"));
});

test("test files and test folders are never counted", () => {
  const marked = (name: string) => `export const ${name} = "${MARK}t${END}";\n`;
  const sources = [
    { file: "copy.test.ts", text: marked("IN_TEST") },
    { file: "popup.harness.test.ts", text: marked("IN_HARNESS") },
    { file: "publicinstance.testserver.ts", text: marked("IN_TESTSERVER") },
    { file: "testing/kit.ts", text: marked("IN_KIT") },
    { file: "testing/released-wording.json", text: `{"a": "${MARK}t${END}"}\n` },
    { file: "copy.ts", text: `export const DONE = "Words.";\n` },
  ];
  assert.deepEqual(releaseWordingPlaceholders(sources), []);
  assert.equal(releaseWordingProblem(sources), null);
  assert.ok(isShippedSource("copy.ts") && isShippedSource("ui/view.tsx"));
  assert.ok(!isShippedSource("copy.test.ts") && !isShippedSource("testing/kit.ts") && !isShippedSource("styles.css"));
});

test("a clean folder passes", () => {
  assert.equal(releaseWordingProblem([{ file: "copy.ts", text: `export const DONE = "Words.";\nexport const OTHER = \`Words for \${"x"}.\`;\n` }]), null);
  assert.equal(releaseWordingProblem([]), null);
});

test("the refusal names the first 50 and then the count", () => {
  const lines = Array.from({ length: 53 }, (_, n) => `export const LINE_${n} = "${MARK}gloss ${n}${END}";`);
  const problem = releaseWordingProblem([{ file: "copy.ts", text: lines.join("\n") + "\n" }]);
  assert.ok(problem !== null);
  assert.ok(problem.includes("copy.ts:50 LINE_49"));
  assert.ok(!problem.includes("LINE_50"));
  assert.ok(problem.includes("3 more, 53 in all"));
});

test("a page, a style sheet, a note and a manifest that ship count line by line; test pages and comments do not", () => {
  const marked = `${MARK}gloss${END}`;
  const sources = [
    { file: "popup.html", text: `<!doctype html>\n<p>${marked}</p>\n` },
    { file: "popup.css", text: `.gap::after { content: "${marked}"; }\n` },
    { file: "INSTALL.txt", text: `Words.\n${marked}\n` },
    { file: "manifest.firefox.json", text: `{ "description": "${marked}" }\n` },
    { file: "theme-boot.js", text: `// ${MARK} in a comment is no line\nconst THEME = "dark";\n` },
    { file: "src/testing/page.html", text: `<p>${marked}</p>\n` },
    { file: "src/view.test.html", text: `<p>${marked}</p>\n` },
    { file: "test-pages/login.html", text: `<p>${marked}</p>\n` },
    { file: "src/options.html", text: "<p>Words.</p>\n" },
  ];
  const found = releaseWordingPlaceholders(sources).map((p) => `${p.file}:${p.line} ${p.name}`);
  assert.deepEqual(found, ["INSTALL.txt:2 text", "manifest.firefox.json:1 text", "popup.css:1 text", "popup.html:2 text"]);
  assert.ok(isShippedText("popup.html") && isShippedText("src/ui/panel.css") && !isShippedText("copy.ts"));
  assert.ok(!isShippedText("src/view.test.html") && !isShippedText("test-pages/login.html") && !isShippedText("src/testing/page.html"));
});

test("every file of the extension's folder that the build copies into a package is read; its build files are not", () => {
  const root = fileURLToPath(new URL("../", import.meta.url));
  const build = readFileSync(root + "build.mjs", "utf8");
  const named = [...build.matchAll(/(?:cpSync|readFileSync)\("([^"/]+)"/g), ...build.matchAll(/"(manifest[a-z.]*\.json)"/g)].map((m) => m[1]);
  const copied = [...new Set(named)].filter((f) => readdirSync(root).includes(f) && statSync(root + f).isFile());
  assert.ok(copied.includes("popup.html") && copied.includes("manifest.safari.json") && copied.length >= 8, copied.join(", "));
  for (const f of copied) assert.ok(isPackagedRootFile(f), f);
  for (const f of ["package.json", "package-lock.json", "tsconfig.json", "build.mjs", "package.mjs", "README.md", "osv-scanner.toml"]) {
    assert.ok(!isPackagedRootFile(f), f);
  }
});

test("this extension's own sources are read the way package.mjs reads them", () => {
  const root = fileURLToPath(new URL("../", import.meta.url));
  const sources = packagedFiles(
    readdirSync(root + "src", { recursive: true }).map((f) => String(f).split(sep).join("/")),
    readdirSync(root),
  )
    .filter((f) => statSync(root + f).isFile())
    .map((file) => ({ file, text: readFileSync(root + file, "utf8") }));
  // Every placeholder found lies in a shipped file, this file (a test) is among those read and left out, and the pages
  // and the manifest of the folder are read too.
  assert.ok(sources.some((s) => s.file === "src/releasegate.test.ts"));
  assert.ok(sources.some((s) => s.file === "popup.html") && sources.some((s) => s.file === "manifest.json"));
  assert.ok(!sources.some((s) => s.file === "package.json" || s.file.startsWith("test-pages/")));
  for (const p of releaseWordingPlaceholders(sources)) assert.ok(isShippedSource(p.file) || isShippedText(p.file), p.file);
});
