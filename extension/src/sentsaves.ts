// A save sent over an item that exists, until it is settled.
//
// The server takes a save made from an older version of an item. It keeps the version that save replaced in the item's
// history, marks the item, and says so in its answer; this browser then makes a copy of the version replaced. That answer
// can be lost, come after a lock, or never reach a worker the browser stopped, and the mark may be gone by the next pull.
// So a small record of the save is kept at rest before it leaves, sealed under a key of the account it is
// made in, and it goes only once the save is settled. A later pull settles it without the answer: the save is found by
// the sum of its own envelope, as the item's live row or in the item's history, whatever became of the mark, and the
// version just below it is the one it replaced. A lock and a sign-out both leave the record: that account's next unlock
// or sign-in here settles it.
//
// Two other saves leave the same record. A version that the server marked, whoever made it, when a save here takes its mark
// off or replaces it: the version under it is owed a copy as well. And a new login whose Save was pressed while
// andvari was locked: it replaced nothing, but whether it landed says whether that Save is settled (heldsaves.ts).
//
// The record holds ids, a revision, those sums, whether the server marked it, and at most the random mark of such a
// Save: no name, no password, nothing else of the item. No browser API here: background.ts wires it.
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";
import type { ItemVersion } from "./api";
import { isUuid } from "./wireids";

/** The [SentSave.baseRev] of a save the server marked, where nobody here knows what it was made from: any version under it is
 *  one it replaced. */
export const BASE_UNKNOWN = -1;

/** The record, kept under the save's mutation id; a save the server marked, under the id of the copy of what it replaced. */
export interface SentSave {
  readonly itemId: string;
  readonly vaultId: string;
  /** The revision the save named: for a press of a question, the one that question was built over. 0: the save made the
   *  item, so it replaced nothing. */
  readonly baseRev: number;
  /** The sum of each envelope sent under the save's one mutation id. A second press seals the save again, and the server
   *  keeps the envelope that reached it first, so any one of them may be the item. */
  readonly sums: readonly string[];
  /** The random mark of the Save pressed while locked that this save came from, while that Save is still counted: found
   *  landed, the save settles it. */
  readonly counted?: string;
  /** A save that the server marked, made on another device as a rule: the version under it is owed a copy. No question asked
   *  here goes on from it, and the lines about that copy speak of no save made here. */
  readonly marked?: true;
  /** The copy that could not be made, once the line that says so is kept: dismissed, that line takes this record with it,
   *  also in a worker started later. Where a sign-out deleted the line, the save is judged again and the line said again. */
  readonly line?: string;
}

/** The sum an envelope is found by: the SHA-256 of its text, which the server stores and gives back as it was sent. */
export const envelopeSum = (blob: string): string => bytesToHex(sha256(new TextEncoder().encode(blob)));

/** Whether [blob], an item's envelope, is what [save] sent. */
export const isSentBy = (save: SentSave, blob: string): boolean => save.sums.includes(envelopeSum(blob));

/** [v] read as a record; null for anything this module did not write. */
export function readSentSave(v: unknown): SentSave | null {
  if (v === null || typeof v !== "object") return null;
  const { itemId, vaultId, baseRev, sums, counted, marked, line } = v as Record<string, unknown>;
  if (!isUuid(itemId) || !isUuid(vaultId) || typeof baseRev !== "number" || !Number.isSafeInteger(baseRev)) return null;
  if (!Array.isArray(sums) || sums.length === 0 || !sums.every((s) => typeof s === "string" && /^[0-9a-f]{64}$/.test(s))) return null;
  if ((counted !== undefined && !isUuid(counted)) || (line !== undefined && !isUuid(line)) || (marked !== undefined && marked !== true)) return null;
  return { itemId, vaultId, baseRev, sums: [...(sums as string[])], ...(counted !== undefined ? { counted } : {}), ...(marked === true ? { marked } : {}), ...(line !== undefined ? { line } : {}) };
}

/** The item's live row as the last pull gave it, whether this browser took it or not; [marked]: the server says that it
 *  replaced a version. */
export interface LiveRow {
  readonly rev: number;
  readonly blob: string;
  readonly marked: boolean;
}

/**
 * What became of a save:
 *  - "nothing": it replaced no version that is owed a copy, or it never landed;
 *  - "unknown": the item's history no longer goes back far enough to tell;
 *  - "waits": the item's history is needed, or a later pull;
 *  - { rev, below }: it landed at [rev] over [below], a version owed a copy; undefined where the history no longer
 *    holds that version.
 */
export type SentSaveEnd = "nothing" | "unknown" | "waits" | { readonly rev: number; readonly below: ItemVersion | undefined };

/** The revision [save] landed at: found as the item's [live] row, or in its history (null where it was not read);
 *  undefined where it is in neither. */
export function landedAt(save: SentSave, live: LiveRow | undefined, versions: readonly ItemVersion[] | null): number | undefined {
  return live !== undefined && isSentBy(save, live.blob) ? live.rev : versions?.find((v) => isSentBy(save, v.blob))?.rev;
}

/** What became of [save], from the item's [live] row (undefined where the item isn't listed) and its history (null where
 *  it was not read). */
export function sentSaveEnd(save: SentSave, live: LiveRow | undefined, versions: readonly ItemVersion[] | null): SentSaveEnd {
  // An item only this save could have made: it is there once the save landed, and nothing was there before it.
  if (save.baseRev === 0) return live !== undefined ? "nothing" : "waits";
  const isLive = live !== undefined && isSentBy(save, live.blob);
  if (isLive && !live.marked) return "nothing";
  if (versions === null) return "waits";
  const rev = landedAt(save, live, versions);
  if (rev === undefined) {
    // Neither the item nor in its history. A history that holds the live row itself is newer than the pull that gave it.
    if (live === undefined || versions.some((v) => v.rev >= live.rev)) return "waits";
    // It never landed, where the item still stands at the revision the save was made from, or the history reaches it.
    return live.rev <= save.baseRev || versions.some((v) => v.rev <= save.baseRev) ? "nothing" : "unknown";
  }
  const below = versionBelow(versions, rev);
  if (below !== undefined && below.rev > save.baseRev) return { rev, below };
  // Nothing newer than the version it was made from stands below it. On a marked live row that means the version it
  // replaced is gone; so it does with nothing below at all where nobody knows what the save was made from (BASE_UNKNOWN).
  // Else, in the history, nothing was replaced, or, with nothing below at all, nobody can tell.
  if (isLive || (below === undefined && save.baseRev === BASE_UNKNOWN)) return { rev, below: undefined };
  return below === undefined ? "unknown" : "nothing";
}

/** The newest of [versions] below the revision [rev]: the version a save stored at [rev] replaced. */
export function versionBelow(versions: readonly ItemVersion[], rev: number): ItemVersion | undefined {
  return versions.reduce<ItemVersion | undefined>((best, v) => (v.rev < rev && (best === undefined || v.rev > best.rev) ? v : best), undefined);
}
