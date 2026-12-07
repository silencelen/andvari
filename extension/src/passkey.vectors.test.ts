// The extension's own run of the shared passkey vectors (spec/test-vectors/passkey.json): CBOR as the COSE key and the
// attestation object need it, the COSE key, authenticatorData, the client data hash, ECDSA signatures in DER and raw
// form, P-256 PKCS#8 through WebCrypto, and ES256 verification. The same file pins the shared core's encodings.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import {
  attestedCredentialData,
  buildAuthenticatorData,
  canonicalPkcs8,
  cborDecode,
  cborEncode,
  clientDataHash,
  decodeCoseEs256,
  decodePkcs8,
  derToRaw,
  encodeCoseEs256,
  encodePkcs8,
  generateP256,
  importP256,
  rawToDer,
  rpIdHash,
  signEs256,
  signedBytes,
  verifyEs256,
  type CborValue,
} from "./passkey.ts";
import { b64Encode, b64Strict } from "./statement.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const V = JSON.parse(readFileSync(vectorsDir + "passkey.json", "utf-8")) as {
  pkcs8: { name: string; dB64: string; xB64: string; yB64: string; pkcs8B64: string }[];
  pkcs8Refused: { why: string; pkcs8B64: string }[];
  pkcs8PairRefused: { why: string; xB64: string; yB64: string; pkcs8B64: string }[];
  coseKey: { name: string; xB64: string; yB64: string; coseB64: string }[];
  coseKeyRefused: { why: string; coseB64: string }[];
  authenticatorData: {
    name: string;
    rpId: string;
    rpIdHashB64: string;
    flags: number;
    signCount: number;
    aaguidB64?: string;
    credentialIdB64?: string;
    coseKeyB64?: string;
    authenticatorDataB64: string;
  }[];
  authenticatorDataRefused: { why: string; flags: number; signCount: number; attested: boolean }[];
  clientData: { clientDataJsonB64: string; clientDataHashB64: string; authenticatorDataB64: string; signedBytesB64: string };
  derRaw: { name: string; rawB64: string; derB64: string }[];
  derRefused: { why: string; derB64: string }[];
  rawRefused: { why: string; rawB64: string }[];
  es256Verify: { name: string; xB64: string; yB64: string; messageB64: string; signatureDerB64: string; valid: boolean }[];
  authenticator: { create: { attestationObjectB64: string; authenticatorDataB64: string }[] };
  base64url: { bytesHex: string; text: string }[];
  base64urlRefused: string[];
};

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

test("base64url without padding: every vector both ways, and the refused texts refused", () => {
  for (const c of V.base64url) {
    assert.equal(b64Encode(Uint8Array.from(Buffer.from(c.bytesHex, "hex"))), c.text, c.bytesHex);
    assert.equal(hex(u(c.text)), c.bytesHex, c.text);
  }
  for (const t of V.base64urlRefused) assert.equal(b64Strict(t), null, JSON.stringify(t));
});

test("COSE key: the vectors encode exactly, read back to the same point, and every refused encoding is refused", () => {
  for (const c of V.coseKey) {
    eq(encodeCoseEs256(u(c.xB64), u(c.yB64)), u(c.coseB64), c.name);
    const back = decodeCoseEs256(u(c.coseB64));
    assert.ok(back, c.name);
    eq(back.x, u(c.xB64), c.name);
    eq(back.y, u(c.yB64), c.name);
  }
  assert.equal(V.coseKeyRefused.length, 17);
  for (const c of V.coseKeyRefused) assert.equal(decodeCoseEs256(u(c.coseB64)), null, c.why);
  assert.throws(() => encodeCoseEs256(new Uint8Array(31), new Uint8Array(32)));
});

test("authenticatorData: the rpId hash and every build vector exact; the refused inputs throw", async () => {
  for (const c of V.authenticatorData) {
    const h = await rpIdHash(c.rpId);
    eq(h, u(c.rpIdHashB64), c.name);
    const attested = c.aaguidB64 ? attestedCredentialData(u(c.aaguidB64), u(c.credentialIdB64!), u(c.coseKeyB64!)) : null;
    eq(buildAuthenticatorData(h, c.flags, c.signCount, attested), u(c.authenticatorDataB64), c.name);
  }
  const first = V.authenticatorData[0]!;
  const attested = attestedCredentialData(u(first.aaguidB64!), u(first.credentialIdB64!), u(first.coseKeyB64!));
  const h = u(first.rpIdHashB64);
  assert.equal(V.authenticatorDataRefused.length, 9);
  for (const c of V.authenticatorDataRefused) {
    assert.throws(() => buildAuthenticatorData(h, c.flags, c.signCount, c.attested ? attested : null), RangeError, c.why);
  }
  assert.throws(() => buildAuthenticatorData(h.subarray(1), 1, 0, null), RangeError, "a 31-byte rpId hash");
  assert.throws(() => attestedCredentialData(new Uint8Array(15), u(first.credentialIdB64!), u(first.coseKeyB64!)), RangeError);
  assert.throws(() => attestedCredentialData(u(first.aaguidB64!), new Uint8Array(0), u(first.coseKeyB64!)), RangeError);
  assert.throws(() => attestedCredentialData(u(first.aaguidB64!), new Uint8Array(1024), u(first.coseKeyB64!)), RangeError);
  for (const c of V.coseKeyRefused) {
    assert.throws(() => attestedCredentialData(u(first.aaguidB64!), u(first.credentialIdB64!), u(c.coseB64)), RangeError, c.why);
  }
});

