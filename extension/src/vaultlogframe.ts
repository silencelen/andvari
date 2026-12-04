import {
  type Field, type FrameParts, isLogKind, LOG_KINDS, type LogKind, type Parsed, type ParseVerdict, parseTemplated, PURPOSE_CODES,
  signatureValid, splitFrame, type Values, ZERO_HASH,
} from "./statement.ts";
import { x25519Image } from "./x25519image.ts";

/**
 * One vault-log entry's frame (design 2026-11-15-onboarding-trust §2, §3.1, §3.2): the split of a purpose 0x03
 * frame, the strict parse of the ten kinds' templates with §3.2's template rule, the signer binding in its X25519
 * form and the signature. The extension's own copy, sharing no code with core or the web; `vaultlog.json` is the
 * arbiter. Nothing here judges an entry against a chain or a vault state: that comes after, and only the signer
 * KEY a state names is handed in here.
 *
 * LEAF module: no chrome, so `node --test` grades the production code.
 */

export { LOG_KINDS, type LogKind };

const VAULT_LOG = PURPOSE_CODES["vault-log"]!;

/** §3.1: every entry starts with this head. */
const LOG_HEAD: readonly Field[] = [
  ["v", "v"], ["purpose", "purpose"], ["vaultId", "uuid"], ["seq", "int"], ["prev", "hex64"], ["kind", "log_kind"], ["actor", "uuid"], ["at", "ms"],
];

/** §3.1: the fields each kind adds after the head, in order. */
const LOG_TAIL: Readonly<Record<LogKind, readonly Field[]>> = {
  genesis: [["ownerKey", "b64_32"], ["vkCommit", "hex64"]],
  add: [["member", "uuid"], ["memberKey", "b64_32"], ["role", "role"], ["grantId", "b64_16"]],
  role: [["member", "uuid"], ["role", "role"]],
  remove: [["member", "uuid"]],
  leave: [],
  offer: [["to", "uuid"], ["toKey", "b64_32"], ["offerId", "b64_16"], ["expiresAt", "ms"]],
  cancel: [["offerId", "b64_16"]],
  accept: [["offerId", "b64_16"]],
  delete: [["deleteId", "b64_16"]],
  restore: [["deleteId", "b64_16"]],
};

/** The template the statement's own `kind` names; null for a kind outside the ten. */
function templateOf(obj: Readonly<Record<string, unknown>>): readonly Field[] | null {
  return isLogKind(obj.kind) ? [...LOG_HEAD, ...LOG_TAIL[obj.kind]] : null;
}

/** §3.2's template rule: a genesis has seq 0 and a zero prev; every other kind has seq >= 1. */
function templateRuleHolds(values: Values): boolean {
  const genesis = values.kind === "genesis";
  if (genesis !== (values.seq === 0)) return false;
  return !genesis || values.prev === ZERO_HASH;
}

/** A vault-log frame split into its parts, the statement parsed. Nothing in it is authenticated yet. */
export interface ParsedLogFrame extends FrameParts {
  readonly values: Values;
}

/**
 * The strict parse of a vault-log statement (spec 01 §5.1 steps 2–6): exactly the canonical rendering of the head
 * and the fields of the kind it names (`non_canonical` otherwise, a kind outside the ten included); then `v` must
 * be 2, the purpose literal `vault-log`, and the template rule must hold (`bad_statement`).
 */
export function parseLogStatement(statement: Uint8Array): Parsed<Values, ParseVerdict> {
  const parsed = parseTemplated(statement, templateOf);
  if (!parsed.ok) return parsed;
  const values = parsed.value;
  if (values.v !== 2 || values.purpose !== "vault-log" || !templateRuleHolds(values)) return { ok: false, verdict: "bad_statement" };
  return parsed;
}

/** The whole §2 parse of a vault-log frame, in §2.4's order (§3.3 verdict 1). No signature is checked here. */
export function parseLogFrame(frame: Uint8Array): Parsed<ParsedLogFrame, ParseVerdict> {
  const split = splitFrame(frame, VAULT_LOG);
  if (!split.ok) return split;
  const parsed = parseLogStatement(split.value.statement);
  if (!parsed.ok) return parsed;
  return { ok: true, value: { ...split.value, values: parsed.value } };
}

/**
 * Signer binding, the X25519 form (§2.1): the image of the frame's signer key under the Ed25519-to-X25519 map
 * equals `x25519Key`. A signer key with no image (small order, not canonical, off the curve, outside the
 * prime-order subgroup) maps to nobody. A and -A share an image, so {@link logSignatureValid} always follows.
 */
export function logSignerMapsTo(entry: Pick<FrameParts, "signerPub">, x25519Key: Uint8Array): boolean {
  if (x25519Key.length !== 32) return false;
  const image = x25519Image(entry.signerPub);
  if (image === null) return false;
  let diff = 0;
  for (let i = 0; i < 32; i++) diff |= image[i]! ^ x25519Key[i]!;
  return diff === 0;
}

/** `crypto_sign_verify_detached` over M (§2.1) under the frame's own signer key, with libsodium's strictness. */
export function logSignatureValid(entry: FrameParts): boolean {
  return signatureValid(VAULT_LOG, entry.signerPub, entry.signature, entry.statement);
}
