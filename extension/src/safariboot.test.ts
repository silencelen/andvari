import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";

const file = (f: string) => readFileSync(new URL(`../${f}`, import.meta.url), "utf8");

/** A background-page global with a storage.local that keeps what it is given, and a real event target. */
function page() {
  const kept: Record<string, unknown> = {};
  const target = new EventTarget();
  const self: Record<string, unknown> = {
    addEventListener: target.addEventListener.bind(target),
    chrome: {
      storage: {
        local: {
          set: (items: Record<string, unknown>) => { Object.assign(kept, JSON.parse(JSON.stringify(items))); return Promise.resolve(); },
          get: (keys: string[], cb: (got: Record<string, unknown>) => void) => cb(Object.fromEntries(keys.map((k) => [k, kept[k]]))),
        },
      },
    },
  };
  self.self = self;
  return { kept, target, self };
}

test("the boot script marks the load, records what the page throws, and marks the end of the load", () => {
  const { kept, target, self } = page();
  vm.runInNewContext(file("safari-boot.js"), self);
  assert.equal(typeof kept["diag.backgroundLoadedAt"], "string");
  assert.equal(kept["diag.backgroundReadyAt"], null);
  assert.deepEqual(kept["diag.backgroundErrors"], []);

  const boom = new Error("chrome.action.setBadgeTextColor is not a function");
  target.dispatchEvent(Object.assign(new Event("error"), { message: boom.message, filename: "background.js", lineno: 7, colno: 3, error: boom }));
  target.dispatchEvent(Object.assign(new Event("unhandledrejection"), { reason: new Error("later") }));
  (self.__andvariBootRecord as (l: string, e: unknown) => void)("alarms.onAlarm", new TypeError("undefined is not an object"));
  const errors = kept["diag.backgroundErrors"] as { kind: string; message: string; where: string | null; stack: string | null }[];
  assert.deepEqual(errors.map((e) => e.kind), ["error", "unhandledrejection", "guarded: alarms.onAlarm"]);
  assert.equal(errors[0]!.message, boom.message);
  assert.equal(errors[0]!.where, "background.js:7:3");
  assert.ok(errors[0]!.stack?.includes("setBadgeTextColor"));

  (self.__andvariBootReady as () => void)();
  assert.equal(typeof kept["diag.backgroundReadyAt"], "string");

  for (let i = 0; i < 10; i++) target.dispatchEvent(Object.assign(new Event("error"), { message: `echo ${i}` }));
  assert.equal((kept["diag.backgroundErrors"] as unknown[]).length, 5, "bounded");
});

test("the boot script survives a page with no storage, and the reader hands back what was recorded", async () => {
  const bare: Record<string, unknown> = { addEventListener: () => {} };
  bare.self = bare;
  vm.runInNewContext(file("safari-boot.js"), bare); // must not throw: it is the first script of the page

  const { self } = page();
  vm.runInNewContext(file("safari-boot.js"), self);
  vm.runInNewContext(file("safari-diag.js"), self);
  const got = await (self.__andvariBackgroundDiag as () => Promise<Record<string, unknown>>)();
  assert.equal(typeof got["diag.backgroundLoadedAt"], "string");
});

test("the Safari background is classic scripts with the boot script first; the other manifests are unchanged", () => {
  const safari = JSON.parse(file("manifest.safari.json")) as { background: Record<string, unknown> };
  assert.deepEqual(safari.background, { scripts: ["safari-boot.js", "background.js"], persistent: false });
  const build = file("build.mjs");
  assert.match(build, /format: target === "safari" \? "iife" : "esm"/);
  assert.match(build, /cpSync\("safari-boot\.js", "dist\/safari-boot\.js"\)/);
  assert.equal((JSON.parse(file("manifest.json")) as { background: unknown }).background && true, true);
  assert.ok(!file("manifest.json").includes("safari-boot.js") && !file("manifest.firefox.json").includes("safari-boot.js"));
});

