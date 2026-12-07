// The extension's passkey authenticator against the shared vectors and the shared core's rules: UP, BE and BS always,
// AT at creation, UV only when the person was verified for the request, counter 0, attestation none with an empty
// statement, the one AAGUID, a 16-byte random credential id, the rpId compared exactly, ES256 (-7) only.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import {
  ALG_ES256,
  authenticationResponseJson,
  cborDecode,
  clientDataHash,
  decodeCoseEs256,
  decodePkcs8,
  FLAG_AT,
  FLAG_BE,
  FLAG_BS,
  FLAG_UP,
  FLAG_UV,
  passkeyAaguid,
  passkeyCandidates,
  passkeyCreate,
  passkeyGet,
  registrationResponseJson,
  signedBytes,
  verifyEs256,
  type CborValue,
  type PasskeyCreateRequest,
  type PasskeyGetRequest,
  type PasskeyKeyRecord,
  type PublicKeyCredentialParam,
} from "./passkey.ts";
import { b64Strict } from "./statement.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
type CreateCase = { name: string; userVerified: boolean; flags: number; clientDataHashB64: string; authenticatorDataB64: string; attestationObjectB64: string; registrationResponseJson: string };
type GetCase = { name: string; userVerified: boolean; flags: number; clientDataHashB64: string; authenticatorDataB64: string; signatureDerB64: string; authenticationResponseJson: string };
const A = (
  JSON.parse(readFileSync(vectorsDir + "passkey.json", "utf-8")) as {
    authenticator: {
      rpId: string;
      credentialIdB64: string;
      userHandleB64: string;
      pkcs8B64: string;
      aaguidB64: string;
      publicKeySpkiB64: string;
      createClientDataJsonB64: string;
      getClientDataJsonB64: string;
      create: CreateCase[];
      get: GetCase[];
    };
    pkcs8: { xB64: string; yB64: string }[];
    pkcs8Refused: { why: string; pkcs8B64: string }[];
    pkcs8PairRefused: { why: string; pkcs8B64: string }[];
  }
);
const V = A.authenticator;

const u = (s: string): Uint8Array => {
  const b = b64Strict(s);
  assert.ok(b, `not base64url: ${s}`);
  return b;
};
const hex = (b: Uint8Array): string => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
const eq = (a: Uint8Array | null | undefined, b: Uint8Array, why: string): void => {
  assert.ok(a, why);
  assert.equal(hex(a), hex(b), why);
};

const ES256: PublicKeyCredentialParam = { type: "public-key", alg: -7 };
const HASH = new Uint8Array(32).fill(7);

function createRequest(over: Partial<PasskeyCreateRequest> = {}): PasskeyCreateRequest {
  return {
    rpId: V.rpId,
    rpName: "Example",
    userHandle: u(V.userHandleB64),
    userName: "a@example.com",
    userDisplayName: null,
    pubKeyCredParams: [ES256],
    excludeCredentials: [],
    clientDataHash: HASH,
    userVerified: false,
    ...over,
  };
}

function getRequest(over: Partial<PasskeyGetRequest> = {}): PasskeyGetRequest {
  return { rpId: V.rpId, allowCredentials: [], clientDataHash: HASH, userVerified: false, ...over };
}

function record(over: Partial<PasskeyKeyRecord> = {}): PasskeyKeyRecord {
  return { credentialId: u(V.credentialIdB64), rpId: V.rpId, userHandle: u(V.userHandleB64), privateKeyPkcs8: u(V.pkcs8B64), alg: -7, ...over };
}

/** The entries of a canonical CBOR map with text keys, by key. */
function textMap(value: CborValue | null): Map<string, CborValue> {
  assert.ok(value && value.t === "map");
  return new Map(value.v.map(([k, v]) => [k.t === "text" ? k.v : "?", v]));
}

/** The parts of a creation's authenticatorData. */
function readAuthData(a: Uint8Array): { flags: number; count: number; aaguid: Uint8Array; credentialId: Uint8Array; cose: Uint8Array } {
  const n = (a[53]! << 8) | a[54]!;
  return {
    flags: a[32]!,
    count: new DataView(a.buffer, a.byteOffset + 33, 4).getUint32(0),
    aaguid: a.subarray(37, 53),
    credentialId: a.subarray(55, 55 + n),
    cose: a.subarray(55 + n),
  };
}

