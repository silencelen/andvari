import { createHash, createHmac } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { xchacha20poly1305 } from "@noble/ciphers/chacha.js";
import nacl from "tweetnacl";

/*
 * Support for the post-quantum tests of the web vault: spec 01's constants as the tests hold them, the loaders of
 * spec/test-vectors/ml-kem-768.json, f3.json and hybrid-seal.json, byte helpers, and INDEPENDENT primitives (Node's
 * own SHA-2, SHA-3, SHAKE and HKDF, tweetnacl's X25519, @noble/ciphers' XChaCha20-Poly1305) for recomputing the
 * hybrid seal's intermediates without the engine under test. It names no API of the change.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const vectorsDir = fileURLToPath(new URL("../../../spec/test-vectors/", import.meta.url));

export function readVector(name: string): unknown {
  return JSON.parse(readFileSync(vectorsDir + name, "utf-8"));
}

// ------------------------------------------------------------------ bytes

/** Lowercase hex, no prefix, no separators; anything else is a broken vector. */
export function hex(s: string): Uint8Array {
  if (!/^(?:[0-9a-f]{2})*$/.test(s)) throw new Error(`not lowercase hex: ${s.slice(0, 40)}`);
  const out = new Uint8Array(s.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(s.slice(2 * i, 2 * i + 2), 16);
  return out;
}

export function toHex(b: Uint8Array): string {
  return Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
}

export function concat(...parts: Uint8Array[]): Uint8Array {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.length;
  }
  return out;
}

export function flipBit(b: Uint8Array, index: number, bit = 0): Uint8Array {
  const out = b.slice();
  out[index] = out[index]! ^ (1 << bit);
  return out;
}

export function withByte(b: Uint8Array, index: number, value: number): Uint8Array {
  const out = b.slice();
  out[index] = value;
  return out;
}

export const allZero = (b: Uint8Array): boolean => b.every((x) => x === 0);

/** `ek` with its 12-bit coefficient number `i` (0..767, FIPS 203 ByteEncode12 order) set to `value`. */
export function withCoefficient(ek: Uint8Array, i: number, value: number): Uint8Array {
  if (!(i >= 0 && i < 768 && value >= 0 && value <= 4095)) throw new Error("test bug: coefficient out of range");
  const out = ek.slice();
  const g = Math.floor(i / 2) * 3;
  if (i % 2 === 0) {
    out[g] = value & 0xff;
    out[g + 1] = (out[g + 1]! & 0xf0) | ((value >> 8) & 0x0f);
  } else {
    out[g + 1] = (out[g + 1]! & 0x0f) | ((value & 0x0f) << 4);
    out[g + 2] = (value >> 4) & 0xff;
  }
  return out;
}

const utf8 = (s: string): Uint8Array => new TextEncoder().encode(s);

// ------------------------------------------------------------------ independent primitives (not the engine under test)

export const Oracle = {
  sha256: (b: Uint8Array): Uint8Array => new Uint8Array(createHash("sha256").update(b).digest()),
  sha3_256: (b: Uint8Array): Uint8Array => new Uint8Array(createHash("sha3-256").update(b).digest()),
  /** SHAKE256(z ‖ ct), 32 bytes: FIPS 203's implicit-rejection value. */
  implicitRejection: (z: Uint8Array, ct: Uint8Array): Uint8Array =>
    new Uint8Array(createHash("shake256", { outputLength: 32 }).update(z).update(ct).digest()),
  /** RFC 5869 HKDF-SHA-256 with an empty salt, from Node's HMAC (Node's own HKDF refuses an info over 1,024 bytes). */
  hkdf: (ikm: Uint8Array, info: Uint8Array, length: number): Uint8Array => {
    const prk = createHmac("sha256", new Uint8Array(32)).update(ikm).digest();
    const out = new Uint8Array(length);
    let t = new Uint8Array(0);
    for (let n = 1, at = 0; at < length; n++, at += 32) {
      t = new Uint8Array(createHmac("sha256", prk).update(t).update(info).update(new Uint8Array([n])).digest());
      out.set(t.subarray(0, Math.min(32, length - at)), at);
    }
    return out;
  },
  /** RFC 7748 X25519 (tweetnacl, which clamps); a point of small order gives 32 zero bytes, no error. */
  x25519: (sk: Uint8Array, pk: Uint8Array): Uint8Array => nacl.scalarMult(sk, pk),
  x25519Base: (sk: Uint8Array): Uint8Array => nacl.scalarMult.base(sk),
  /** XChaCha20-Poly1305-IETF: ciphertext ‖ tag. */
  aeadEncrypt: (key: Uint8Array, nonce: Uint8Array, plaintext: Uint8Array, ad: Uint8Array): Uint8Array =>
    xchacha20poly1305(key, nonce, ad).encrypt(plaintext),
};

// ------------------------------------------------------------------ spec 01 §6.8, as written there

