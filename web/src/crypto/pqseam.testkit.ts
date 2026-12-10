/*
 * THE TEST SEAM of the web vault's post-quantum primitives: the ONE file that names their API before it exists
 * (spec 01 §5.6 the account's ML-KEM key and F3, §6.7 sealed blobs name their algorithm, §6.8 the hybrid seal).
 *
 * Every name marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of
 * a placeholder (or the module an import comes from) with the real call and changes nothing else, in this file or any
 * other. Each entry says what it must MEAN; a real API that cannot keep that meaning is a question for a written
 * security review, not an edit.
 *
 * Rules for the mapping below (they are part of the tests):
 * - Each verdict comes from exactly ONE product error type. Nothing here catches `CryptoError`, `Error` or anything
 *   else general: an unexpected throw must reach the test and fail it ("never a crash"). An error that is an instance
 *   of two verdict types is reported as a fault of the mapping.
 * - Nothing here retries, re-shapes, trims or copies a blob, a key or a purpose before it reaches the product.
 * - The ML-KEM message and the ephemeral X25519 secret are never handed to the product as arguments: no shipped
 *   interface takes them (spec 01 §6.8). Tests fix them by answering the platform random source (libsodium's
 *   `randombytes_buf`) with given values, through `SodiumSpy.withRandom`.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
import { SealedAlgorithmUnknownError } from "./sealed"; // exists today: `needs_newer_andvari`
import { SodiumSpy } from "./pqspy.testkit";
// PLACEHOLDER M0: the one module of the checked ML-KEM-768 functions (it alone names libsodium's ML-KEM functions).
import * as MlKemModule from "./mlkem";
import { MlKem768, MlKemRefusedError } from "./mlkem";
// PLACEHOLDER F0: the module of the account's ML-KEM key and F3.
import * as IdentityF3Module from "./identityf3";
import { AccountKem, IdentityF3 } from "./identityf3";
// PLACEHOLDER H0: the one module of the hybrid sealer and opener.
import * as HybridModule from "./hybridseal";
import {
  HYBRID_PURPOSES,
  HybridKeyNotAnchoredError,
  HybridPurposeRefusedError,
  HybridRecipientKeyRefusedError,
  HybridSeal,
  HybridUnopenableError,
  SealedOldFormError,
  parseHybridPurpose,
  type HybridPurpose,
} from "./hybridseal";
// PLACEHOLDER H8: the hybrid sealer's named refusal of a plaintext that is not a real Uint8Array.
import { HybridPlaintextRefusedError } from "./hybridseal";

// ------------------------------------------------------------------ names the source guards read

/** PLACEHOLDER S1: the repository path of the one module that names libsodium's ML-KEM functions. */
export const ML_KEM_SOURCE = "web/src/crypto/mlkem.ts";

/** PLACEHOLDER S2: the repository path of the one module that holds the hybrid sealer and opener. */
export const HYBRID_SOURCE = "web/src/crypto/hybridseal.ts";

/** PLACEHOLDER S3: the repository path of the module of the account's ML-KEM key and F3. */
export const F3_SOURCE = "web/src/crypto/identityf3.ts";

/** PLACEHOLDER S4: the name of the closed purpose type, as the hybrid module's signatures spell it. */
export const PURPOSE_TYPE_NAME = "HybridPurpose";

/** PLACEHOLDER S5: the names of the hybrid module's sealer and opener functions, as declared in it. */
export const SEAL_FUNCTION_NAME = "seal";
export const OPEN_FUNCTION_NAME = "open";

/** The product modules whose exported functions the source guard inspects at run time (no placeholder of its own). */
export const PRODUCT_MODULES: ReadonlyArray<readonly [string, Record<string, unknown>]> = [
  [ML_KEM_SOURCE, MlKemModule as unknown as Record<string, unknown>],
  [HYBRID_SOURCE, HybridModule as unknown as Record<string, unknown>],
  [F3_SOURCE, IdentityF3Module as unknown as Record<string, unknown>],
];

/**
 * PLACEHOLDER D1: the order in which ONE hybrid seal draws from the platform random source, as 32-byte values: the
 * ML-KEM message `m` (spec 01 §6.8 step 2) and the raw X25519 secret of the ephemeral pair (step 3, `eph =
 * X25519(ephPriv, 9)`). A seal draws exactly these two values and nothing else from the random source.
 */
export const RANDOM_DRAWS_OF_A_SEAL = (ephPriv: Uint8Array, m: Uint8Array): Uint8Array[] => [m, ephPriv];

// ------------------------------------------------------------------ outcomes, as the tests compare them

/** What a checked ML-KEM call gave: a value, or the ONE input refusal (its error type's name and message). */
export type Kem<T> = { ok: true; value: T } | { ok: false; refusalType: string; message: string };

