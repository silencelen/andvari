/*
 * THE TEST SEAM of the locked-save tests (lockedsave.*.harness.test.ts): the ONE file that names what the change adds
 * before it exists: how the Update offer an unlock shows names the saved login's site, which tab messages draw
 * something on the page, and how a press of an offer reaches the worker.
 *
 * Every name marked PLACEHOLDER is a guess. Whoever builds the change replaces the RIGHT-HAND SIDE of a placeholder
 * with the real field, message type or call and changes nothing else, in this file or any other. Each entry says what
 * it must MEAN; a real shape that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for the mapping below (they are part of the tests):
 * - Nothing here decides an outcome: no entry writes, saves, drops or retries anything. They only read what the
 *   worker sent or answered, or build the message the page itself would send.
 * - SHOWN_ON_PAGE lists EVERY tab message type that draws a save banner, an Update offer or a save toast on the page.
 *   A new type the change adds for any of these goes in the list; none is ever taken out.
 *
 * This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
import type { PendingSave } from "../messages.ts";
import { saveOfferCopy } from "../saveoffer.ts";

// ------------------------------------------------------------------ what an offer says

/**
 * PLACEHOLDER, alignment point 1 of 9: the exact host of the SAVED login an Update offer would change, as the offer carries it to the page
 * (the host of the login's own saved address, normalized as a match target: "shop.example.com"), never the host of
 * the page the password was caught on. Null for an offer that names no saved login's site.
 */
export function offerLoginHost(p: PendingSave): string | null {
  return p.updatesItemHost ?? null;
}

/** PLACEHOLDER, alignment point 2 of 9: the id of the saved login an offer would change; null for an offer of a new login. */
export function updatesLogin(p: PendingSave): string | null {
  return p.updatesItemId ?? null;
}

/**
 * PLACEHOLDER, alignment point 3 of 9: the banner the page draws for an offer, as one line of text, and the words of its one button that
 * writes. The line is what a person reads; the tests look only for the saved login's host in it and for the button's
 * kind (copy.ts UPDATE or SAVE), never for a sentence.
 */
export function bannerLine(p: PendingSave): { text: string; primary: string } {
  const c = saveOfferCopy(p);
  return { text: c.parts.map((x) => x.text).join(""), primary: c.primary };
}

// ------------------------------------------------------------------ what the worker sends to a page

/** PLACEHOLDER, alignment point 4 of 9: every tab message type that draws a save banner, an Update offer or a save toast on a page. */
export const SHOWN_ON_PAGE: readonly string[] = ["offerPendingSave", "pendingSaveCommitted"];

/** PLACEHOLDER, alignment point 5 of 9: the tab message type of the toast that says a login was saved (the "Saved" line). */
export const SAVED_TOAST = "pendingSaveCommitted";

/** PLACEHOLDER, alignment point 6 of 9: the offer a tab message draws, or null for a message that draws no offer. */
export function offerIn(msg: unknown): PendingSave | null {
  const m = msg as { type?: unknown; pending?: unknown } | null | undefined;
  if (m === null || m === undefined || m.type !== "offerPendingSave") return null;
  return typeof m.pending === "object" && m.pending !== null ? (m.pending as PendingSave) : null;
}

// ------------------------------------------------------------------ what a page sends to the worker

/** PLACEHOLDER, alignment point 7 of 9: the message the page sends when the person presses the one button of the banner drawn for [p]. */
export function pressOf(p: PendingSave): Record<string, unknown> {
  return { type: "resolvePendingSave", action: "save", offerSeq: p.offerSeq };
}

/** PLACEHOLDER, alignment point 8 of 9: the page's read of the offer it should draw now (the content script's poll at each page load). */
export const PENDING_READ: Record<string, unknown> = { type: "pendingSave" };

/** PLACEHOLDER, alignment point 9 of 9: the offer in the answer to PENDING_READ, or null when there is none to draw. */
export function pendingIn(answer: unknown): PendingSave | null {
  const p = (answer as { pending?: unknown } | null | undefined)?.pending;
  return typeof p === "object" && p !== null ? (p as PendingSave) : null;
}
