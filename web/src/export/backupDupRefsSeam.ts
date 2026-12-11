// THE TEST SEAM of the web backup writer's file references: the ONE file of these web tests that names an API before it
// exists.
//
// Every entry marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the BODY of a
// placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must
// MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit.
//
// Rules for the mappings below (they are part of the tests): nothing here may drop, merge, de-duplicate, sort or
// re-check a reference, an entry or a name; the mapping hands the product's own answer on as it is. Nothing here catches.
import type { VaultItem } from "../vault/store";
import type { BackupPayload } from "./export";
import { arrangementProblem as arrangedProblem, planAttachments } from "./plan";

/** Why the writer left one reference of an item out of the file. */
export type WriterLeftOutReason =
  /** The document names a file the server binds to an item of ANOTHER vault: never fetched for this item, never written under it. */
  | "other_vault"
  /** The document names one file more than once: the file is written once, the extra reference is not. */
  | "duplicate";

/** One reference the writer left out, as it names it: the item's id, the file's name as the document gives it, why. */
export interface WriterLeftOut {
  itemId: string;
  name: string;
  reason: WriterLeftOutReason;
}

/** What a plan of the attached files holds: each [itemId, fileId] it takes, in order; the names over the cap; the references left out. */
export interface PlannedFiles {
  pairs: Array<[string, string]>;
  overCap: string[];
  leftOut: WriterLeftOut[];
}

/**
 * PLACEHOLDER P1: the web planner of a backup's attached files (`planAttachments`) over [items] in export order, where
 * [bound] gives, per item id, the file ids the server binds to that item (the `attachmentIds` of the item's served row;
 * an item missing from the map has none). The plan takes each (item, file) at most once, and a file only under an item it
 * is bound to; a reference it does not take for either reason is in `leftOut` with its reason and counts nothing against
 * the 64 MiB cap. Today's planner takes no bound lists: [bound] is ignored, and nothing is named.
 */
export function planFor(items: VaultItem[], bound: ReadonlyMap<string, readonly string[]>): PlannedFiles {
  const p = planAttachments(items, undefined, (it) => bound.get(it.itemId) ?? []);
  return { pairs: p.included.map((e) => [e.item.itemId, e.ref.id] as [string, string]), overCap: p.overCap, leftOut: p.leftOut };
}

/**
 * PLACEHOLDER P2: the web writer's own run of the restore's acceptance check (the twin of core's
 * `BackupRestore.open` arrangement rules) over a made file's [payload] and its count of file parts [sectionCount]: null
 * when a restore would take the file; otherwise the code a restore refuses it with ("truncated" for an entry naming a
 * part the file does not hold, "bad_payload" for an entry naming no part, the same (item, file) twice, an entry under an
 * item whose document does not name that file, or one file id under items of two vaults). The writer runs it before it
 * says a backup was saved. Today the web has no such check: null for every payload.
 */
export function arrangementProblem(payload: BackupPayload, sectionCount: number): string | null {
  return arrangedProblem(payload, sectionCount);
}
