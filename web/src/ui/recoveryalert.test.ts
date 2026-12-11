import "fake-indexeddb/auto"; // the forgetting removes the account's copy too
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import type { RecoveryRequestList, RecoveryRequestSummary } from "../api/wire";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { Account } from "../vault/account";
import { recordSelfIdentityPub } from "../vault/selfidentity";
import {
  fill,
  RECOVERY_ALERT,
  RECOVERY_ALERT_CANCEL,
  RECOVERY_ALERT_STOPPED,
  RECOVERY_CANCEL_REFUSED,
  RECOVERY_CANCEL_REQUEST_UNKNOWN,
  RECOVERY_CANCEL_UPDATE_REQUIRED,
  RECOVERY_REQUEST_ANSWERED,
  RECOVERY_REQUEST_CANCEL_NOT_TAKEN,
  RECOVERY_REQUEST_DETAILS,
  RECOVERY_REQUEST_HOLD_CUT_SHORT,
  RECOVERY_REQUEST_UNREADABLE_HERE,
  RECOVERY_REQUEST_WAS_ME,
  RECOVERY_REQUESTS_NOT_READ,
  RESTORED_ASK_OPERATOR,
  RESTORED_KEEP_SAVES,
  RESTORED_STATUS,
  RESTORED_STOPPED,
} from "./copy";
import { fmtDate } from "./format";
import { browserStorages } from "./forget-earlier.testkit";
import { alertOf, HOLD_MS, keepMine, NOTHING_READ, readMine, readsAfterSync, takeCancel, takeList, unreadableLineOf, WAS_ME_PREFIX, wasMe, wasMeKey } from "./recoveryalert";
import { earlierCopyOf, forgetEarlierAccount, isAccountScopedKey } from "./session";
import { friendlyError } from "./Sharing";
import { webStorage } from "./restorestop.testkit";

/** The alert of a request for the operator's help (design §9.3 step 2), decided without the page, as the shared code decides it. */

const A = "AAECAwQFBgcICQoLDA0ODw";
const B = "EBESExQVFhcYGRobHB0eHw";
const NOW = 1_763_164_800_000;
const request = (requestId: string, over: Partial<RecoveryRequestSummary> = {}): RecoveryRequestSummary => ({
  requestId, state: "holding", createdAt: NOW - 3_600_000, verifiedAt: NOW - 3_000_000, holdEndsAt: NOW - 3_000_000 + HOLD_MS, platform: "android", ...over,
});
/** A read of the list as the reader answers it: the rows it decoded, and how many it dropped. */
const list = (rows: RecoveryRequestSummary[], unreadable = 0): RecoveryRequestList => ({ rows, unreadable });
const none: ReadonlySet<string> = new Set();

