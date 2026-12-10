import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

/**
 * The web's ML-KEM engine is libsodium.js at exactly the version and bytes that were fetched once, checked and recorded
 * before any product used it: libsodium-wrappers-sumo 0.8.4 and libsodium-sumo 0.8.4. The package file names the exact
 * version (no range), and the lock file names the exact version, the registry address and the integrity hash of each.
 *
 * The integrity values below are the ones the npm registry served on 7 December 2026, when the packages were fetched
 * once (registry.npmjs.org only, install scripts off) and `npm audit signatures` verified their registry signatures.
 * A new version of either is a new fetch, a new record and a written security review, never an edit here alone.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const FETCHED: Record<string, { version: string; resolved: string; integrity: string }> = {
  "libsodium-wrappers-sumo": {
    version: "0.8.4",
    resolved: "https://registry.npmjs.org/libsodium-wrappers-sumo/-/libsodium-wrappers-sumo-0.8.4.tgz",
    integrity: "sha512-ql7hcgulKZ3ekfa2DGAogcCKsWU0diA/0nArz1CFzh93WQdb46/Kj18ka/Hifq6uA3Ush34Pc6vU/6HXeRwUkg==",
  },
  "libsodium-sumo": {
    version: "0.8.4",
    resolved: "https://registry.npmjs.org/libsodium-sumo/-/libsodium-sumo-0.8.4.tgz",
    integrity: "sha512-TMtHShQfVVsaxDygyapvUC3o7YsPgXa/hRWeIgzyFz6w5k/1hirGptCxp1U7XwW3rCskaTTYKgV10v86UiGgNw==",
  },
};

interface LockEntry {
  version?: string;
  resolved?: string;
  integrity?: string;
  dev?: boolean;
  dependencies?: Record<string, string>;
}

interface PackageFile {
  dependencies?: Record<string, string>;
  devDependencies?: Record<string, string>;
  overrides?: Record<string, unknown>;
}

const read = (f: string): unknown => JSON.parse(readFileSync(new URL(f, import.meta.url), "utf-8"));
const pkg = read("../../package.json") as PackageFile;
const lock = read("../../package-lock.json") as { lockfileVersion: number; packages: Record<string, LockEntry> };

/** The lock entry `name` resolves to from the package at `from` (npm's nested node_modules, then each parent, then the top). */
function resolveFrom(from: string, name: string): [string, LockEntry] {
  let at = from;
  for (;;) {
    const key = at === "" ? `node_modules/${name}` : `${at}/node_modules/${name}`;
    const entry = lock.packages[key];
    if (entry !== undefined) return [key, entry];
    if (at === "") throw new Error(`the lock file has no ${name} for ${from || "the web package"}`);
    const i = at.lastIndexOf("/node_modules/");
    at = i < 0 ? "" : at.slice(0, i);
  }
}

describe("PostQuantumPinsTest", () => {
  it("thePackageFileNamesTheExactVersions", () => {
    expect(pkg.dependencies?.["libsodium-wrappers-sumo"], "a runtime dependency at exactly 0.8.4, no range").toBe("0.8.4");
    // The wrappers ask for libsodium-sumo ^0.8.0; the web holds it at exactly 0.8.4, by an override or as its own dependency.
    const held = pkg.overrides?.["libsodium-sumo"] ?? pkg.dependencies?.["libsodium-sumo"];
    expect(held, "libsodium-sumo is held at exactly 0.8.4").toBe("0.8.4");
    expect(pkg.dependencies?.["@noble/post-quantum"], "the web's ML-KEM is libsodium's alone").toBeUndefined();
    expect(pkg.devDependencies?.["@noble/post-quantum"]).toBeUndefined();
  });

  it("theLockFileHoldsTheFetchedBytes", () => {
    expect(lock.lockfileVersion).toBeGreaterThanOrEqual(2);
    expect(lock.packages[""]?.dependencies?.["libsodium-wrappers-sumo"]).toBe("0.8.4");
    const [wrappersKey, wrappers] = resolveFrom("", "libsodium-wrappers-sumo");
    expect(wrappersKey).toBe("node_modules/libsodium-wrappers-sumo");
    const [, core] = resolveFrom(wrappersKey, "libsodium-sumo");
    for (const [name, entry] of [["libsodium-wrappers-sumo", wrappers], ["libsodium-sumo", core]] as const) {
      const want = FETCHED[name]!;
      expect(entry.version, `${name} version`).toBe(want.version);
      expect(entry.resolved, `${name} comes from the npm registry`).toBe(want.resolved);
      expect(entry.integrity, `${name} integrity is the fetched one`).toBe(want.integrity);
      expect(entry.dev, `${name} ships: not a development dependency`).not.toBe(true);
    }
  });

  it("theWebHasOneLibsodiumAndNoOtherPostQuantumEngine", () => {
    for (const [key, entry] of Object.entries(lock.packages)) {
      if (/(^|\/)node_modules\/libsodium(-wrappers)?(-sumo)?$/.test(key)) {
        expect(entry.version, `${key}: every copy of libsodium in the web is the fetched one`).toBe("0.8.4");
        const name = key.slice(key.lastIndexOf("node_modules/") + "node_modules/".length);
        const want = FETCHED[name];
        expect(want, `${key}: only the sumo build and its wrappers`).toBeDefined();
        expect(entry.integrity, key).toBe(want!.integrity);
      }
      expect(/(^|\/)node_modules\/@noble\/post-quantum$/.test(key), `${key}: no second ML-KEM engine in the web`).toBe(false);
    }
  });
});
