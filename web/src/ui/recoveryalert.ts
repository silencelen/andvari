import { ApiError } from "../api/client";
import type { RecoveryRequestList, RecoveryRequestSummary } from "../api/wire";
import { isB64_16, isPlatform } from "../crypto/trust/grammar";
import type { VetoOutcome } from "../vault/settingsflow";
import {
  fill,
  RECOVERY_CANCEL_REFUSED,
  RECOVERY_CANCEL_REQUEST_UNKNOWN,
  RECOVERY_CANCEL_UPDATE_REQUIRED,
  RECOVERY_REQUEST_ANSWERED,
  RECOVERY_REQUEST_CANCEL_NOT_TAKEN,
  RECOVERY_REQUEST_DETAILS,
  RECOVERY_REQUEST_HOLD_CUT_SHORT,
  RECOVERY_REQUEST_UNREADABLE_HERE,
  RECOVERY_REQUESTS_NOT_READ,
} from "./copy";
import { fmtDate } from "./format";
import { friendlyError } from "./Sharing";

/**
 * The alert of a request for the operator's help made for this account (design §9.3 step 2), as the shared code raises
 * it: what the last read of the account's list (`GET /account/recovery-requests`) showed, against the count the last
 * sync was served with (spec 03 §4, `recoveryRequests`). The page (RecoveryAlert.tsx) reads and cancels; this module
 * only decides, so that it can be tested without the page.
 */
export interface AlertReading {
  /** The account's live requests as last read; null before a read answered. */
  readonly listed: readonly RecoveryRequestSummary[] | null;
  /**
   * What the last read stands for: the number of requests the list showed (or the sync's count where nothing was
   * listed because the server offers none), so that a sync whose count differs reads the list again; -1 before a read,
   * -2 after a read that failed (the next completed sync reads again).
   */
  readonly countRead: number;
  /** Which line says that something could not be read ({@link UnreadableKind}), or null for none. */
  readonly unreadable: UnreadableKind | null;
  /** "This was me" pressed on an alert that could not be read: not raised again until the count changes. */
  readonly unreadableDismissedAt: number | null;
  /** Requests a Cancel from this browser was answered as done for, which the server still lists. */
  readonly cancelNotTaken: ReadonlySet<string>;
}

/**
 * What could not be read: `"request"`, a listed request with a state or a kind of device this browser doesn't know, or a
 * row the reader dropped; `"counted"`, the last sync counted more requests than the list holds; `"list"`, a read of the
 * list failed while a request is listed or after a sync counted one (a Cancel's own read included). Where the first two
 * both hold, the first.
 */
export type UnreadableKind = "request" | "counted" | "list";

/** The line of [kind]: the first two say a request could not be read, the third that the list could not be read just now. */
export function unreadableLineOf(kind: UnreadableKind): string {
  return kind === "list" ? RECOVERY_REQUESTS_NOT_READ : RECOVERY_REQUEST_UNREADABLE_HERE;
}

export const NOTHING_READ: AlertReading = { listed: null, countRead: -1, unreadable: null, unreadableDismissedAt: null, cancelNotTaken: new Set() };

/** Spec 03 §18.3: the states of a live request, each of them still cancellable. */
const LISTED_STATES: ReadonlySet<string> = new Set(["holding", "awaiting_operator", "ready"]);

/** §9.3: every request waits seven days after its code was proved. */
export const HOLD_MS = 7 * 86_400_000;
/** Clocks differ: a wait shorter than the hold by more than this is said. */
export const HOLD_SLACK_MS = 5 * 60_000;

/**
 * What a read of the list answered ([answer]: the rows and the number of rows the reader dropped, or null for a read
 * that failed), against the sync's [counted] (-1 when no pull answered yet). A server that offers no requests (a public
 * instance's 404) answers an empty list. A row this browser cannot read (one the reader dropped, or an id, a platform or
 * a state outside the grammar) is dropped and raises the alert as one it could not read, and so does a count above the
 * list: which one lies, the count or the list, is not known here. A read that failed keeps what was shown, and says that
 * the list could not be read where a request is shown or the sync counted one.
 */