export const HybridSpec = {
  ID: 0x02,
  OLD_ID: 0x01,
  LABEL: "andvari/v2|seal|x25519mlkem768",
  EPH_BYTES: 32,
  CT_BYTES: 1088,
  TAG_BYTES: 16,
  OVERHEAD: 1 + 32 + 1088 + 16, // 1,137
  OKM_BYTES: 56,
  KEY_BYTES: 32,
  NONCE_BYTES: 24,
  EK_BYTES: 1184,
  DK_BYTES: 2400,
  SEED_BYTES: 64,
  Q: 3329,
  /** The closed table of spec 01 §6.8, "Purposes". */
  PURPOSES: ["grant", "recovery-copy", "recovery-answer", "device-link-outer"] as const,
  /** Where each part starts in a blob. */
  AT_EPH: 1,
  AT_CT: 1 + 32, // 33
  AT_AEAD: 1 + 32 + 1088, // 1,121
  /** dk = dkPKE (1,152) ‖ ek (1,184) ‖ H(ek) (32) ‖ z (32). */
  DK_EK_AT: 1152,
  DK_HASH_AT: 1152 + 1184, // 2,336
  DK_Z_AT: 1152 + 1184 + 32, // 2,368
  /** The X25519 base point u = 9. */
  basePoint: (): Uint8Array => withByte(new Uint8Array(32), 0, 9),
  ascii: (s: string): Uint8Array => {
    if (!/^[ -~]*$/.test(s)) throw new Error(`test bug: not printable ASCII: ${s}`);
    return utf8(s);
  },
  /** `id ‖ ASCII(purpose)`. */
  ad: (purpose: string, id = 0x02): Uint8Array => concat(new Uint8Array([id]), HybridSpec.ascii(purpose)),
  /** `ASCII(label) ‖ 0x00 ‖ ct ‖ eph ‖ SHA-256(ek) ‖ pkX ‖ ASCII(purpose)`, built here from its parts. */
  info: (ct: Uint8Array, eph: Uint8Array, ek: Uint8Array, pkX: Uint8Array, purpose: string): Uint8Array =>
    concat(HybridSpec.ascii(HybridSpec.LABEL), new Uint8Array([0]), ct, eph, Oracle.sha256(ek), pkX, HybridSpec.ascii(purpose)),
  blob: (eph: Uint8Array, ct: Uint8Array, aead: Uint8Array, id = 0x02): Uint8Array => concat(new Uint8Array([id]), eph, ct, aead),
};

// ------------------------------------------------------------------ ml-kem-768.json

export interface KemCase {
  name: string;
  seed: string;
  ek: string;
  dk: string;
  m: string;
  ct: string;
  ss: string;
  rejections: Array<{ name: string; ct: string; ss: string }>;
}

export interface KemRefusalRow {
  name: string;
  op: "keygen" | "encaps" | "decaps";
  case?: string;
  seed?: string;
  ek?: string;
  m?: string;
  ct?: string;
  dk?: string;
  expect: string;
}

export interface KemFile {
  cases: KemCase[];
  accumulated: { about: string; rows: Array<{ iterations: number; hash: string }> };
  refusals: { mlkem: KemRefusalRow[]; x25519: Array<{ name: string; sk: string; pk: string; expect: string }> };
}

export const kemFile = (): KemFile => readVector("ml-kem-768.json") as KemFile;

/** The 7 X25519 points of small order of ml-kem-768.json (refusals.x25519): each gives an all-zero result. */
export const smallOrderPoints = (): Uint8Array[] => kemFile().refusals.x25519.map((r) => hex(r.pk));

// ------------------------------------------------------------------ f3.json

export interface F3Case {
  name: string;
  identitySeed: string;
  identityPub: string;
  kemSeed: string;
  ek: string;
  ekSha256: string;
  pqSigPlace: string;
  f3: string;
  shortForm: string;
  linkF: string;
}

export interface F3File {
  cases: F3Case[];
  places: Array<{ name: string; place: string; expect: "empty" | "needs_newer_andvari" | "malformed" }>;
}

export const f3File = (): F3File => readVector("f3.json") as F3File;

// ------------------------------------------------------------------ hybrid-seal.json (shape: the README of these tests)

export class HRecipient {
  readonly name: string;
  readonly skX: Uint8Array;
  readonly pkX: Uint8Array;
  readonly kemSeed: Uint8Array;
  readonly ek: Uint8Array;
  readonly dk: Uint8Array;
  readonly ekSha256: Uint8Array;
  constructor(o: Record<string, unknown>) {
    this.name = text(o, "name");
    this.skX = bytes(o, "skX");
    this.pkX = bytes(o, "pkX");
    this.kemSeed = bytes(o, "kemSeed");
    this.ek = bytes(o, "ek");
    this.dk = bytes(o, "dk");
    this.ekSha256 = bytes(o, "ekSha256");
  }
}

