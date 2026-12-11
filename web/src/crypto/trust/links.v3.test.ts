import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import { CryptoError, initSodium } from "../sodium";
import { verdictOf } from "./checked";
import { encodeStatement, parseStatement } from "./codec";
import { vector } from "./vectors";

beforeAll(async () => {
  await initSodium();
});

/**
 * Version-3 link statements on the web (spec 01 §5.1 "Version-3 templates"; spec 05: the web never creates, opens or
 * answers a link). The web holds the link templates only because its codec is graded on the shared `statement-v2.json`;
 * it has no link reader and no link writer of its own. So:
 *
 * 1. The codec's link templates are the version-3 ones, in the spec's order, and match the regenerated vector file.
 * 2. Read with no version named, or with version 3, a version-3 link statement parses; a version-2 one (the old key set)
 *    is `bad_statement`, and so is a version-3 key set marked 2. Named version 2, nothing parses: there is no
 *    version-2 link template left.
 * 3. The writer writes the version-3 template and nothing else: the old key set is refused under every version.
 * 4. Source guard over the web's and the extension's product files: the link purposes are named only in the codec and
 *    frame tables (and the extension's purpose-code table); no file names a link's envelope AD or a `/links` route. The
 *    extension makes and reads no link.
 *
 * There is no input-copy test here: no web function takes a link's bytes from a caller (the codec takes statement
 * bytes it only reads). Change an assertion only with a written security review.
 */

const LINK_ID = "AAECAwQFBgcICQoLDA0ODw";
const ALICE = "11111111-1111-4111-8111-111111111111";
const BOB = "22222222-2222-4222-8222-222222222222";
const INSTANCE = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const ALICE_KEY = "QUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUE";
const BOB_KEY = "QkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkI";
const ALICE_KEM = "a1".repeat(32);
const BOB_KEM = "b2".repeat(32);
const NAME = "QWxpY2U"; // "Alice"
const NONCE = "Tk5OTk5OTk5OTk5OTk5OTk5OTk5OTk5OTk5OTk5OTk4";
const T0 = "1794744000000";
const EXPIRES = "1794744600000";

const OFFER_FIELDS: Record<string, string> = {
  linkId: LINK_ID, kind: "connect", origin: "https://vault.example.org", instanceId: INSTANCE, cardHash: "ab".repeat(32), from: ALICE,
  fromKey: ALICE_KEY, fromKem: ALICE_KEM, fromPqSig: "none", name: NAME, commit: "cd".repeat(32), expiresAt: EXPIRES, issuedAt: T0,
};
const ANSWER_FIELDS: Record<string, string> = {
  linkId: LINK_ID, offerHash: "ef".repeat(32), to: ALICE, toKey: ALICE_KEY, toKem: ALICE_KEM, toPqSig: "none", from: BOB, fromKey: BOB_KEY,
  fromKem: BOB_KEM, fromPqSig: "none", name: NAME, nonce: NONCE, issuedAt: T0,
};

const OFFER_V3_KEYS = [
  "v", "purpose", "linkId", "kind", "origin", "instanceId", "cardHash", "from", "fromKey", "fromKem", "fromPqSig", "name", "commit", "expiresAt", "issuedAt",
];
const ANSWER_V3_KEYS = [
  "v", "purpose", "linkId", "offerHash", "to", "toKey", "toKem", "toPqSig", "from", "fromKey", "fromKem", "fromPqSig", "name", "nonce", "issuedAt",
];
const NUMERIC = new Set(["v", "expiresAt", "issuedAt"]);

/** The canonical rendering of [values] in [keys] order, written by hand: numbers bare, everything else quoted. */
function render(keys: readonly string[], values: Record<string, string>): Uint8Array {
  const body = keys.map((k) => `"${k}":${NUMERIC.has(k) ? values[k] : `"${values[k]}"`}`).join(",");
  return new TextEncoder().encode(`{${body}}`);
}