export function takeList(r: AlertReading, answer: RecoveryRequestList | null, counted: number): AlertReading {
  let next: AlertReading;
  if (answer !== null) {
    const rows = answer.rows.filter((q) => isB64_16(q.requestId) && isPlatform(q.platform) && LISTED_STATES.has(q.state));
    const ids = new Set(rows.map((q) => q.requestId));
    next = {
      ...r,
      listed: rows,
      countRead: rows.length,
      unreadable: rows.length < answer.rows.length || answer.unreadable > 0 ? "request" : counted > rows.length ? "counted" : null,
      cancelNotTaken: new Set([...r.cancelNotTaken].filter((id) => ids.has(id))),
    };
  } else {
    next = { ...r, countRead: -2, unreadable: counted > 0 || (r.listed?.length ?? 0) > 0 ? "list" : null };
  }
  return next.unreadable !== null ? next : { ...next, unreadableDismissedAt: null };
}

/** After a completed sync served with [counted]: whether the list is read again (its count differs from what the last read stands for). */
export function readsAfterSync(r: AlertReading, counted: number): boolean {
  return counted >= 0 && counted !== r.countRead;
}

/** One request of the alert: its id, its details line, and its flags in the shared code's order. */
export interface AlertRow {
  readonly requestId: string;
  readonly details: string;
  readonly flags: readonly string[];
}

/** The alert to show, or null where nothing is to be said: the listed requests not marked as the person's own ([mine]). */
export interface Alert {
  readonly rows: readonly AlertRow[];
  /** Which line says that something could not be read ({@link unreadableLineOf}), or null for none. */
  readonly unreadable: UnreadableKind | null;
}

export function alertOf(r: AlertReading, mine: ReadonlySet<string>, nowMs: number): Alert | null {
  const live = (r.listed ?? []).filter((q) => !mine.has(q.requestId));
  const unreadable = r.unreadable !== null && r.unreadableDismissedAt !== r.countRead ? r.unreadable : null;
  if (live.length === 0 && unreadable === null) return null;
  return { rows: live.map((q) => rowOf(q, r.cancelNotTaken.has(q.requestId), nowMs)), unreadable };
}

function rowOf(q: RecoveryRequestSummary, notTaken: boolean, nowMs: number): AlertRow {
  // §9.3: a shorter wait, or "over" before then, is the server's own doing; nothing here can stop it, so it is said.
  const cut = q.holdEndsAt - q.verifiedAt < HOLD_MS - HOLD_SLACK_MS || (q.state !== "holding" && nowMs < q.verifiedAt + HOLD_MS - HOLD_SLACK_MS);
  const flags = [q.state === "ready" ? RECOVERY_REQUEST_ANSWERED : null, cut ? RECOVERY_REQUEST_HOLD_CUT_SHORT : null, notTaken ? RECOVERY_REQUEST_CANCEL_NOT_TAKEN : null];
  return { requestId: q.requestId, details: fill(RECOVERY_REQUEST_DETAILS, fmtDate(q.createdAt), q.platform, fmtDate(q.holdEndsAt)), flags: flags.filter((f): f is string => f !== null) };
}

/** "This was me" on [shown]: the ids it adds to the person's own, and the reading with the unreadable line put aside until the count changes. */
export function wasMe(r: AlertReading, shown: Alert): { readonly mine: readonly string[]; readonly reading: AlertReading } {
  return { mine: shown.rows.map((row) => row.requestId), reading: shown.unreadable !== null ? { ...r, unreadableDismissedAt: r.countRead } : r };
}

