import { createHash } from "node:crypto";
import nacl from "tweetnacl";
import type { AccountKeysV2 } from "../api/wire";
import { adIdkey } from "./ad";
import { toB64 } from "./bytes";
import { seal as sealEnvelope } from "./envelope";
import { DEFAULT_KDF_PARAMS } from "./keys";
import { accountKemFromIdentitySeed } from "./pqseam.testkit";
import { concat, f3File, hex, kemFile, toHex } from "./pqrows.testkit";

/*
 * Support for the tests of the account ID and the operator's anchor as F3. It names no API of the change.
 *
 * - The accounts are f3.json's two seed rows (Bouncy Castle and Python, not this engine): identity key, the SHA-256 of
 *   the account's ML-KEM key, F3 and its short form, each recomputed here from the file and checked against it.
 * - Genesis frames are written BYTE FOR BYTE by this file from spec 01 §5.1 (the frame) and §5.4 (the version-3 and
 *   version-2 templates, in the field order of accountgenesis.json), and signed with tweetnacl's Ed25519 from the
 *   account's own seed (libsodium's `crypto_sign_seed_keypair` makes the same key): no product signer is used, so a
 *   frame the product would never write can be built too.
 * - F3 and the old form are recomputed with Node's SHA-256.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

export const USER = "11111111-1111-4111-8111-111111111111";
export const OTHER_USER = "22222222-2222-4222-8222-222222222222";
export const INSTANCE = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
export const OTHER_INSTANCE = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
export const PERSONAL_VAULT = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
export const CREATED_AT = 1763164800000;
export const EMAIL = "alice@example.org";

const utf8 = (s: string): Uint8Array => new TextEncoder().encode(s);
const sha256 = (b: Uint8Array): Uint8Array => new Uint8Array(createHash("sha256").update(b).digest());
const sha512 = (b: Uint8Array): Uint8Array => new Uint8Array(createHash("sha512").update(b).digest());

/** Unpadded base64url, by Node (not the product's encoder). */
export const b64 = (b: Uint8Array): string => Buffer.from(b).toString("base64url");

const F3_LABEL = "andvari/v2|identity-f3";
const EMPTY_PLACE = new Uint8Array([0, 0, 0]);
const FRAME_MAGIC = new Uint8Array([0x61, 0x76, 0x73, 0x02]);
const FRAME_DOMAIN = "andvari/v2|signed-statement";
export const GENESIS_PURPOSE = 0x05;

/** An account of the tests: its seed and everything public made from it, F3 and the old form included. */
export interface RigAccount {
  readonly name: string;
  readonly seed: Uint8Array;
  readonly identityPub: Uint8Array;
  readonly identityB64: string;
  /** The account's Ed25519 key pair from its seed (tweetnacl: 32-byte public key, 64-byte secret key). */
  readonly signPub: Uint8Array;
  readonly signSecret: Uint8Array;
  /** The account's ML-KEM-768 encapsulation key (f3.json's `ek`), its SHA-256, and that as 64 lowercase hex: the genesis' `kemKey`. */
  readonly ek: Uint8Array;
  readonly ekSha256: Uint8Array;
  readonly kemKey: string;
  /** F3 in 64 lowercase hex, its short form (the account ID), and the old form `hex(SHA-256(identityPub))`. */
  readonly f3: string;
  readonly shortForm: string;
  readonly old: string;
}

/** The X25519 key libsodium's `crypto_box_seed_keypair` makes from [seed]: X25519 of the first half of SHA-512(seed). */
export function identityPubOfSeed(seed: Uint8Array): Uint8Array {
  return nacl.scalarMult.base(sha512(seed).subarray(0, 32));
}

/** F3 (spec 01 §5.6) in 64 lowercase hex, by Node's SHA-256. */
export function f3Hex(identityPub: Uint8Array, ekSha256: Uint8Array, place: Uint8Array = EMPTY_PLACE): string {
  return toHex(sha256(concat(utf8(F3_LABEL), new Uint8Array([0]), identityPub, ekSha256, place)));
}

/** The old form, `hex(SHA-256(identityPub))`, which no anchor accepts and no account ID is. */
export function oldForm(identityPub: Uint8Array): string {
  return toHex(sha256(identityPub));
}

