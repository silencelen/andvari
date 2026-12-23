// node --test. In-page Save where the engine has no IntersectionObserver v2, the content half: a capture the
// worker lost in a stop of the background is never silent on the page.
// On a wake the worker tells the content script { type: "toolbarCaptureNotKept", kind }. Where a toolbar line is drawn,
// the page replaces it with the approved not-kept line for that kind, shown with only the ghost Not now, through
// content-ui.ts; where none is drawn, it draws nothing.
// content.ts and content-ui.ts touch `document` and do not run under node, so, as inpagesave.pins.test.ts does, these
// pin the source's structure, not its exact code: which function draws the line is found by where the approved names
// are used, and from the message's handler by what it calls.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

/** The approved page not-kept lines, by name: [login, card]. */
const NOT_KEPT_LINES = ["TOOLBAR_LOGIN_NOT_KEPT_LINE", "TOOLBAR_CARD_NOT_KEPT_LINE"] as const;
/** The worker's message to the content script. */
const MESSAGE = "toolbarCaptureNotKept";

const read = (file: string): string => readFileSync(new URL(file, import.meta.url), "utf-8");
const cu = read("./content-ui.ts");
const ct = read("./content.ts");

/** Code lines only: the comments are free to name what they forbid. */
function code(s: string): string {
  return s
    .split("\n")
    .filter((l) => !l.trim().startsWith("//") && !l.trim().startsWith("*") && !l.trim().startsWith("/*"))
    .join("\n");
}

/** Whether [at] in [src] is on a code line (not a comment line). */
function onCodeLine(src: string, at: number): boolean {
  const line = src.slice(src.lastIndexOf("\n", at) + 1, at).trim();
  return !line.startsWith("//") && !line.startsWith("*") && !line.startsWith("/*");
}

/** The first match of [re] (global) in [src] on a code line, from [from] on; -1 if none. */
function firstInCode(src: string, re: RegExp, from = 0): number {
  for (const m of src.matchAll(re)) if (m.index >= from && onCodeLine(src, m.index)) return m.index;
  return -1;
}

/** A top-level declaration: a function, to its closing brace at the start of a line; or a const or let, to the first
 *  `;` that ends a line. */