const offerV3 = (over: Record<string, string> = {}) => render(OFFER_V3_KEYS, { v: "3", purpose: "link-offer", ...OFFER_FIELDS, ...over });
const answerV3 = (over: Record<string, string> = {}) => render(ANSWER_V3_KEYS, { v: "3", purpose: "link-answer", ...ANSWER_FIELDS, ...over });
const without = (keys: readonly string[], drop: readonly string[]) => keys.filter((k) => !drop.includes(k));
const OFFER_V2_KEYS = without(OFFER_V3_KEYS, ["fromKem", "fromPqSig"]);
const ANSWER_V2_KEYS = without(ANSWER_V3_KEYS, ["toKem", "toPqSig", "fromKem", "fromPqSig"]);
const offerV2 = (v = "2") => render(OFFER_V2_KEYS, { v, purpose: "link-offer", ...OFFER_FIELDS });
const answerV2 = (v = "2") => render(ANSWER_V2_KEYS, { v, purpose: "link-answer", ...ANSWER_FIELDS });
const fieldsOf = (all: Record<string, string>, keys: readonly string[]) => Object.fromEntries(keys.filter((k) => k in all).map((k) => [k, all[k]!]));
const text = (b: Uint8Array) => new TextDecoder().decode(b);

describe("link statements, version 3 (web codec)", () => {
  it("the regenerated vector file's link templates are the version-3 ones", () => {
    const v = vector("statement-v2.json");
    expect((v.templates["link-offer"] as [string, string][]).map(([k]) => k)).toEqual(OFFER_V3_KEYS);
    expect((v.templates["link-answer"] as [string, string][]).map(([k]) => k)).toEqual(ANSWER_V3_KEYS);
  });

  it("a version-3 link statement parses with no version named, and with version 3", () => {
    for (const [purpose, bytes, fields] of [
      ["link-offer", offerV3(), OFFER_FIELDS],
      ["link-answer", answerV3(), ANSWER_FIELDS],
    ] as const) {
      for (const parsed of [parseStatement(purpose, bytes), parseStatement(purpose, bytes, 3)]) {
        expect(verdictOf(parsed), purpose).toBe("ok");
        if (parsed.ok) for (const [k, x] of Object.entries(fields)) expect(parsed.value[k], `${purpose}: ${k}`).toBe(x);
      }
    }
  });

  it("a version-2 link statement is bad_statement under every version", () => {
    for (const [purpose, v2, v3marked2] of [
      ["link-offer", offerV2(), offerV3({ v: "2" })],
      ["link-answer", answerV2(), answerV3({ v: "2" })],
    ] as const) {
      expect(verdictOf(parseStatement(purpose, v2)), `${purpose}: the old key set`).toBe("bad_statement");
      expect(verdictOf(parseStatement(purpose, v2, 3)), `${purpose}: the old key set, version 3 named`).toBe("bad_statement");
      expect(verdictOf(parseStatement(purpose, v3marked2)), `${purpose}: the new key set marked 2`).toBe("bad_statement");
      // Named version 2: there is no version-2 link template left to read it under.
      let named: string;
      try {
        named = verdictOf(parseStatement(purpose, v2, 2));
      } catch (e) {
        expect(e).toBeInstanceOf(CryptoError);
        named = "refused";
      }
      expect(named, `${purpose}: version 2 named`).not.toBe("ok");
    }
    // The old key set marked 3: one of the two refusals, never ok.
    expect(["bad_statement", "non_canonical"]).toContain(verdictOf(parseStatement("link-offer", offerV2("3"))));
    expect(["bad_statement", "non_canonical"]).toContain(verdictOf(parseStatement("link-answer", answerV2("3"))));
  });

  it("the writer writes the version-3 template and refuses the old key set under every version", () => {
    expect(text(encodeStatement("link-offer", OFFER_FIELDS))).toBe(text(offerV3()));
    expect(text(encodeStatement("link-answer", ANSWER_FIELDS))).toBe(text(answerV3()));
    expect(text(encodeStatement("link-offer", OFFER_FIELDS, {}, 3))).toBe(text(offerV3()));
    for (const [purpose, all, v2keys] of [
      ["link-offer", OFFER_FIELDS, OFFER_V2_KEYS],
      ["link-answer", ANSWER_FIELDS, ANSWER_V2_KEYS],
    ] as const) {
      const old = fieldsOf(all, v2keys);
      expect(() => encodeStatement(purpose, old), `${purpose}: default`).toThrow(CryptoError);
      expect(() => encodeStatement(purpose, old, {}, 3), `${purpose}: version 3`).toThrow(CryptoError);
      expect(() => encodeStatement(purpose, old, {}, 2), `${purpose}: version 2`).toThrow(CryptoError);
      expect(() => encodeStatement(purpose, all, {}, 2), `${purpose}: the new fields under version 2`).toThrow(CryptoError);
    }
    // A key hash outside its grammar is refused (hex64: 64 lowercase hex characters).
    expect(() => encodeStatement("link-offer", { ...OFFER_FIELDS, fromKem: "A1".repeat(32) })).toThrow(CryptoError);
    expect(() => encodeStatement("link-answer", { ...ANSWER_FIELDS, toKem: "a1".repeat(31) })).toThrow(CryptoError);
  });
});

