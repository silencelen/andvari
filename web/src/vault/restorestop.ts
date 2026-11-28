/**
 * A browser with its offline copy after the server was put back from a backup (decided on 24 November 2026).
 *
 * The operator's restore command moves the server's change counter far ahead. A browser whose copy synced with that
 * server before notices it at its next sync by two numbers it sees anyway, its cursor and the number the answer is at
 * ({@link counterJumped}); the server says nothing of a restore. It then takes nothing of that answer and stops: the
 * session becomes a read-only copy, and nothing more is sent for that account, from this tab or any other, after a
 * reload, and after the browser was closed and opened again. Every browser with its copy stops, whether or not it holds
 * anything newer than the backup: it cannot tell. The stop ends only when its person signs out or forgets the server;
 * both delete the copy and the marks. A browser without its offline copy never stops (it starts every session at zero).
 *
 * The stop is kept twice. Here, in localStorage: the one store every tab of the origin reads synchronously, so the
 * transport's gate reads it before every request and the unlock card can read it before anything is sent; a `storage`
 * event tells open tabs at once. And in the copy itself (idbcache.ts `restoreStop`), which the 410 resync's clear never
 * removes: a copy found carrying it stops at hydrate and raises this mark again. A copy whose marks were both lost meets
 * the jump again at its next pull: nothing of the jump's answer moved its cursor.
 *
 * All of this is code the server itself serves to the browser: the stop holds against an honest server's data, never
 * against a server that serves another page.
 */

/**
 * Whether a sync answer that serves [lastJumpRev], the number the last run of the server's restore command moved its
 * counter to, tells a browser whose cursor is [cursor] to stop. It does exactly when the cursor is above zero (a browser
 * that holds nothing has nothing to compare), [lastJumpRev] is a safe whole number of at least zero (anything else, or
 * none, is not served and stops nothing), and it is above the cursor. How far the answer's own number moved plays no
 * part.
 */
export function counterJumped(cursor: number, lastJumpRev: unknown): boolean {
  return cursor > 0 && typeof lastJumpRev === "number" && Number.isSafeInteger(lastJumpRev) && lastJumpRev >= 0 && lastJumpRev > cursor;
}

/** localStorage key of the stop of [userId]'s copy (an account-scoped key: a sign-out keeps such keys unless told). */
export const RESTORE_STOP_PREFIX = "andvari.restoreStop.";
const keyOf = (userId: string): string => RESTORE_STOP_PREFIX + userId;

/** The stop's reason as the transport's gate gives it. */
export const RESTORE_STOP = "server_counter_jumped";

/** What a mark holds: when it was written and the two numbers that made it. Nothing secret. */
export interface RestoreStopMark {
  readonly at: number;
  readonly cursor: number;
  readonly served: number;
}

/**
 * The stops this tab found while the browser's storage refused the localStorage mark (at a sync, at a hydrate, or read
 * from a copy at its start, ui/opensession.ts readStopAtStart): held in this document's memory for the life of the tab. The browser's storage may refuse the mark
 * again (a full storage refuses sessionStorage too, which a duplicated tab would also carry over); memory refuses
 * nothing, and the transport's gate reads it synchronously before every request. The next start reads the copy again.
 */
const heldInTab = new Set<string>();

/** Holds the stop of [userId]'s copy, read from the copy, for the life of this tab. */
export function holdRestoreStopInTab(userId: string): void {
  heldInTab.add(userId);
}

/** Whether [userId]'s copy is stopped in this browser. A mark that does not read as a mark still stops (the safer side). */
export function restoreStopped(userId: string | null): boolean {
  if (userId === null) return false;
  if (heldInTab.has(userId)) return true;
  try {
    return localStorage.getItem(keyOf(userId)) !== null;
  } catch {
    return false; // storage unreachable: the copy's own mark and the store's frozen state still hold
  }
}

const listeners = new Set<(userId: string) => void>();
let listening = false;

function onStorage(e: StorageEvent): void {
  if (e.key === null) return;
  if (!e.key.startsWith(RESTORE_STOP_PREFIX) || e.newValue === null) return;
  const userId = e.key.slice(RESTORE_STOP_PREFIX.length);
  for (const fn of [...listeners]) fn(userId);
}

/**
 * Ends every stop held for this tab. Only tests call it, after each case, so that a stop held in one case of a test
 * file does not stay held in the next one; a tab of the app ends a hold only by the person's sign-out
 * ({@link clearRestoreStop}).
 */
export function resetRestoreStopHoldsForTest(): void {
  heldInTab.clear();
}

/**
 * Writes the stop of [userId]'s copy, and tells every listener of this tab at once (another tab hears of it from the
 * browser's `storage` event). Returns whether the mark could be written. Where the storage refuses it, the stop is held
 * for this tab instead, wherever it was found (at a sync, at a hydrate, or at a start), so that no later request of
 * this tab leaves over the copy; another tab knows of it only from the copy's own mark.
 */
export function markRestoreStop(userId: string, mark: RestoreStopMark): boolean {
  let written = false;
  try {
    localStorage.setItem(keyOf(userId), JSON.stringify(mark));
    written = localStorage.getItem(keyOf(userId)) !== null;
  } catch {
    written = false;
  }
  if (!written) holdRestoreStopInTab(userId);
  for (const fn of [...listeners]) fn(userId);
  return written;
}

/** Removes the stop of [userId]'s copy: only for the person's sign-out and for forgetting the server, with the copy's wipe. */
export function clearRestoreStop(userId: string): void {
  heldInTab.delete(userId);
  try {
    localStorage.removeItem(keyOf(userId));
  } catch {
    /* storage unreachable */
  }
}

/**
 * [fn] is called with the account whose copy stopped, in this tab or in another tab of this browser. Returns the
 * function that stops listening.
 */
export function onRestoreStop(fn: (userId: string) => void): () => void {
  listeners.add(fn);
  if (!listening && typeof window !== "undefined" && typeof window.addEventListener === "function") {
    window.addEventListener("storage", onStorage);
    listening = true;
  }
  return () => {
    listeners.delete(fn);
    if (listeners.size === 0 && listening && typeof window !== "undefined") {
      window.removeEventListener("storage", onStorage);
      listening = false;
    }
  };
}