/** One seal row. Every field is required. */
export class HSealRow {
  readonly name: string;
  readonly purpose: string;
  readonly size: string;
  readonly recipient: string;
  readonly ephPriv: Uint8Array;
  readonly eph: Uint8Array;
  readonly m: Uint8Array;
  readonly plaintext: Uint8Array;
  readonly ssK: Uint8Array;
  readonly ct: Uint8Array;
  readonly ssX: Uint8Array;
  readonly ikm: Uint8Array;
  readonly info: Uint8Array;
  readonly infoLength: number;
  readonly okm: Uint8Array;
  readonly key: Uint8Array;
  readonly nonce: Uint8Array;
  readonly ad: Uint8Array;
  readonly aead: Uint8Array;
  readonly blob: Uint8Array;
  readonly blobLength: number;
  constructor(o: Record<string, unknown>) {
    this.name = text(o, "name");
    this.purpose = text(o, "purpose");
    this.size = text(o, "size");
    this.recipient = text(o, "recipient");
    this.ephPriv = bytes(o, "ephPriv");
    this.eph = bytes(o, "eph");
    this.m = bytes(o, "m");
    this.plaintext = bytes(o, "plaintext");
    this.ssK = bytes(o, "ssK");
    this.ct = bytes(o, "ct");
    this.ssX = bytes(o, "ssX");
    this.ikm = bytes(o, "ikm");
    this.info = bytes(o, "info");
    this.infoLength = num(o, "infoLength");
    this.okm = bytes(o, "okm");
    this.key = bytes(o, "key");
    this.nonce = bytes(o, "nonce");
    this.ad = bytes(o, "ad");
    this.aead = bytes(o, "aead");
    this.blob = bytes(o, "blob");
    this.blobLength = num(o, "blobLength");
  }
}

export class HOpenRow {
  readonly name: string;
  readonly case: string;
  readonly from: string;
  readonly purpose: string;
  readonly keys: { skX: string; pkX: string; dk: string; ek: string };
  readonly blob: Uint8Array;
  readonly expect: string;
  readonly plaintext: Uint8Array | null;
  constructor(o: Record<string, unknown>) {
    this.name = text(o, "name");
    this.case = text(o, "case");
    this.from = text(o, "from");
    this.purpose = text(o, "purpose");
    const k = o["keys"] as Record<string, unknown> | undefined;
    if (k === undefined) throw new Error(`missing field keys in ${this.name}`);
    this.keys = { skX: text(k, "skX"), pkX: text(k, "pkX"), dk: text(k, "dk"), ek: text(k, "ek") };
    this.blob = bytes(o, "blob");
    this.expect = text(o, "expect");
    this.plaintext = "plaintext" in o ? bytes(o, "plaintext") : null;
  }
}

function text(o: Record<string, unknown>, key: string): string {
  const v = o[key];
  if (typeof v !== "string") throw new Error(`missing field ${key}`);
  return v;
}

function bytes(o: Record<string, unknown>, key: string): Uint8Array {
  return hex(text(o, key));
}

function num(o: Record<string, unknown>, key: string): number {
  const v = o[key];
  if (typeof v !== "number") throw new Error(`missing field ${key}`);
  return v;
}

/** spec/test-vectors/hybrid-seal.json. */
export class HybridSealFile {
  readonly json: Record<string, unknown>;
  readonly recipients: Map<string, HRecipient>;
  readonly seals: HSealRow[];
  readonly opens: HOpenRow[];

  constructor() {
    this.json = readVector("hybrid-seal.json") as Record<string, unknown>;
    const list = (key: string): Array<Record<string, unknown>> => {
      const v = this.json[key];
      if (!Array.isArray(v)) throw new Error(`hybrid-seal.json has no ${key} list`);
      return v as Array<Record<string, unknown>>;
    };
    this.recipients = new Map(list("recipients").map((o) => new HRecipient(o)).map((r) => [r.name, r] as const));
    this.seals = list("seal").map((o) => new HSealRow(o));
    this.opens = list("open").map((o) => new HOpenRow(o));
  }

  recipient(name: string): HRecipient {
    const r = this.recipients.get(name);
    if (r === undefined) throw new Error(`no recipient ${name}`);
    return r;
  }

  row(purpose: string, size: string): HSealRow {
    const rows = this.seals.filter((r) => r.purpose === purpose && r.size === size);
    if (rows.length !== 1) throw new Error(`${rows.length} seal rows for ${purpose} ${size}, not one`);
    return rows[0]!;
  }

  recipientOf(row: HSealRow): HRecipient {
    return this.recipient(row.recipient);
  }

  /** A recipient other than `row`'s. */
  other(row: HSealRow): HRecipient {
    const o = [...this.recipients.values()].find((r) => r.name !== row.recipient);
    if (o === undefined) throw new Error("hybrid-seal.json has one recipient");
    return o;
  }
}
