import { copyOfBytes, toB64, toHexLower, utf8 } from "./bytes";
import { shortForm as shortFormOfHex } from "./fingerprint";
import { hkdfSha256 } from "./hkdf";
import { MlKem768, type MlKemKeyPair } from "./mlkem";
import { sha256 } from "./provider";
import { CryptoError } from "./sodium";

/**
 * The account's ML-KEM-768 key and the identity fingerprint F3 (spec 01 §5.6). Twin of core `crypto/IdentityF3`.
 */

const ACCOUNT_KEM_INFO = "andvari/v2|account-mlkem768";
const IDENTITY_SEED_BYTES = 32;

/**
 * The account's key pair (`ek` 1,184 bytes, `dk` 2,400 bytes) from its 32-byte identity seed: HKDF-SHA-256 with an
 * empty salt and its own info to the 64-byte seed `d ‖ z`, then the checked key generation. This module's copy of the
 * identity seed and the 64-byte seed are wiped as soon as the pair is made; the caller's identity seed stays the
 * caller's to wipe. Those are JavaScript arrays only: WebCrypto copies the identity seed when HKDF signs it with HMAC
 * and keeps the derived key in its own key object, and libsodium.js frees its heap copy of the 64-byte seed without zeroing it, both out of this module's reach.
 */
async function fromIdentitySeed(identitySeed: Uint8Array): Promise<MlKemKeyPair> {
  const seed = copyOfBytes(identitySeed);
  let kemSeed: Uint8Array | null = null;
  try {
    if (seed === null || seed.length !== IDENTITY_SEED_BYTES) {
      throw new CryptoError(`identity seed must be ${IDENTITY_SEED_BYTES} bytes`);
    }
    kemSeed = await hkdfSha256(seed, new Uint8Array(0), utf8(ACCOUNT_KEM_INFO), MlKem768.SEED_BYTES);
    return await MlKem768.keypairFromSeed(kemSeed);
  } finally {
    seed?.fill(0);
    kemSeed?.fill(0);
  }
}

export const AccountKem = Object.freeze({ INFO: ACCOUNT_KEM_INFO, IDENTITY_SEED_BYTES, fromIdentitySeed });

/** What F3 is for a given set of keys and post-quantum signature place. */
export type F3Verdict =
  /** The 32-byte F3. */
  | { readonly kind: "value"; readonly f3: Uint8Array }
  /** The place names a post-quantum signature key: a later version reads it; this one never hashes it as empty. */
  | { readonly kind: "needs_newer_andvari" }
  /** A key of the wrong length, an `ek` failing FIPS 203 §7.2, or a place that does not match its own length or is alg 0 with a value. */
  | { readonly kind: "malformed" };

const F3_LABEL = "andvari/v2|identity-f3";
const IDENTITY_PUB_BYTES = 32;
const MALFORMED: F3Verdict = Object.freeze({ kind: "malformed" });
const NEEDS_NEWER: F3Verdict = Object.freeze({ kind: "needs_newer_andvari" });

/**
 * F3 of `identityPub` and `ek` with the post-quantum signature place `place` as its bytes stand:
 * `SHA-256("andvari/v2|identity-f3" ‖ 0x00 ‖ identityPub (32) ‖ SHA-256(ek) (32) ‖ place)`, where the place is
 * `alg (1) ‖ len (2, big-endian) ‖ value (len)` and is `00 00 00` for every account today.
 */
async function compute(identityPub: Uint8Array, ek: Uint8Array, place: Uint8Array): Promise<F3Verdict> {
  // Each input is copied once and only the copies are read: the bytes checked are the bytes hashed.
  const pub = copyOfBytes(identityPub);
  const key = copyOfBytes(ek);
  const placeBytes = copyOfBytes(place);
  if (pub === null || pub.length !== IDENTITY_PUB_BYTES) return MALFORMED;
  if (key === null || !MlKem768.ekPasses(key)) return MALFORMED;
  if (placeBytes === null || placeBytes.length < 3) return MALFORMED;
  return f3Of(pub, key, placeBytes);
}

/**
 * F3 as {@link compute} makes it, from the 32-byte `SHA-256(ek)` a genesis' `kemKey` names instead of the key itself
 * (spec 04 §4 step 2: the anchor has the hash, never the key). Same verdicts; each input is copied once on entry.
 */
async function fromEkHash(identityPub: Uint8Array, ekSha256: Uint8Array, place: Uint8Array): Promise<F3Verdict> {
  const pub = copyOfBytes(identityPub);
  const hash = copyOfBytes(ekSha256);
  const placeBytes = copyOfBytes(place);
  if (pub === null || pub.length !== IDENTITY_PUB_BYTES) return MALFORMED;
  if (hash === null || hash.length !== 32) return MALFORMED;
  if (placeBytes === null || placeBytes.length < 3) return MALFORMED;
  return f3OfHash(pub, hash, placeBytes);
}

/** F3 of inputs this module owns: the place rules, then the hash. */
async function f3Of(identityPub: Uint8Array, ek: Uint8Array, place: Uint8Array): Promise<F3Verdict> {
  const placeVerdict = placeRefusal(place);
  if (placeVerdict !== null) return placeVerdict;
  return f3OfHash(identityPub, await sha256(ek), place);
}

/** The place rules: null when the place is the empty place, else the verdict. */
function placeRefusal(place: Uint8Array): F3Verdict | null {
  const alg = place[0]!;
  const len = (place[1]! << 8) | place[2]!;
  if (place.length !== 3 + len) return MALFORMED;
  if (alg === 0 && len !== 0) return MALFORMED;
  if (alg !== 0) return NEEDS_NEWER;
  return null;
}

/** F3 of owned inputs with the key's hash in hand. */
async function f3OfHash(identityPub: Uint8Array, ekSha256: Uint8Array, place: Uint8Array): Promise<F3Verdict> {
  const placeVerdict = placeRefusal(place);
  if (placeVerdict !== null) return placeVerdict;
  const label = utf8(F3_LABEL);
  const input = new Uint8Array(label.length + 1 + IDENTITY_PUB_BYTES + 32 + place.length);
  let at = 0;
  input.set(label, at);
  at += label.length;
  input[at] = 0;
  at += 1;
  input.set(identityPub, at);
  at += IDENTITY_PUB_BYTES;
  input.set(ekSha256, at);
  at += 32;
  input.set(place, at);
  return { kind: "value", f3: await sha256(input) };
}

/** The short form: the first 32 lowercase hex characters of F3 (spec 01 §5). */
function shortForm(f3: Uint8Array): string {
  return shortFormOfHex(toHexLower(ownF3(f3)));
}

/** The link's `F`: unpadded base64url of F3's first 16 bytes (spec 01 §5.5). */
function linkF(f3: Uint8Array): string {
  return toB64(ownF3(f3).subarray(0, 16));
}

/** A copy of `f3` when it is a real `Uint8Array`; anything else is refused. */
function ownF3(f3: Uint8Array): Uint8Array {
  const copy = copyOfBytes(f3);
  if (copy === null) throw new CryptoError("F3 must be a Uint8Array");
  return copy;
}

export const IdentityF3 = Object.freeze({ LABEL: F3_LABEL, IDENTITY_PUB_BYTES, compute, fromEkHash, shortForm, linkF });