beforeAll(async () => {
  await initSodium(); // the ids' grammar decodes them
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("the approved words of the alert", () => {
  it("are the approved words byte for byte, the alert's own lines and the lines it shares with the phone alike", () => {
    expect(RECOVERY_ALERT).toBe("Someone asked the server's admin to reset your account. If this wasn't you, cancel it.");
    expect(RECOVERY_ALERT_CANCEL).toBe("Cancel");
    expect(RECOVERY_ALERT_STOPPED).toBe("You can still cancel it here, although andvari stopped using this server on this device.");
    // The approved words for CopyKey.RECOVERY_REQUEST_DETAILS, _ANSWERED, _HOLD_CUT_SHORT, _CANCEL_NOT_TAKEN and _WAS_ME;
    // the shared code's keys follow these words, and until they do, its text may differ from what is pinned here.
    expect(RECOVERY_REQUEST_DETAILS).toBe("Asked on {0}, from a device the server says is {1}. The wait ends on {2}. After that, the server's admin will be asked to help whoever made this request set a new master password for this account.");
    expect(RECOVERY_REQUEST_ANSWERED).toBe("The server's admin has already answered this request, so whoever made it may already be able to open your vault. If it wasn't you, change your master password now, move what matters to a new account, and tell the admin.");
    expect(RECOVERY_REQUEST_HOLD_CUT_SHORT).toBe("The server says this request's wait ends sooner than the 7 days every request must wait. This device can't stop that. If it wasn't you, cancel it and tell the server's admin.");
    expect(RECOVERY_REQUEST_CANCEL_NOT_TAKEN).toBe("The server said this request was canceled, but it still lists it. Try again, and tell the server's admin.");
    expect(RECOVERY_REQUEST_WAS_ME).toBe("This was me");
  });

  it("the lines a stopped copy shows are the owner's, approved on 26 November 2026, with the admin named as approved on 8 December 2026", () => {
    expect(RESTORED_STOPPED).toBe("This server looks as if it was restored from an earlier backup, so andvari stopped using it on this device and took none of its items.");
    expect(RESTORED_KEEP_SAVES).toBe("This device may hold saves the server no longer has. To keep them, make a backup file before you sign out; it holds your items, not their attached files. Then sign out and sign in again to see what the server holds.");
    expect(RESTORED_ASK_OPERATOR).toBe("If nobody told you about a restore, ask the server's admin before you sign out: the server may be misbehaving.");
    expect(RESTORED_STATUS).toBe("andvari stopped using this server on this device");
  });

  it("the lines that a request or the list could not be read are the owner's, approved on 26 November 2026, with the admin named as approved on 8 December 2026", () => {
    expect(RECOVERY_REQUEST_UNREADABLE_HERE).toBe("The server says someone asked its admin to reset this account, but this device couldn't read the request, so it can't cancel it. Ask the admin to stop it.");
    expect(RECOVERY_REQUESTS_NOT_READ).toBe("The server says someone asked its admin to reset this account, but this device couldn't read the list of requests just now. If a request shown here wasn't you, cancel it. If none is shown and it wasn't you, ask the admin to stop it.");
  });
});

describe("what a read of the account's list raises", () => {
  it("the listed requests not marked as the person's own, each with its details; an empty list raises nothing; a read before the first answers nothing", () => {
    expect(alertOf(NOTHING_READ, none, NOW)).toBeNull();
    expect(alertOf(takeList(NOTHING_READ, list([]), -1), none, NOW)).toBeNull();
    const r = takeList(NOTHING_READ, list([request(A), request(B)]), -1);
    const a = alertOf(r, none, NOW)!;
    expect(a.unreadable).toBeNull();
    expect(a.rows.map((x) => x.requestId)).toEqual([A, B]);
    expect(a.rows[0]!.details).toBe(fill(RECOVERY_REQUEST_DETAILS, fmtDate(NOW - 3_600_000), "android", fmtDate(NOW - 3_000_000 + HOLD_MS)));
    expect(a.rows[0]!.flags).toEqual([]);
    expect(alertOf(r, new Set([A]), NOW)!.rows.map((x) => x.requestId), "one marked as the person's").toEqual([B]);
    expect(alertOf(r, new Set([A, B]), NOW), "both marked").toBeNull();
  });

  it("the flags in the shared code's order: answered, a wait cut short (by its length, or over before seven days), a Cancel the server did not take", () => {
    const ready = request(A, { state: "ready" });
    expect(alertOf(takeList(NOTHING_READ, list([ready]), -1), none, NOW)!.rows[0]!.flags, "answered, and over before seven days").toEqual([RECOVERY_REQUEST_ANSWERED, RECOVERY_REQUEST_HOLD_CUT_SHORT]);
    const short = request(A, { holdEndsAt: NOW - 3_000_000 + HOLD_MS - 6 * 60_000 });
    expect(alertOf(takeList(NOTHING_READ, list([short]), -1), none, NOW)!.rows[0]!.flags, "six minutes short").toEqual([RECOVERY_REQUEST_HOLD_CUT_SHORT]);
    const slack = request(A, { holdEndsAt: NOW - 3_000_000 + HOLD_MS - 4 * 60_000 });
    expect(alertOf(takeList(NOTHING_READ, list([slack]), -1), none, NOW)!.rows[0]!.flags, "within the clocks' slack").toEqual([]);
    const after = request(A, { state: "awaiting_operator", verifiedAt: NOW - HOLD_MS - 1, holdEndsAt: NOW - 1 });
    expect(alertOf(takeList(NOTHING_READ, list([after]), -1), none, NOW)!.rows[0]!.flags, "awaiting after its seven days").toEqual([]);
    const t = takeCancel(takeList(NOTHING_READ, list([request(A)]), -1), A, { kind: "vetoed" }, list([request(A)]), -1);
    expect(alertOf(t.reading, none, NOW)!.rows[0]!.flags).toEqual([RECOVERY_REQUEST_CANCEL_NOT_TAKEN]);
  });

  it("a row this browser cannot read, or a count above the list, raises the line that it could not be read; a read that fails keeps what was shown", () => {
    for (const bad of [request(B, { platform: "toaster" }), request(B, { state: "vetoed" }), request("short", {})]) {
      const a = alertOf(takeList(NOTHING_READ, list([request(A), bad]), -1), none, NOW)!;
      expect(a.unreadable, JSON.stringify(bad)).toBeTruthy();
      expect(a.rows.map((x) => x.requestId)).toEqual([A]);
    }
    const dropped = alertOf(takeList(NOTHING_READ, list([request(A)], 1), -1), none, NOW)!;
    expect(dropped.unreadable, "a row the reader dropped").toBeTruthy();
    expect(dropped.rows.map((x) => x.requestId), "the row beside it").toEqual([A]);
    expect(alertOf(takeList(NOTHING_READ, list([]), 1), none, NOW)?.unreadable, "the count names one the list does not show").toBeTruthy();
    const shown = takeList(NOTHING_READ, list([request(A)]), 1);
    const failed = takeList(shown, null, 1);
    expect(failed.countRead).toBe(-2);
    expect(alertOf(failed, none, NOW)!.rows.map((x) => x.requestId), "what was shown stays").toEqual([A]);
    expect(alertOf(takeList(NOTHING_READ, null, -1), none, NOW), "nothing shown, no count: nothing").toBeNull();
    const counted = alertOf(takeList(NOTHING_READ, null, 2), none, NOW);
    expect(counted?.rows, "nothing shown, the count names some").toEqual([]);
    expect(counted?.unreadable, "nothing shown, the count names some").toBeTruthy();
  });

  it("the line that a request could not be read tells its three cases apart: a request it cannot read, a count above the list, a list not read", () => {
    const kindOf = (r: ReturnType<typeof takeList>) => alertOf(r, none, NOW)?.unreadable ?? null;
    expect(kindOf(takeList(NOTHING_READ, list([request(A), request(B, { platform: "toaster" })]), -1)), "a request with a kind of device it doesn't know").toBe("request");
    expect(kindOf(takeList(NOTHING_READ, list([request(A), request(B, { state: "vetoed" })]), -1)), "a request with a state it doesn't know").toBe("request");
    expect(kindOf(takeList(NOTHING_READ, list([request(A)], 1), -1)), "a row the reader dropped").toBe("request");
    expect(kindOf(takeList(NOTHING_READ, list([request(A)]), 2)), "the sync counted more than the list holds").toBe("counted");
    expect(kindOf(takeList(NOTHING_READ, list([request(A)], 1), 3)), "both: the line once, the first case's").toBe("request");
    expect(kindOf(takeList(takeList(NOTHING_READ, list([request(A)]), 1), null, 1)), "a read that failed while a request is listed").toBe("list");
    expect(kindOf(takeList(NOTHING_READ, null, 2)), "a read that failed after a sync counted 2, nothing listed before").toBe("list");
    expect(kindOf(takeList(NOTHING_READ, list([request(A)]), 1)), "a list that agrees").toBeNull();
    expect(unreadableLineOf("request")).toBe(RECOVERY_REQUEST_UNREADABLE_HERE);
    expect(unreadableLineOf("counted")).toBe(RECOVERY_REQUEST_UNREADABLE_HERE);
    expect(unreadableLineOf("list")).toBe(RECOVERY_REQUESTS_NOT_READ);
  });

  it("a Cancel answered as done whose read of the list fails, over two listed rows: the list not read, both rows with their Cancel, and the failure", () => {
    const t = takeCancel(takeList(NOTHING_READ, list([request(A), request(B)]), 2), A, { kind: "vetoed" }, null, 2);
    const a = alertOf(t.reading, none, NOW)!;
    expect(a.unreadable).toBe("list");
    expect(a.rows.map((x) => x.requestId)).toEqual([A, B]);
    expect(t.failure).toBe(friendlyError(new TypeError("the list was not read")));
  });

  it("\"This was me\" puts the requests shown aside, and an unreadable line until the count changes", () => {
    const r = takeList(NOTHING_READ, list([request(A)]), 2);
    const a = alertOf(r, none, NOW)!;
    expect(a.unreadable).toBeTruthy();
    const w = wasMe(r, a);
    expect(w.mine).toEqual([A]);
    expect(alertOf(w.reading, new Set(w.mine), NOW)).toBeNull();
    expect(alertOf(takeList(w.reading, list([request(A)]), 2), new Set(w.mine), NOW), "the same count: still aside").toBeNull();
    expect(alertOf(takeList(w.reading, list([request(A), request(B)]), 3), new Set(w.mine), NOW)!.rows.map((x) => x.requestId), "a new one").toEqual([B]);
  });
});

describe("when the list is read again after a sync", () => {
  it("where the sync's count differs from what the last read stands for; never without a count", () => {
    expect(readsAfterSync(NOTHING_READ, -1)).toBe(false);
    expect(readsAfterSync(NOTHING_READ, 0)).toBe(true);
    const one = takeList(NOTHING_READ, list([request(A)]), -1);
    expect(readsAfterSync(one, 1)).toBe(false);
    expect(readsAfterSync(one, 2)).toBe(true);
    expect(readsAfterSync(one, 0)).toBe(true);
    expect(readsAfterSync(takeList(one, null, 1), 1), "after a read that failed, the next sync reads").toBe(true);
  });
});

describe("what a Cancel did", () => {
  let shown = NOTHING_READ;
  beforeAll(() => {
    shown = takeList(NOTHING_READ, list([request(A), request(B)]), 2);
  });

  it("answered as done and no longer listed: the row goes, and nothing is said; still listed: the line under its row", () => {
    const gone = takeCancel(shown, A, { kind: "vetoed" }, list([request(B)]), 2);
    expect(gone.failure).toBeNull();
    expect(alertOf(gone.reading, none, NOW)!.rows.map((x) => x.requestId)).toEqual([B]);
    const last = takeCancel(gone.reading, B, { kind: "vetoed" }, list([]), 2);
    expect(alertOf(last.reading, none, NOW), "the last row goes with the alert: the sync's count before the Cancel is not held against the list").toBeNull();
    const still = takeCancel(shown, A, { kind: "vetoed" }, list([request(A), request(B)]), 2);
    expect(still.failure).toBeNull();
    expect(alertOf(still.reading, none, NOW)!.rows.map((x) => x.flags)).toEqual([[RECOVERY_REQUEST_CANCEL_NOT_TAKEN], []]);
  });

  it("answered as done and the list not read; refused; no answer: the failure to say, and what was shown stays", () => {
    const notRead = takeCancel(shown, A, { kind: "vetoed" }, null, 2);
    expect.soft(notRead.failure, "as at no answer").toBe(friendlyError(new TypeError("the list was not read")));
    expect(alertOf(notRead.reading, none, NOW)!.rows.map((x) => x.requestId)).toEqual([A, B]);
    for (const [code, line] of [
      ["request_unknown", RECOVERY_CANCEL_REQUEST_UNKNOWN],
      ["bad_statement", RECOVERY_CANCEL_REFUSED],
      ["upgrade_required", RECOVERY_CANCEL_UPDATE_REQUIRED],
      ["rate_limited", friendlyError(new ApiError(429, "rate_limited", ""))],
      ["bad_request_id", friendlyError(new ApiError(400, "bad_request_id", ""))],
      ["some_other_code", friendlyError(new ApiError(400, "some_other_code", ""))],
    ] as const) {
      const t = takeCancel(shown, A, { kind: "refused", code }, list([request(A), request(B)]), 2);
      expect.soft(t.failure, code).toBe(line);
      expect(alertOf(t.reading, none, NOW)!.rows.map((x) => x.requestId), code).toEqual([A, B]);
    }
    // Refused, and the list's read after it failed too: the line that the list could not be read, and every request
    // shown before stays with its Cancel.
    for (const code of ["request_unknown", "bad_statement", "upgrade_required", "rate_limited"] as const) {
      const t = takeCancel(shown, A, { kind: "refused", code }, null, 2);
      const a = alertOf(t.reading, none, NOW)!;
      expect(a.unreadable === null ? null : unreadableLineOf(a.unreadable), `${code}, the list not read`).toBe(RECOVERY_REQUESTS_NOT_READ);
      expect(a.rows.map((x) => x.requestId), `${code}, the list not read: the rows, each with its Cancel`).toEqual([A, B]);
    }
    for (const lost of [new TypeError("no answer"), new ApiError(503, "unavailable", "")]) {
      expect(takeCancel(shown, A, { kind: "unknown", error: lost }, null, 2).failure, String(lost)).toBe(friendlyError(lost));
    }
  });

  it("a session the server ended: nothing changes and nothing is said (App's own road ends it)", () => {
    const t = takeCancel(shown, A, { kind: "session_ended" }, null, 2);
    expect(t).toEqual({ reading: shown, failure: null });
  });
});

describe("the requests marked as the person's own", () => {
  const uid = "11111111-2222-3333-4444-555555555555";
  const HERE = "https://vault.example.org";
  const THERE = "https://other.example.net:8443";

  it("are kept under an account-scoped key, so that a forgetting of the account removes them", () => {
    vi.stubGlobal("localStorage", webStorage());
    expect([...readMine(uid, HERE)]).toEqual([]);
    expect([...keepMine(uid, HERE, [B, A])]).toEqual([B, A]);
    expect([...readMine(uid, HERE)].sort()).toEqual([A, B].sort());
    expect(isAccountScopedKey(wasMeKey(uid, HERE), uid)).toBe(true);
    expect([...readMine("another", HERE)]).toEqual([]);
  });

  it("are kept by server and account, as the shared code keeps them: a mark at one server is not read at another", () => {
    vi.stubGlobal("localStorage", webStorage());
    keepMine(uid, HERE, [A]);
    expect([...readMine(uid, THERE)], "another server").toEqual([]);
    keepMine(uid, THERE, [B]);
    expect([...readMine(uid, HERE)]).toEqual([A]);
    expect([...readMine(uid, THERE)]).toEqual([B]);
    expect(localStorage.getItem(`${WAS_ME_PREFIX}${uid}.${HERE}`), "the key: the account's id, then the server").toBe(A);
  });

  it("a mark kept under the account's id alone (the earlier key) is read nowhere, and nothing moves it", () => {
    vi.stubGlobal("localStorage", webStorage());
    localStorage.setItem(WAS_ME_PREFIX + uid, A);
    expect([...readMine(uid, HERE)]).toEqual([]);
    keepMine(uid, HERE, [B]);
    expect([...readMine(uid, HERE)]).toEqual([B]);
    expect(localStorage.getItem(WAS_ME_PREFIX + uid), "the earlier key stays as it was").toBe(A);
  });

  it("the forgetting of the account removes the mark at every server, and another account's stays", async () => {
    const st = browserStorages();
    vi.stubGlobal("fetch", vi.fn(() => Promise.reject(new Error("nothing may be sent"))));
    const other = "66666666-7777-4888-8999-aaaaaaaaaaaa";
    try {
      recordSelfIdentityPub(uid, { identityPub: randomBytes(32) } as unknown as Account, "alice@example.org");
      keepMine(uid, HERE, [A]);
      keepMine(uid, THERE, [B]);
      keepMine(other, HERE, [A]);
      expect(await forgetEarlierAccount("alice@example.org", uid, await earlierCopyOf(uid), other)).toEqual({ kind: "forgotten" });
      expect(st.local.getItem(wasMeKey(uid, HERE))).toBeNull();
      expect(st.local.getItem(wasMeKey(uid, THERE))).toBeNull();
      expect([...readMine(other, HERE)], "another account's").toEqual([A]);
    } finally {
      st.restore();
      indexedDB.deleteDatabase(`andvari-vault-${uid}`);
    }
  });
});
