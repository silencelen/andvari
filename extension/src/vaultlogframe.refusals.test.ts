// The strict vault-log parse refuses everything that is not exactly the canonical rendering of one of the ten
// templates (design 2026-11-15-onboarding-trust §2, §3.1, §3.2): a cut or lengthened frame, a wrong kind, a field
// out of order, a missing or extra field, any byte the canonical form would not have. Each refusal is its own test.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import nacl from "tweetnacl";
import { b64Encode, MAGIC, signedMessage } from "./statement.ts";
import { LOG_KINDS, logSignatureValid, logSignerMapsTo, parseLogFrame, parseLogStatement } from "./vaultlogframe.ts";

const VAULT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const ALICE = "11111111-1111-4111-8111-111111111111";
const BOB = "22222222-2222-4222-8222-222222222222";
const PREV = "ab".repeat(32);
const ZERO = "0".repeat(64);
const KEY = b64Encode(new Uint8Array(32).fill(7));
const ID16 = b64Encode(new Uint8Array(16).fill(9));
const AT = 1763164800000;

const TAILS: Record<string, string> = {
  genesis: `,"ownerKey":"${KEY}","vkCommit":"${PREV}"`,
  add: `,"member":"${BOB}","memberKey":"${KEY}","role":"writer","grantId":"${ID16}"`,
  role: `,"member":"${BOB}","role":"reader"`,
  remove: `,"member":"${BOB}"`,
  leave: "",
  offer: `,"to":"${BOB}","toKey":"${KEY}","offerId":"${ID16}","expiresAt":${AT + 1000}`,
  cancel: `,"offerId":"${ID16}"`,
  accept: `,"offerId":"${ID16}"`,
  delete: `,"deleteId":"${ID16}"`,
  restore: `,"deleteId":"${ID16}"`,
};

const head = (kind: string, seq: number, prev: string) =>
  `"v":2,"purpose":"vault-log","vaultId":"${VAULT}","seq":${seq},"prev":"${prev}","kind":"${kind}","actor":"${ALICE}","at":${AT}`;
/** The canonical statement of `kind` at its first legal position. */
const canonical = (kind: string) => (kind === "genesis" ? `{${head(kind, 0, ZERO)}${TAILS[kind]}}` : `{${head(kind, 1, PREV)}${TAILS[kind]}}`);

const signer = nacl.sign.keyPair.fromSeed(new Uint8Array(32).fill(5));
const ascii = (s: string) => new TextEncoder().encode(s);
function frameOf(statement: Uint8Array | string, code = 0x03): Uint8Array {
  const st = typeof statement === "string" ? ascii(statement) : statement;
  const sig = nacl.sign.detached(signedMessage(code, signer.publicKey, st), signer.secretKey);
  const out = new Uint8Array(101 + st.length);
  out.set(MAGIC, 0);
  out[4] = code;
  out.set(signer.publicKey, 5);
  out.set(sig, 37);
  out.set(st, 101);
  return out;
}
const verdict = (frame: Uint8Array) => {
  const r = parseLogFrame(frame);
  return r.ok ? "ok" : r.verdict;
};
const stVerdict = (s: string) => {
  const r = parseLogStatement(ascii(s));
  return r.ok ? "ok" : r.verdict;
};

test("each of the ten kinds parses in its canonical form, and its signature verifies", () => {
  assert.deepEqual([...LOG_KINDS], ["genesis", "add", "role", "remove", "leave", "offer", "cancel", "accept", "delete", "restore"]);
  for (const kind of LOG_KINDS) {
    const parsed = parseLogFrame(frameOf(canonical(kind)));
    assert.ok(parsed.ok, kind);
    if (!parsed.ok) continue;
    assert.equal(parsed.value.values.kind, kind);
    assert.equal(logSignatureValid(parsed.value), true, kind);
  }
});

test("a truncated frame is refused: cut inside the signature, and cut by one statement byte", () => {
  const frame = frameOf(canonical("add"));
  assert.equal(verdict(frame.slice(0, 80)), "bad_frame");
  assert.equal(verdict(frame.slice(0, 102)), "bad_frame");
  assert.equal(verdict(frame.slice(0, 3)), "bad_frame");
  assert.equal(verdict(frame.slice(0, frame.length - 1)), "non_canonical");
});

test("a trailing byte after the statement is refused", () => {
  const frame = frameOf(canonical("remove"));
  for (const extra of [0x7d, 0x20, 0x00, 0x0a, 0x2c]) {
    const longer = new Uint8Array(frame.length + 1);
    longer.set(frame);
    longer[frame.length] = extra;
    assert.equal(verdict(longer), "non_canonical", `0x${extra.toString(16)}`);
  }
});

test("a wrong kind is refused: one outside the ten, and one whose fields are another kind's", () => {
  assert.equal(verdict(frameOf(canonical("remove").replace('"kind":"remove"', '"kind":"rename"'))), "non_canonical");
  assert.equal(verdict(frameOf(canonical("remove").replace('"kind":"remove"', '"kind":"leave"'))), "non_canonical");
  assert.equal(verdict(frameOf(canonical("cancel").replace('"kind":"cancel"', '"kind":"delete"'))), "non_canonical");
  assert.equal(verdict(frameOf(canonical("add").replace('"kind":"add"', '"kind":"Add"'))), "non_canonical");
});

test("a field out of template order is refused, in the head and in the tail", () => {
  const swappedHead = canonical("leave").replace(`"actor":"${ALICE}","at":${AT}`, `"at":${AT},"actor":"${ALICE}"`);
  assert.equal(verdict(frameOf(swappedHead)), "non_canonical");
  const swappedTail = canonical("add").replace(`"memberKey":"${KEY}","role":"writer"`, `"role":"writer","memberKey":"${KEY}"`);
  assert.equal(verdict(frameOf(swappedTail)), "non_canonical");
  const kindLast = canonical("delete").replace(`"kind":"delete",`, "").replace("}", `,"kind":"delete"}`);
  assert.equal(verdict(frameOf(kindLast)), "non_canonical");
});

