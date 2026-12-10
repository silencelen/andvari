import { copyOfBytes, ctEquals } from "./bytes";
import { randomBytes } from "./provider";
import { CryptoError, sodium } from "./sodium";

/**
 * ML-KEM-768 (FIPS 203) over libsodium, with every input check made here before the engine (spec 01 §6.8, "Recipient
 * keys"): every length, the §7.2 modulus check of an encapsulation key and the §7.3 hash check of a decapsulation key,
 * whatever libsodium checks itself, so that every engine refuses the same inputs. Every refusal, and every fault of the
 * engine, is the one {@link MlKemRefusedError}. Twin of core `crypto/MlKem768`.
 *
 * Keys come only from a 64-byte seed `d ‖ z`. The encapsulation that ships draws its 32-byte message from the platform
 * random source; no exported function takes a message.
 *
 * Each exported function copies every byte input once, on entry, after checking that it is a real `Uint8Array`, and
 * from then on reads only that copy: the checks and the engine see the same bytes, whatever the caller's array does.
 * Wiping: the JavaScript arrays this module holds (the copies of a seed and a `dk`, and the message) are zeroed after
 * use. libsodium.js copies them into its WebAssembly heap and frees those copies without zeroing them; that is out of
 * this module's reach.
 */

const SEED_BYTES = 64;
const EK_BYTES = 1184;
const DK_BYTES = 2400;
const CT_BYTES = 1088;
const SS_BYTES = 32;
const MESSAGE_BYTES = 32;

const Q = 3329;
/** The 3 polynomials of 256 12-bit coefficients at the start of an encapsulation key. */
const T_HAT_BYTES = 1152;
/** Where the encapsulation key and its SHA3-256 sit inside a decapsulation key. */
const DK_EK_AT = 1152;
const DK_HASH_AT = DK_EK_AT + EK_BYTES;

/** The one refusal of the checked ML-KEM-768 code: an input FIPS 203 refuses, or an engine that failed. */
export class MlKemRefusedError extends CryptoError {
  constructor() {
    super("ML-KEM-768 input refused");
    this.name = "MlKemRefusedError";
  }
}

export interface MlKemKeyPair {
  publicKey: Uint8Array;
  privateKey: Uint8Array;
}

export interface MlKemEncapsulation {
  ciphertext: Uint8Array;
  sharedSecret: Uint8Array;
}

function isBytes(x: unknown, length: number): x is Uint8Array {
  return x instanceof Uint8Array && x.length === length;
}

/** A fresh copy of `x` when it is a real `Uint8Array` of `length` bytes, else null. Each export reads its input only so. */
function taken(x: unknown, length: number): Uint8Array | null {
  const copy = copyOfBytes(x);
  if (copy === null) return null;
  if (copy.length !== length) {
    copy.fill(0);
    return null;
  }
  return copy;
}

/** §7.2 on a copy this module owns. */
function ekPassesOwn(ek: Uint8Array): boolean {
  for (let i = 0; i < T_HAT_BYTES; i += 3) {
    const b0 = ek[i]!;
    const b1 = ek[i + 1]!;
    const b2 = ek[i + 2]!;
    if ((b0 | ((b1 & 0x0f) << 8)) >= Q) return false;
    if (((b1 >> 4) | (b2 << 4)) >= Q) return false;
  }
  return true;
}

/** §7.3 on a copy this module owns. */
function dkPassesOwn(dk: Uint8Array): boolean {
  const hash = sodium().crypto_hash_sha3256(dk.subarray(DK_EK_AT, DK_HASH_AT));
  return ctEquals(hash, dk.subarray(DK_HASH_AT, DK_HASH_AT + 32));
}

/** The FIPS 203 §7.2 check of an encapsulation key: a real `Uint8Array`, its length and every 12-bit coefficient below q. */
function ekPasses(ek: Uint8Array): boolean {
  const own = taken(ek, EK_BYTES);
  return own !== null && ekPassesOwn(own);
}

/** The FIPS 203 §7.3 check of a decapsulation key: a real `Uint8Array`, its length, and the SHA3-256 of the `ek` inside it. */
function dkPasses(dk: Uint8Array): boolean {
  const own = taken(dk, DK_BYTES);
  if (own === null) return false;
  try {
    return dkPassesOwn(own);
  } finally {
    own.fill(0);
  }
}

/** Whatever the engine throws, an Error or not, becomes the one refusal. */
function engineCall<T>(call: () => T): T {
  try {
    return call();
  } catch {
    throw new MlKemRefusedError();
  }
}

/**
 * The key pair of the seed `d ‖ z`. The caller's seed is the caller's to wipe; this module's copy is wiped. The engine's answer is held to the same checks:
 * an `ek` that would be refused, or a `dk` that does not carry that `ek` and its hash, is wiped and never handed on.
 */
async function keypairFromSeed(seed: Uint8Array): Promise<MlKemKeyPair> {
  const own = taken(seed, SEED_BYTES);
  if (own === null) throw new MlKemRefusedError();
  try {
    const pair = engineCall(() => sodium().crypto_kem_mlkem768_seed_keypair(own));
    const ek: unknown = pair?.publicKey;
    const dk: unknown = pair?.privateKey;
    const good =
      isBytes(ek, EK_BYTES) && isBytes(dk, DK_BYTES) && ekPassesOwn(ek) && dkPassesOwn(dk) && ctEquals(dk.subarray(DK_EK_AT, DK_HASH_AT), ek);
    if (!good) {
      if (dk instanceof Uint8Array) dk.fill(0);
      throw new MlKemRefusedError();
    }
    return { publicKey: ek, privateKey: dk };
  } finally {
    own.fill(0);
  }
}

/** A fresh encapsulation to `ek`; its 32-byte message comes from the platform's random source and is wiped. */
async function encaps(ek: Uint8Array): Promise<MlKemEncapsulation> {
  const key = taken(ek, EK_BYTES);
  if (key === null || !ekPassesOwn(key)) throw new MlKemRefusedError();
  const msg = randomBytes(MESSAGE_BYTES);
  try {
    const out = engineCall(() => sodium().crypto_kem_mlkem768_enc_deterministic(key, msg));
    const ct: unknown = out?.ciphertext;
    const ss: unknown = out?.sharedSecret;
    if (!isBytes(ct, CT_BYTES) || !isBytes(ss, SS_BYTES)) {
      if (ss instanceof Uint8Array) ss.fill(0);
      throw new MlKemRefusedError();
    }
    return { ciphertext: ct, sharedSecret: ss };
  } finally {
    msg.fill(0);
  }
}

/** The shared secret of `ct` under `dk` (a damaged `ct` gives a wrong secret, never an error). The caller's `dk` is the caller's to wipe; this module's copy is wiped. */
async function decaps(dk: Uint8Array, ct: Uint8Array): Promise<Uint8Array> {
  const cipher = taken(ct, CT_BYTES);
  const key = taken(dk, DK_BYTES);
  try {
    if (cipher === null || key === null || !dkPassesOwn(key)) throw new MlKemRefusedError();
    const ss: unknown = engineCall(() => sodium().crypto_kem_mlkem768_dec(cipher, key));
    if (!isBytes(ss, SS_BYTES)) {
      if (ss instanceof Uint8Array) ss.fill(0);
      throw new MlKemRefusedError();
    }
    return ss;
  } finally {
    key?.fill(0);
  }
}

export const MlKem768 = Object.freeze({
  SEED_BYTES,
  EK_BYTES,
  DK_BYTES,
  CT_BYTES,
  SS_BYTES,
  ekPasses,
  dkPasses,
  keypairFromSeed,
  encaps,
  decaps,
});
