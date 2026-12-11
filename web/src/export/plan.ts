import type { AttachmentRef } from "../api/types";
import type { VaultInfo, VaultItem } from "../vault/store";
import { MAX_TOTAL_ATTACHMENT_PLAINTEXT, type BackupPayload } from "./export";

/**
 * Pure UI-adjacent export logic (spec 07): filename minting, item ordering, the
 * moment-of-truth preflight summary, the §2.5 attachment plan, and the lastExportAt
 * bookkeeping. Kept DOM-free so it unit-tests in the node vitest environment (no jsdom
 * setup exists for panels).
 */

// ---- filenames (spec 07 §1/§2.6) ----

/** `andvari-backup-YYYY-MM-DD.andvari` / `andvari-export-YYYY-MM-DD.csv` (local date). */
export function exportFilename(kind: "backup" | "csv", date: Date = new Date()): string {
  const y = date.getFullYear();
  const m = String(date.getMonth() + 1).padStart(2, "0");
  const d = String(date.getDate()).padStart(2, "0");
  return kind === "backup" ? `andvari-backup-${y}-${m}-${d}.andvari` : `andvari-export-${y}-${m}-${d}.csv`;
}

// The break-glass export suppression (isExportOriginAllowed) is DELETED with ui/origin.ts
// (design 2026-07-15 §5.4.2): it was SHOULD-level advertising — the page already holds the
// decrypted vault — and origin is no longer a posture signal. Export renders whenever unlocked.

// ---- ordering + preflight ----

/**
 * spec 07 §1: vault order (as [vaults] lists them — personal first, then shared by
 * name, the store's own order) then `updatedAt` ascending within a vault. Items in
 * vaults not listed (opted out) are dropped.
 */
export function orderForExport(items: VaultItem[], vaults: VaultInfo[]): VaultItem[] {
  const order = new Map(vaults.map((v, i) => [v.vaultId, i]));
  return items
    .filter((it) => order.has(it.vaultId))
    .sort((a, b) => {
      const byVault = order.get(a.vaultId)! - order.get(b.vaultId)!;
      return byVault !== 0 ? byVault : a.updatedAt - b.updatedAt;
    });
}

/** One preflight row: the per-vault line of the moment-of-truth screen. */
export interface VaultPreflight extends VaultInfo {
  itemCount: number;
}

/** Per-vault item counts in vault order (the export preview, spec 07 intro + §3). */
export function buildPreflight(vaults: VaultInfo[], items: VaultItem[]): VaultPreflight[] {
  const counts = new Map<string, number>();
  for (const it of items) counts.set(it.vaultId, (counts.get(it.vaultId) ?? 0) + 1);
  return vaults.map((v) => ({ ...v, itemCount: counts.get(v.vaultId) ?? 0 }));
}

// ---- §2.5 attachment plan ----

export interface AttachmentPlanEntry {
  item: VaultItem;
  ref: AttachmentRef;
}

export interface AttachmentPlan {
  /** In export order (item order, then the doc's own attachments[] order). */
  included: AttachmentPlanEntry[];
  /** Names skipped because including them would cross the cap (spec 07 §2.5 — BY NAME). */
  overCap: string[];
  /** Total plaintext bytes of the included set. */
  totalBytes: number;
  /** The references over the cap, each with its item (the same files as [overCap], in the same order). */
  overCapEntries: AttachmentPlanEntry[];
  /** The references not taken for a reason other than the cap, each named with its item and why. */
  leftOut: PlanLeftOut[];
}

/** One reference a plan did not take, other than for the cap: the item's id, the file's name as the document gives it, why. */
export interface PlanLeftOut {
  itemId: string;
  name: string;
  /** "other_vault": the server binds the file to no item of this one's, so it is never fetched for it; "duplicate": the document names the file again. */
  reason: "other_vault" | "duplicate";
}

/**
 * Greedy in-order plan of attachment sections under the §2.5 64 MiB total-plaintext
 * cap ([cap] overridable for tests). Over-cap attachments are skipped by name and the
 * scan continues — a later smaller file may still fit (spec: "over-cap attachments are
 * skipped by name", never fatal).
 */
