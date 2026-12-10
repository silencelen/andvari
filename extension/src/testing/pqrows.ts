import { createHash, createHmac } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { ml_kem768 } from "@noble/post-quantum/ml-kem.js";
import type { TestEngine } from "./pqseam.ts";

/*
 * Support for the extension's post-quantum tests: the loaders of spec/test-vectors/ml-kem-768.json and f3.json, byte
 * helpers, independent primitives (Node's own SHA-256, SHA3-256 and HKDF), and a recording engine over
 * @noble/post-quantum's ML-KEM-768 key generation (test code may import the library; product code only in its one
 * module). It names no API of the change.
 *
 * This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const vectorsDir = fileURLToPath(new URL("../../../spec/test-vectors/", import.meta.url));

export function readVector(name: string): unknown {
  return JSON.parse(readFileSync(vectorsDir + name, "utf-8"));
}

export const EK_BYTES = 1184;
export const DK_BYTES = 2400;
export const DK_EK_AT = 1152;
export const DK_HASH_AT = 1152 + 1184;
export const Q = 3329;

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

export function flipBit(b: Uint8Array, index: number, bit = 0): Uint8Array {
  const out = b.slice();
  out[index] = out[index]! ^ (1 << bit);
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

export const Oracle = {
  sha256: (b: Uint8Array): Uint8Array => new Uint8Array(createHash("sha256").update(b).digest()),
  sha3_256: (b: Uint8Array): Uint8Array => new Uint8Array(createHash("sha3-256").update(b).digest()),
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
};

// ------------------------------------------------------------------ the vector files

export interface KemCase {
  name: string;
  seed: string;
  ek: string;
  dk: string;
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
  refusals: { mlkem: KemRefusalRow[] };
}

export const kemFile = (): KemFile => readVector("ml-kem-768.json") as KemFile;

export interface F3Case {
  name: string;
  identitySeed: string;
  identityPub: string;
  kemSeed: string;
  ek: string;
  ekSha256: string;
  pqSigPlace: string;
  f3: string;
}

export interface F3File {
  cases: F3Case[];
  places: Array<{ name: string; place: string; expect: "empty" | "needs_newer_andvari" | "malformed" }>;
}

export const f3File = (): F3File => readVector("f3.json") as F3File;

// ------------------------------------------------------------------ a recording engine

export type EngineMode =
  | "real"
  | "throwing"
  | "throwing-a-non-error"
  | "dk-all-zero"
  | "dk-of-another-seed"
  | "dk-hash-changed"
  | "ek-coefficient-q"
  | "ek-of-1183-bytes"
  | "dk-of-2399-bytes";

/**
 * @noble/post-quantum's ML-KEM-768 key generation, counted, with every seed it was handed (the array itself and a copy
 * as it was then) and every decapsulation key it handed out, so a test can prove a refusal came before the engine and
 * that the extension wiped the seed and the decapsulation key. Other modes stand in for a faulty engine.
 */
export class RecordingEngine implements TestEngine {
  readonly mode: EngineMode;
  calls = 0;
  readonly seeds: Uint8Array[] = [];
  readonly seedsAtCall: Uint8Array[] = [];
  readonly secretKeys: Uint8Array[] = [];

  constructor(mode: EngineMode = "real") {
    this.mode = mode;
  }

  keygen(seed: Uint8Array): { publicKey: Uint8Array; secretKey: Uint8Array } {
    this.calls++;
    this.seeds.push(seed);
    this.seedsAtCall.push(seed.slice());
    if (this.mode === "throwing") throw new Error("engine");
    if (this.mode === "throwing-a-non-error") throw "engine";
    const real = ml_kem768.keygen(seed.slice());
    let publicKey = real.publicKey;
    let secretKey = real.secretKey;
    switch (this.mode) {
      case "dk-all-zero":
        secretKey = new Uint8Array(DK_BYTES);
        break;
      case "dk-of-another-seed": {
        const other = seed.slice();
        other[0] = other[0]! ^ 1;
        secretKey = ml_kem768.keygen(other).secretKey;
        break;
      }
      case "dk-hash-changed":
        secretKey = flipBit(secretKey, DK_HASH_AT);
        break;
      case "ek-coefficient-q":
        publicKey = withCoefficient(publicKey, 0, Q);
        break;
      case "ek-of-1183-bytes":
        publicKey = publicKey.slice(0, EK_BYTES - 1);
        break;
      case "dk-of-2399-bytes":
        secretKey = secretKey.slice(0, DK_BYTES - 1);
        break;
      default:
        break;
    }
    this.secretKeys.push(secretKey);
    return { publicKey, secretKey };
  }
}