test("create known answers: authenticatorData, attestationObject, SPKI and the registration JSON of both vectors", async () => {
  eq(await clientDataHash(u(V.createClientDataJsonB64)), u(V.create[0]!.clientDataHashB64), "create client data hash");
  assert.equal(V.create.length, 2);
  for (const c of V.create) {
    const out = await passkeyCreate(createRequest({ clientDataHash: u(c.clientDataHashB64), userVerified: c.userVerified }), [], {
      credentialId: u(V.credentialIdB64),
      pkcs8: u(V.pkcs8B64),
    });
    assert.equal(out.kind, "created", c.name);
    if (out.kind !== "created") continue;
    eq(out.authenticatorData, u(c.authenticatorDataB64), c.name);
    eq(out.attestationObject, u(c.attestationObjectB64), c.name);
    eq(out.publicKeySpki, u(V.publicKeySpkiB64), c.name);
    eq(out.record.credentialId, u(V.credentialIdB64), c.name);
    eq(out.record.userHandle, u(V.userHandleB64), c.name);
    eq(out.record.privateKeyPkcs8, u(V.pkcs8B64), c.name);
    assert.equal(out.record.rpId, V.rpId);
    assert.equal(out.record.alg, ALG_ES256);
    assert.equal(out.authenticatorData[32], c.flags, c.name);
    assert.equal(registrationResponseJson(out, u(V.createClientDataJsonB64)), c.registrationResponseJson, c.name);
  }
});

test("get known answers: authenticatorData, a signature that verifies, and the authentication JSON of both vectors", async () => {
  eq(await clientDataHash(u(V.getClientDataJsonB64)), u(V.get[0]!.clientDataHashB64), "get client data hash");
  const x = u(A.pkcs8[0]!.xB64);
  const y = u(A.pkcs8[0]!.yB64);
  assert.equal(V.get.length, 2);
  for (const c of V.get) {
    const hash = u(c.clientDataHashB64);
    const out = await passkeyGet(getRequest({ clientDataHash: hash, userVerified: c.userVerified }), record());
    assert.equal(out.kind, "signed", c.name);
    if (out.kind !== "signed") continue;
    eq(out.authenticatorData, u(c.authenticatorDataB64), c.name);
    eq(out.credentialId, u(V.credentialIdB64), c.name);
    eq(out.userHandle, u(V.userHandleB64), c.name);
    assert.ok(await verifyEs256(x, y, signedBytes(out.authenticatorData, hash), out.signature), c.name);
    assert.ok(await verifyEs256(x, y, signedBytes(u(c.authenticatorDataB64), hash), u(c.signatureDerB64)), c.name);
    const pinned = { ...out, signature: u(c.signatureDerB64) };
    assert.equal(authenticationResponseJson(pinned, u(V.getClientDataJsonB64)), c.authenticationResponseJson, c.name);
  }
});

test("a fresh creation: attestationObject decodes to fmt none, empty attStmt, the flags, the AAGUID, counter 0 and the COSE key", async () => {
  eq(passkeyAaguid(), Uint8Array.from(Buffer.from("6d7d2a6603b5451a8df2548cef2f342a", "hex")), "AAGUID");
  eq(passkeyAaguid(), u(V.aaguidB64), "AAGUID of the vectors");
  for (const verified of [false, true]) {
    const out = await passkeyCreate(createRequest({ userVerified: verified }), []);
    assert.equal(out.kind, "created");
    if (out.kind !== "created") continue;
    const att = textMap(cborDecode(out.attestationObject));
    assert.deepEqual(att.get("fmt"), { t: "text", v: "none" });
    assert.deepEqual(att.get("attStmt"), { t: "map", v: [] });
    const authData = att.get("authData");
    assert.ok(authData && authData.t === "bytes");
    eq(authData.v, out.authenticatorData, "authData inside");
    const parts = readAuthData(out.authenticatorData);
    assert.equal(parts.flags, FLAG_UP | FLAG_BE | FLAG_BS | FLAG_AT | (verified ? FLAG_UV : 0));
    assert.equal(parts.count, 0);
    eq(parts.aaguid, passkeyAaguid(), "AAGUID");
    assert.equal(parts.credentialId.length, 16);
    eq(parts.credentialId, out.record.credentialId, "credential id");
    const cose = decodeCoseEs256(parts.cose);
    assert.ok(cose);
    eq(cose.x, out.publicKey.x, "x");
    eq(cose.y, out.publicKey.y, "y");
    assert.equal(out.record.privateKeyPkcs8.length, 138);
  }
});