export function planAttachments(
  orderedItems: VaultItem[],
  cap: number = MAX_TOTAL_ATTACHMENT_PLAINTEXT,
  bound?: (item: VaultItem) => readonly string[],
): AttachmentPlan {
  const included: AttachmentPlanEntry[] = [];
  const overCap: string[] = [];
  const overCapEntries: AttachmentPlanEntry[] = [];
  const leftOut: PlanLeftOut[] = [];
  let totalBytes = 0;
  for (const item of orderedItems) {
    // [bound]: the file ids the server binds to the item (its served row's list). A document can name any id (a
    // co-member's can name another vault's file); a file goes in only under an item bound to it, and each once.
    const mine = bound === undefined ? undefined : new Set(bound(item));
    const seen = new Set<string>();
    for (const ref of item.doc.attachments ?? []) {
      if (seen.has(ref.id)) {
        leftOut.push({ itemId: item.itemId, name: ref.name, reason: "duplicate" });
        continue;
      }
      seen.add(ref.id);
      if (mine !== undefined && !mine.has(ref.id)) {
        leftOut.push({ itemId: item.itemId, name: ref.name, reason: "other_vault" });
        continue;
      }
      // ref.size is the author's claim: a non-positive one is skipped like an over-cap one
      // (security review 2026-10; store.downloadAttachment refuses a body that contradicts it).
      if (ref.size <= 0 || ref.size > cap - totalBytes) {
        overCap.push(ref.name);
        overCapEntries.push({ item, ref });
      } else {
        included.push({ item, ref });
        totalBytes += ref.size;
      }
    }
  }
  return { included, overCap, totalBytes, overCapEntries, leftOut };
}

/**
 * The restore's acceptance of how a made file lays out its attached files (the twin of core's
 * `BackupRestore.arrangementProblem`), run before a backup is said to be saved: null when a restore takes every entry;
 * "truncated" for an entry naming a part the file does not hold; "bad_payload" for an entry naming no part, the same
 * (item, file) twice, an entry under an item whose document does not name that file, or one file id under items of two
 * vaults. Entries under an item the file does not hold are not judged here.
 */
export function arrangementProblem(payload: BackupPayload, sectionCount: number): string | null {
  if (payload.attachments.some((e) => e.section > sectionCount)) return "truncated";
  const items = new Map<string, BackupPayload["items"][number]>();
  for (const it of payload.items) if (!items.has(it.itemId)) items.set(it.itemId, it);
  const pairs = new Set<string>();
  const vaultOf = new Map<string, string>();
  for (const e of payload.attachments) {
    const item = items.get(e.itemId);
    if (item === undefined) continue;
    if (e.section < 1) return "bad_payload";
    if (!(item.doc.attachments ?? []).some((a) => a.id === e.attachmentId)) return "bad_payload";
    const pair = JSON.stringify([e.itemId, e.attachmentId]);
    if (pairs.has(pair)) return "bad_payload";
    pairs.add(pair);
    const v = vaultOf.get(e.attachmentId);
    if (v !== undefined && v !== item.vaultId) return "bad_payload";
    vaultOf.set(e.attachmentId, item.vaultId);
  }
  return null;
}

// ---- lastExportAt (spec 07 §2.6 — recorded LOCALLY, never server-side) ----

const lastExportKey = (userId: string) => `andvari.lastExportAt.${userId}`;

export function readLastExportAt(userId: string): number | null {
  if (typeof localStorage === "undefined") return null;
  const raw = localStorage.getItem(lastExportKey(userId));
  if (!raw) return null;
  const n = Number(raw);
  return Number.isFinite(n) && n > 0 ? n : null;
}

export function writeLastExportAt(userId: string, at: number): void {
  if (typeof localStorage === "undefined") return;
  try {
    localStorage.setItem(lastExportKey(userId), String(at));
  } catch {
    // A storage that refuses the write: the file was handed out all the same; only the date for the reminder is not kept.
  }
}

const NUDGE_AFTER_MS = 90 * 24 * 60 * 60 * 1000;

/** The Settings nudge line, or null when the last backup is recent enough. */
export function backupNudge(lastExportAt: number | null, now: number = Date.now()): string | null {
  if (lastExportAt === null) {
    return "You have never made a backup — an encrypted backup file is the only way back if the server and all its backups are lost.";
  }
  if (now - lastExportAt > NUDGE_AFTER_MS) {
    const days = Math.floor((now - lastExportAt) / (24 * 60 * 60 * 1000));
    return `Your last backup is ${days} days old — consider making a fresh one.`;
  }
  return null;
}
