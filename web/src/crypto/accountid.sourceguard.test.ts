import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import * as Seam from "./accountf3seam.testkit";

/**
 * Source guard for the account ID and the operator's anchor (spec 01 §5, §5.6: the identity fingerprint is F3, and the
 * old `SHA-256(identityPub)` form "is no longer computed for any account"; spec 04 §4 step 2: the anchor is F3 made from
 * the genesis' `kemKey`, "never from an ML-KEM key the file hands over"), over every product file of the web
 * (`web/src`, tests, test kits and the journey and end-to-end harnesses left out):
 *
 * 1. No product file makes an account-ID-shaped value the old way: a short form whose argument holds a bare SHA-256,
 *    the old identity fingerprint helpers (`identityFingerprint`, `shortIdentityFingerprint`,
 *    `identityFingerprintShort`, `identityFingerprintFull`, called or declared), or a digest whose argument names an
 *    identity key; outside the closed list [Seam.OLD_FORM_SITES], each of which must still exist.
 * 2. The files that make the anchor ([Seam.ANCHOR_SOURCES]) never make F3 from an ML-KEM key in hand: they name no
 *    `IdentityF3.compute`, no `AccountKem`, no `MlKem768`. The anchor's F3 comes from the genesis' `kemKey` only.
 * 3. The files that show an opened account's ID ([Seam.OPENED_ID_SITES]) go through the one account-ID call
 *    ([Seam.ACCOUNT_ID_CALL]), which the behaviour tests pin to F3.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner first runs on planted
 * files, so a scanner that finds nothing because it is broken goes red.
 *
 * The lists and patterns pin required boundaries; change one only with a written security review.
 */

const repo = fileURLToPath(new URL("../../../", import.meta.url));

/** A test or test machinery: `*.test.ts(x)`, `*.testkit.ts(x)`, `__tests__`, and the journey and end-to-end harnesses. */
const isTestPath = (rel: string): boolean => /\.test\.tsx?$|\.testkit\.tsx?$|(^|\/)__tests__\/|^web\/src\/(journeys|e2e)\//.test(rel);

/** Every product TypeScript file of the web, by its path relative to the repository. */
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
  expect(out.has("web/src/crypto/escrow.ts"), "the walk reached the web's crypto folder").toBe(true);
  expect(out.has("web/src/vault/accountopen.ts"), "the walk reached the web's vault folder").toBe(true);
  return out;
}

/**
 * `text` without comments: a name in a comment is not a call. Strings stay. A small scanner for quotes, template text
 * and the two comment forms; a slash after a backslash never starts a comment.
 */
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

/** The argument text of every call [name] makes in [c]: from its `(` to the matching `)`. */
function argsOf(c: string, name: RegExp): string[] {
  const out: string[] = [];
  for (const m of c.matchAll(new RegExp(name.source, "g"))) {
    const start = m.index! + m[0].length;
    let depth = 1;
    let i = start;
    while (i < c.length && depth > 0) {
      if (c[i] === "(") depth++;
      else if (c[i] === ")") depth--;
      i++;
    }
    out.push(c.slice(start, Math.max(start, i - 1)));
  }
  return out;
}

// ------------------------------------------------------------------ 1. the old form

