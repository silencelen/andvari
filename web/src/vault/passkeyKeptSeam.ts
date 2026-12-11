// The names the tests of the web editor's passkey rule and the seal's blank-key refusal take from the product and from
// the account's internals. Only the right-hand side of an entry may be replaced, by a call that keeps what the entry
// says it MEANS; nothing else in this file changes without a written security review.
import { copyOfBytes } from "../crypto/bytes";
import type { Account } from "./account";
import type { ItemLogHead } from "./itemhead";

/**
 * K1. The error class the web's item seal throws when the document holds a passkey whose private key is blank (empty,
 * only white space or padding, null or missing). It must be a class that exists today; the seal's refusal of a closed
 * form throws a plain `Error`, so that is the placeholder.
 */
export const SEAL_REFUSAL: new (message: string) => Error = Error;

/**
 * K2 (rig). A copy of the vault key [account] holds for [vaultId]: what another device of the same account, or another
 * member of a shared vault, seals that vault's items under. Used only to plant a row on the fake server the way such a
 * writer would, without the product's own seal (which these tests change).
 */
export function vaultKeyOf(account: Account, vaultId: string): Uint8Array {
  const held = (account as unknown as { vk(v: string): Uint8Array }).vk(vaultId);
  const copy = copyOfBytes(held);
  if (copy === null) throw new Error("the rig could not read the vault key");
  return copy;
}

/**
 * K3 (rig). The verified log head [account] stamps on a write to the shared vault [vaultId] (null where it stamps none).
 */
export function logHeadOf(account: Account, vaultId: string): ItemLogHead | null {
  return (account as unknown as { logHeads(v: string): ItemLogHead | null }).logHeads(vaultId);
}
