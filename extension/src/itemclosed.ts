import { brand, brandLabel, cardSubtitle, composeShortExpiry, digitsOnly, maskedLast4 } from "./card.ts";
import { CARD_FALLBACK_NAME, CARD_SUBTITLE_NO_NUMBER } from "./copy.ts";

/**
 * The closed form of an item document: what the service worker keeps of an item between two uses, in memory and in its
 * storage.session copy. The whole document is opened from the item's sealed envelope for one use (background.ts
 * openItem) and nothing of it is kept.
 *
 * The same field list as the web vault's closed form (web/src/vault/itemclosed.ts) and the shared engine's: a test of
 * the web suite closes the same documents with both and asks for the same result.
 *
 * Kept, because the list, search, sort and fill matching read them: the type, the name, the favourite mark, the duplicate
 * mark, the last check of a login; a login's user name and addresses; a passkey's public description (its credential
 * id, site id and name, user handle and names, algorithm and creation time); a card's brand and last four digits; each
 * attachment's id, name and size; the vault log head the item was stamped with.
 *
 * Closed, never kept: notes, a login's password, its one-time code key, its password history, a passkey's private key,
 * a card's holder, number, expiry, security code and postal code, each attachment's file key, and every field this
 * client does not know, at any level. Whether a closed field is set is kept as a yes or no.
 *
 * A closed document carries its facts under the symbol {@link CLOSED_MARK}; it is never sealed or sent: every write
 * opens the item first. The mark is a symbol, never a text key: an item's document comes from whoever sealed it and may
 * carry any text key, but no JSON can carry a symbol, so a document never decides by itself that it is closed. The text
 * key the mark once had is taken out of every opened document ({@link withoutMarkTexts}). The storage.session copy
 * holds each item's facts beside its document ({@link closedFromCopy}).
 */
export const CLOSED_MARK: unique symbol = Symbol.for("andvari.closed");

/** The text keys that once stood for the marks: an opened document is never left holding them. */
export const MARK_TEXTS: readonly string[] = ["andvari.closed", "andvari.kept"];

/** [doc] without the text keys of {@link MARK_TEXTS} at its top level; [doc] itself when it holds none. */
export function withoutMarkTexts<D>(doc: D): D {
  if (!isObj(doc) || !MARK_TEXTS.some((k) => k in doc)) return doc;
  const out: Obj = { ...doc };
  for (const k of MARK_TEXTS) delete out[k];
  return out as D;
}

const FACT_FLAGS = ["hasPassword", "hasTotp", "hasNotes", "hasNumber", "hasExpiry", "hasSecurityCode", "hasHolder"] as const;

/** [v] as closed facts when it has their shape; null otherwise. */
function factsOf(v: unknown): ClosedFacts | null {
  if (!isObj(v) || !FACT_FLAGS.every((k) => typeof v[k] === "boolean")) return null;
  if (v.last4 !== undefined && typeof v.last4 !== "string") return null;
  if (v.brand !== undefined && typeof v.brand !== "string") return null;
  const out = Object.fromEntries(FACT_FLAGS.map((k) => [k, v[k]])) as unknown as ClosedFacts;
  if (typeof v.last4 === "string") out.last4 = v.last4;
  if (typeof v.brand === "string") out.brand = v.brand;
  return out;
}

/**
 * The closed form of an item as the worker's own storage.session copy holds it: [doc], its closed document, and
 * [facts], the facts {@link closedFacts} gave when the copy was written. Null when [facts] is not of their shape (a copy
 * an older worker wrote): such an item is left out until the next pull brings it again.
 */
export function closedFromCopy<D extends ClosableDoc>(doc: D, facts: unknown): D | null {
  const f = factsOf(facts);
  if (f === null) return null;
  const out = closeItemDoc(withoutMarkTexts(doc)) as unknown as Obj;
  out[CLOSED_MARK] = f;
  return out as unknown as D;
}

/** Whether the closed form keeps an item's notes. It does not: notes are closed like every other hidden field. */
export const NOTES_KEPT_FOR_SEARCH = false;

/** The yes-or-no facts a closed form keeps about its closed fields. */
export interface ClosedFacts {
  hasPassword: boolean;
  hasTotp: boolean;
  hasNotes: boolean;
  hasNumber: boolean;
  hasExpiry: boolean;
  hasSecurityCode: boolean;
  hasHolder: boolean;
  last4?: string;
  brand?: string;
}

/** The fields of a document this module reads; every other field is closed. */
export interface ClosableDoc {
  type: string;
  name: string;
  login?: { username?: string; password?: string; totp?: string; uris?: string[] };
  card?: { number?: string; expMonth?: string; expYear?: string; securityCode?: string; cardholderName?: string } | null;
  attachments?: { id: string }[];
}

type Obj = Record<PropertyKey, unknown>;
const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);
const str = (v: unknown): string | undefined => (typeof v === "string" ? v : undefined);

/** Whether [doc] is a closed form: one {@link closeItemDoc} made, never one that says so in its text. */
export function isClosedDoc(doc: ClosableDoc): boolean {
  return isObj(doc) && isObj((doc as unknown as Obj)[CLOSED_MARK]);
}

