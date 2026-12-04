// The Ed25519-to-X25519 public-key map (x25519image.ts) answers exactly as libsodium's
// crypto_sign_ed25519_pk_to_curve25519 does, which the Kotlin and web engines call. A wrong accept would bind a log
// entry to a member key it does not belong to. The extension does not depend on libsodium: its answers are recorded once in
// x25519image.libsodium-answers.json, and every row there is compared with x25519Image, byte for byte:
//  - edge: every y in 0..40 and p - 20..p + 18, each with either top bit (y >= p, the identity, the point of order
//    2 and x = 0 with the sign bit set among them); the eight small-order points, their negations and each with its
//    top bit flipped; and for 10 real keys A, -A and A + T for each of the eight torsion points T;
//  - realKeys: 200 Ed25519 public keys from fixed seeds;
//  - random: 1000 fixed 32-byte strings, libsodium's accept or refuse and its image.
// The fixture is test data only: the bundle does not hold it.
import { strict as assert } from "node:assert";
import { readdirSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import nacl from "tweetnacl";
import { x25519Image } from "./x25519image.ts";

type Row = [string, "ok" | "refused", string];
const answers = JSON.parse(readFileSync(new URL("./x25519image.libsodium-answers.json", import.meta.url), "utf8")) as {
  edge: Row[];
  realKeys: Row[];
  random: Row[];
};
const hex = (b: Uint8Array | null) => (b === null ? "refused" : Buffer.from(b).toString("hex"));
const bytes = (h: string) => new Uint8Array(Buffer.from(h, "hex"));

/** Every row: x25519Image gives libsodium's image where it accepted, and null where it refused. */
function compareAll(rows: Row[], group: string) {
  for (const [input, verdict, image] of rows) {
    assert.equal(input.length, 64, `${group}: ${input}`);
    assert.equal(hex(x25519Image(bytes(input))), verdict === "ok" ? image : "refused", `${group}: ${input}`);
  }
}

test("the fixture holds every group, in full", () => {
  assert.equal(answers.realKeys.length, 200);
  assert.equal(answers.random.length, 1000);
  assert.ok(answers.edge.length >= 200, `edge rows ${answers.edge.length}`);
  for (const group of [answers.edge, answers.realKeys, answers.random])
    for (const [input, verdict, image] of group) {
      assert.match(input, /^[0-9a-f]{64}$/);
      assert.ok(verdict === "ok" ? /^[0-9a-f]{64}$/.test(image) : verdict === "refused" && image === "", input);
    }
  assert.ok(answers.realKeys.every((r) => r[1] === "ok"));
  const accepted = answers.random.filter((r) => r[1] === "ok").length;
  assert.ok(accepted > 0 && accepted < 1000, `random accepted ${accepted}`);
});

test("the edge set: the same answer as libsodium on every row", () => {
  compareAll(answers.edge, "edge");
});

test("200 real keys: the same image as libsodium, byte for byte", () => {
  compareAll(answers.realKeys, "realKeys");
});

test("1000 random byte strings: the same answer as libsodium, accept or refuse", () => {
  compareAll(answers.random, "random");
});

test("the identity and every y >= p are refused, with either top bit", () => {
  const P = 2n ** 255n - 19n;
  const encodeY = (y: bigint, top: boolean) => {
    const out = new Uint8Array(32);
    let n = y;
    for (let i = 0; i < 32; i++, n >>= 8n) out[i] = Number(n & 0xffn);
    if (top) out[31] = out[31]! | 0x80;
    return out;
  };
  const edge = new Map(answers.edge.map((r) => [r[0], r[1]]));
  const cases = [encodeY(1n, false), encodeY(1n, true)];
  for (let k = 0n; k <= 18n; k++) cases.push(encodeY(P + k, false), encodeY(P + k, true));
  for (const c of cases) {
    assert.equal(edge.get(hex(c)), "refused", `libsodium on ${hex(c)}`);
    assert.equal(x25519Image(c), null, hex(c));
  }
});

test("a key that is not 32 bytes is refused", () => {
  const pub = nacl.sign.keyPair.fromSeed(new Uint8Array(32).fill(3)).publicKey;
  assert.equal(x25519Image(pub.subarray(0, 31)), null);
  const longer = new Uint8Array(33);
  longer.set(pub);
  assert.equal(x25519Image(longer), null);
});

test("libsodium stays out of the extension: no source file imports it and the package does not name it", () => {
  const dir = fileURLToPath(new URL(".", import.meta.url));
  const sources = readdirSync(dir).filter((f) => f.endsWith(".ts"));
  assert.ok(sources.length > 10);
  for (const f of sources) assert.doesNotMatch(readFileSync(dir + f, "utf8"), /from\s+["']libsodium|require\(\s*["']libsodium/, f);
  const pkg = JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8"));
  const named = [...Object.keys(pkg.dependencies ?? {}), ...Object.keys(pkg.devDependencies ?? {})];
  assert.equal(named.some((d: string) => d.includes("sodium")), false);
});
