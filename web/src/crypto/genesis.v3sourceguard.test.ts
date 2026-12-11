import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import * as Seam from "./accountf3seam.testkit";

/**
 * Source guard for the web's version-3 genesis (spec 01 §5.4), over every product file of the web (`web/src`, tests,
 * test kits and the journey and end-to-end harnesses left out):
 *
 * 1. Only the registration ([Seam.GENESIS_SIGN_SITES]) names the genesis signer ([Seam.GENESIS_SIGN_CALL]), besides the
 *    module that defines it: no other path writes an account genesis.
 * 2. Only the one open ([Seam.GENESIS_UNLOCK_CHECK_SITES]) names the genesis check ([Seam.GENESIS_CHECK_CALL]), besides
 *    its module: every unlock reads the genesis through the open the behaviour tests pin.
 * 3. The registration ([Seam.REGISTRATION_SOURCE]) makes the genesis' `kemKey` through the one checked maker
 *    ([Seam.KEM_KEY_MAKER_CALL]), from the account's ML-KEM key it derives from its own seed ([Seam.ACCOUNT_KEM_NAME]); it never
 *    writes a SHA-256 or a hex encoding of a key of its own for it.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner first runs on planted
 * files, so a scanner that finds nothing because it is broken goes red.
 *
 * The lists and patterns pin required boundaries; change one only with a written security review.
 */

const repo = fileURLToPath(new URL("../../../", import.meta.url));

const isTestPath = (rel: string): boolean => /\.test\.tsx?$|\.testkit\.tsx?$|(^|\/)__tests__\/|^web\/src\/(journeys|e2e)\//.test(rel);

function productSources(): Map<string, string> {
  const out = new Map<string, string>();
  const walk = (dir: string): void => {
    for (const name of readdirSync(dir)) {
      if (name === "node_modules" || name === "dist" || name.startsWith(".")) continue;
      const full = join(dir, name);
      if (statSync(full).isDirectory()) walk(full);
      else if (/\.tsx?$/.test(name)) {
        const rel = relative(repo, full).split(sep).join("/");
        if (!isTestPath(rel)) out.set(rel, readFileSync(full, "utf-8"));
      }
    }
  };
  walk(join(repo, "web", "src"));
  expect(out.size, `the walk found the product sources (${out.size} files)`).toBeGreaterThan(100);
  expect(out.has(Seam.GENESIS_MODULE), "the walk reached the genesis module").toBe(true);
  expect(out.has(Seam.REGISTRATION_SOURCE), "the walk reached the registration").toBe(true);
  return out;
}

/** `text` without comments: a name in a comment is not a use. Strings stay. */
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

const word = (name: string): RegExp => new RegExp(`\\b${name.replace(/[$]/g, "\\$&")}\\b`);
const callOf = (name: string): RegExp => new RegExp(`\\b${name.replace(/[$]/g, "\\$&")}\\s*\\(`);

/** The files of [sources] other than [allowed] whose code names [name]. */
function namedOutside(sources: Map<string, string>, name: string, allowed: readonly string[]): string[] {
  return [...sources].filter(([rel, text]) => !allowed.includes(rel) && word(name).test(code(text))).map(([rel]) => rel);
}

/** What is wrong with the registration's source [text] (rule 3). */
function registrationFaults(text: string): string[] {
  const c = code(text);
  const out: string[] = [];
  if (!callOf(Seam.KEM_KEY_MAKER_CALL).test(c)) out.push(`no call of ${Seam.KEM_KEY_MAKER_CALL}`);
  if (!word(Seam.ACCOUNT_KEM_NAME).test(c)) out.push("no AccountKem: the ek is not derived from the account's own seed");
  if (/\bkemKey\s*:\s*(?:toHexLower|hex\w*|sha256\w*)\s*\(/.test(c)) out.push("kemKey written from a hash or hex of its own");
  return out;
}

describe("GenesisV3SourceGuardTest", () => {
  it("theScannersFindPlantedFaults", () => {
    const planted = new Map<string, string>([
      ["web/src/vault/other.ts", `import { ${Seam.GENESIS_SIGN_CALL} } from "../crypto/trust/genesis";\nexport const f = ${Seam.GENESIS_SIGN_CALL};`],
      ["web/src/vault/unlock2.ts", `const v = ${Seam.GENESIS_CHECK_CALL}(frame, expect);`],
      ["web/src/vault/comment.ts", `// ${Seam.GENESIS_SIGN_CALL} and ${Seam.GENESIS_CHECK_CALL} in a comment\nconst x = 1;`],
      [Seam.GENESIS_SIGN_SITES[0]!, `${Seam.GENESIS_SIGN_CALL}(s, f);`],
    ]);
    expect(namedOutside(planted, Seam.GENESIS_SIGN_CALL, [Seam.GENESIS_MODULE, ...Seam.GENESIS_SIGN_SITES])).toEqual(["web/src/vault/other.ts"]);
    expect(namedOutside(planted, Seam.GENESIS_CHECK_CALL, [Seam.GENESIS_MODULE, ...Seam.GENESIS_UNLOCK_CHECK_SITES])).toEqual(["web/src/vault/unlock2.ts"]);
    const good = `const kem = await ${Seam.ACCOUNT_KEM_NAME}.fromIdentitySeed(seed);\nconst kemKey = ${Seam.KEM_KEY_MAKER_CALL}(kem.publicKey);`;
    expect(registrationFaults(good)).toEqual([]);
    expect(registrationFaults(`const kem = await ${Seam.ACCOUNT_KEM_NAME}.fromIdentitySeed(seed);\n// ${Seam.KEM_KEY_MAKER_CALL}(kem.publicKey)`)).toHaveLength(1);
    expect(registrationFaults(`const kemKey = ${Seam.KEM_KEY_MAKER_CALL}(served.ek);`)).toEqual(["no AccountKem: the ek is not derived from the account's own seed"]);
    expect(registrationFaults(`${good}\nsign({ kemKey: toHexLower(sha256Sync(kem.publicKey)) });`)).toEqual(["kemKey written from a hash or hex of its own"]);
  });

  it("onlyTheRegistrationSignsAGenesis", () => {
    const sources = productSources();
    for (const f of Seam.GENESIS_SIGN_SITES) expect(sources.has(f), `${f} is listed and must exist`).toBe(true);
    expect(namedOutside(sources, Seam.GENESIS_SIGN_CALL, [Seam.GENESIS_MODULE, ...Seam.GENESIS_SIGN_SITES])).toEqual([]);
  });

  it("onlyTheOneOpenChecksTheGenesis", () => {
    const sources = productSources();
    for (const f of Seam.GENESIS_UNLOCK_CHECK_SITES) expect(sources.has(f), `${f} is listed and must exist`).toBe(true);
    expect(namedOutside(sources, Seam.GENESIS_CHECK_CALL, [Seam.GENESIS_MODULE, ...Seam.GENESIS_UNLOCK_CHECK_SITES])).toEqual([]);
  });

  it("theRegistrationMakesKemKeyThroughTheOneCheckedMakerFromItsOwnSeed", () => {
    const sources = productSources();
    expect(registrationFaults(sources.get(Seam.REGISTRATION_SOURCE)!)).toEqual([]);
  });
});
