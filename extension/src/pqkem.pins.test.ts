// node --test. The extension's ML-KEM engine is @noble/post-quantum at exactly the version and bytes that were fetched
// once, checked and recorded before any product used it: 0.7.1, with the three @noble packages it pins exactly
// (@noble/curves, @noble/hashes and @noble/ciphers, 2.4.0) at the place it resolves them from. The package file names
// the exact version (no range); the lock file names the exact version, the registry address and the integrity hash of
// each. @noble/curves arrives only as @noble/post-quantum's own dependency: the extension never names it (its X25519
// stays tweetnacl), and the extension ships no libsodium (no WebAssembly in a Manifest V3 worker).
//
// The integrity values below are the ones the npm registry served on 7 December 2026, when the packages were fetched
// once (registry.npmjs.org only, install scripts off) and `npm audit signatures` verified their registry signatures.
// A new version of any of them is a new fetch, a new record and a written security review, never an edit here alone.
//
// These tests pin required behaviour; change one only with a written security review.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const FETCHED: Record<string, { version: string; resolved: string; integrity: string }> = {
  "@noble/post-quantum": {
    version: "0.7.1",
    resolved: "https://registry.npmjs.org/@noble/post-quantum/-/post-quantum-0.7.1.tgz",
    integrity: "sha512-+P9981IiAnVh+rmcubozzVwrEy3XsN/tMhTnvsjV9VDaYpOnNCqWqKo2FLWxbu92YHfjGIlE5XnW175UK+ln+Q==",
  },
  "@noble/curves": {
    version: "2.4.0",
    resolved: "https://registry.npmjs.org/@noble/curves/-/curves-2.4.0.tgz",
    integrity: "sha512-P4/62zrgfH33CneE3Dn4WhJVA22YUU0eR51wKIan4NVRvwsA0YnPTwWGpNbpuacSujmSFLvyzpyuR30+fbq2Ew==",
  },
  "@noble/hashes": {
    version: "2.4.0",
    resolved: "https://registry.npmjs.org/@noble/hashes/-/hashes-2.4.0.tgz",
    integrity: "sha512-X5XaVWZIBCT7HHZGm5I7ZQXDwLG+bGXuSrMQAW+7Zvl87h1kmc1ZB1VSRJcpUfoUrGQp4Fkoxm5kZ+Ms+aW+eA==",
  },
  "@noble/ciphers": {
    version: "2.4.0",
    resolved: "https://registry.npmjs.org/@noble/ciphers/-/ciphers-2.4.0.tgz",
    integrity: "sha512-AnjFn0Jv92laAkvMrghlFZq4qQCIN/4DxFV/eooqtC2YTjB7kBeLMS2T9KJX4Dn+ZVXLOwK0lSgqDtx9gvxtiw==",
  },
};

interface LockEntry {
  version?: string;
  resolved?: string;
  integrity?: string;
  dev?: boolean;
  dependencies?: Record<string, string>;
}

const read = (f: string): unknown => JSON.parse(readFileSync(new URL(f, import.meta.url), "utf-8"));
const pkg = read("../package.json") as Record<string, Record<string, string> | undefined>;
const lock = read("../package-lock.json") as { lockfileVersion: number; packages: Record<string, LockEntry> };

/** The lock entry `name` resolves to from the package at `from` (npm's nested node_modules, then each parent, then the top). */
function resolveFrom(from: string, name: string): [string, LockEntry] {
  let at = from;
  for (;;) {
    const key = at === "" ? `node_modules/${name}` : `${at}/node_modules/${name}`;
    const entry = lock.packages[key];
    if (entry !== undefined) return [key, entry];
    if (at === "") throw new Error(`the lock file has no ${name} for ${from || "the extension"}`);
    const i = at.lastIndexOf("/node_modules/");
    at = i < 0 ? "" : at.slice(0, i);
  }
}

test("thePackageFileNamesTheExactVersion", () => {
  assert.equal(pkg["dependencies"]?.["@noble/post-quantum"], "0.7.1", "a runtime dependency at exactly 0.7.1, no range");
  for (const field of ["dependencies", "devDependencies", "optionalDependencies", "peerDependencies"]) {
    assert.equal(pkg[field]?.["@noble/curves"], undefined, `@noble/curves is no ${field} entry of the extension's own`);
    for (const name of ["libsodium-wrappers-sumo", "libsodium-wrappers", "libsodium-sumo", "libsodium"]) {
      assert.equal(pkg[field]?.[name], undefined, `${name}: the extension ships no libsodium`);
    }
  }
});

test("theLockFileHoldsTheFetchedBytes", () => {
  assert.ok(lock.lockfileVersion >= 2);
  assert.equal(lock.packages[""]?.dependencies?.["@noble/post-quantum"], "0.7.1");
  const [pqKey, pq] = resolveFrom("", "@noble/post-quantum");
  assert.equal(pqKey, "node_modules/@noble/post-quantum");
  const check = (name: string, entry: LockEntry, where: string): void => {
    const want = FETCHED[name]!;
    assert.equal(entry.version, want.version, `${where}: version`);
    assert.equal(entry.resolved, want.resolved, `${where}: comes from the npm registry`);
    assert.equal(entry.integrity, want.integrity, `${where}: the fetched integrity`);
    assert.notEqual(entry.dev, true, `${where}: ships, not a development dependency`);
  };
  check("@noble/post-quantum", pq, pqKey);
  // Its own dependencies, exactly as it pins them, where it resolves them from.
  assert.deepEqual(pq.dependencies, { "@noble/ciphers": "2.4.0", "@noble/curves": "2.4.0", "@noble/hashes": "2.4.0" });
  for (const dep of ["@noble/curves", "@noble/hashes", "@noble/ciphers"]) {
    const [key, entry] = resolveFrom(pqKey, dep);
    check(dep, entry, key);
  }
  // @noble/curves' own dependency on @noble/hashes resolves to the fetched bytes too.
  const [curvesKey] = resolveFrom(pqKey, "@noble/curves");
  const [hashesKey, hashes] = resolveFrom(curvesKey, "@noble/hashes");
  check("@noble/hashes", hashes, hashesKey);
});

test("everyCopyOfThePostQuantumEngineAndOfCurvesIsTheFetchedOne", () => {
  for (const [key, entry] of Object.entries(lock.packages)) {
    if (/(^|\/)node_modules\/@noble\/(post-quantum|curves)$/.test(key)) {
      const name = key.slice(key.lastIndexOf("node_modules/") + "node_modules/".length);
      assert.equal(entry.version, FETCHED[name]!.version, `${key}: version`);
      assert.equal(entry.integrity, FETCHED[name]!.integrity, `${key}: integrity`);
    }
    assert.ok(!/(^|\/)node_modules\/libsodium/.test(key), `${key}: the extension ships no libsodium`);
  }
});