// ---------------------------------------------------------------------------------------------------- source guard

const repo = fileURLToPath(new URL("../../../../", import.meta.url));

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
  walk(join(repo, "extension", "src"));
  expect(out.size, `the walk found the product sources (${out.size} files)`).toBeGreaterThan(100);
  for (const f of PURPOSE_TABLES) expect(out.has(f), `the walk reached ${f}`).toBe(true);
  return out;
}

/** `text` without comments: a name in a comment is not a use. Strings stay. */
function code(src: string): string {
  let out = "";
  let i = 0;
  let quote: string | null = null;
  while (i < src.length) {
    const ch = src[i]!;
    const next = src[i + 1];
    if (quote !== null) {
      out += ch;
      if (ch === "\\" && i + 1 < src.length) {
        out += next;
        i += 2;
        continue;
      }
      if (ch === quote || (ch === "\n" && quote !== "`")) quote = null;
      i++;
      continue;
    }
    if (ch === "/" && next === "/" && src[i - 1] !== "\\") {
      while (i < src.length && src[i] !== "\n") i++;
      continue;
    }
    if (ch === "/" && next === "*" && src[i - 1] !== "\\") {
      const end = src.indexOf("*/", i + 2);
      i = end < 0 ? src.length : end + 2;
      out += " ";
      continue;
    }
    if (ch === '"' || ch === "'" || ch === "`") quote = ch;
    out += ch;
    i++;
  }
  return out;
}

/** The files that may name a link purpose: the web codec and frame tables, and the extension's purpose-code table. */
const PURPOSE_TABLES = ["web/src/crypto/trust/codec.ts", "web/src/crypto/trust/frame.ts", "extension/src/statement.ts"];
const EXTENSION_TABLE = "extension/src/statement.ts";

const LINK_PURPOSE = /link-(?:offer|answer)/;
const LINK_AD = /link-(?:offer|answer)\||\blink(?:Offer|Answer)Ad\b|\bAd\s*\.\s*link(?:Offer|Answer)\b/;
const LINK_ROUTE = /["'`](?:\/api\/v1)?\/links\b/;

function linkFaults(sources: Map<string, string>): string[] {
  const out: string[] = [];
  for (const [rel, src] of sources) {
    const c = code(src);
    if (!PURPOSE_TABLES.includes(rel) && LINK_PURPOSE.test(c)) out.push(`${rel}: names a link purpose`);
    if (LINK_AD.test(c)) out.push(`${rel}: names a link's envelope AD`);
    if (LINK_ROUTE.test(c)) out.push(`${rel}: names a /links route`);
    // The extension's table maps codes only: each link purpose once, and no link template.
    if (rel === EXTENSION_TABLE) {
      for (const p of ["link-offer", "link-answer"]) {
        const n = c.split(`"${p}"`).length - 1;
        if (n !== 1) out.push(`${rel}: ${p} named ${n} times (the purpose-code table only)`);
      }
    }
  }
  return out;
}

describe("LinksV3WebSourceGuard", () => {
  it("the scanner finds planted faults", () => {
    const planted = new Map<string, string>([
      ["web/src/vault/links.ts", `export const p = "link-offer";`],
      ["web/src/api/links.ts", `const r = await get(\`/api/v1/links/\${id}\`);`],
      ["extension/src/links.ts", `const ad = utf8("andvari/v2|link-answer|" + id);`],
      ["web/src/crypto/trust/codec.ts", `const T = { "link-offer": [] };`],
      ["web/src/ui/comment.ts", `/** shows the link-offer banner */\nconst x = 1;`],
      [EXTENSION_TABLE, `const PURPOSE_CODES = { "link-offer": 0x06, "link-answer": 0x07 };\nconst TEMPLATES = { "link-offer": [] };`],
    ]);
    expect(linkFaults(planted)).toEqual([
      "web/src/vault/links.ts: names a link purpose",
      "web/src/api/links.ts: names a /links route",
      "extension/src/links.ts: names a link purpose",
      "extension/src/links.ts: names a link's envelope AD",
      `${EXTENSION_TABLE}: link-offer named 2 times (the purpose-code table only)`,
    ]);
  });

  it("the web and the extension make and read no link", () => {
    expect(linkFaults(productSources())).toEqual([]);
  });
});