/** A short form call (the shared hex short form; F3's own goes through `IdentityF3.shortForm(f3)`, whose argument holds no digest). */
const shortFormCall = /\bshortForm\s*\(/;
/** A digest call, its `(` right after the name. */
const digestCall = /(?:\bsha256\w*|\bfingerprint|\bidentityFingerprint|\bshortIdentityFingerprint|\.digest|\bcrypto_hash_sha256|\bcrypto_hash|\bcrypto_generichash)\s*\(/;
const oldHelpers = /\b(?:identityFingerprint|shortIdentityFingerprint|identityFingerprintShort|identityFingerprintFull)\s*\(/;
const namesIdentity = /identity/i;

/** Whether [c] (code, no comments) makes an account-ID-shaped value the old way. */
function makesOldForm(c: string): boolean {
  if (argsOf(c, shortFormCall).some((a) => digestCall.test(a))) return true;
  if (oldHelpers.test(c)) return true;
  return argsOf(c, digestCall).some((a) => namesIdentity.test(a));
}

function oldFormHits(files: Map<string, string>): string[] {
  return [...files].filter(([rel, text]) => !Seam.OLD_FORM_SITES.has(rel) && makesOldForm(code(text))).map(([rel]) => rel);
}

// ------------------------------------------------------------------ 2. the anchor's F3

const f3FromAnEk = /\bIdentityF3\s*\.\s*compute\s*\(|\bAccountKem\b|\bMlKem768\b|\baccountKem\w*\s*\(/;

// ------------------------------------------------------------------ 3. the opened account's ID

const escapeRegExp = (s: string): string => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
const namesTheCall = (c: string): boolean => new RegExp(`\\b${escapeRegExp(Seam.ACCOUNT_ID_CALL)}\\s*\\(`).test(c);

describe("AccountIdSourceGuardTest", () => {
  it("theOldFormScannerFindsEveryPlantedShape", () => {
    const planted = new Map([
      ["a.ts", "export function accountId(identityPub: Uint8Array): string {\n  return shortForm(toHexLower(sha256Sync(identityPub)));\n}\n"],
      ["b.ts", "const id = shortForm(\n  toHexLower(\n    sha256Sync(pub),\n  ),\n);\n"],
      ["c.ts", "const id = await shortIdentityFingerprint(opened.identity.publicKey);\n"],
      ["d.ts", "account.identityFingerprintShort().then(setFingerprint);\n"],
      ["e.ts", "identityFingerprintFull(): Promise<string> {\n  return x;\n}\n"],
      ["f.ts", "if (!(await fingerprint(identityPub)).startsWith(anchor)) refuse();\n"],
      ["g.ts", "const h = toHexLower(await sha256(identityCheck.identityPubB64 === '' ? a : b));\n"],
      ["h.ts", "const d = await crypto.subtle.digest('SHA-256', opened.identity.publicKey);\n"],
      ["i.ts", "const d = sodium().crypto_hash_sha256(identityKey).slice(0, 16);\n"],
      ["j.ts", "const id = shortForm(await fingerprint(pub));\n"],
      // Not the old form:
      ["k.ts", "const id = IdentityF3.shortForm(f3.f3);\nconst full = shortForm(f3Hex);\n"],
      ["l.ts", "const fp = await fingerprint(recoveryKeypair.publicKey);\nconst h = toHexLower(sha256Sync(frame));\n"],
      ["m.ts", "// return shortForm(toHexLower(sha256Sync(identityPub)));\n/* identityFingerprintShort() */\nconst x = 1;\n"],
      ["n.ts", "export interface X { identityFingerprint: string }\nconst y = { identityFingerprint: id };\n"],
      ["o.ts", "const t = \"the identity fingerprint (old form)\";\n"],
    ]);
    expect(oldFormHits(planted)).toEqual(["a.ts", "b.ts", "c.ts", "d.ts", "e.ts", "f.ts", "g.ts", "h.ts", "i.ts", "j.ts"]);
  });

  it("noProductFileMakesAnAccountIdOrAnAnchorTheOldWay", () => {
    const files = productSources();
    for (const allowed of Seam.OLD_FORM_SITES.keys()) {
      expect(files.has(allowed), `the allowed site ${allowed} is gone: take it off the list (a written security review)`).toBe(true);
    }
    expect(oldFormHits(files), "makes an account ID or an anchor as the old SHA-256(identityPub), outside the closed list").toEqual([]);
  });

  it("theF3ScannerSeesPlantedMakers", () => {
    expect(f3FromAnEk.test(code("const f3 = await IdentityF3.compute(pub, ek, place);\n"))).toBe(true);
    expect(f3FromAnEk.test(code("const pair = await AccountKem.fromIdentitySeed(seed);\n"))).toBe(true);
    expect(f3FromAnEk.test(code("const ok = MlKem768.ekPasses(ek);\n"))).toBe(true);
    expect(f3FromAnEk.test(code("const f3 = await IdentityF3.fromEkHash(pub, kemKey, place);\n"))).toBe(false);
    expect(f3FromAnEk.test(code("// IdentityF3.compute(pub, ek, place)\nconst x = 1;\n"))).toBe(false);
  });

  it("theAnchorsF3IsNeverMadeFromAnMlKemKeyInHand", () => {
    const files = productSources();
    expect(Seam.ANCHOR_SOURCES.length, "the anchor is made somewhere").toBeGreaterThan(0);
    for (const rel of Seam.ANCHOR_SOURCES) expect(files.has(rel), `the anchor source ${rel} exists`).toBe(true);
    expect(Seam.ANCHOR_SOURCES.filter((rel) => f3FromAnEk.test(code(files.get(rel)!))), "an anchor source makes F3 from an ML-KEM key in hand").toEqual([]);
  });

  it("theSitesThatShowAnOpenedAccountsIdGoThroughTheOneCall", () => {
    expect(namesTheCall(code(`const id = ${Seam.ACCOUNT_ID_CALL}(opened);\n`)), "the call scanner sees a planted call").toBe(true);
    expect(namesTheCall(code(`// ${Seam.ACCOUNT_ID_CALL}(opened)\nconst id = 1;\n`)), "a call in a comment is not a call").toBe(false);
    const files = productSources();
    for (const rel of Seam.OPENED_ID_SITES) {
      expect(existsSync(join(repo, rel)), `the site ${rel} exists`).toBe(true);
      expect(namesTheCall(code(files.get(rel) ?? "")), `${rel} shows an opened account's ID through ${Seam.ACCOUNT_ID_CALL}`).toBe(true);
    }
  });
});
