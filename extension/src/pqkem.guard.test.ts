// node --test. Source guards for the extension's post-quantum code (spec 01 §5.6 and §6.5; the threat model: the
// extension derives its ML-KEM key and never decapsulates; @noble's pure JavaScript has no side-channel protection, so
// it holds no decapsulation key):
//
// 1. Only the extension's one crypto module imports @noble/post-quantum, once, as `ml_kem768` from its ML-KEM-768 file
//    (never the package root, the hybrid file or another parameter set).
// 2. In that module the imported engine is used only as `.keygen(`: never decapsulate, encapsulate or any other call,
//    and never handed on whole.
// 3. No extension product file names a decapsulation or encapsulation, libsodium's KEM, another ML-KEM size or X-Wing.
// 4. X25519 stays on tweetnacl: no file in extension/src, product or test, imports @noble/curves, and the package
//    names it as no dependency of its own (it arrives only as @noble/post-quantum's).
//
// A net for the commonest slips, read from source with patterns, not a proof. Each scanner first runs on planted
// files, so a scanner that finds nothing because it is broken goes red.
//
// The lists and patterns pin required boundaries; change one only with a written security review.
import { strict as assert } from "node:assert";
import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { PQ_SOURCE } from "./testing/pqseam.ts";

const repo = fileURLToPath(new URL("../../", import.meta.url));

/** Test code: `*.test.ts`, `*.testkit.ts`, and the `src/testing/` folder. */
const isTestPath = (rel: string): boolean => /\.test\.[cm]?[jt]s$|\.testkit\.[cm]?[jt]s$|(^|\/)src\/testing\//.test(rel);

/** Every TypeScript and JavaScript file under extension/src, by its path relative to the repository. */
function allSources(): Map<string, string> {
  const out = new Map<string, string>();
  const walk = (dir: string): void => {
    for (const name of readdirSync(dir)) {
      if (name === "node_modules" || name === "dist" || name.startsWith(".")) continue;
      const full = join(dir, name);
      if (statSync(full).isDirectory()) walk(full);
      else if (/\.[cm]?[jt]s$/.test(name)) out.set(relative(repo, full).split(sep).join("/"), readFileSync(full, "utf-8"));
    }
  };
  walk(join(repo, "extension", "src"));
  assert.ok(out.size > 100, `the walk found the extension's sources (${out.size} files)`);
  assert.ok(out.has("extension/src/crypto.ts"), "the walk reached the extension's crypto module");
  return out;
}

function productSources(): Map<string, string> {
  return new Map([...allSources()].filter(([rel]) => !isTestPath(rel)));
}

/** `text` without comments: a name in a comment is not a call. Strings stay. A slash after a backslash never starts a comment. */
function code(text: string): string {
  let out = "";
  let i = 0;
  let quote: string | null = null;
  while (i < text.length) {
    const ch = text[i]!;
    const next = text[i + 1];
    if (quote !== null) {
      out += ch;
      if (ch === "\\" && i + 1 < text.length) {
        out += next;
        i += 2;
        continue;
      }
      if (ch === quote || (ch === "\n" && quote !== "`")) quote = null;
      i++;
      continue;
    }
    if (ch === "/" && next === "/" && text[i - 1] !== "\\") {
      while (i < text.length && text[i] !== "\n") i++;
      continue;
    }
    if (ch === "/" && next === "*" && text[i - 1] !== "\\") {
      const end = text.indexOf("*/", i + 2);
      i = end < 0 ? text.length : end + 2;
      out += " ";
      continue;
    }
    if (ch === '"' || ch === "'" || ch === "`") quote = ch;
    out += ch;
    i++;
  }
  return out;
}

// ------------------------------------------------------------------ 1, 2. @noble/post-quantum, in one module, keygen only

const NOBLE_PQ = /@noble\/post-quantum/;

