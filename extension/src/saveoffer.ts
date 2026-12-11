import * as T from "./copy.ts";
import type { PendingSave } from "./messages";
import { SLOT_MAX, slotText } from "./slottext.ts";
import { shownVaultName } from "./vaultname.ts";

/**
 * The save/update banner's words (security review 2026-10, branch A11, q14). Pure and DOM-free so it is node-testable;
 * content-ui.ts renders the parts. The banner always names the DESTINATION vault (the name decrypted under a key this
 * browser holds, never a server label), and an Update into a vault other than the in-force personal vault says so in
 * words: whoever else holds that vault can read the new password.
 */
export interface OfferPart {
  text: string;
  hl: boolean;
  /** A highlighted slot's value apart from the quotation marks around it, for the page to draw the value inside an
   *  isolate (content-ui.ts appendParts); `text` is open + value + close. */
  slot?: { open: string; value: string; close: string };
}

export { SLOT_MAX, slotText };

/** Design 2026-11-15 §12.2 rule 4: the extension writes only to the personal vault, so a changed password for a
 *  login in a shared vault is not an Update offer: it is this notice, and its one button only closes the banner. */
export function sharedLoginNotice(p: PendingSave): boolean {
  return p.updatesItemId !== null && p.vaultShared !== false;
}

/**
 * [template]'s words as parts, each `{n}` slot a highlighted part holding `values[n]` (as text, never markup). A slot
 * with quotation marks around it in the template ("“{1}”") takes them into the highlight. Empty text parts are left
 * out, so a line's parts read exactly as the line. Every value passes through slotText.
 */
export function slotParts(template: string, ...values: string[]): OfferPart[] {
  const parts: OfferPart[] = [];
  const re = /“?\{(\d+)\}”?/g;
  let at = 0;
  for (const m of template.matchAll(re)) {
    const i = m.index ?? 0;
    if (i > at) parts.push({ text: template.slice(at, i), hl: false });
    const v = slotText(values[Number(m[1])] ?? m[0]);
    const open = m[0].startsWith("“") ? "“" : "";
    const close = m[0].endsWith("”") ? "”" : "";
    parts.push({ text: `${open}${v}${close}`, hl: true, slot: { open, value: v, close } });
    at = i + m[0].length;
  }
  if (at < template.length) parts.push({ text: template.slice(at), hl: false });
  return parts;
}

/** What the banner's primary press asks the worker: save where the banner names, or save this one login in the
 *  personal vault (a new login whose vault the write gate refuses has no press that saves there). */
export type OfferAction = "save" | "savePersonal";