test("every top-level listener registration in the worker stands alone", () => {
  const bg = readFileSync(new URL("./background.ts", import.meta.url), "utf8");
  const bare = bg.split("\n").filter((l) => /^(void )?chrome\.[A-Za-z.]+\.(addListener|setBadge\w+)\(/.test(l));
  assert.deepEqual(bare, [], "a registration outside atLoad ends the whole page on an engine that lacks the API");
  assert.ok(bg.trimEnd().endsWith("__andvariBootReady?.();"), "the last statement marks the end of the load");
  assert.match(bg, /type: BUILD_TARGET === "safari" \? "classic" : "module"/);
});

// The popup on iPhone sat against the left edge with an empty band on the right: the desktop popup's fixed 360 px
// column inside a sheet as wide as the screen.
test("the Safari popup fills the sheet: no fixed pixel width on its root, centred when the sheet is wider, and only in that build", () => {
  const css = file("popup.safari.css").replace(/\/\*[\s\S]*?\*\//g, "");
  const rule = (selector: string): string => new RegExp(`(?:^|})\\s*${selector}\\s*\\{([^}]*)\\}`).exec(css)?.[1] ?? "";
  for (const selector of ["html", "body"]) {
    const body = rule(selector);
    assert.match(body, /(?:^|;)\s*width:\s*100%/, `${selector} is as wide as the sheet`);
    assert.ok(!/(?:^|;|\s)(?:min-|max-)?width:\s*\d+(?:\.\d+)?px/.test(body), `${selector} has no pixel width`);
    assert.match(body, /overflow-x:\s*hidden/, `${selector} cannot scroll sideways`);
  }
  const body = rule("body");
  assert.match(body, /margin-left:\s*auto/);
  assert.match(body, /margin-right:\s*auto/);
  assert.match(body, /padding-left:\s*env\(safe-area-inset-left/);
  assert.match(body, /padding-right:\s*env\(safe-area-inset-right/);
  // Full height: a flex column as tall as the sheet at every detent, the scroll region (the notices and the open view)
  // growing and scrolling as one, and the bottom bar pinned to the bottom.
  const rules = [...css.matchAll(/([^{}]+)\{([^}]*)\}/g)].map((m) => ({ selector: m[1]!.replace(/\s+/g, " ").trim(), body: m[2]! }));
  const all = (selector: string): string => rules.filter((r) => r.selector.split(",").map((x) => x.trim()).includes(selector)).map((r) => r.body).join(";");
  assert.match(all("body"), /display:\s*flex/);
  assert.match(all("body"), /flex-direction:\s*column/);
  assert.match(all("body"), /height:\s*100dvh/);
  assert.match(all("body"), /height:\s*-webkit-fill-available/);
  assert.match(all("body"), /overflow:\s*hidden/, "the page itself does not scroll");
  assert.match(all("body"), /padding-bottom:\s*env\(safe-area-inset-bottom/);
  assert.match(all("body:has(> .pop-head) > .pop-scroll"), /flex:\s*1 1 auto/);
  assert.match(all("body:has(> .pop-head) > .pop-scroll"), /min-height:\s*0/);
  assert.match(all("body:has(> .pop-head) > .pop-scroll"), /overflow-y:\s*auto/);
  assert.match(all("body > .pop-foot"), /margin-top:\s*auto/);
  // The markup this relies on: the scroll region and the footer are direct children of body, the open view sits in
  // the region, and the list grows inside the open view rather than scrolling on its own.
  const html = file("popup.html");
  assert.match(html, /\n    <div class="pop-scroll">\n[\s\S]*\n    <section id="unlocked" class="unlocked" hidden>/);
  assert.match(html, /\n    <footer class="pop-foot">/);
  assert.match(file("popup.css"), /\.vault-scroll \{ flex: none; \}/);
  // Linked after popup.css so it wins, with a viewport, and only when the target is Safari.
  const build = file("build.mjs");
  assert.match(build, /if \(target === "safari"\) \{[\s\S]*?width=device-width, initial-scale=1, viewport-fit=cover[\s\S]*?popup\.safari\.css[\s\S]*?\} else \{\s*cpSync\("popup\.html", "dist\/popup\.html"\);/);
  assert.ok(!file("popup.html").includes("popup.safari.css"), "the desktop popup's page is untouched");
  assert.match(file("popup.css"), /html \{ width: 360px; \}/, "the desktop popup keeps its fixed column");
});

// A rule in the Safari sheet that weighs less than the popup.css rule it means to replace is dead, however late it
// comes. Read the declaration that actually wins on the scroll region, by specificity and then by source order, from
// the sheets in the order each build links them.
type Decl = { value: string; important: boolean };
type Rule = { selectors: string[]; decls: Map<string, Decl> };
type El = { tag: string; classes: string[]; id?: string; hidden?: boolean; parent?: El; children: El[] };

/** The style rules of a sheet in source order; the rules inside an @media or @supports block count where they stand. */
function sheetRules(css: string): Rule[] {
  const text = css.replace(/\/\*[\s\S]*?\*\//g, "");
  const out: Rule[] = [];
  let i = 0;
  for (let guard = 0; guard < 10_000 && i < text.length; guard++) {
    const open = text.indexOf("{", i);
    if (open < 0) break;
    const prelude = text.slice(i, open).trim();
    if (prelude.startsWith("@")) {
      let depth = 1;
      let j = open + 1;
      for (; j < text.length && depth > 0; j++) depth += text[j] === "{" ? 1 : text[j] === "}" ? -1 : 0;
      out.push(...sheetRules(text.slice(open + 1, j - 1)));
      i = j;
      continue;
    }
    const close = text.indexOf("}", open);
    const decls = new Map<string, Decl>();
    for (const d of text.slice(open + 1, close).split(";")) {
      const colon = d.indexOf(":");
      if (colon < 0) continue;
      const raw = d.slice(colon + 1).trim();
      const important = /!\s*important$/.test(raw);
      decls.set(d.slice(0, colon).trim(), { value: raw.replace(/!\s*important$/, "").trim(), important });
    }
    out.push({ selectors: splitTop(prelude, ","), decls });
    i = close + 1;
  }
  return out;
}

/** Splits at a character that stands outside any parentheses or brackets. */
function splitTop(s: string, at: string): string[] {
  const parts: string[] = [];
  let depth = 0;
  let cur = "";
  for (const ch of s) {
    if (ch === "(" || ch === "[") depth++;
    if (ch === ")" || ch === "]") depth--;
    if (ch === at && depth === 0) { parts.push(cur.trim()); cur = ""; } else cur += ch;
  }
  parts.push(cur.trim());
  return parts.filter((p) => p !== "");
}

/** The end of the parenthesised or bracketed group that opens at `start`. */
function groupEnd(s: string, start: number): number {
  let depth = 0;
  for (let j = start; j < s.length; j++) {
    if (s[j] === "(" || s[j] === "[") depth++;
    if (s[j] === ")" || s[j] === "]") depth--;
    if (depth === 0) return j;
  }
  return s.length - 1;
}

/** Specificity as [ids, classes + attributes + pseudo-classes, types], for the selector forms these sheets use. */
function specificity(selector: string): [number, number, number] {
  const sum = (x: number[], y: number[]): [number, number, number] => [x[0]! + y[0]!, x[1]! + y[1]!, x[2]! + y[2]!];
  const most = (list: string): [number, number, number] =>
    splitTop(list.replace(/^\s*[>+~]\s*/, ""), ",").map(specificity).reduce((a, b) => (cmp(a, b) >= 0 ? a : b), [0, 0, 0]);
  let s: [number, number, number] = [0, 0, 0];
  for (let i = 0; i < selector.length; ) {
    const ch = selector[i]!;
    const word = /^-?[A-Za-z_][\w-]*/.exec(selector.slice(i + (ch === "#" || ch === "." ? 1 : 0)))?.[0] ?? "";
    if (ch === "#") { s = sum(s, [1, 0, 0]); i += 1 + word.length; }
    else if (ch === ".") { s = sum(s, [0, 1, 0]); i += 1 + word.length; }
    else if (ch === "[") { s = sum(s, [0, 1, 0]); i = groupEnd(selector, i) + 1; }
    else if (selector.startsWith("::", i)) { s = sum(s, [0, 0, 1]); i += 2 + (/^[\w-]*/.exec(selector.slice(i + 2))?.[0].length ?? 0); }
    else if (ch === ":") {
      const name = /^[\w-]*/.exec(selector.slice(i + 1))![0];
      i += 1 + name.length;
      if (selector[i] === "(") {
        const end = groupEnd(selector, i);
        const arg = selector.slice(i + 1, end);
        if (name === "has" || name === "not" || name === "is") s = sum(s, most(arg));
        else if (name !== "where") s = sum(s, [0, 1, 0]);
        i = end + 1;
      } else s = sum(s, [0, 1, 0]);
    } else if (/[A-Za-z]/.test(ch)) { s = sum(s, [0, 0, 1]); i += /^[\w-]*/.exec(selector.slice(i))![0].length; }
    else i++;
  }
  return s;
}

function cmp(a: number[], b: number[]): number {
  for (let k = 0; k < 3; k++) if (a[k] !== b[k]) return a[k]! - b[k]!;
  return 0;
}

/** Whether one compound selector (no combinator) holds for an element of the model. */
function compoundHolds(compound: string, el: El): boolean {
  for (let i = 0; i < compound.length; ) {
    const ch = compound[i]!;
    if (ch === "*") { i++; continue; }
    if (ch === "#" || ch === ".") {
      const word = /^-?[A-Za-z_][\w-]*/.exec(compound.slice(i + 1))?.[0] ?? "";
      if (ch === "#" ? el.id !== word : !el.classes.includes(word)) return false;
      i += 1 + word.length;
    } else if (ch === "[") {
      const end = groupEnd(compound, i);
      if (compound.slice(i + 1, end).trim() !== "hidden" || !el.hidden) return false;
      i = end + 1;
    } else if (ch === ":") {
      if (compound.startsWith("::", i)) return false; // a pseudo-element is never the region itself
      const name = /^[\w-]*/.exec(compound.slice(i + 1))![0];
      i += 1 + name.length;
      if (compound[i] !== "(") return false; // a state (hover, focus, ...) the page does not start in
      const end = groupEnd(compound, i);
      const arg = compound.slice(i + 1, end);
      i = end + 1;
      if (name === "has") {
        const holds = splitTop(arg, ",").some((rel) => {
          const child = /^\s*>/.test(rel);
          const inner = rel.replace(/^\s*>\s*/, "");
          const pool = child ? el.children : descendants(el);
          return pool.some((c) => selectorHolds(inner, c));
        });
        if (!holds) return false;
      } else if (name === "not") {
        if (splitTop(arg, ",").some((x) => selectorHolds(x, el))) return false;
      } else if (name === "is" || name === "where") {
        if (!splitTop(arg, ",").some((x) => selectorHolds(x, el))) return false;
      } else return false;
    } else {
      const tag = /^[\w-]+/.exec(compound.slice(i))?.[0] ?? "";
      if (tag === "" || tag !== el.tag) return false;
      i += tag.length;
    }
  }
  return true;
}

function descendants(el: El): El[] {
  return el.children.flatMap((c) => [c, ...descendants(c)]);
}

/** Whether a complex selector (compounds joined by descendant, child or sibling combinators) holds for an element. */
function selectorHolds(selector: string, el: El): boolean {
  const parts: string[] = [];
  let cur = "";
  let depth = 0;
  for (const ch of selector.trim()) {
    if (ch === "(" || ch === "[") depth++;
    if (ch === ")" || ch === "]") depth--;
    if (depth === 0 && (ch === ">" || ch === "+" || ch === "~" || ch === " ")) {
      if (cur.trim() !== "") parts.push(cur.trim());
      cur = "";
      if (ch !== " ") parts.push(ch);
      else if (parts.length > 0 && !/^[>+~ ]$/.test(parts[parts.length - 1]!)) parts.push(" ");
    } else cur += ch;
  }
  if (cur.trim() !== "") parts.push(cur.trim());
  const tokens = parts.filter((p, k) => !(p === " " && /^[>+~]$/.test(parts[k + 1] ?? "")));
  const at = (k: number, e: El | undefined): boolean => {
    if (!e || !compoundHolds(tokens[k]!, e)) return false;
    if (k === 0) return true;
    const comb = tokens[k - 1]!;
    const siblings = e.parent ? e.parent.children.slice(0, e.parent.children.indexOf(e)) : [];
    if (comb === ">") return at(k - 2, e.parent);
    if (comb === "+") return at(k - 2, siblings[siblings.length - 1]);
    if (comb === "~") return siblings.some((s) => at(k - 2, s));
    for (let p = e.parent; p; p = p.parent) if (at(k - 2, p)) return true;
    return false;
  };
  return at(tokens.length - 1, el);
}

/** The popup page's outer frame as popup.html builds it, with every notice and the message strip hidden. */
function popupFrame(): { region: El; foot: El } {
  const html: El = { tag: "html", classes: [], children: [] };
  const body: El = { tag: "body", classes: [], parent: html, children: [] };
  html.children.push(body);
  const kid = (tag: string, classes: string[], id?: string, hidden?: boolean): El => {
    const e: El = { tag, classes, id, hidden, parent: body, children: [] };
    body.children.push(e);
    return e;
  };
  kid("header", ["pop-head"]);
  const region = kid("div", ["pop-scroll"]);
  kid("div", ["msg"], "msg", true);
  kid("span", ["visually-hidden"], "copy-live");
  const foot = kid("footer", ["pop-foot"]);
  return { region, foot };
}

/** The value each property finally takes on an element from the sheets in link order, with flex split in three. */
function winning(sheets: string[], el: El): Map<string, string> {
  const longhands = (value: string): [string, string, string] => {
    if (value === "none") return ["0", "0", "auto"];
    if (value === "auto") return ["1", "1", "auto"];
    if (value === "initial") return ["0", "1", "auto"];
    const t = value.split(/\s+/);
    const num = (x: string | undefined) => x !== undefined && /^\d*\.?\d+$/.test(x);
    if (t.length === 1) return num(t[0]) ? [t[0]!, "1", "0%"] : ["1", "1", t[0]!];
    if (t.length === 2) return num(t[1]) ? [t[0]!, t[1]!, "0%"] : [t[0]!, "1", t[1]!];
    return [t[0]!, t[1]!, t[2]!];
  };
  // Rules are read in source order, so of two equal in weight and importance the later one is kept.
  const seen = new Map<string, { value: string; important: boolean; spec: [number, number, number] }>();
  for (const rule of sheets.flatMap(sheetRules)) {
    const hits = rule.selectors.filter((s) => selectorHolds(s, el));
    if (hits.length === 0) continue;
    const spec = hits.map(specificity).reduce((a, b) => (cmp(a, b) >= 0 ? a : b));
    for (const [prop, d] of rule.decls) {
      const set: [string, string][] = prop === "flex"
        ? ["flex-grow", "flex-shrink", "flex-basis"].map((p, k): [string, string] => [p, longhands(d.value)[k]!])
        : [[prop, d.value]];
      for (const [p, value] of set) {
        const was = seen.get(p);
        const beats = !was || (d.important !== was.important ? d.important : cmp(spec, was.spec) >= 0);
        if (beats) seen.set(p, { value, important: d.important, spec });
      }
    }
  }
  return new Map([...seen].map(([p, w]) => [p, w.value]));
}

test("in the Safari build the region's own rules win the cascade, so the region reaches the bottom bar; the desktop popup keeps its own", () => {
  const { region, foot } = popupFrame();
  const flexOf = (w: Map<string, string>) => [w.get("flex-grow"), w.get("flex-shrink"), w.get("flex-basis")].join(" ");

  const desktop = winning([file("popup.css")], region);
  assert.equal(flexOf(desktop), "0 1 auto", "on the desktop the region gives up height but never grows");
  assert.equal(desktop.get("overflow-y"), "auto");

  const safari = winning([file("popup.css"), file("popup.safari.css")], region);
  assert.equal(flexOf(safari), "1 1 auto", "on iPhone the region takes all the height between the header and the bottom bar");
  assert.equal(safari.get("min-height"), "0");
  assert.equal(safari.get("overflow-y"), "auto");
  assert.equal(safari.get("-webkit-overflow-scrolling"), "touch");
  assert.equal(winning([file("popup.css"), file("popup.safari.css")], foot).get("margin-top"), "auto");

  // The reader itself: a later rule of equal weight wins, a heavier earlier one is not overruled, and a child rule
  // under :has weighs one class more than the same rule without it.
  assert.deepEqual(specificity("body:has(> .pop-head) > .pop-scroll"), [0, 2, 1]);
  assert.deepEqual(specificity("body > .pop-scroll"), [0, 1, 1]);
  const heavier = "body:has(> .pop-head) > .pop-scroll { flex: 0 1 auto; }";
  assert.equal(flexOf(winning([heavier, "body > .pop-scroll { flex: 1 1 auto; }"], region)), "0 1 auto");
  assert.equal(flexOf(winning([heavier, heavier.replace("0 1 auto", "1 1 auto")], region)), "1 1 auto");
  assert.equal(flexOf(winning(["@media (hover: hover) { .pop-scroll { flex: 1; } }"], region)), "1 1 0%");
  assert.equal(winning(["body:has(> .missing) > .pop-scroll { flex: none; }"], region).size, 0);
});