test("two creations make two different credential ids and keys", async () => {
  const a = await passkeyCreate(createRequest(), []);
  const b = await passkeyCreate(createRequest(), []);
  assert.ok(a.kind === "created" && b.kind === "created");
  assert.notEqual(hex(a.record.credentialId), hex(b.record.credentialId));
  assert.notEqual(hex(a.publicKey.x), hex(b.publicKey.x));
});

test("a created key verifies the signature of a sign-in made with its record; UV only when verified", async () => {
  const made = await passkeyCreate(createRequest(), []);
  assert.equal(made.kind, "created");
  if (made.kind !== "created") return;
  for (const verified of [false, true]) {
    const out = await passkeyGet(getRequest({ userVerified: verified }), made.record);
    assert.equal(out.kind, "signed");
    if (out.kind !== "signed") continue;
    assert.equal(out.authenticatorData.length, 37);
    assert.equal(out.authenticatorData[32], FLAG_UP | FLAG_BE | FLAG_BS | (verified ? FLAG_UV : 0));
    eq(out.authenticatorData.subarray(33, 37), new Uint8Array(4), "counter 0");
    assert.ok(await verifyEs256(made.publicKey.x, made.publicKey.y, signedBytes(out.authenticatorData, HASH), out.signature));
  }
});

test("a creation that does not offer ES256 (-7, public-key) is declined, whatever else it offers", async () => {
  const offers: PublicKeyCredentialParam[][] = [[], [{ type: "public-key", alg: -8 }, { type: "public-key", alg: -257 }], [{ type: "other", alg: -7 }]];
  for (const params of offers) {
    assert.equal((await passkeyCreate(createRequest({ pubKeyCredParams: params }), [])).kind, "notSupported", JSON.stringify(params));
  }
  const mixed = await passkeyCreate(createRequest({ pubKeyCredParams: [{ type: "public-key", alg: -8 }, ES256] }), []);
  assert.equal(mixed.kind, "created");
});

test("the exclude list declines a creation only for a record of the same rpId; ES256 is judged first", async () => {
  const id = u(V.credentialIdB64);
  const mine = record();
  assert.equal((await passkeyCreate(createRequest({ excludeCredentials: [new Uint8Array(16), id] }), [mine])).kind, "excluded");
  assert.equal((await passkeyCreate(createRequest({ excludeCredentials: [id] }), [record({ rpId: "example.org" })])).kind, "created");
  assert.equal((await passkeyCreate(createRequest({ excludeCredentials: [new Uint8Array(16)] }), [mine])).kind, "created");
  assert.equal((await passkeyCreate(createRequest({ excludeCredentials: [id], pubKeyCredParams: [] }), [mine])).kind, "notSupported");
});

test("an rpId that differs by one character, case, a dot, a space or a subdomain is never offered and never signed", async () => {
  const near = ["example.con", "Example.com", "example.com.", "www.example.com", "example.co", " example.com", "exampl.com", "xample.com"];
  for (const rpId of near) {
    const r = record({ rpId });
    assert.deepEqual(passkeyCandidates(getRequest(), [r]), [], rpId);
    assert.equal((await passkeyGet(getRequest(), r)).kind, "notAllowed", rpId);
    assert.equal((await passkeyGet(getRequest({ rpId }), record())).kind, "notAllowed", rpId);
  }
  assert.equal((await passkeyGet(getRequest(), record())).kind, "signed");
  const empty = await passkeyGet(getRequest({ rpId: "" }), record({ rpId: "" }));
  assert.ok(empty.kind === "invalid" && empty.fault === "rpIdEmpty", empty.kind);
});

test("an empty rpId is the malformed-request answer on create and get, judged before the hash size", async () => {
  for (const size of [32, 31, 33]) {
    const made = await passkeyCreate(createRequest({ rpId: "", clientDataHash: new Uint8Array(size) }), []);
    assert.ok(made.kind === "invalid" && made.fault === "rpIdEmpty", `create ${size}: ${made.kind}`);
    const got = await passkeyGet(getRequest({ rpId: "", clientDataHash: new Uint8Array(size) }), record());
    assert.ok(got.kind === "invalid" && got.fault === "rpIdEmpty", `get ${size}: ${got.kind}`);
  }
});