/**
 * What a Cancel of [requestId] did: the veto's [outcome], then the list read after it ([answer]; never read after a
 * session the server ended, whose end App's own road makes). [counted] is the last sync's count, which predates this
 * Cancel: after a veto answered as done only the list read now counts, until the next sync. [failure] is the line the
 * page says under the alert, or null for nothing: a request the server doesn't know, a statement it refused and a version
 * too old each say their own line; every other failure says the browser's own line for it (Sharing.tsx friendlyError).
 * A veto answered as done says nothing where the list was read (the row is gone, or it shows {@link RECOVERY_REQUEST_CANCEL_NOT_TAKEN}).
 */
export function takeCancel(r: AlertReading, requestId: string, outcome: VetoOutcome, answer: RecoveryRequestList | null, counted: number): { readonly reading: AlertReading; readonly failure: string | null } {
  if (outcome.kind === "session_ended") return { reading: r, failure: null };
  const vetoed = outcome.kind === "vetoed";
  const still = answer?.rows.some((q) => q.requestId === requestId) === true;
  const withMark: AlertReading = vetoed && still ? { ...r, cancelNotTaken: new Set([...r.cancelNotTaken, requestId]) } : r;
  return { reading: takeList(withMark, answer, vetoed ? -1 : counted), failure: failureOf(outcome, answer) };
}

function failureOf(outcome: Exclude<VetoOutcome, { kind: "session_ended" }>, answer: RecoveryRequestList | null): string | null {
  switch (outcome.kind) {
    // Answered as done, and the list could not be read: whether the server took it cannot be told; as at no answer.
    case "vetoed":
      return answer === null ? friendlyError(new TypeError("the list was not read after the Cancel")) : null;
    case "refused":
      switch (outcome.code) {
        // The server doesn't know the request (its 404): nothing was cancelled, and trying again does not help.
        case "request_unknown":
          return RECOVERY_CANCEL_REQUEST_UNKNOWN;
        // The signed statement was refused, by the server's 400 or by this browser's own failure to sign it.
        case "bad_statement":
          return RECOVERY_CANCEL_REFUSED;
        // The server's 426: App's upgrade bar shows too.
        case "upgrade_required":
          return RECOVERY_CANCEL_UPDATE_REQUIRED;
      }
      // Any other refusal as the transport answered it (vault/settingsflow.ts refusalOf names a 429 by its kind).
      return friendlyError(new ApiError(outcome.code === "rate_limited" ? 429 : 400, outcome.code, outcome.code));
    case "unknown":
      return friendlyError(outcome.error);
  }
}

/** The start of the localStorage key of the requests a person marked as their own ("This was me"). */
export const WAS_ME_PREFIX = "andvari.recoveryWasMe.";

/**
 * The localStorage key of the requests [userId]'s person marked as their own at the server of [origin], as the shared
 * code keeps them, by server and account: the account's id is the key's third segment, so that a forgetting of the
 * account, or its deletion here, removes it (session.ts isAccountScopedKey). A mark kept under the account's id alone, as
 * this browser kept it before, is read nowhere: the requests it named show again until they are marked again.
 */
export function wasMeKey(userId: string, origin: string): string {
  return `${WAS_ME_PREFIX}${userId}.${origin}`;
}

/** The requests [userId]'s person marked as their own at [origin] in this browser (none where the storage cannot be read). */
export function readMine(userId: string, origin: string): ReadonlySet<string> {
  try {
    return new Set((localStorage.getItem(wasMeKey(userId, origin)) ?? "").split(",").filter((id) => id !== ""));
  } catch {
    return new Set();
  }
}

/** Adds [ids] to [userId]'s own requests at [origin]; a storage that refuses keeps them for this page only (the caller holds them too). */
export function keepMine(userId: string, origin: string, ids: readonly string[]): ReadonlySet<string> {
  const all = new Set([...readMine(userId, origin), ...ids]);
  try {
    localStorage.setItem(wasMeKey(userId, origin), [...all].sort().join(","));
  } catch {
    /* storage refused: the alert still steps aside on this page */
  }
  return all;
}
