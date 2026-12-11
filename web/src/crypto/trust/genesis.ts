import { copyOfBytes, ctEquals, toB64, toHexLower } from "../bytes";
import { adVkPersonal } from "../ad";
import { open } from "../envelope";
import { allZero } from "../keyfloor";
import { MlKem768, MlKemRefusedError } from "../mlkem";
import { ed25519PkToCurve25519, type KeyPairBytes, sha256Sync } from "../provider";
import { CryptoError } from "../sodium";
import { type Checked, ok, refused } from "./checked";
import { encodeStatement, parseFrame } from "./codec";
import { frameHash, type FrameVerdict, signatureValid, signerIs, signerMapsTo, signFrame } from "./frame";
import { fromB64Canonical, fromB64Exact } from "./grammar";

/**
 * The account genesis record (design 2026-11-15 §5, purpose 0x05): signed once, at registration, by the
 * account's own identity key. It binds the account to its instance and to its one personal vault, so a
 * server can swap neither later. Twin of core `AccountGenesis`, graded off the same `accountgenesis.json`.
 *
 * ```
 * {"v":3,"purpose":"account-genesis","userId":<uuid>,"identityKey":<b64_32>,"kemKey":<hex64>,"pqSig":<pqsig>,
 *  "instanceId":<uuid>,"personalVaultId":<uuid>,"createdAt":<ms>}
 * ```
 *
 * Version 3 only: a version-2 genesis is `bad_statement`, and a `pqSig` other than `none` is `needs_newer_andvari`.
 */

export interface GenesisFields {
  readonly userId: string;
  /** The account's X25519 identity key, `b64_32` text. */
  readonly identityKey: string;
  /** `hexLower(SHA-256(ek))` of the account's ML-KEM-768 key, made by {@link kemKeyOf}. */
  readonly kemKey: string;
  readonly instanceId: string;
  /** The account's one personal vault, forever (§5.3). */
  readonly personalVaultId: string;
  readonly createdAt: number;
}

/** §2.4 "Account genesis" (VR-13), in check order. Every one is the same identity security fault (`IDENTITY_MISMATCH` copy). */
export type GenesisVerdict =
  | FrameVerdict
  | "needs_newer_andvari"
  | "signer_not_pinned_key"
  | "bad_signature"
  | "identity_mismatch"
  | "user_mismatch"
  | "instance_mismatch"
  | "personal_vault_mismatch";

declare const verifiedGenesis: unique symbol;

/** A genesis that passed every check of {@link verifyGenesis}. `hash` is `H(frame)`. */
export interface VerifiedGenesis {
  readonly [verifiedGenesis]: true;
  readonly fields: GenesisFields;
  readonly hash: string;
}

/** What an unlock checks the genesis against (§5.2). */
export interface GenesisExpectation {
  /**
   * The Ed25519 signing key derived from the identity SEED at this unlock (`crypto_sign_seed_keypair`). The
   * genesis's `signerPub` must equal it byte for byte (§2.4, the Signer binding row 0x05): its X25519 image
   * is not enough, because the negated key shares it.
   */
  readonly signPub: Uint8Array;
  /** The X25519 key derived from the identity SEED at this unlock, never the served `identityPub`: what `identityKey` must equal. */
  readonly identityPub: Uint8Array;
  /** SHA-256 of the ML-KEM-768 key derived from the identity SEED at this unlock (32 bytes): what `kemKey` must name. */
  readonly ekSha256: Uint8Array;
  /** The session's `userId`. */
  readonly userId: string;
  /** The pinned card's `instanceId`. */
  readonly instanceId: string;
  /** The served `personalWrap.vaultId`, or null when no wrap is served. */
  readonly personalVaultId: string | null;
}

/**
 * Encode and sign the genesis with `signer`, the account's joint Ed25519 key, at registration (§5.2: the
 * registering client signs exactly one; that single call site is the sign-up flow's to keep). Throws
 * `CryptoError` outside the grammar and for a signer that does not map to `identityKey`.
 */
export function signGenesis(signer: KeyPairBytes, genesis: GenesisFields): Uint8Array {
  let image: Uint8Array;
  try {
    image = ed25519PkToCurve25519(signer.publicKey);
  } catch (e) {
    throw new CryptoError("account genesis: the signer is not a usable Ed25519 key", { cause: e });
  }
  if (toB64(image) !== genesis.identityKey) throw new CryptoError("account genesis: signed by the identity key it names");
  const statement = encodeStatement("account-genesis", {
    userId: genesis.userId, identityKey: genesis.identityKey, kemKey: genesis.kemKey, pqSig: PQ_SIG_NONE,
    instanceId: genesis.instanceId, personalVaultId: genesis.personalVaultId, createdAt: String(genesis.createdAt),
  }, {}, 3);
  return signFrame(signer, "account-genesis", statement);
}

/** The empty post-quantum signature place (spec 01 §5.6): the only `pqSig` this version reads. */
const PQ_SIG_NONE = "none";

/**
 * The one maker of a genesis' `kemKey`: `hexLower(SHA-256(ek))` of the account's ML-KEM-768 encapsulation key. [ek] is
 * copied once and only the copy is read; anything that is not a real 1,184-byte key passing the FIPS 203 §7.2 check is
 * refused with `MlKemRefusedError`, so no genesis names a key no engine may encapsulate to.
 */