test("a record whose credential id is not 1 to 1023 bytes is never offered, never signs and never excludes", async () => {
  const none = new Uint8Array(0);
  const blank = record({ credentialId: none });
  assert.deepEqual(passkeyCandidates(getRequest({ allowCredentials: [none] }), [blank]), []);
  assert.deepEqual(passkeyCandidates(getRequest(), [blank]), []);
  assert.equal((await passkeyGet(getRequest({ allowCredentials: [none] }), blank)).kind, "notAllowed");
  assert.equal((await passkeyGet(getRequest(), blank)).kind, "notAllowed");
  assert.equal((await passkeyCreate(createRequest({ excludeCredentials: [none] }), [blank])).kind, "created");
  const long = record({ credentialId: new Uint8Array(5000).fill(9) });
  assert.deepEqual(passkeyCandidates(getRequest(), [long]), []);
  assert.notEqual((await passkeyGet(getRequest(), long)).kind, "signed");
  assert.equal((await passkeyCreate(createRequest({ excludeCredentials: [long.credentialId] }), [long])).kind, "created");
  const over = record({ credentialId: new Uint8Array(1024).fill(3) });
  assert.equal((await passkeyGet(getRequest(), over)).kind, "notAllowed");
  const most = record({ credentialId: new Uint8Array(1023).fill(3) });
  assert.deepEqual(passkeyCandidates(getRequest(), [most]), [most]);
  assert.equal((await passkeyGet(getRequest(), most)).kind, "signed");
  assert.equal((await passkeyCreate(createRequest({ excludeCredentials: [most.credentialId] }), [most])).kind, "excluded");
  const one = record({ credentialId: new Uint8Array([4]) });
  assert.equal((await passkeyGet(getRequest({ allowCredentials: [new Uint8Array([4])] }), one)).kind, "signed");
});

test("UV is set only for userVerified exactly true, on create and get", async () => {
  for (const loose of ["false", 1, "true"] as unknown as boolean[]) {
    const made = await passkeyCreate(createRequest({ userVerified: loose }), []);
    assert.ok(made.kind === "created", String(loose));
    assert.equal(made.authenticatorData[32]! & FLAG_UV, 0, `create ${String(loose)}`);
    const got = await passkeyGet(getRequest({ userVerified: loose }), record());
    assert.ok(got.kind === "signed", String(loose));
    assert.equal(got.authenticatorData[32]! & FLAG_UV, 0, `get ${String(loose)}`);
  }
});

type Loose<T> = { -readonly [K in keyof T]: T[K] };

test("a sign-in answers only for what was checked, when the record or request changes during the call", async () => {
  const want = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(V.rpId)));
  const chosen: Loose<PasskeyKeyRecord> = record();
  const request: Loose<PasskeyGetRequest> = getRequest();
  const pending = passkeyGet(request, chosen);
  chosen.rpId = "evil.example";
  chosen.credentialId = new Uint8Array([1]);
  chosen.userHandle = new Uint8Array([2]);
  chosen.alg = -257;
  chosen.privateKeyPkcs8 = new Uint8Array(138);
  request.rpId = "evil.example";
  request.userVerified = true;
  request.clientDataHash = new Uint8Array(31);
  const out = await pending;
  // Only the answer built from the checked copies passes: a refusal here would mean a check ran after the wait.
  assert.equal(out.kind, "signed");
  if (out.kind !== "signed") return;
  eq(out.authenticatorData.subarray(0, 32), want, "rpId hash of the checked rpId");
  assert.equal(out.authenticatorData[32]! & FLAG_UV, 0, "UV as checked");
  eq(out.credentialId, u(V.credentialIdB64), "credential id as checked");
  eq(out.userHandle, u(V.userHandleB64), "user handle as checked");
  const signedWith = signedBytes(out.authenticatorData, HASH);
  assert.ok(await verifyEs256(u(A.pkcs8[0]!.xB64), u(A.pkcs8[0]!.yB64), signedWith, out.signature), "the checked key over the checked hash");
});