function account(name: string, seed: Uint8Array, ek: Uint8Array, ekSha256: Uint8Array): RigAccount {
  const identityPub = identityPubOfSeed(seed);
  const sign = nacl.sign.keyPair.fromSeed(seed);
  const f3 = f3Hex(identityPub, ekSha256);
  return {
    name, seed, identityPub, identityB64: b64(identityPub), signPub: sign.publicKey, signSecret: sign.secretKey, ek, ekSha256, kemKey: toHex(ekSha256),
    f3, shortForm: f3.slice(0, 32), old: oldForm(identityPub),
  };
}

/** f3.json's two seed rows, each recomputed here and checked against the file. */
export function f3Accounts(): RigAccount[] {
  const file = f3File();
  if (file.cases.length !== 2) throw new Error("test: f3.json has two seed rows");
  return file.cases.map((c) => {
    const a = account(c.name, hex(c.identitySeed), hex(c.ek), hex((c as unknown as { ekSha256: string }).ekSha256));
    if (toHex(a.identityPub) !== c.identityPub) throw new Error(`test: ${c.name}: the rig's identity key is not the file's`);
    if (toHex(sha256(hex(c.ek))) !== a.kemKey) throw new Error(`test: ${c.name}: the file's ekSha256 is not SHA-256 of its ek`);
    if (a.f3 !== c.f3 || a.shortForm !== c.shortForm) throw new Error(`test: ${c.name}: the rig's F3 is not the file's`);
    return a;
  });
}

/** ml-kem-768.json's encapsulation keys that FIPS 203 refuses (the refusal rows that carry an `ek`), by name. */
export function refusedEks(): Array<[string, Uint8Array]> {
  const rows = kemFile().refusals.mlkem.filter((r) => typeof (r as { ek?: unknown }).ek === "string");
  if (rows.length !== 4) throw new Error(`test: ml-kem-768.json has four ek refusal rows, not ${rows.length}`);
  return rows.map((r): [string, Uint8Array] => [r.name, hex((r as unknown as { ek: string }).ek)]);
}

/**
 * The account ID of [seed] made outside the account-ID code: the identity key from the seed (tweetnacl), the ML-KEM key
 * from the seed through the shared derivation (graded on f3.json by its own vector test), F3 by Node's SHA-256.
 */
export async function accountIdOfSeed(seed: Uint8Array): Promise<string> {
  const pair = await accountKemFromIdentitySeed(seed.slice());
  try {
    return f3Hex(identityPubOfSeed(seed), sha256(pair.ek)).slice(0, 32);
  } finally {
    pair.dk.fill(0);
  }
}

// ------------------------------------------------------------------ statements and frames, byte for byte

/** A JSON string as the canonical templates write it (the tests use ASCII only). */
export const q = (s: string): string => JSON.stringify(s);

/** A statement as an ordered list of fields, each value already in its JSON form. */
export class Statement {
  constructor(readonly fields: ReadonlyArray<readonly [string, string]>) {}

  /** spec 01 §5.4, version 3: `{"v":3,"purpose":"account-genesis","userId","identityKey","kemKey","pqSig","instanceId","personalVaultId","createdAt"}`. */
  static v3(userId: string, identityB64: string, kemKey: string, pqSig = "none"): Statement {
    return new Statement([
      ["v", "3"], ["purpose", q("account-genesis")], ["userId", q(userId)], ["identityKey", q(identityB64)], ["kemKey", q(kemKey)],
      ["pqSig", q(pqSig)], ["instanceId", q(INSTANCE)], ["personalVaultId", q(PERSONAL_VAULT)], ["createdAt", String(CREATED_AT)],
    ]);
  }

  /** The version-2 template, which names no ML-KEM key. */
  static v2(userId: string, identityB64: string): Statement {
    return new Statement([
      ["v", "2"], ["purpose", q("account-genesis")], ["userId", q(userId)], ["identityKey", q(identityB64)], ["instanceId", q(INSTANCE)],
      ["personalVaultId", q(PERSONAL_VAULT)], ["createdAt", String(CREATED_AT)],
    ]);
  }

  /** The same statement with [key]'s value replaced by [raw] (its JSON form). */
  with(key: string, raw: string): Statement {
    if (!this.fields.some(([k]) => k === key)) throw new Error(`test bug: no field ${key}`);
    return new Statement(this.fields.map(([k, v]) => (k === key ? [k, raw] : [k, v])));
  }

