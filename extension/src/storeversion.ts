/**
 * The Chrome Web Store build's version. The extension's version is the release's three parts, the same in its three
 * manifests and package.json (package.mjs refuses any drift). Chrome takes up to four parts, and the store refuses an
 * upload whose version is not higher than the last one it took, so a second package of the same release (a fix the
 * review asked for) needs a version of its own. The store build's manifest is therefore `<release>.<n>`, with the
 * release's own three parts as its `version_name`, which is what Chrome and the store show a person. `n` is set in one
 * place, package.mjs's CHROME_STORE_PACKAGE; every other build keeps the plain three parts.
 *
 * The server takes the four-part version in the client header as it is, and a minimum-version pin (three parts) still
 * compares the release's three first (server FourPartClientVersionTest); the self-update check compares four parts
 * the same way (version.ts), and the store build runs none (buildtarget.ts selfUpdateChannelAllowed).
 *
 * LEAF module: no chrome import, so build.mjs, package.mjs and the node test runner load it directly.
 */

/** Three whole numbers, each one a Chrome version part (0 to 65535, no leading zero). */
const PART = "(?:0|[1-9]\\d{0,4})";
const RELEASE_RE = new RegExp(`^${PART}\\.${PART}\\.${PART}$`);

function releaseProblem(release: string): string | null {
  if (typeof release !== "string" || !RELEASE_RE.test(release) || release.split(".").some((p) => Number(p) > 65535)) {
    return `the extension's version must be three parts, not ${JSON.stringify(release)}`;
  }
  return null;
}

function partProblem(part: number): string | null {
  if (!Number.isInteger(part) || part < 1 || part > 65535) {
    return `the Chrome store's fourth version part must be a whole number from 1 to 65535, not ${JSON.stringify(part)}`;
  }
  return null;
}

/** `<release>.<part>`, or a throw naming what is wrong with either. */
export function chromeStoreVersion(release: string, part: number): string {
  const problem = releaseProblem(release) ?? partProblem(part);
  if (problem !== null) throw new Error(problem);
  return `${release}.${part}`;
}

/** The store build's manifest from the Chrome manifest: `version` four parts, `version_name` (next to it) the release's
 *  three; every other key as it was, in its place. */
export function chromeStoreManifest(m: Record<string, unknown>, part: number): Record<string, unknown> {
  const release = m.version as string;
  const version = chromeStoreVersion(release, part);
  if ("version_name" in m) throw new Error("manifest.json already names a version_name: the store build sets its own");
  return Object.fromEntries(
    Object.entries(m).flatMap(([k, v]): [string, unknown][] =>
      k === "version" ? [["version", version], ["version_name", release]] : [[k, v]],
    ),
  );
}

/** Null when a built store manifest says `<release>.<part>` with `version_name` `<release>`; otherwise why it is not
 *  the package of that release, which package.mjs refuses to zip. */
export function chromeStoreVersionProblem(built: unknown, release: string, part: number): string | null {
  const own = releaseProblem(release) ?? partProblem(part);
  if (own !== null) return own;
  const m = (built ?? {}) as { version?: unknown; version_name?: unknown };
  const parts = typeof m.version === "string" ? m.version.split(".") : [];
  if (parts.length !== 4 || parts.slice(0, 3).join(".") !== release) {
    return `the Chrome store package must be version ${release}.${part} (the release's ${release} and a fourth part), but its manifest says ${JSON.stringify(m.version)}`;
  }
  if (parts[3] !== String(part)) {
    return `the Chrome store package must be version ${release}.${part}, but its manifest says ${JSON.stringify(m.version)}`;
  }
  if (m.version_name !== release) {
    return `the Chrome store package must show the release's version ${release} (version_name), but its manifest says ${JSON.stringify(m.version_name)}`;
  }
  return null;
}