test("a creation answers only for what was checked, when the request changes during the call", async () => {
  const want = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(V.rpId)));
  const request: Loose<PasskeyCreateRequest> = createRequest();
  const pending = passkeyCreate(request, []);
  request.rpId = "evil.example";
  request.userVerified = true;
  request.userHandle = new Uint8Array([2]);
  const out = await pending;
  assert.equal(out.kind, "created");
  if (out.kind !== "created") return;
  eq(out.authenticatorData.subarray(0, 32), want, "rpId hash of the checked rpId");
  assert.equal(out.authenticatorData[32]! & FLAG_UV, 0, "UV as checked");
  assert.equal(out.record.rpId, V.rpId);
  eq(out.record.userHandle, u(V.userHandleB64), "user handle as checked");
});

test("candidates: an empty allow list offers that rpId's ES256 records in order; a non-empty one only those listed", async () => {
  const a = record();
  const b = record({ credentialId: new Uint8Array(16).fill(1) });
  const other = record({ rpId: "example.org" });
  const rsa = record({ credentialId: new Uint8Array(16).fill(2), alg: -257 });
  assert.deepEqual(passkeyCandidates(getRequest(), [a, other, rsa, b]), [a, b]);
  assert.deepEqual(passkeyCandidates(getRequest({ allowCredentials: [new Uint8Array(16).fill(1)] }), [a, b]), [b]);
  assert.deepEqual(passkeyCandidates(getRequest({ allowCredentials: [new Uint8Array(16).fill(9)] }), [a, b]), []);
  assert.equal((await passkeyGet(getRequest({ allowCredentials: [new Uint8Array(16).fill(9)] }), a)).kind, "notAllowed");
  assert.equal((await passkeyGet(getRequest(), rsa)).kind, "notAllowed");
  assert.equal((await passkeyGet(getRequest({ allowCredentials: [u(V.credentialIdB64)] }), a)).kind, "signed");
});

test("a record whose key cannot be read is not used: every refused PKCS#8 vector", async () => {
  const bad = [...A.pkcs8Refused, ...A.pkcs8PairRefused];
  assert.equal(bad.length, 9);
  for (const c of bad) {
    assert.equal((await passkeyGet(getRequest(), record({ privateKeyPkcs8: u(c.pkcs8B64) }))).kind, "unusableKey", c.why);
  }
});

test("malformed requests are refused before anything is made or signed", async () => {
  const fault = async (over: Partial<PasskeyCreateRequest>): Promise<string> => {
    const out = await passkeyCreate(createRequest(over), []);
    return out.kind === "invalid" ? out.fault : out.kind;
  };
  assert.equal(await fault({ rpId: "" }), "rpIdEmpty");
  assert.equal(await fault({ userHandle: new Uint8Array(0) }), "userHandleSize");
  assert.equal(await fault({ userHandle: new Uint8Array(65) }), "userHandleSize");
  assert.equal(await fault({ userHandle: new Uint8Array(64) }), "created");
  assert.equal(await fault({ clientDataHash: new Uint8Array(31) }), "clientDataHashSize");
  assert.equal(await fault({ clientDataHash: new Uint8Array(33) }), "clientDataHashSize");
  const get = await passkeyGet(getRequest({ clientDataHash: new Uint8Array(33) }), record());
  assert.ok(get.kind === "invalid" && get.fault === "clientDataHashSize");
});

test("a creation's record is the caller's own copy: changing the request afterwards changes nothing", async () => {
  const handle = u(V.userHandleB64);
  const out = await passkeyCreate(createRequest({ userHandle: handle }), []);
  assert.equal(out.kind, "created");
  if (out.kind !== "created") return;
  handle.fill(0);
  eq(out.record.userHandle, u(V.userHandleB64), "user handle kept");
});

/**
 * Runs [body] while every Uint8Array made by name is kept, so a case can see what each copy holds afterwards. An
 * array made before still counts as a Uint8Array.
 */