  without(key: string): Statement {
    return new Statement(this.fields.filter(([k]) => k !== key));
  }

  /** [key] moved to stand right after [after]. */
  moved(key: string, after: string): Statement {
    const f = this.fields.find(([k]) => k === key);
    if (f === undefined) throw new Error(`test bug: no field ${key}`);
    const rest = this.fields.filter(([k]) => k !== key);
    const at = rest.findIndex(([k]) => k === after);
    if (at < 0) throw new Error(`test bug: no field ${after}`);
    return new Statement([...rest.slice(0, at + 1), f, ...rest.slice(at + 1)]);
  }

  /** [key] written twice, the second right after the first. */
  doubled(key: string): Statement {
    const at = this.fields.findIndex(([k]) => k === key);
    if (at < 0) throw new Error(`test bug: no field ${key}`);
    return new Statement([...this.fields.slice(0, at + 1), this.fields[at]!, ...this.fields.slice(at + 1)]);
  }

  /** A field added after [after], or at the end. */
  plus(key: string, raw: string, after?: string): Statement {
    const at = after === undefined ? this.fields.length - 1 : this.fields.findIndex(([k]) => k === after);
    if (at < 0) throw new Error(`test bug: no field ${after}`);
    return new Statement([...this.fields.slice(0, at + 1), [key, raw], ...this.fields.slice(at + 1)]);
  }

  render(): string {
    return `{${this.fields.map(([k, v]) => `${q(k)}:${v}`).join(",")}}`;
  }
}

/** The account's genesis statement in [version], as an honest client of that version writes it. */
export function genesisStatement(a: RigAccount, version: 2 | 3, userId = USER): Statement {
  return version === 3 ? Statement.v3(userId, a.identityB64, a.kemKey) : Statement.v2(userId, a.identityB64);
}

/**
 * A signed frame (spec 01 §5.1): magic, purpose code, signer, Ed25519 signature over
 * `"andvari/v2|signed-statement" ‖ 0x00 ‖ frame[0..5) ‖ signerPub ‖ statement`, statement.
 */
export function frame(signer: RigAccount, statement: string, purposeCode = GENESIS_PURPOSE): Uint8Array {
  const st = utf8(statement);
  const head = concat(FRAME_MAGIC, new Uint8Array([purposeCode]));
  const message = concat(utf8(FRAME_DOMAIN), new Uint8Array([0]), head, signer.signPub, st);
  const signature = nacl.sign.detached(message, signer.signSecret);
  return concat(head, signer.signPub, signature, st);
}

/** [a]'s honest genesis in [version], signed by its own key, as unpadded base64url. */
export function honestGenesisB64(a: RigAccount, version: 2 | 3 = 3): string {
  return b64(frame(a, genesisStatement(a, version).render()));
}

/** [f] with the last byte of its signature flipped. */
export function withBrokenSignature(f: Uint8Array): Uint8Array {
  const out = f.slice();
  out[100] = out[100]! ^ 0x01;
  return out;
}

// ------------------------------------------------------------------ account keys as a server serves them

/**
 * [a]'s keys as a server serves them for an unlock: its identity seed sealed under [uvk] with `andvari/v1|idkey|{userId}`
 * (the product's envelope sealer, the same every client uses), its identity key, and [genesisB64] (by default its honest
 * version-3 genesis, written by this rig). No personal wrap unless one is given.
 */
export function servedKeys(
  a: RigAccount, uvk: Uint8Array, identityPubB64 = a.identityB64, genesisB64: string | null = honestGenesisB64(a, 3),
  personalWrap: AccountKeysV2["personalWrap"] = null, userId = USER,
): AccountKeysV2 {
  return {
    kdfSalt: b64(new Uint8Array(16)),
    kdfParams: DEFAULT_KDF_PARAMS,
    wrappedUvk: b64(new Uint8Array(72)),
    encryptedIdentitySeed: toB64(sealEnvelope(uvk, a.seed.slice(), adIdkey(userId))),
    identityPub: identityPubB64,
    recoveryConfirmed: false,
    personalWrap,
    genesis: genesisB64,
  };
}