test("client data: SHA-256 of the exact JSON bytes and the bytes an assertion signs", async () => {
  const c = V.clientData;
  const hash = await clientDataHash(u(c.clientDataJsonB64));
  eq(hash, u(c.clientDataHashB64), "hash");
  eq(signedBytes(u(c.authenticatorDataB64), hash), u(c.signedBytesB64), "signed bytes");
  assert.throws(() => signedBytes(u(c.authenticatorDataB64), hash.subarray(1)), RangeError);
  assert.throws(() => signedBytes(new Uint8Array(36), hash), RangeError);
});

test("DER and raw r||s both ways, leading zeros included; every refused form refused", () => {
  for (const c of V.derRaw) {
    eq(derToRaw(u(c.derB64)), u(c.rawB64), c.name);
    eq(rawToDer(u(c.rawB64)), u(c.derB64), c.name);
  }
  assert.equal(V.derRefused.length, 12);
  for (const c of V.derRefused) assert.equal(derToRaw(u(c.derB64)), null, c.why);
  for (const c of V.rawRefused) assert.equal(rawToDer(u(c.rawB64)), null, c.why);
});

test("PKCS#8: the vector key reads to its d, x and y, writes back byte for byte, and imports into WebCrypto", async () => {
  for (const c of V.pkcs8) {
    const parts = decodePkcs8(u(c.pkcs8B64));
    assert.ok(parts, c.name);
    eq(parts.d, u(c.dB64), c.name);
    eq(parts.x, u(c.xB64), c.name);
    eq(parts.y, u(c.yB64), c.name);
    eq(encodePkcs8(u(c.dB64), u(c.xB64), u(c.yB64)), u(c.pkcs8B64), c.name);
    const key = await importP256(u(c.pkcs8B64));
    assert.ok(key, c.name);
    eq(key.x, u(c.xB64), c.name);
    eq(key.y, u(c.yB64), c.name);
    // WebCrypto's own PKCS#8 export of this key is the same 138 bytes.
    const native = await crypto.subtle.importKey("pkcs8", u(c.pkcs8B64) as Uint8Array<ArrayBuffer>, { name: "ECDSA", namedCurve: "P-256" }, true, ["sign"]);
    eq(new Uint8Array(await crypto.subtle.exportKey("pkcs8", native)), u(c.pkcs8B64), c.name);
  }
});

test("PKCS#8: every refused key, d = 0, n and n + 1 and a foreign public point among them, is refused", async () => {
  assert.equal(V.pkcs8Refused.length, 8);
  for (const c of V.pkcs8Refused) {
    assert.equal(decodePkcs8(u(c.pkcs8B64)), null, c.why);
    assert.equal(await importP256(u(c.pkcs8B64)), null, c.why);
  }
  assert.equal(V.pkcs8PairRefused.length, 1);
  for (const c of V.pkcs8PairRefused) {
    assert.ok(decodePkcs8(u(c.pkcs8B64)), "well formed");
    assert.equal(await importP256(u(c.pkcs8B64)), null, c.why);
  }
});

test("PKCS#8: a browser export in another shape is rewritten into the 138-byte one from its JWK", async () => {
  const c = V.pkcs8[0]!;
  const jwk = async (): Promise<JsonWebKey> => ({ kty: "EC", crv: "P-256", d: c.dB64, x: c.xB64, y: c.yB64 });
  eq(await canonicalPkcs8(u(c.pkcs8B64), jwk), u(c.pkcs8B64), "already the shape");
  eq(await canonicalPkcs8(u(V.pkcs8Refused[0]!.pkcs8B64), jwk), u(c.pkcs8B64), "no public key inside");
  assert.equal(await canonicalPkcs8(u(V.pkcs8Refused[0]!.pkcs8B64), async () => ({ kty: "EC", crv: "P-384", d: c.dB64, x: c.xB64, y: c.yB64 })), null);
  assert.equal(await canonicalPkcs8(u(V.pkcs8Refused[0]!.pkcs8B64), async () => ({ kty: "EC", crv: "P-256", d: c.dB64.slice(1), x: c.xB64, y: c.yB64 })), null);
});