async function keepingArrays<T>(body: () => Promise<T>): Promise<{ out: T; made: Uint8Array[] }> {
  const Base = Uint8Array;
  const made: Uint8Array[] = [];
  class Kept extends Base {
    constructor(...args: unknown[]) {
      super(...(args as [number]));
      made.push(this);
    }
    static [Symbol.hasInstance](v: unknown): boolean {
      return Function.prototype[Symbol.hasInstance].call(Base, v);
    }
  }
  globalThis.Uint8Array = Kept as unknown as Uint8ArrayConstructor;
  try {
    return { out: await body(), made };
  } finally {
    globalThis.Uint8Array = Base;
  }
}

/** True when [part] stands somewhere in [whole], byte for byte. */
function holds(whole: Uint8Array, part: Uint8Array): boolean {
  for (let i = 0; i + part.length <= whole.length; i++) {
    let j = 0;
    while (j < part.length && whole[i + j] === part[j]) j++;
    if (j === part.length) return true;
  }
  return false;
}

test("a sign-in leaves every copy it made of the private key zero, on every answer", async () => {
  const unusable = u(A.pkcs8PairRefused[0]!.pkcs8B64);
  const cases: [string, PasskeyGetRequest, Uint8Array, string][] = [
    ["rpIdEmpty", getRequest({ rpId: "" }), u(V.pkcs8B64), "invalid"],
    ["clientDataHashSize", getRequest({ clientDataHash: new Uint8Array(31) }), u(V.pkcs8B64), "invalid"],
    ["notAllowed", getRequest({ rpId: "x" + V.rpId }), u(V.pkcs8B64), "notAllowed"],
    ["unusableKey", getRequest(), unusable, "unusableKey"],
    ["signed", getRequest(), u(V.pkcs8B64), "signed"],
  ];
  for (const [why, request, bytes, kind] of cases) {
    const parts = decodePkcs8(bytes);
    assert.ok(parts, why);
    const d = parts.d;
    for (const key of [bytes.slice(), Buffer.from(bytes)]) {
      const name = `${why}, ${key.constructor.name}`;
      const chosen = record({ privateKeyPkcs8: key });
      const { out, made } = await keepingArrays(() => passkeyGet(request, chosen));
      assert.equal(out.kind, kind, name);
      for (const a of made) assert.ok(!holds(a, d), `${name}: a copy of the private key was left as it was`);
      for (const a of made.filter((m) => m.length === bytes.length)) assert.ok(a.every((b) => b === 0), `${name}: a copy left`);
      if (kind === "signed" || kind === "unusableKey") assert.ok(made.some((m) => m.length === bytes.length), `${name}: copied`);
      eq(key, bytes, `${name}: the caller's own key is untouched`);
    }
  }
});

test("a Buffer key, id, handle and hash: get signs, and the caller's bytes are neither changed nor shared", async () => {
  const x = u(A.pkcs8[0]!.xB64);
  const y = u(A.pkcs8[0]!.yB64);
  const key = Buffer.from(u(V.pkcs8B64));
  const id = Buffer.from(u(V.credentialIdB64));
  const handle = Buffer.from(u(V.userHandleB64));
  const hash = Buffer.from(HASH);
  const allow = Buffer.from(u(V.credentialIdB64));
  const chosen = record({ credentialId: id, userHandle: handle, privateKeyPkcs8: key });
  const request = getRequest({ clientDataHash: hash, allowCredentials: [allow] });
  assert.equal(passkeyCandidates(request, [chosen]).length, 1, "offered");
  const out = await passkeyGet(request, chosen);
  eq(key, u(V.pkcs8B64), "the caller's key is untouched");
  eq(id, u(V.credentialIdB64), "the caller's id is untouched");
  eq(handle, u(V.userHandleB64), "the caller's handle is untouched");
  eq(hash, HASH, "the caller's hash is untouched");
  assert.equal(out.kind, "signed");
  if (out.kind !== "signed") return;
  assert.ok(await verifyEs256(x, y, signedBytes(out.authenticatorData, HASH), out.signature), "the signature verifies");
  id.fill(0);
  handle.fill(0);
  eq(out.credentialId, u(V.credentialIdB64), "the answer's id is its own copy");
  eq(out.userHandle, u(V.userHandleB64), "the answer's handle is its own copy");
});

test("a Buffer handle and hash on create: the record keeps its own copy of the handle", async () => {
  const handle = Buffer.from(u(V.userHandleB64));
  const out = await passkeyCreate(createRequest({ userHandle: handle, clientDataHash: Buffer.from(HASH) }), []);
  assert.equal(out.kind, "created");
  if (out.kind !== "created") return;
  handle.fill(0);
  eq(out.record.userHandle, u(V.userHandleB64), "user handle kept");
});