interface Decl {
  name: string;
  kind: "function" | "value";
  exported: boolean;
  at: number;
  end: number;
  body: string;
}
function decls(src: string): Decl[] {
  const out: Decl[] = [];
  for (const m of src.matchAll(/^(export )?(?:async )?function\s*\*?\s*(\w+)\s*[(<]/gm)) {
    const end = src.indexOf("\n}\n", m.index);
    if (end > m.index) out.push({ name: m[2]!, kind: "function", exported: m[1] !== undefined, at: m.index, end: end + 2, body: code(src.slice(m.index, end + 2)) });
  }
  for (const m of src.matchAll(/^(export )?(?:const|let)\s+(\w+)\b/gm)) {
    const end = src.indexOf(";\n", m.index);
    if (end > m.index) out.push({ name: m[2]!, kind: "value", exported: m[1] !== undefined, at: m.index, end: end + 1, body: code(src.slice(m.index, end + 1)) });
  }
  return out;
}
const cuDecls = decls(cu);
const ctDecls = decls(ct);
const names = (name: string): RegExp => new RegExp(`\\b${name}\\b`);
const calls = (body: string, name: string): boolean => new RegExp(`\\b${name}\\s*\\(`).test(body);

/** The top-level declaration of [ds] that holds [at]. */
function enclosing(ds: Decl[], at: number): Decl | undefined {
  return ds.filter((d) => d.at <= at && at < d.end).sort((a, b) => b.at - a.at)[0];
}

/** A function that builds the banner shell: a banner drawer. */
const drawsBanner = (d: Decl): boolean => d.kind === "function" && d.body.includes("bannerShell(");

/** The content-ui.ts functions that draw the banner saying T.[name]: the declaration that uses it, if it builds the
 *  shell, or else the nearest functions that reach it (a word chooser, a table of lines) and build the shell. */
function drawersOf(name: string): Decl[] {
  const at = firstInCode(cu, new RegExp(`\\bT\\.${name}\\b`, "g"));
  assert.ok(at > -1, `content-ui.ts names the approved ${name} (T.${name}) in code`);
  const home = enclosing(cuDecls, at);
  assert.ok(home !== undefined, `T.${name} is used inside a top-level declaration of content-ui.ts`);
  let frontier: Decl[] = [home];
  const seen = new Set<string>([home.name]);
  for (let depth = 0; depth < 4 && frontier.length > 0; depth++) {
    const drawers = frontier.filter(drawsBanner);
    if (drawers.length > 0) return drawers;
    frontier = cuDecls.filter((d) => !seen.has(d.name) && frontier.some((f) => names(f.name).test(d.body)));
    for (const d of frontier) seen.add(d.name);
  }
  assert.fail(`no banner (bannerShell) draws T.${name}: it is used in ${home.name}, which no banner drawer reaches`);
}

/** content.ts's handling of the message: from the line that tests its type to the next message type tested. */
function handler(): string {
  const listen = ct.indexOf("chrome.runtime.onMessage.addListener(");
  assert.ok(listen > -1, "content.ts listens for the worker's messages");
  const at = firstInCode(ct, new RegExp(`(?:\\.type\\s*===\\s*|case\\s+)["']${MESSAGE}["']`, "g"), listen);
  assert.ok(at > -1, `content.ts's message listener tests for { type: "${MESSAGE}" }`);
  const start = ct.lastIndexOf("\n", at) + 1;
  const next = firstInCode(ct, /(?:\.type\s*===\s*|case\s+)["']\w+["']/g, at + MESSAGE.length);
  return code(ct.slice(start, next > at ? Math.min(next, at + 1200) : at + 1200));
}

/** The content.ts functions [text] reaches through calls, [depth] levels deep, with [text] itself first. */
function reachedFrom(text: string, depth = 3): string[] {
  const out = [text];
  const seen = new Set<string>();
  let frontier = [text];
  for (let i = 0; i < depth; i++) {
    const next = ctDecls.filter((d) => d.kind === "function" && !seen.has(d.name) && frontier.some((t) => calls(t, d.name)));
    for (const d of next) seen.add(d.name);
    frontier = next.map((d) => d.body);
    out.push(...frontier);
  }
  return out;
}

/** content.ts's imports from content-ui.ts. */
function contentUiImports(): string {
  const end = ct.indexOf('} from "./content-ui"');
  assert.ok(end > -1, "content.ts imports content-ui.ts");
  return ct.slice(ct.lastIndexOf("import", end), end);
}

/** The early return of a guard: an `if` whose body is the return itself. */
const EARLY_RETURN = /if\s*\([^;{}]*\)\s*\{?\s*return\b/;

test(`content.ts's message listener takes { type: "${MESSAGE}", kind }`, () => {
  assert.match(handler(), /\bkind\b/, "the handling reads the message's kind (login or card)");
});

test(`content-ui.ts names the page not-kept lines by their approved names (${NOT_KEPT_LINES.join(", ")}), and content.ts names neither`, () => {
  for (const name of NOT_KEPT_LINES) {
    assert.ok(names(`T\\.${name}`).test(code(cu)), `content-ui.ts draws T.${name}`);
    assert.ok(!names(name).test(code(ct)), `content.ts does not name ${name}: the line is drawn through content-ui.ts`);
  }
});

test("each not-kept line is a toolbar banner with only the ghost Not now: no primary press, ungated, a real click, announced", () => {
  for (const name of NOT_KEPT_LINES) {
    for (const d of drawersOf(name)) {
      const b = d.body;
      assert.ok(d.exported, `${d.name}, which draws T.${name}, is exported, for content.ts to call`);
      assert.ok(!b.includes("offerBanner("), `${d.name}: not the offer banner, which builds the primary press`);
      assert.ok(!b.includes('"primary"') && !/className\s*=\s*["'`][^"'`]*\bprimary\b/.test(b), `${d.name}: no primary press is built`);
      assert.ok(b.includes('"ghost"'), `${d.name}: the ghost button`);
      assert.ok(b.includes("T.NOT_NOW"), `${d.name}: labelled Not now`);
      assert.ok(!b.includes("activationAllowed"), `${d.name}: Not now is never gated, and nothing else is pressable`);
      assert.ok(b.includes("isTrusted"), `${d.name}: Not now answers a real click only`);
      assert.ok(b.includes("announceLive("), `${d.name}: announced through the live region, as the toolbar line it replaces is`);
    }
  }
});

test(`content.ts's handling of ${MESSAGE} draws the not-kept line through content-ui.ts's banner`, () => {
  const reach = reachedFrom(handler());
  const imports = contentUiImports();
  for (const name of NOT_KEPT_LINES) {
    const drawers = drawersOf(name).filter((d) => names(d.name).test(imports));
    assert.ok(drawers.length > 0, `content.ts imports the banner that draws T.${name}`);
    assert.ok(
      reach.some((t) => drawers.some((d) => calls(t, d.name))),
      `the handling of ${MESSAGE} calls ${drawers.map((d) => d.name).join(" or ")}, which draws T.${name}`,
    );
  }
});

test(`where no toolbar line is drawn, ${MESSAGE} draws nothing: a guard returns before the banner is built`, () => {
  const reach = reachedFrom(handler());
  for (const name of NOT_KEPT_LINES) {
    const drawers = drawersOf(name);
    // The guard stands in content.ts before the call of the drawer, or in the drawer before its shell is built.
    const beforeCall = reach.some((t) => drawers.some((d) => {
      const m = new RegExp(`\\b${d.name}\\s*\\(`).exec(t);
      return m !== null && EARLY_RETURN.test(t.slice(0, m.index));
    }));
    const beforeShell = drawers.some((d) => EARLY_RETURN.test(d.body.slice(0, d.body.indexOf("bannerShell("))));
    assert.ok(beforeCall || beforeShell, `an early return guards the drawing of T.${name}, where no toolbar line is drawn`);
  }
});
