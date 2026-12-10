import { sealOpen, sealTo } from "./provider";
import { CryptoError } from "./sodium";

/**
 * A blob sealed to a public key names its algorithm in its first byte (spec 01 §6.7): `id ‖ seal`. Twin of core
 * `crypto/Sealed`.
 *
 * - `0x01`: `crypto_box_seal` (X25519, XSalsa20-Poly1305), the only algorithm this build writes or opens.
 * - `0x02`: the hybrid seal, X25519 + ML-KEM-768 (spec 01 §6.8), not X-Wing. This reader does not open it: the hybrid
 *   seal's own module (`hybridseal.ts`) writes and opens it, and this reader refuses it as an id it does not know.
 *
 * A reader reads the first byte before anything else and opens only an id it knows. Any other first byte, and a blob
 * with no byte at all, is {@link SealedAlgorithmUnknownError}: a form that needs a newer andvari. Such a blob is never
 * retried as another id and never read as a bare seal, so data written without the byte is refused the same way;
 * nothing here guesses whether a blob has one.
 */

/** `crypto_box_seal`. */
const X25519_SEALED_BOX = 0x01;
/** The hybrid seal X25519 + ML-KEM-768 (spec 01 §6.8); written and opened only by `hybridseal.ts`, never here. */
const RESERVED_HYBRID = 0x02;

/**
 * A sealed blob whose first byte names no algorithm this build opens; `algorithm` is that byte, or null for an empty
 * blob. It is a {@link CryptoError}, so a caller that only knows "did not open" still refuses it; a caller with named
 * verdicts answers `needs_newer_andvari` for it.
 */
export class SealedAlgorithmUnknownError extends CryptoError {
  readonly verdict = "needs_newer_andvari" as const;
  constructor(readonly algorithm: number | null) {
    super(`sealed with an algorithm this andvari does not open (${algorithm ?? "none"}): it needs a newer andvari`);
    this.name = "SealedAlgorithmUnknownError";
  }
}

/** The algorithm id `blob` names (0..255), or null for an empty blob. */
function algorithmOf(blob: Uint8Array): number | null {
  return blob.length === 0 ? null : blob[0]!;
}

/** True only when `blob` names an algorithm this build opens. */
function isKnown(blob: Uint8Array): boolean {
  return algorithmOf(blob) === X25519_SEALED_BOX;
}

/** Seal `plaintext` to `recipientPublicKey` with the one algorithm this build writes: `0x01 ‖ crypto_box_seal`. */
function seal(recipientPublicKey: Uint8Array, plaintext: Uint8Array): Uint8Array {
  const box = sealTo(recipientPublicKey, plaintext);
  const out = new Uint8Array(box.length + 1);
  out[0] = X25519_SEALED_BOX;
  out.set(box, 1);
  return out;
}

/**
 * Open `blob` with (`publicKey`, `privateKey`). Throws {@link SealedAlgorithmUnknownError} when the first byte is not
 * an id this build opens (checked first, before any key is used), and {@link CryptoError} when a known form does not
 * open.
 */
function open(publicKey: Uint8Array, privateKey: Uint8Array, blob: Uint8Array): Uint8Array {
  if (!isKnown(blob)) throw new SealedAlgorithmUnknownError(algorithmOf(blob));
  return sealOpen(publicKey, privateKey, blob.subarray(1));
}

export const Sealed = Object.freeze({ X25519_SEALED_BOX, RESERVED_HYBRID, algorithmOf, isKnown, seal, open });