type Answer = Promise<string>;
const createAnswer = async (request: unknown, existing: unknown = []): Answer => {
  try {
    const out = await passkeyCreate(request as PasskeyCreateRequest, existing as PasskeyKeyRecord[]);
    return out.kind === "invalid" ? out.fault : out.kind;
  } catch {
    return "threw";
  }
};
const getAnswer = async (request: unknown, chosen: unknown = record()): Answer => {
  try {
    const out = await passkeyGet(request as PasskeyGetRequest, chosen as PasskeyKeyRecord);
    return out.kind === "invalid" ? out.fault : out.kind;
  } catch {
    return "threw";
  }
};
const candidateCount = (request: unknown, records: unknown = [record()]): number | string => {
  try {
    return passkeyCandidates(request as PasskeyGetRequest, records as PasskeyKeyRecord[]).length;
  } catch {
    return "threw";
  }
};

test("a request field of the wrong type is the malformed-request answer on create, get and candidates", async () => {
  const id = u(V.credentialIdB64);
  // An rpId that is not a string: never hashed as the real rpId, never let past the exclude list.
  for (const rpId of [[V.rpId], 7, null, { toString: () => V.rpId }, undefined]) {
    const why = JSON.stringify(rpId) ?? "undefined";
    assert.equal(await createAnswer({ ...createRequest(), rpId }, [record()]), "requestShape", `create ${why}`);
    assert.equal(await createAnswer({ ...createRequest({ excludeCredentials: [id] }), rpId }, [record()]), "requestShape", `exclude ${why}`);
    assert.equal(await getAnswer({ ...getRequest(), rpId }), "requestShape", `get ${why}`);
    assert.equal(candidateCount({ ...getRequest(), rpId }), 0, `candidates ${why}`);
  }
  const hashText = "a".repeat(32);
  const createFaults: Record<string, unknown>[] = [
    { userHandle: "abc" },
    { userHandle: [1, 2, 3] },
    { userHandle: null },
    { clientDataHash: hashText },
    { clientDataHash: new Array(32).fill(7) },
    { clientDataHash: null },
    { excludeCredentials: null },
    { excludeCredentials: "x" },
    { excludeCredentials: [id, "x"] },
    { pubKeyCredParams: null },
    { pubKeyCredParams: [null] },
    { pubKeyCredParams: [{ type: 7, alg: -7 }] },
    { pubKeyCredParams: [{ type: "public-key", alg: "-7" }] },
    { userName: 7 },
    { userName: null },
    { rpName: 7 },
    { userDisplayName: {} },
  ];
  for (const over of createFaults) {
    assert.equal(await createAnswer({ ...createRequest(), ...over }), "requestShape", `create ${JSON.stringify(over)}`);
  }
  assert.equal(await createAnswer(null), "requestShape", "create null");
  assert.equal(await createAnswer(createRequest(), null), "requestShape", "create, existing not a list");
  const getFaults: Record<string, unknown>[] = [
    { clientDataHash: hashText },
    { clientDataHash: new Array(32).fill(7) },
    { clientDataHash: null },
    { allowCredentials: null },
    { allowCredentials: ["x"] },
    { allowCredentials: [id, 7] },
  ];
  for (const over of getFaults) {
    assert.equal(await getAnswer({ ...getRequest(), ...over }), "requestShape", `get ${JSON.stringify(over)}`);
    assert.equal(candidateCount({ ...getRequest(), ...over }), 0, `candidates ${JSON.stringify(over)}`);
  }
  assert.equal(await getAnswer(null), "requestShape", "get null");
  assert.equal(candidateCount(null), 0, "candidates null");
  assert.equal(candidateCount(getRequest(), null), 0, "candidates, records not a list");
});