test("PKCS#8: a JWK whose d is from one key and x, y from another is refused, not rewritten", async () => {
  const c = V.pkcs8[0]!;
  const other = V.pkcs8PairRefused[0]!;
  const mixed = async (): Promise<JsonWebKey> => ({ kty: "EC", crv: "P-256", d: c.dB64, x: other.xB64, y: other.yB64 });
  assert.equal(await canonicalPkcs8(u(V.pkcs8Refused[0]!.pkcs8B64), mixed), null);
});

test("a generated key is exported in the 138-byte shape and imports back to the same point", async () => {
  const made = await generateP256();
  assert.equal(made.pkcs8.length, 138);
  const parts = decodePkcs8(made.pkcs8);
  assert.ok(parts);
  eq(parts.x, made.x, "x");
  eq(parts.y, made.y, "y");
  const key = await importP256(made.pkcs8);
  assert.ok(key);
  const sig = await signEs256(key, new Uint8Array([1, 2, 3]));
  assert.ok(await verifyEs256(made.x, made.y, new Uint8Array([1, 2, 3]), sig));
});

test("ES256 verify: every vector signature (DER, converted to raw for WebCrypto) gives its answer", async () => {
  assert.equal(V.es256Verify.length, 7);
  for (const c of V.es256Verify) {
    assert.equal(await verifyEs256(u(c.xB64), u(c.yB64), u(c.messageB64), u(c.signatureDerB64)), c.valid, c.name);
  }
  const c = V.es256Verify[0]!;
  assert.equal(await verifyEs256(u(c.xB64), u(c.xB64), u(c.messageB64), u(c.signatureDerB64)), false, "a point off the curve");
});

test("signing with the vector key gives strict DER that verifies", async () => {
  const c = V.pkcs8[0]!;
  const key = await importP256(u(c.pkcs8B64));
  assert.ok(key);
  for (let i = 0; i < 4; i++) {
    const der = await signEs256(key, new TextEncoder().encode("sample"));
    assert.ok(derToRaw(der), "strict DER");
    assert.ok(await verifyEs256(u(c.xB64), u(c.yB64), new TextEncoder().encode("sample"), der));
  }
});

test("CBOR: the attestation objects of the vectors read back and write back to the same bytes", () => {
  for (const c of V.authenticator.create) {
    const value = cborDecode(u(c.attestationObjectB64));
    assert.ok(value && value.t === "map");
    const keys = value.v.map(([k]) => (k.t === "text" ? k.v : "?"));
    assert.deepEqual(keys, ["fmt", "attStmt", "authData"]);
    eq(cborEncode(value), u(c.attestationObjectB64), "re-encoded");
  }
});

test("CBOR: shortest heads, canonical key order, and the strict reader's refusals", () => {
  const int = (v: number): CborValue => ({ t: "int", v });
  const cases: [number, string][] = [
    [0, "00"], [23, "17"], [24, "1818"], [255, "18ff"], [256, "190100"], [65535, "19ffff"], [65536, "1a00010000"],
    [4294967295, "1affffffff"], [4294967296, "1b0000000100000000"], [-1, "20"], [-24, "37"], [-25, "3818"], [-7, "26"],
  ];
  for (const [v, h] of cases) {
    assert.equal(hex(cborEncode(int(v))), h, String(v));
    assert.deepEqual(cborDecode(Uint8Array.from(Buffer.from(h, "hex"))), int(v), h);
  }
  // Keys sorted by their encoded bytes, shorter first, whatever order they are given in.
  const map: CborValue = { t: "map", v: [[{ t: "text", v: "bb" }, int(1)], [int(-1), int(2)], [{ t: "text", v: "a" }, int(3)], [int(1), int(4)]] };
  assert.equal(hex(cborEncode(map)), "a40104200261610362626201");
  assert.throws(() => cborEncode({ t: "map", v: [[int(1), int(1)], [int(1), int(2)]] }), RangeError, "a key twice");
  assert.throws(() => cborEncode(int(2 ** 53)), RangeError, "past the safe integers");
  let deep: CborValue = int(0);
  for (let i = 0; i < 9; i++) deep = { t: "array", v: [deep] };
  assert.throws(() => cborEncode(deep), RangeError, "nine levels");
  const refused = [
    "", "1800", "1817", "190017", "f6", "f97c00", "c001", "5f4100ff", "9f01ff", "62c328", "0001", "a2616101616101",
    "a2616201616101", "1b8000000000000000", "1c", "5801", "81818181818181818100",
  ];
  for (const h of refused) assert.equal(cborDecode(Uint8Array.from(Buffer.from(h, "hex"))), null, h);
  assert.equal(cborDecode(Uint8Array.from(Buffer.from("818181818181818100", "hex")))?.t, "array", "eight arrays around a value are read");
});