export interface KemPair {
  ek: Uint8Array;
  dk: Uint8Array;
}

export interface KemEnc {
  ct: Uint8Array;
  ss: Uint8Array;
}

export type F3Outcome = { kind: "value"; f3: Uint8Array } | { kind: "needs_newer_andvari" } | { kind: "malformed" };

export type HVerdict = "OLD_SEAL" | "NEEDS_NEWER_ANDVARI" | "UNOPENABLE" | "PURPOSE_REFUSED";

/** What a reader said about a blob. `id` is the algorithm id the refusal names, where the product reports one. */
export type HOpen =
  | { kind: "opened"; plaintext: Uint8Array }
  | { kind: "refused"; verdict: HVerdict; refusalType: string; message: string; id: number | null };

export type HSealRefusal =
  /** The one FIPS 203 input refusal of the shared ML-KEM code (a wrong length, a coefficient >= 3,329, an engine fault). */
  | "EK_INPUT"
  /** The `ek` does not hash to the SHA-256 its anchor covers, or there is no `ek`: a security fault, no fall-back. */
  | "EK_NOT_ANCHORED"
  /** The recipient's X25519 key is not one a seal may go to (wrong length, small order, all-zero `ssX`). */
  | "RECIPIENT_X25519"
  /** The purpose is not one of the closed table's. */
  | "PURPOSE_REFUSED";

/** What a sender's seal did. */
export type HSeal = { kind: "blob"; blob: Uint8Array } | { kind: "refused"; refusal: HSealRefusal; refusalType: string; message: string };

/** An error class, as `instanceof` takes it. */
type ErrorType = Function;

/** The one verdict [e] answers to in [table], null for none; two is a fault of the mapping. */
function oneOf<K>(e: unknown, table: ReadonlyArray<readonly [ErrorType, K]>): K | null {
  const hits = table.filter(([type]) => e instanceof type);
  if (hits.length > 1) throw new Error(`test seam: one product error answers to two verdicts: ${hits.map((h) => String(h[1])).join(", ")}`);
  return hits.length === 1 ? hits[0]![1] : null;
}

function nameOf(e: unknown): string {
  return (e as { constructor?: { name?: string } })?.constructor?.name ?? "?";
}