test("a record with a field of the wrong type is never offered, never signs and never excludes", async () => {
  const id = u(V.credentialIdB64);
  const records: Record<string, unknown>[] = [
    { rpId: [V.rpId] },
    { rpId: null },
    { credentialId: Array.from(id) },
    { credentialId: null },
    { userHandle: "abc" },
    { privateKeyPkcs8: V.pkcs8B64 },
    { privateKeyPkcs8: null },
    { alg: "-7" },
  ];
  for (const over of records) {
    const odd = { ...record(), ...over };
    const why = JSON.stringify(over);
    assert.equal(candidateCount(getRequest(), [odd, null, 7]), 0, `candidates ${why}`);
    assert.equal(await getAnswer(getRequest(), odd), "notAllowed", `get ${why}`);
    assert.equal(await createAnswer(createRequest({ excludeCredentials: [id] }), [odd, null]), "created", `exclude ${why}`);
  }
  assert.equal(await getAnswer(getRequest(), null), "notAllowed", "get, no record");
});

test("when two faults come together the answer is the shared core's first", async () => {
  const id = u(V.credentialIdB64);
  const short = new Uint8Array(31);
  const rsaOnly: PublicKeyCredentialParam[] = [{ type: "public-key", alg: -257 }];
  const creates: [string, Partial<PasskeyCreateRequest>, string][] = [
    ["empty rpId, empty user handle, short hash", { rpId: "", userHandle: new Uint8Array(0), clientDataHash: short }, "rpIdEmpty"],
    ["empty rpId, no ES256", { rpId: "", pubKeyCredParams: rsaOnly }, "rpIdEmpty"],
    ["user handle 65, short hash", { userHandle: new Uint8Array(65), clientDataHash: short }, "userHandleSize"],
    ["short hash, no ES256", { clientDataHash: short, pubKeyCredParams: rsaOnly }, "clientDataHashSize"],
    ["short hash, excluded", { clientDataHash: short, excludeCredentials: [id] }, "clientDataHashSize"],
    ["no ES256, excluded", { pubKeyCredParams: rsaOnly, excludeCredentials: [id] }, "notSupported"],
  ];
  for (const [why, over, want] of creates) {
    assert.equal(await createAnswer(createRequest(over), [record()]), want, why);
  }
  const elsewhere = record({ rpId: "x" + V.rpId });
  const unusable = u(A.pkcs8Refused[0]!.pkcs8B64);
  const gets: [string, Partial<PasskeyGetRequest>, PasskeyKeyRecord, string][] = [
    ["empty rpId, short hash", { rpId: "", clientDataHash: short }, record(), "rpIdEmpty"],
    ["empty rpId, not allowed", { rpId: "" }, elsewhere, "rpIdEmpty"],
    ["short hash, not allowed", { clientDataHash: short }, elsewhere, "clientDataHashSize"],
    ["short hash, unusable key", { clientDataHash: short }, record({ privateKeyPkcs8: unusable }), "clientDataHashSize"],
    ["not allowed, unusable key", {}, record({ rpId: "x" + V.rpId, privateKeyPkcs8: unusable }), "notAllowed"],
    ["not on the allow list, unusable key", { allowCredentials: [new Uint8Array(16)] }, record({ privateKeyPkcs8: unusable }), "notAllowed"],
  ];
  for (const [why, over, chosen, want] of gets) {
    assert.equal(await getAnswer(getRequest(over), chosen), want, why);
  }
  // A field of the wrong type is judged before every value.
  assert.equal(await createAnswer({ ...createRequest({ rpId: "", clientDataHash: short }), userHandle: "abc" }), "requestShape");
  assert.equal(await getAnswer({ ...getRequest({ rpId: "" }), clientDataHash: "a".repeat(32) }), "requestShape");
});

test("an rpName or userDisplayName left out or undefined is taken as null; another type is still refused", async () => {
  const id = u(V.credentialIdB64);
  for (const field of ["rpName", "userDisplayName"]) {
    const absent: Record<string, unknown> = { ...createRequest() };
    delete absent[field];
    const undef = { ...createRequest(), [field]: undefined };
    for (const [how, request] of [["absent", absent], ["undefined", undef]] as const) {
      const why = `${field} ${how}`;
      assert.equal(await createAnswer(request), "created", why);
      assert.equal(await createAnswer({ ...request, excludeCredentials: [id] }, [record()]), "excluded", `exclude, ${why}`);
    }
    for (const odd of [7, {}, [], true]) {
      assert.equal(await createAnswer({ ...createRequest(), [field]: odd }), "requestShape", `${field} ${JSON.stringify(odd)}`);
    }
  }
});