/** The one allowed import: `import { ml_kem768 } from "@noble/post-quantum/ml-kem.js";` (an alias allowed). */
const ALLOWED_IMPORT = /^import\s*\{\s*ml_kem768(?:\s+as\s+([A-Za-z_$][\w$]*))?\s*\}\s*from\s*["']@noble\/post-quantum\/ml-kem\.js["']\s*;?\s*$/m;

function pqImportHits(files: Map<string, string>): string[] {
  return [...files].filter(([rel, t]) => rel !== PQ_SOURCE && NOBLE_PQ.test(code(t))).map(([rel]) => rel);
}

/** What is wrong with the PQ module's use of the library: an empty list when it imports ml_kem768 once and only calls `.keygen(`. */
function moduleProblems(text: string): string[] {
  const c = code(text);
  const problems: string[] = [];
  const mentions = c.match(new RegExp(NOBLE_PQ.source, "g")) ?? [];
  if (mentions.length !== 1) problems.push(`@noble/post-quantum is named ${mentions.length} times, not once`);
  const imp = c.match(ALLOWED_IMPORT);
  if (imp === null) {
    problems.push("the import is not `import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\"`");
    return problems;
  }
  const local = imp[1] ?? "ml_kem768";
  const rest = c.replace(imp[0], "");
  for (const m of rest.matchAll(new RegExp(`\\b${local}\\b`, "g"))) {
    const after = rest.slice(m.index! + local.length);
    if (!/^\s*\.\s*keygen\s*\(/.test(after)) problems.push(`${local} is used other than as .keygen(: ${rest.slice(m.index!, m.index! + 40)}`);
  }
  if (!/\.\s*keygen\s*\(/.test(rest)) problems.push("the module never calls .keygen(");
  return problems;
}

test("theImportScannerFindsAPlantedImport", () => {
  const planted = new Map([
    ["extension/src/background.ts", "import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\";\n"],
    ["extension/src/popup.ts", "const m = await import('@noble/post-quantum');\n"],
    ["extension/src/statement.ts", "import * as pq from \"@noble/post-quantum/hybrid.js\";\n"],
    ["extension/src/comment.ts", "// @noble/post-quantum is imported only in the crypto module\n"],
    [PQ_SOURCE, "import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\";\n"],
  ]);
  assert.deepEqual(pqImportHits(planted), ["extension/src/background.ts", "extension/src/popup.ts", "extension/src/statement.ts"]);
});

test("theModuleScannerFindsEveryOtherUse", () => {
  const ok = "import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\";\nconst engine = { keygen: (s: Uint8Array) => ml_kem768.keygen(s) };\n";
  assert.deepEqual(moduleProblems(ok), []);
  const aliased = "import { ml_kem768 as kem } from '@noble/post-quantum/ml-kem.js';\nexport const k = (s: Uint8Array) => kem . keygen (s);\n";
  assert.deepEqual(moduleProblems(aliased), []);
  for (const bad of [
    "import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\";\nconst ss = ml_kem768.decapsulate(ct, dk);\n",
    "import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\";\nconst e = ml_kem768;\n",
    "import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\";\nconst f = ml_kem768[\"decapsulate\"];\n",
    "import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\";\nexport { ml_kem768 };\n",
    "import { ml_kem768, ml_kem1024 } from \"@noble/post-quantum/ml-kem.js\";\nml_kem768.keygen(s);\n",
    "import { ml_kem768 } from \"@noble/post-quantum\";\nml_kem768.keygen(s);\n",
    "import { ml_kem768 } from \"@noble/post-quantum/ml-kem.js\";\nimport { XWing } from \"@noble/post-quantum/hybrid.js\";\nml_kem768.keygen(s);\n",
    "import * as K from \"@noble/post-quantum/ml-kem.js\";\nK.ml_kem768.keygen(s);\n",
  ]) {
    assert.ok(moduleProblems(bad).length > 0, `planted: ${bad}`);
  }
});

test("onlyTheOneCryptoModuleImportsTheLibraryAndOnlyItsKeyGeneration", () => {
  const files = productSources();
  assert.deepEqual(pqImportHits(files), [], "a product file other than the one crypto module names @noble/post-quantum");
  const mod = files.get(PQ_SOURCE);
  assert.ok(mod !== undefined, `${PQ_SOURCE} exists`);
  assert.deepEqual(moduleProblems(mod), [], `${PQ_SOURCE} imports ml_kem768 once and calls only its key generation`);
});

// ------------------------------------------------------------------ 3. no decapsulation anywhere

const KEM_USE = /\bdecapsulate\b|\bencapsulate\b|\bdecaps\b|\bencaps\b|\bcrypto_kem_|\bml_kem(512|1024)\b|\bxwing\b|\bXWing\b|\bml_kem768_x25519\b/;

function kemUseHits(files: Map<string, string>): string[] {
  return [...files].filter(([, t]) => KEM_USE.test(code(t))).map(([rel]) => rel);
}

test("theKemUseScannerFindsAPlantedCall", () => {
  const planted = new Map([
    ["a.ts", "const ss = kem.decapsulate(ct, dk);\n"],
    ["b.ts", "const { cipherText } = engine.encapsulate(ek);\n"],
    ["c.ts", "const k = ml_kem1024.keygen(s);\n"],
    ["d.ts", "const x = XWing.keygen();\n"],
    ["f.ts", "// the extension never calls decapsulate\n"],
    ["g.ts", "const ek = ml_kem768.keygen(seed).publicKey;\n"],
  ]);
  assert.deepEqual(kemUseHits(planted), ["a.ts", "b.ts", "c.ts", "d.ts"]);
});

test("noExtensionProductFileDecapsulatesOrEncapsulates", () => {
  assert.deepEqual(kemUseHits(productSources()), [], "an extension product file names a decapsulation, an encapsulation or another KEM");
});

// ------------------------------------------------------------------ 4. X25519 stays tweetnacl

const CURVES_IMPORT = /(?:\bfrom\s*|\bimport\s*\(\s*|\brequire\s*\(\s*|^\s*import\s+)["']@noble\/curves(?:\/[^"']*)?["']/m;

function curvesHits(files: Map<string, string>): string[] {
  return [...files].filter(([, t]) => CURVES_IMPORT.test(code(t))).map(([rel]) => rel);
}

test("theCurvesScannerFindsAPlantedImport", () => {
  const planted = new Map([
    ["a.ts", "import { x25519 } from \"@noble/curves/ed25519.js\";\n"],
    ["b.ts", "const c = await import('@noble/curves/ed25519.js');\n"],
    ["c.ts", "import \"@noble/curves\";\n"],
    ["d.ts", "assert.ok(!(\"@noble/curves\" in pkg.dependencies));\n"], // names it, imports nothing
    ["e.ts", "// import { x25519 } from \"@noble/curves/ed25519.js\";\n"],
  ]);
  assert.deepEqual(curvesHits(planted), ["a.ts", "b.ts", "c.ts"]);
});

test("x25519StaysTweetnaclNoFileImportsNobleCurves", () => {
  // This file is left out: its planted examples above name the import on purpose.
  const others = new Map([...allSources()].filter(([rel]) => rel !== "extension/src/pqkem.guard.test.ts"));
  assert.deepEqual(curvesHits(others), [], "a file in extension/src imports @noble/curves");
  const pkg = JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf-8")) as Record<string, Record<string, string> | undefined>;
  for (const field of ["dependencies", "devDependencies", "optionalDependencies", "peerDependencies"]) {
    assert.equal(pkg[field]?.["@noble/curves"], undefined, `@noble/curves is no ${field} entry of the extension's own`);
  }
  assert.ok(pkg["dependencies"]?.["tweetnacl"] !== undefined, "tweetnacl stays the extension's X25519");
});