function messageOf(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

// ------------------------------------------------------------------ ML-KEM-768 (spec 01 §6.8 "Recipient keys", FIPS 203)

async function kem<T>(call: () => Promise<T>): Promise<Kem<T>> {
  try {
    return { ok: true, value: await call() };
  } catch (e) {
    // PLACEHOLDER M1: the ONE refusal of the checked ML-KEM code, for every input FIPS 203 refuses and every engine fault.
    if (e instanceof MlKemRefusedError) return { ok: false, refusalType: nameOf(e), message: messageOf(e) };
    throw e;
  }
}

/** PLACEHOLDER M2: the checked key generation from the 64-byte seed `d ‖ z` (the seed stays the caller's to wipe). */
export const kemKeypairFromSeed = (seed: Uint8Array): Promise<Kem<KemPair>> =>
  kem(async () => {
    const pair = await MlKem768.keypairFromSeed(seed);
    return { ek: pair.publicKey, dk: pair.privateKey };
  });

/**
 * PLACEHOLDER M3: the checked encapsulation to `ek`, the one that ships: it draws its 32-byte message from the platform
 * random source (libsodium `randombytes_buf`, through the provider's `randomBytes`) and wipes it.
 */
export const kemEncaps = (ek: Uint8Array): Promise<Kem<KemEnc>> =>
  kem(async () => {
    const e = await MlKem768.encaps(ek);
    return { ct: e.ciphertext, ss: e.sharedSecret };
  });

/** The shipped encapsulation with its message fixed through the random source (no placeholder of its own). */
export async function kemEncapsWithMessage(ek: Uint8Array, m: Uint8Array): Promise<Kem<KemEnc>> {
  const { result } = await SodiumSpy.withRandom([m], () => kemEncaps(ek));
  return result;
}

/** PLACEHOLDER M4: the checked decapsulation (`dk` stays the caller's to wipe; a damaged `ct` gives a value). */
export const kemDecaps = (dk: Uint8Array, ct: Uint8Array): Promise<Kem<Uint8Array>> => kem(async () => await MlKem768.decaps(dk, ct));

/** PLACEHOLDER M5: the FIPS 203 §7.2 check of an encapsulation key (length and every coefficient below 3,329). */
export const ekPasses = (ek: Uint8Array): boolean => MlKem768.ekPasses(ek);

/** PLACEHOLDER M6: the FIPS 203 §7.3 check of a decapsulation key (length and the SHA3-256 of its ek inside it). */
export const dkPasses = (dk: Uint8Array): boolean => MlKem768.dkPasses(dk);

// ------------------------------------------------------------------ the account's ML-KEM key and F3 (spec 01 §5.6)

/**
 * PLACEHOLDER F1: the account's ML-KEM key pair from its 32-byte identity seed (HKDF-SHA-256 with info
 * "andvari/v2|account-mlkem768" to the 64-byte `d ‖ z`, then the checked key generation). A seed of the wrong length
 * is refused with a `CryptoError`; the identity seed stays the caller's to wipe; the 64-byte seed is wiped.
 */
export async function accountKemFromIdentitySeed(identitySeed: Uint8Array): Promise<KemPair> {
  const pair = await AccountKem.fromIdentitySeed(identitySeed);
  return { ek: pair.publicKey, dk: pair.privateKey };
}

/**
 * PLACEHOLDER F2: F3 of `identityPub` and `ek` with the post-quantum signature place `place` as its bytes stand: the
 * 32-byte value, `needs_newer_andvari` for a filled place, or `malformed` (a key of the wrong length, an `ek` that
 * fails the FIPS 203 §7.2 check, a place whose bytes do not match its own length, or alg 0 with a value).
 */
export async function f3(identityPub: Uint8Array, ek: Uint8Array, place: Uint8Array): Promise<F3Outcome> {
  const v = await IdentityF3.compute(identityPub, ek, place);
  if (v.kind === "value") return { kind: "value", f3: v.f3 };
  if (v.kind === "needs_newer_andvari") return { kind: "needs_newer_andvari" };
  if (v.kind === "malformed") return { kind: "malformed" };
  throw new Error("test seam: an F3 verdict the tests do not know");
}

/** PLACEHOLDER F3: the short form (the first 32 lowercase hex characters of F3). */
export const f3ShortForm = (value: Uint8Array): string => IdentityF3.shortForm(value);

/** PLACEHOLDER F4: the link's F (unpadded base64url of F3's first 16 bytes). */
export const f3LinkF = (value: Uint8Array): string => IdentityF3.linkF(value);

// ------------------------------------------------------------------ the hybrid seal (spec 01 §6.7, §6.8)

/** PLACEHOLDER P1: the text of every entry of the product's closed purpose table. */
export const purposeTable = (): string[] => HYBRID_PURPOSES.map((p) => String(p));

/** PLACEHOLDER P2: the product's one parse of a purpose's text; no trimming, case folding or normalising. */
export const productAcceptsPurpose = (text: string): boolean => parseHybridPurpose(text) !== null;

/**
 * A purpose as the product's type: the product's own value for a known text; any other text is handed over as it
 * stands, as a JavaScript caller could, so the tests can prove the product refuses it at run time.
 */
function asPurpose(text: string): HybridPurpose {
  return parseHybridPurpose(text) ?? (text as unknown as HybridPurpose);
}

async function sealing(call: () => Promise<Uint8Array>): Promise<HSeal> {
  try {
    return { kind: "blob", blob: await call() };
  } catch (e) {
    // PLACEHOLDER H3: the product's seal refusal types, one per kind.
    const refusal = oneOf<HSealRefusal>(e, [
      [MlKemRefusedError, "EK_INPUT"],
      [HybridKeyNotAnchoredError, "EK_NOT_ANCHORED"],
      [HybridRecipientKeyRefusedError, "RECIPIENT_X25519"],
      [HybridPurposeRefusedError, "PURPOSE_REFUSED"],
    ]);
    if (refusal === null) throw e;
    return { kind: "refused", refusal, refusalType: nameOf(e), message: messageOf(e) };
  }
}

/**
 * PLACEHOLDER H1: the ONE shipped sealer. Seals `plaintext` for `purpose` to the recipient's X25519 key `pkX` and
 * ML-KEM key `ek`, where `anchorEkSha256` is the SHA-256 of `ek` that the purpose's anchor covers (a pin's F3, the
 * recovery fingerprint, the request code, the device-link MAC). It draws its own `m` and ephemeral secret.
 */
export const seal = (purpose: string, pkX: Uint8Array, ek: Uint8Array, anchorEkSha256: Uint8Array, plaintext: Uint8Array): Promise<HSeal> =>
  sealing(async () => await HybridSeal.seal(asPurpose(purpose), pkX, ek, anchorEkSha256, plaintext));

/**
 * The shipped sealer with `ephPriv` (the raw 32-byte X25519 secret) and the 32-byte ML-KEM message `m` fixed through the
 * random source, in the order of D1 (no placeholder of its own). A blob is only accepted when the seal drew every value
 * given; a refused seal may stop before it draws them.
 */
export async function sealDeterministic(
  purpose: string, pkX: Uint8Array, ek: Uint8Array, anchorEkSha256: Uint8Array, plaintext: Uint8Array,
  ephPriv: Uint8Array, m: Uint8Array,
): Promise<HSeal> {
  const { result, unused } = await SodiumSpy.withRandom(RANDOM_DRAWS_OF_A_SEAL(ephPriv, m), () => seal(purpose, pkX, ek, anchorEkSha256, plaintext));
  if (result.kind === "blob" && unused !== 0) throw new Error(`test seam: a blob was written with ${unused} of the given random values not drawn`);
  return result;
}

/**
 * PLACEHOLDER H4: the ONE opener for the hybrid purposes, with the reader's own keys: X25519 `skX` / `pkX` (raw RFC 7748
 * keys, the form `crypto_box` keys have) and ML-KEM `dk` (2,400 bytes) / `ek`. If the product takes fewer keys (it
 * reads `ek` from `dk`, or `pkX` from `skX`), it ignores the extra ones here; it never takes more.
 */
export async function open(purpose: string, skX: Uint8Array, pkX: Uint8Array, dk: Uint8Array, ek: Uint8Array, blob: Uint8Array): Promise<HOpen> {
  try {
    return { kind: "opened", plaintext: await HybridSeal.open(asPurpose(purpose), skX, pkX, dk, ek, blob) };
  } catch (e) {
    // PLACEHOLDER H5 (`old_seal`), H6 (`unopenable`, the one verdict after the id); `needs_newer_andvari` stays the existing
    // SealedAlgorithmUnknownError, which carries the id it read; H7 is the purpose refusal of H3.
    const verdict = oneOf<HVerdict>(e, [
      [SealedOldFormError, "OLD_SEAL"],
      [SealedAlgorithmUnknownError, "NEEDS_NEWER_ANDVARI"],
      [HybridUnopenableError, "UNOPENABLE"],
      [HybridPurposeRefusedError, "PURPOSE_REFUSED"],
    ]);
    if (verdict === null) throw e;
    const id = verdict === "OLD_SEAL" ? 0x01 : verdict === "UNOPENABLE" ? 0x02
      : verdict === "NEEDS_NEWER_ANDVARI" ? (e as SealedAlgorithmUnknownError).algorithm : null;
    return { kind: "refused", verdict, refusalType: nameOf(e), message: messageOf(e), id };
  }
}

/** PLACEHOLDER Z1..Z4: the product's constants of spec 01 §6.8. */
export const Sizes = {
  get ID(): number {
    return HybridSeal.ID; // 0x02
  },
  get OVERHEAD(): number {
    return HybridSeal.OVERHEAD; // 1,137
  },
  get MIN_BLOB_BYTES(): number {
    return HybridSeal.MIN_BLOB_BYTES; // 1 + 32 + 1,088 + 16
  },
  get INFO_LABEL(): string {
    return HybridSeal.INFO_LABEL; // "andvari/v2|seal|x25519mlkem768"
  },
};

// ------------------------------------------------------------------ the sealer's plaintext refusal (the input-copy tests)

/** What a sender's seal did, where the plaintext may also be refused. */
export type HSealOrPlaintextRefused =
  | HSeal
  | { kind: "refused"; refusal: "PLAINTEXT_REFUSED"; refusalType: string; message: string };

/**
 * PLACEHOLDER H8: the ONE shipped sealer (H1), with a plaintext that may not be a real Uint8Array, as a JavaScript caller
 * could hand it over. A plaintext that is not one (undefined, null, a string, a number array, another typed array, an
 * ArrayBuffer, a DataView, a Proxy) is refused with the sealer's own named plaintext refusal, before any random draw or
 * key use; the four seal refusals of H3 keep their meaning. One product type per verdict, as above.
 */
export async function sealAnyPlaintext(
  purpose: string, pkX: Uint8Array, ek: Uint8Array, anchorEkSha256: Uint8Array, plaintext: unknown,
): Promise<HSealOrPlaintextRefused> {
  if (typeof HybridPlaintextRefusedError !== "function") {
    throw new Error("test seam: the hybrid module exports no named plaintext refusal (placeholder H8)");
  }
  try {
    return { kind: "blob", blob: await HybridSeal.seal(asPurpose(purpose), pkX, ek, anchorEkSha256, plaintext as Uint8Array) };
  } catch (e) {
    const refusal = oneOf<HSealRefusal | "PLAINTEXT_REFUSED">(e, [
      [MlKemRefusedError, "EK_INPUT"],
      [HybridKeyNotAnchoredError, "EK_NOT_ANCHORED"],
      [HybridRecipientKeyRefusedError, "RECIPIENT_X25519"],
      [HybridPurposeRefusedError, "PURPOSE_REFUSED"],
      [HybridPlaintextRefusedError, "PLAINTEXT_REFUSED"],
    ]);
    if (refusal === null) throw e;
    return { kind: "refused", refusal, refusalType: nameOf(e), message: messageOf(e) };
  }
}