test("a missing field, an extra field and a repeated field are refused", () => {
  assert.equal(stVerdict(canonical("add").replace(`,"grantId":"${ID16}"`, "")), "non_canonical");
  assert.equal(stVerdict(canonical("leave").replace("}", `,"member":"${BOB}"}`)), "non_canonical");
  assert.equal(stVerdict(canonical("remove").replace("}", `,"member":"${BOB}"}`)), "non_canonical");
  assert.equal(stVerdict(canonical("role").replace(`"role":"reader"`, `"role":"reader","role":"writer"`)), "non_canonical");
});

test("any byte the canonical form would not have is refused", () => {
  const add = canonical("add");
  assert.equal(stVerdict(add.replace(`"seq":1`, `"seq": 1`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"seq":1`, `"seq":01`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"seq":1`, `"seq":1.0`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"seq":1`, `"seq":"1"`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"role":"writer"`, `"role":"wr\\u0069ter"`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"role":"writer"`, `"role":"owner"`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"grantId":"${ID16}"`, `"grantId":"${ID16}A"`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"grantId":"${ID16}"`, `"grantId":"${ID16.slice(0, 21)}B"`)), "non_canonical"); // non-zero trailing bits
  assert.equal(stVerdict(add.replace(`"memberKey":"${KEY}"`, `"memberKey":"${KEY}="`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"at":${AT}`, `"at":0`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"seq":1`, `"seq":9007199254740992`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"prev":"${PREV}"`, `"prev":"${PREV.toUpperCase()}"`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"member":"${BOB}"`, `"member":["${BOB}"]`)), "non_canonical");
  assert.equal(stVerdict(add.replace(`"actor":"${ALICE}"`, `"actor":"${ALICE}${String.fromCharCode(0xe9)}"`)), "non_canonical");
  assert.equal(stVerdict(canonical("offer").replace(`"expiresAt":${AT + 1000}`, `"expiresAt":0`)), "non_canonical");
  assert.equal(stVerdict(`[${add}]`), "non_canonical");
  assert.equal(stVerdict("{}"), "non_canonical");
});

test("the template rules and the head literals are bad_statement", () => {
  assert.equal(stVerdict(canonical("genesis").replace(`"seq":0`, `"seq":1`)), "bad_statement");
  assert.equal(stVerdict(canonical("genesis").replace(`"prev":"${ZERO}"`, `"prev":"${PREV}"`)), "bad_statement");
  assert.equal(stVerdict(canonical("add").replace(`"seq":1`, `"seq":0`)), "bad_statement");
  assert.equal(stVerdict(canonical("leave").replace(`"seq":1`, `"seq":0`).replace(PREV, ZERO)), "bad_statement");
  assert.equal(stVerdict(canonical("add").replace(`"v":2`, `"v":3`)), "bad_statement");
  assert.equal(stVerdict(canonical("add").replace(`"purpose":"vault-log"`, `"purpose":"instance-card"`)), "bad_statement");
  assert.equal(stVerdict(canonical("add").replace(`"purpose":"vault-log"`, `"purpose":"vault-logs"`)), "non_canonical");
  assert.equal(stVerdict(canonical("add").replace(`"prev":"${PREV}"`, `"prev":"${ZERO}"`)), "ok"); // a zero prev later is the chain's bad_prev
});

test("the frame: wrong magic, another purpose code, a reserved code, too long", () => {
  const frame = frameOf(canonical("add"));
  const changed = (i: number, b: number) => {
    const c = frame.slice();
    c[i] = b;
    return c;
  };
  assert.equal(verdict(changed(3, 0x03)), "unknown_format");
  assert.equal(verdict(changed(0, 0x62)), "unknown_format");
  assert.equal(verdict(frameOf(canonical("add"), 0x04)), "bad_frame");
  assert.equal(verdict(frameOf(canonical("add"), 0x0b)), "bad_frame");
  assert.equal(verdict(frameOf(canonical("add"), 0x00)), "bad_frame");
  const tooLong = new Uint8Array(101 + 1025);
  tooLong.set(frame.subarray(0, 101));
  tooLong.fill(0x20, 101);
  assert.equal(verdict(tooLong), "bad_frame");
});

test("the signature covers the purpose code, the signer and every statement byte", () => {
  const frame = frameOf(canonical("role"));
  const parsed = parseLogFrame(frame);
  assert.ok(parsed.ok);
  if (!parsed.ok) return;
  assert.equal(logSignatureValid(parsed.value), true);
  const flipped = frame.slice();
  flipped[40] = flipped[40]! ^ 0x01;
  const p2 = parseLogFrame(flipped);
  assert.ok(p2.ok && !logSignatureValid(p2.value));
  // The same statement signed under the instance-card code does not verify as a log entry.
  const other = frameOf(canonical("role"), 0x04);
  other[4] = 0x03;
  const p3 = parseLogFrame(other);
  assert.ok(p3.ok && !logSignatureValid(p3.value));
});

test("signer binding refuses a key that is not 32 bytes", () => {
  const parsed = parseLogFrame(frameOf(canonical("leave")));
  assert.ok(parsed.ok);
  if (!parsed.ok) return;
  assert.equal(logSignerMapsTo(parsed.value, new Uint8Array(31)), false);
  assert.equal(logSignerMapsTo(parsed.value, new Uint8Array(33)), false);
  assert.equal(logSignerMapsTo(parsed.value, new Uint8Array(32)), false);
});