export function saveOfferCopy(p: PendingSave): { parts: OfferPart[]; primary: string; action: OfferAction } {
  const named = p.vaultName ?? null;
  // A banner's sentence comes from its vault's kind (the worker tells it from the vault id against the personal
  // vault's), never from the name: a shared vault is always called a shared vault, whatever it is named, and the
  // personal vault is always named by the name andvari writes. A shared name that reads as the personal row's, or as
  // nothing, is not shown (vaultname.ts shownVaultName): a second line, after the kind.
  const sharedName = named === null ? null : shownVaultName(named, false);
  if (sharedLoginNotice(p)) {
    const parts = sharedName !== null ? slotParts(T.SHARED_LOGIN_NOTICE, sharedName) : slotParts(T.SHARED_LOGIN_NOTICE_UNNAMED);
    return { parts, primary: T.OK, action: "save" };
  }
  // A new login whose vault the write gate refuses (only a shared vault ever is): the banner says so, and its one press
  // saves this login in the personal vault; a change of the popup's switch offers the banner again.
  if (!p.updatesItemId && p.vaultRefused === true) {
    const parts = sharedName !== null ? slotParts(T.SAVE_LOGIN_VAULT_NOT_WRITABLE, p.host, sharedName) : slotParts(T.SAVE_LOGIN_VAULT_NOT_WRITABLE_UNNAMED, p.host);
    return { parts, primary: T.SAVE_IN_PERSONAL, action: "savePersonal" };
  }
  if (p.updatesItemId) {
    // The existing item's username too: auto-saved items are named after the host, so the name alone can't
    // distinguish a password change from a wrong-account merge (2b guard).
    const item = p.updatesItemName ?? T.THIS_LOGIN;
    const user = p.updatesItemUsername || null;
    // The saved login's own host, which says which login would change (on a sibling host the page's is another). A
    // pending an older worker kept carries none: then the page's host, whose site the login shares.
    const at = p.updatesItemHost || p.host;
    // The login's vault by kind: the personal vault only where the worker says so from the vault id (an update with no
    // kind, such as one an older worker kept, is a shared vault); never the stored name of either.
    const parts =
      p.updatesPersonal === true
        ? user !== null
          ? slotParts(T.UPDATE_PASSWORD_OFFER_USER_AT_IN, item, user, at, T.VAULT_ROW_PERSONAL)
          : slotParts(T.UPDATE_PASSWORD_OFFER_AT_IN, item, at, T.VAULT_ROW_PERSONAL)
        : sharedName !== null
          ? user !== null
            ? slotParts(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED, item, user, at, sharedName)
            : slotParts(T.UPDATE_PASSWORD_OFFER_AT_IN_SHARED, item, at, sharedName)
          : user !== null
            ? slotParts(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED_UNNAMED, item, user, at)
            : slotParts(T.UPDATE_PASSWORD_OFFER_AT_IN_SHARED_UNNAMED, item, at);
    return { parts, primary: T.UPDATE, action: "save" };
  }
  // A new login: the shared vault by kind; the personal vault where one is named (a login caught while locked names no
  // vault yet, and says only "to andvari").
  const parts =
    p.vaultShared === true
      ? sharedName !== null
        ? slotParts(T.SAVE_LOGIN_OFFER_IN_SHARED, p.host, sharedName)
        : slotParts(T.SAVE_LOGIN_OFFER_IN_SHARED_UNNAMED, p.host)
      : named !== null && named !== ""
        ? slotParts(T.SAVE_LOGIN_OFFER_IN, p.host, T.VAULT_ROW_PERSONAL)
        : slotParts(T.SAVE_LOGIN_OFFER, p.host);
  return { parts, primary: T.SAVE, action: "save" };
}

/** Where a new login was saved, as the save's answer carries it: the kind of the vault it landed in (`savedShared`, from
 *  the vault id, never the name), the shared vault's shown name where it reads, and the vault an earlier try whose answer
 *  was lost may also have saved it in. Updates and cards carry no kind. */
export interface SavedWhere {
  savedIn?: string;
  savedShared?: boolean;
  alsoMaybeIn?: { shared: boolean; name?: string };
}

const plain = (text: string): OfferPart[] => [{ text, hl: false }];

/** The toast after a save, as parts: the line for the vault the login landed in, by its kind, and after it the line for
 *  another vault an earlier try may also have saved it in. A vault's name is a slot, drawn as the banner draws one. */
export function savedToastParts(r: SavedWhere): OfferPart[] {
  let line: OfferPart[];
  if (r.savedShared === true) {
    const name = typeof r.savedIn === "string" ? shownVaultName(r.savedIn, false) : null;
    line = name !== null ? slotParts(T.SAVED_IN_SHARED, name) : plain(T.SAVED_IN_SHARED_UNNAMED);
  } else if (r.savedShared === false) {
    line = slotParts(T.SAVED_IN, T.VAULT_ROW_PERSONAL);
  } else {
    line = plain(T.SAVED_TO_HOARD);
  }
  const also = r.alsoMaybeIn;
  if (also === undefined || r.savedShared === undefined) return line;
  if (!also.shared) return [...line, ...plain(` ${T.SAVED_ALSO_MAYBE_IN_PERSONAL}`)];
  const earlier = typeof also.name === "string" ? shownVaultName(also.name, false) : null;
  return [...line, ...plain(" "), ...(earlier !== null ? slotParts(T.SAVED_ALSO_MAYBE_IN_SHARED, earlier) : plain(T.SAVED_ALSO_MAYBE_IN_SHARED_UNNAMED))];
}

/** The toast after a save as one line of text: savedToastParts read in order. */
export function savedToast(r: SavedWhere): string {
  return savedToastParts(r)
    .map((x) => x.text)
    .join("");
}
