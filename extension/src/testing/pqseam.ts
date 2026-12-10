/*
 * THE TEST SEAM of the extension's post-quantum primitives: the ONE file that names their API before it exists
 * (spec 01 §5.6 the account's ML-KEM key and F3; spec 01 §6.5 and the threat model: the extension derives its ML-KEM
 * key and never decapsulates; X25519 stays on tweetnacl).
 *
 * Every name marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of
 * a placeholder (or the module an import comes from) with the real call and changes nothing else, in this file or any
 * other. Each entry says what it must MEAN; a real API that cannot keep that meaning is a question for a written
 * security review, not an edit.
 *
 * Rules for the mapping below (they are part of the tests):
 * - The one refusal comes from exactly ONE product error type. Nothing here catches `Error` or anything else general:
 *   an unexpected throw must reach the test and fail it.
 * - Nothing here re-shapes, trims or copies a key or a seed before it reaches the product.
 * - The engine a test hands in has @noble/post-quantum's own shape (`keygen(seed)` giving `publicKey` and
 *   `secretKey`). If the product's engine has another shape, the adapter goes HERE, and it must hand the product's
 *   calls to the test's engine one for one.
 *
 * This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
// PLACEHOLDER E0: the extension's one crypto module, which alone imports @noble/post-quantum.
import {
  MlKemRefusedError,
  accountEkFromIdentitySeed as productAccountEk,
  ekFromKemSeed as productEkFromKemSeed,
  ekPasses as productEkPasses,
  identityF3 as productIdentityF3,
} from "../crypto.ts";

// ------------------------------------------------------------------ names the source guard reads

/** PLACEHOLDER S1: the repository path of the one extension module that imports @noble/post-quantum. */
export const PQ_SOURCE = "extension/src/crypto.ts";

// ------------------------------------------------------------------ outcomes, as the tests compare them

/** An ML-KEM engine as @noble/post-quantum's `ml_kem768` has it, reduced to the one call the extension may make. */
export interface TestEngine {
  keygen(seed: Uint8Array): { publicKey: Uint8Array; secretKey: Uint8Array };
}

export type Kem<T> = { ok: true; value: T } | { ok: false; refusalType: string; message: string };

export type F3Outcome = { kind: "value"; f3: Uint8Array } | { kind: "needs_newer_andvari" } | { kind: "malformed" };

function nameOf(e: unknown): string {
  return (e as { constructor?: { name?: string } })?.constructor?.name ?? "?";
}

async function kem<T>(call: () => Promise<T>): Promise<Kem<T>> {
  try {
    return { ok: true, value: await call() };
  } catch (e) {
    // PLACEHOLDER E1: the ONE refusal of the extension's checked ML-KEM code (a seed of the wrong length, an engine that
    // fails, an engine answer whose ek or dk fails FIPS 203 §7.2 / §7.3, or whose dk does not carry its ek).
    if (e instanceof MlKemRefusedError) return { ok: false, refusalType: nameOf(e), message: (e as Error).message };
    throw e;
  }
}

// ------------------------------------------------------------------ the checked key generation (no decapsulation)

/**
 * PLACEHOLDER E2: the encapsulation key of the 64-byte seed `d ‖ z`, through the checked key generation over `engine`
 * (over @noble/post-quantum's `ml_kem768` when none is given). The seed stays the caller's; the decapsulation key the
 * engine made is wiped before this returns and never handed out: the extension never holds one.
 */
export const ekFromKemSeed = (seed: Uint8Array, engine?: TestEngine): Promise<Kem<Uint8Array>> =>
  kem(async () => await productEkFromKemSeed(seed, engine));

/**
 * PLACEHOLDER E3: the account's encapsulation key from its 32-byte identity seed (HKDF-SHA-256, empty salt, info
 * "andvari/v2|account-mlkem768", 64 bytes, then E2). The identity seed stays the caller's; the 64-byte seed is wiped as
 * soon as the key is made. A seed of the wrong length is refused before any engine call.
 */
export const accountEkFromIdentitySeed = (identitySeed: Uint8Array, engine?: TestEngine): Promise<Kem<Uint8Array>> =>
  kem(async () => await productAccountEk(identitySeed, engine));

/** PLACEHOLDER E4: the FIPS 203 §7.2 check of an encapsulation key (exactly 1,184 bytes, every coefficient below 3,329). */
export const ekPasses = (ek: Uint8Array): boolean => productEkPasses(ek);

/**
 * PLACEHOLDER E5: F3 of `identityPub` and `ek` with the post-quantum signature place `place` as its bytes stand
 * (spec 01 §5.6): the 32-byte value, `needs_newer_andvari` for a filled place, or `malformed` (a key of the wrong
 * length, an ek that fails E4, a place whose bytes do not match its own length, or alg 0 with a value).
 */
export async function f3(identityPub: Uint8Array, ek: Uint8Array, place: Uint8Array): Promise<F3Outcome> {
  const v = await productIdentityF3(identityPub, ek, place);
  if (v.kind === "value") return { kind: "value", f3: v.f3 };
  if (v.kind === "needs_newer_andvari") return { kind: "needs_newer_andvari" };
  if (v.kind === "malformed") return { kind: "malformed" };
  throw new Error("test seam: an F3 verdict the tests do not know");
}
