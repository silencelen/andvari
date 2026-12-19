import { useId, type ReactNode } from "react";
import { addressParts } from "./addressbreak";
import { ACCOUNT_LINE_SPOKEN, fill, PASSWORD_FIELD_DESCRIBED, SERVER_LINE_SPOKEN } from "./copy";

/**
 * Who and where, above a master-password field: the account's email after a person icon, and the server's
 * full address after a server icon, in the quiet colour and a small size, with no visible labels. A screen reader hears
 * each line as its label, then its value ("Account, {email}", "Server, {origin}"); the icons are not read.
 *
 * The server's address is the one this page sends the password to (the caller's ctx.origin, as the browser serialises
 * it: the scheme, the host in ASCII, a port that is not the default), never a name the server gives itself. Neither line
 * is ever cut: each wraps by addressbreak.ts's rule, after a "/" or a ".", never just before one, never at a "-".
 */

/** Characters an email is shown without: format characters (the direction embeddings, overrides, isolates and marks,
 *  zero-width spaces and joiners, the word joiner, the byte order mark), control characters (line feed, carriage return,
 *  next line and the rest) and the line and paragraph separators. */
const EMAIL_DROPPED = /[\p{Cf}\p{Cc}\p{Zl}\p{Zp}]/gu;

/** [raw] as an email is shown and spoken beside a password field: the characters above dropped, the ends trimmed, never cut. */
export function emailAsShown(raw: string): string {
  return raw.replace(EMAIL_DROPPED, "").trim();
}

/** [value] drawn by addressbreak.ts's rule: a break point after each "/" and ".", held pairs on one line. */
export function Address({ value }: { value: string }): ReactNode {
  return addressParts(value).map((p, i) =>
    p.kind === "break" ? <wbr key={i} /> : p.kind === "hold" ? <span key={i} className="addr-hold">{p.text}</span> : p.text,
  );
}

/** The words of [template] before and after "{0}". */
function aroundValue(template: string): [string, string] {
  const at = template.indexOf("{0}");
  return [template.slice(0, at), template.slice(at + 3)];
}

const PERSON = (
  <svg className="quiet-icon" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
    <path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2" />
    <circle cx="12" cy="7" r="4" />
  </svg>
);

const SERVER = (
  <svg className="quiet-icon" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
    <rect x="2" y="2" width="20" height="8" rx="2" ry="2" />
    <rect x="2" y="14" width="20" height="8" rx="2" ry="2" />
    <line x1="6" y1="6" x2="6.01" y2="6" />
    <line x1="6" y1="18" x2="6.01" y2="18" />
  </svg>
);

function QuietLine({ icon, spoken, value, address }: { icon: ReactNode; spoken: string; value: string; address: boolean }) {
  const [before, after] = aroundValue(spoken);
  return (
    <p className={address ? "quiet-line quiet-address" : "quiet-line"}>
      {icon}
      <span className="quiet-value">
        <span className="visually-hidden">{before}</span>
        <Address value={value} />
        {after !== "" && <span className="visually-hidden">{after}</span>}
      </span>
    </p>
  );
}

/**
 * The quiet lines: the account line when [email] is known and not empty (already cleaned by {@link emailAsShown}), then
 * the server line. Where the email is a field of its own on the same screen, the caller gives no email: the server line
 * alone.
 */
export function QuietLines({ email, origin }: { email?: string; origin: string }) {
  return (
    <div className="quiet-lines">
      {email !== undefined && email !== "" && <QuietLine icon={PERSON} spoken={ACCOUNT_LINE_SPOKEN} value={email} address={false} />}
      <QuietLine icon={SERVER} spoken={SERVER_LINE_SPOKEN} value={origin} address />
    </div>
  );
}

/**
 * The master-password field's description: "Account, {email}, Server, {origin}", or "Server, {origin}" alone while no
 * email is known. One string in one element, so a screen reader keeps its commas.
 */
export function passwordFieldDescription(email: string, origin: string): string {
  return email === "" ? fill(SERVER_LINE_SPOKEN, origin) : fill(PASSWORD_FIELD_DESCRIBED, email, origin);
}

/** The visually hidden element a master-password field is described by (aria-describedby={id}). */
export function PasswordFieldDescription({ id, email, origin }: { id: string; email: string; origin: string }) {
  return (
    <span id={id} className="visually-hidden">
      {passwordFieldDescription(email, origin)}
    </span>
  );
}

/** A stable id for a field's description. */
export const useDescriptionId = (): string => useId();
