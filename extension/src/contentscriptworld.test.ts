// node --test. The content scripts run as classic scripts in a page's frames: content.js and passkey-relay.js in the
// extension's own world there, which all of its content scripts in a frame share, and passkey-page.js in the page's own
// world. Each one a release build ships (the real build.mjs, run in a copy of this folder) leaves no name in the world it
// runs in. Bundled as an ES module, each one's top-level names were globals of that world: content.js, run later, gave the
// relay's helpers values of its own, so no page's passkey request reached the worker; and a script of the page's own that
// declared one of the page script's names with let, const or class failed to run.
// Change an assertion only with a written security review.
import { strict as assert } from "node:assert";
import { execFileSync } from "node:child_process";
import { cpSync, existsSync, mkdtempSync, readFileSync, rmSync, symlinkSync, unlinkSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import vm from "node:vm";
import * as esbuild from "esbuild";

const extension = resolve(fileURLToPath(new URL("..", import.meta.url)));
/** The content scripts a build can ship: the worker registers them in a page's frames. */
const CONTENT_SCRIPTS = ["content.js", "passkey-relay.js", "passkey-page.js"];
/** The settings that make a build something other than a plain release build; none reaches the builds below. */
const NOT_PLAIN = ["DEBUG", "UITEST", "CARDFILL", "TESTBUILD", "CHROMESTORE", "RELEASE", "TARGET"];

const builds = new Map<string, Map<string, string>>();
/** The content scripts build.mjs ships as the release build of [target], by name: built once per target, in a fresh copy
 *  of this folder. */
function shipped(target: "chrome" | "firefox" | "safari"): Map<string, string> {
  let out = builds.get(target);
  if (out === undefined) builds.set(target, (out = build(target)));
  return out;
}

function build(target: "chrome" | "firefox" | "safari"): Map<string, string> {
  const copy = mkdtempSync(join(tmpdir(), "andvari-ext-world-"));
  const modules = join(copy, "node_modules");
  try {
    cpSync(extension, copy, { recursive: true, filter: (src) => src !== join(extension, "node_modules") && src !== join(extension, "dist") });
    symlinkSync(join(extension, "node_modules"), modules, "dir");
    const env: Record<string, string | undefined> = { ...process.env };
    for (const name of NOT_PLAIN) delete env[name];
    try {
      execFileSync(process.execPath, ["build.mjs"], { cwd: copy, env: { ...env, TARGET: target }, stdio: "pipe" });
    } catch (e) {
      assert.fail(`the ${target} release build failed: ${String((e as { stderr?: unknown }).stderr ?? e)}`);
    }
    const out = new Map<string, string>();
    for (const f of CONTENT_SCRIPTS) {
      const file = join(copy, "dist", f);
      if (existsSync(file)) out.set(f, readFileSync(file, "utf8"));
    }
    return out;
  } finally {
    try {
      unlinkSync(modules); // the link only, never the folder it names
    } catch {
      /* never made */
    }
    rmSync(copy, { recursive: true, force: true });
  }
}

/**
 * The names [code] leaves in a fresh world when it runs there as a classic script, as a content script runs: every name
 * the code holds that a later script of that world can no longer declare with let (made by var or function on the
 * world's global object, or declared with let, const or class), and every own property of the world's global object it
 * added. The script may stop early here, as the world has no page; its top-level names are made before its first
 * statement runs.
 */
function namesLeft(code: string): string[] {
  const world = vm.createContext({});
  const fresh = vm.createContext({});
  try {
    vm.runInContext(code, world, { timeout: 5000 });
  } catch {
    // No page in this world: the script stops where it first needs one.
  }
  const own = (ctx: vm.Context): string[] => vm.runInContext("Object.getOwnPropertyNames(globalThis)", ctx) as string[];
  const ownFresh = new Set(own(fresh));
  const left = new Set(own(world).filter((n) => !ownFresh.has(n)));
  for (const name of namesIn(code)) {
    if (canDeclare(fresh, name) && !canDeclare(world, name)) left.add(name);
  }
  return [...left].sort();
}

/** Every word of [code] that could be a name. */
function namesIn(code: string): Set<string> {
  return new Set(code.match(/[A-Za-z_$][\w$]*/g) ?? []);
}

/** Whether a script of its own declaring [name] with let at its top level runs in [world] (it then holds that name). */
function canDeclare(world: vm.Context, name: string): boolean {
  try {
    vm.runInContext(`let ${name} = 1;`, world);
    return true;
  } catch {
    return false;
  }
}

test("control: the check finds every name a classic script leaves (var, function, let, const, class, a property), and none of one in a single IIFE", () => {
  assert.deepEqual(namesLeft("var a = 1; function f() {} let g = 2; const k = 3; class C {} globalThis.p = 4;"), ["C", "a", "f", "g", "k", "p"]);
  assert.deepEqual(namesLeft('"use strict";(() => { var a = 1; function f() {} let g = 2; const k = 3; class C {} })();'), []);
  assert.deepEqual(namesLeft("var a = 1; null.stop; var b = 2;"), ["a", "b"], "a script that stops early has made its names");
});

test("control: the relay bundled as an ES module, as the builds before this check shipped it, leaves its names in its world", async () => {
  const out = await esbuild.build({ entryPoints: [new URL("./passkey-relay.ts", import.meta.url).pathname], bundle: true, format: "esm", target: "es2022", minify: true, write: false, logLevel: "silent" });
  const left = namesLeft(out.outputFiles[0]!.text);
  assert.ok(left.length > 0, "an ES-module bundle of the relay leaves names");
});

for (const [name, target] of [
  ["Chrome", "chrome"],
  ["Firefox", "firefox"],
] as const) {
  test(`a script of the page's own declares with let any name the ${name} release build's page script holds, after that script ran in the page's world`, () => {
    const code = shipped(target).get("passkey-page.js");
    assert.ok(code !== undefined, `the ${name} release build lacks passkey-page.js`);
    const page = vm.createContext({});
    try {
      vm.runInContext(code, page, { timeout: 5000 });
    } catch {
      // No page objects in this world: the page script stops where it first needs one.
    }
    const anywhere = vm.createContext({});
    const refused = [...namesIn(code)].filter((n) => canDeclare(anywhere, n) && !canDeclare(page, n)).sort();
    assert.deepEqual(refused, [], `a script of the page's own declaring one of these with let fails to run: ${refused.join(" ")}`);
  });
}

for (const [name, target, files] of [
  ["Chrome", "chrome", CONTENT_SCRIPTS],
  ["Firefox", "firefox", CONTENT_SCRIPTS],
  ["Safari", "safari", ["content.js"]],
] as const) {
  test(`every content script of the ${name} release build leaves no name in the world it runs in`, () => {
    const built = shipped(target);
    for (const f of files) {
      const code = built.get(f);
      assert.ok(code !== undefined, `the ${name} release build lacks ${f}`);
      assert.deepEqual(namesLeft(code), [], `the ${name} release build's ${f} leaves names in its world`);
    }
  });
}