/** The facts of a closed form; null for a whole document. */
export function closedFacts(doc: ClosableDoc): ClosedFacts | null {
  const f = (doc as unknown as Obj)[CLOSED_MARK];
  return isObj(f) ? (f as unknown as ClosedFacts) : null;
}

/** The passkey's public description, its private key left empty; undefined when the login holds no record. */
function closedPasskey(p: unknown): Obj | undefined {
  if (!isObj(p)) return undefined;
  const out: Obj = {};
  for (const k of ["credentialId", "rpId", "rpName", "userHandle", "userName", "userDisplayName", "alg", "createdAt"]) if (k in p) out[k] = p[k];
  out.privateKey = "";
  return out;
}

/** The closed form of [doc]; a closed form is returned as it is. */
export function closeItemDoc<D extends ClosableDoc>(doc: D): D {
  if (isClosedDoc(doc)) return doc;
  const d = doc as unknown as Obj;
  const login = isObj(d.login) ? d.login : undefined;
  const card = isObj(d.card) ? d.card : undefined;
  const facts: ClosedFacts = {
    hasPassword: !!login?.password,
    hasTotp: !!login?.totp,
    hasNotes: !!d.notes,
    hasNumber: !!card?.number,
    hasExpiry: typeof card?.expMonth === "string" && typeof card?.expYear === "string" && composeShortExpiry(card.expMonth, card.expYear) !== null,
    hasSecurityCode: !!card?.securityCode,
    hasHolder: !!card?.cardholderName,
  };
  const out: Obj = { type: d.type, name: d.name };
  if (NOTES_KEPT_FOR_SEARCH && d.notes !== undefined) out.notes = d.notes;
  if (d.favorite !== undefined) out.favorite = d.favorite;
  if (d.dupeAck !== undefined) out.dupeAck = d.dupeAck;
  if (d.check !== undefined && d.check !== null) {
    const c = d.check as Obj;
    out.check = { at: c.at, result: c.result, ...(c.okAt !== undefined ? { okAt: c.okAt } : {}), ...(c.until !== undefined ? { until: c.until } : {}) };
  }
  if (login !== undefined) {
    const l: Obj = {};
    if (str(login.username) !== undefined) l.username = login.username;
    if (Array.isArray(login.uris)) l.uris = login.uris.filter((u): u is string => typeof u === "string");
    const pk = closedPasskey(login.passkey);
    if (pk !== undefined) l.passkey = pk;
    out.login = l;
  }
  if (d.card !== undefined && d.card !== null) {
    const digits = digitsOnly(typeof card?.number === "string" ? card.number : "");
    if (digits !== "") {
      facts.last4 = digits.slice(-4);
      const b = brand(digits);
      if (b !== null) facts.brand = b;
    }
    out.card = {};
  }
  // The vault log head a writer stamped on the item: no hidden field, read to follow a shared vault's log.
  if (d.logHead !== undefined) out.logHead = d.logHead;
  if (Array.isArray(d.attachments)) out.attachments = (d.attachments as Obj[]).map((a) => ({ id: a.id, name: a.name, size: a.size, fileKey: "" }));
  out[CLOSED_MARK] = facts;
  return out as unknown as D;
}

/** Whether the login of [doc] has a one-time code key, closed or whole. */
export const hasTotp = (doc: ClosableDoc): boolean => closedFacts(doc)?.hasTotp ?? !!doc.login?.totp;

/** The card list's flags of [doc], closed or whole: what the popup may offer to copy. */
export function cardFlags(doc: ClosableDoc): { subtitle: string; hasNumber: boolean; hasExpiry: boolean; hasCvv: boolean; hasName: boolean } {
  const f = closedFacts(doc);
  if (f === null) {
    const c = doc.card ?? undefined;
    return {
      subtitle: cardSubtitle(c?.number),
      hasNumber: digitsOnly(c?.number ?? "") !== "",
      hasExpiry: composeShortExpiry(c?.expMonth ?? "", c?.expYear ?? "") !== null,
      hasCvv: (c?.securityCode ?? "") !== "",
      hasName: (c?.cardholderName ?? "") !== "",
    };
  }
  const subtitle = f.last4 === undefined ? CARD_SUBTITLE_NO_NUMBER : `${brandLabel(f.brand ?? null) ?? CARD_FALLBACK_NAME} ${maskedLast4(f.last4)}`;
  return { subtitle, hasNumber: f.last4 !== undefined, hasExpiry: f.hasExpiry, hasCvv: f.hasSecurityCode, hasName: f.hasHolder };
}

/** A new random key for the marks of one unlock: HMAC-SHA-256, never extractable. */
export function newMarkKey(): Promise<CryptoKey> {
  return crypto.subtle.generateKey({ name: "HMAC", hash: "SHA-256", length: 256 }, false, ["sign"]);
}

/** The mark of [value] under [key]: HMAC-SHA-256 in lower-case hex. Equal for equal values; nothing else is learned. */
export async function markOf(key: CryptoKey, value: string): Promise<string> {
  const mac = new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(value) as BufferSource));
  return Array.from(mac, (b) => b.toString(16).padStart(2, "0")).join("");
}