export function kemKeyOf(ek: Uint8Array): string {
  const own = copyOfBytes(ek);
  if (own === null || !MlKem768.ekPasses(own)) throw new MlKemRefusedError();
  return toHexLower(sha256Sync(own));
}

/**
 * §5.2 at EVERY unlock, online and offline (against the genesis cached with the AccountKeys, R14), in
 * §2.4's order; the first failure is the verdict:
 *
 * 1. the parse verdicts;
 * 2. `signer_not_pinned_key`: `signerPub` is not, byte for byte, the seed-derived Ed25519 key; `bad_signature`;
 * 3. `identity_mismatch`: `identityKey` is not the seed-derived X25519 key;
 * 4. `user_mismatch`: `userId` is not the session's;
 * 5. `instance_mismatch`: `instanceId` is not the pinned card's;
 * 6. `personal_vault_mismatch`: a served wrap names another vault than `personalVaultId`.
 */
export function verifyGenesis(frame: Uint8Array, expect: GenesisExpectation): Checked<VerifiedGenesis, GenesisVerdict> {
  const parsed = parseFrame(frame, "account-genesis", 3);
  if (!parsed.ok) return parsed;
  const { raw, parts } = parsed.value;
  // Spec 01 §5.1 step 4: a filled place is refused at the parse, never read as empty.
  if (raw.pqSig !== PQ_SIG_NONE) return refused("needs_newer_andvari");
  if (!signerIs(parts, expect.signPub)) return refused("signer_not_pinned_key");
  if (!signatureValid(parts)) return refused("bad_signature");
  const named = fromB64Exact(raw.identityKey!, 32);
  if (named === null || expect.identityPub.length !== 32 || !ctEquals(named, expect.identityPub)) return refused("identity_mismatch");
  if (expect.ekSha256.length !== 32 || raw.kemKey !== toHexLower(expect.ekSha256)) return refused("identity_mismatch");
  if (raw.userId !== expect.userId) return refused("user_mismatch");
  if (raw.instanceId !== expect.instanceId) return refused("instance_mismatch");
  if (expect.personalVaultId !== null && raw.personalVaultId !== expect.personalVaultId) return refused("personal_vault_mismatch");
  const fields: GenesisFields = {
    userId: raw.userId!, identityKey: raw.identityKey!, kemKey: raw.kemKey!, instanceId: raw.instanceId!, personalVaultId: raw.personalVaultId!,
    createdAt: Number(raw.createdAt),
  };
  return ok(Object.freeze({ fields: Object.freeze(fields), hash: frameHash(frame) }) as VerifiedGenesis);
}

/**
 * Spec 04 §4 step 2: the SHA-256 of the account's ML-KEM key that the stored genesis [genesisB64] names, read only when
 * it is a canonical base64url frame of purpose 0x05, a version-3 statement with `pqSig` `none`, signed by a key whose
 * X25519 image is [identityPub] with a valid signature, and naming [identityPub] as its `identityKey`. Null otherwise
 * (no genesis included): the anchor then has no F3, and the old form is never a fallback.
 */
export function anchorEkSha256(genesisB64: string | null | undefined, identityPub: Uint8Array): Uint8Array | null {
  if (typeof genesisB64 !== "string") return null;
  const frame = fromB64Canonical(genesisB64);
  if (frame === null) return null;
  const parsed = parseFrame(frame, "account-genesis", 3);
  if (!parsed.ok) return null;
  const { raw, parts } = parsed.value;
  if (raw.pqSig !== PQ_SIG_NONE) return null;
  if (identityPub.length !== 32 || !signerMapsTo(parts, identityPub) || !signatureValid(parts)) return null;
  const named = fromB64Exact(raw.identityKey!, 32);
  if (named === null || !ctEquals(named, identityPub)) return null;
  const hex = raw.kemKey!;
  if (!/^[0-9a-f]{64}$/.test(hex)) return null;
  const out = new Uint8Array(32);
  for (let i = 0; i < 32; i++) out[i] = parseInt(hex.slice(2 * i, 2 * i + 2), 16);
  return out;
}

/**
 * §5.3: the personal vault's key when a served wrap is IN FORCE, on any device, with no question: it
 * names the verified genesis's `personalVaultId` and opens under `uvk` with
 * `andvari/v1|vk-personal|{vaultId}|{userId}`. Null for a withheld, foreign or unopenable wrap: "no
 * personal vault", an anomaly, not the identity fault.
 */
export function personalWrapInForce(
  genesis: VerifiedGenesis,
  uvk: Uint8Array,
  wrap: { readonly vaultId: string; readonly wrappedVk: Uint8Array } | null,
): Uint8Array | null {
  if (wrap === null || wrap.vaultId !== genesis.fields.personalVaultId) return null;
  try {
    const vk = open(uvk, wrap.wrappedVk, adVkPersonal(genesis.fields.personalVaultId, genesis.fields.userId));
    // Core AccountOpen.check twin: a wrap that opens to zeros does not open, so no personal vault is in force.
    if (vk.length === 32 && !allZero(vk)) return vk; // the caller's to wipe
    vk.fill(0);
    return null;
  } catch {
    return null;
  }
}
