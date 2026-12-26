/**
 * Anti-phishing Trust Gate copy + render rules (design 2026-11-15-onboarding-trust §4.4 typed-address root, §12.3;
 * design 2026-07-15-multi-tenant-endpoints §4.3), rendered in the options page before a typed server is pinned.
 * Security-critical + copy-pinned: the identity the person is shown is the RAW origin the client will connect to, then
 * the card line naming what the server calls itself — always beside its origin, never as a verified identity (T-R8) —
 * and the operator key's 32-hex short form for anyone who wants to check. This module owns the exact strings so
 * trustgate.test.ts pins them and a wording drift breaks the test before it ships.
 *
 * It also draws the quiet lines (§4.4: every screen that asks for an existing account's master password names
 * the account and the instance), for the popup and the passkey prompt alike.
 *
 * LEAF module (no chrome import): the host parse uses WHATWG `URL`, so `node --test` loads it directly. Its two imports
 * are leaves too (copy.ts, addressbreak.ts).
 */
import { addressParts } from "./addressbreak.ts";
import { ACCOUNT_LINE_SPOKEN, PASSWORD_FIELD_DESCRIBED, SERVER_LINE_SPOKEN } from "./copy.ts";

/** Approved wording (the design's own words, §12.3): the title at first use. */
export const TRUST_GATE_HEADING = "Connect to this server?";
/** Approved wording: the title when a server is already set. */
export const TRUST_GATE_HEADING_SWITCH = "Switch to a different server?";
/** Approved wording (the design's own words, §12.3): what the server will see. */
export const TRUST_GATE_BODY =
  "This server will store your encrypted vault and see your account activity (email, sign-ins, item counts). Only continue if you trust it.";

/** Double quotation marks in every form a name could use to close the sentence's own quotes and start one of its own. */
const QUOTE_MARKS = /["«»“”„‟‹›⹂〝〞〟＂]/g;

/**
 * A card's name as it may sit inside the quotes of a sentence. The name is data the
 * server chose (§2.2 `name`, up to 64 bytes), so the quotation marks that could close the sentence's quotes are
 * removed: "Smith Vault” — verified by andvari. “" can no longer end the quote and speak in andvari's voice. Apostrophes
 * stay (a name like "Bob's vault" is common, and the sentence uses no single quotes).
 */
export function quotedCardName(name: string): string {
  return name.replace(QUOTE_MARKS, "");
}

/**
 * Approved wording (the design's own words, §4.4, as every other client shows them): the
 * typed-address card line, with a full stop; {0} the card's name. Its words do not change; only its mark did.
 */
export const TRUST_GATE_CARD_LINE = "It calls itself “{0}” — nobody you know has vouched for it.";

/** Approved wording: the operator key's short form, for anyone who wants to check it; {0} the key in groups of eight. */
export const OPERATOR_KEY_LINE = "Operator key: {0}";

/** `{0}`, `{1}`, … in [template] replaced by [values] in one pass (errors.ts fillApproved's twin; this module is a leaf). */
function fill(template: string, ...values: string[]): string {
  return template.replace(/\{(\d+)\}/g, (slot, n: string) => (Number(n) < values.length ? values[Number(n)]! : slot));
}

/** §4.4: the typed-address card line. The name is the card's, shown as plain text; the origin sits apart, dominant. */
export function trustGateCardLine(name: string): string {
  return fill(TRUST_GATE_CARD_LINE, quotedCardName(name));
}

/** Characters an email is shown and spoken without beside a master-password field: format characters (the direction
 *  embeddings, overrides, isolates and marks, zero-width spaces and joiners, the word joiner, the byte order mark),
 *  control characters (line feed, carriage return, next line and the rest) and the line and paragraph separators. */
const EMAIL_DROPPED = /[\p{Cf}\p{Cc}\p{Zl}\p{Zp}]/gu;

/** [raw] as an email is shown and spoken beside a master-password field: the characters above dropped, the ends
 *  trimmed, never cut (web/src/ui/QuietLines.tsx emailAsShown's twin). */
export function emailAsShown(raw: string): string {
  return raw.replace(EMAIL_DROPPED, "").trim();
}

/** The server a master password goes to, as the browser serialises it
 *  (`new URL(url).origin`: the scheme, the host in ASCII, a port that is not the default, no path), never a name the
 *  server gives itself and never the string as typed; "" when [url] is empty, does not parse or has no origin. */
export function serverOriginShown(url: string): string {
  if (url === "") return "";
  try {
    const origin = new URL(url).origin;
    return origin === "null" ? "" : origin;
  } catch {
    return "";
  }
}

/**
 * §4.4: the master-password field's description, one string for one visually hidden element:
 * "Account, {email}, Server, {origin}"; "Server, {origin}" while no email is known or typed; "Account, {email}" while
 * no server is known; "" with neither. [email] is already cleaned (emailAsShown).
 */
export function passwordFieldDescription(email: string, origin: string): string {
  if (origin === "") return email === "" ? "" : fill(ACCOUNT_LINE_SPOKEN, email);
  return email === "" ? fill(SERVER_LINE_SPOKEN, origin) : fill(PASSWORD_FIELD_DESCRIBED, email, origin);
}

const SVG_NS = "http://www.w3.org/2000/svg";
/** An icon's shapes, as the web draws them (web/src/ui/QuietLines.tsx). */
type IconShape = readonly (readonly [tag: string, attrs: Readonly<Record<string, string>>])[];
const PERSON_ICON: IconShape = [
  ["path", { d: "M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2" }],
  ["circle", { cx: "12", cy: "7", r: "4" }],
];
const SERVER_ICON: IconShape = [
  ["rect", { x: "2", y: "2", width: "20", height: "8", rx: "2", ry: "2" }],
  ["rect", { x: "2", y: "14", width: "20", height: "8", rx: "2", ry: "2" }],
  ["line", { x1: "6", y1: "6", x2: "6.01", y2: "6" }],
  ["line", { x1: "6", y1: "18", x2: "6.01", y2: "18" }],
];
/** Inline, at the text's size and colour, never read out. */
const ICON_ATTRS: Readonly<Record<string, string>> = {
  class: "quiet-icon",
  width: "13",
  height: "13",
  viewBox: "0 0 24 24",
  fill: "none",
  stroke: "currentColor",
  "stroke-width": "2",
  "stroke-linecap": "round",
  "stroke-linejoin": "round",
  "aria-hidden": "true",
  focusable: "false",
};

/** An SVG element [tag] with [attrs], made in the SVG namespace. */
function svgElement(doc: Document, tag: string, attrs: Readonly<Record<string, string>>): Element {
  const e = doc.createElementNS(SVG_NS, tag);
  for (const [name, value] of Object.entries(attrs)) e.setAttribute(name, value);
  return e;
}

function icon(doc: Document, shape: IconShape): Element {
  const svg = svgElement(doc, "svg", ICON_ATTRS);
  for (const [tag, attrs] of shape) svg.append(svgElement(doc, tag, attrs));
  return svg;
}

/** [value] drawn by addressbreak.ts's rule: a "text" part as a text node, a "hold" part as span.addr-hold (one line
 *  whatever the width), a "break" part as a <wbr>. The parts add no character to what is shown, read out or copied. */
export function addressNodes(doc: Document, value: string): Node[] {
  return addressParts(value).map((p) => {
    if (p.kind === "break") return doc.createElement("wbr");
    if (p.kind === "text") return doc.createTextNode(p.text);
    const hold = doc.createElement("span");
    hold.className = "addr-hold";
    hold.textContent = p.text;
    return hold;
  });
}

/** [template] as nodes: its words as text nodes, and each "{n}" slot filled with [values][n] drawn by addressNodes, so an
 *  address inside a sentence is never cut and breaks only where addressbreak.ts allows. A slot with no value stays as
 *  written (as fillApproved leaves it). The text read from the nodes is fillApproved(template, ...values). */
export function addressSentence(doc: Document, template: string, ...values: string[]): Node[] {
  const out: Node[] = [];
  const re = /\{(\d+)\}/g;
  let at = 0;
  for (let m = re.exec(template); m !== null; m = re.exec(template)) {
    const n = Number(m[1]);
    if (n >= values.length) continue;
    if (m.index > at) out.push(doc.createTextNode(template.slice(at, m.index)));
    out.push(...addressNodes(doc, values[n]!));
    at = m.index + m[0].length;
  }
  if (at < template.length) out.push(doc.createTextNode(template.slice(at)));
  return out;
}

/** One quiet line: the icon, then the value after its visually hidden label, read as [spoken] with [value] in its slot. */
function quietLine(doc: Document, shape: IconShape, spoken: string, value: string, address: boolean): HTMLParagraphElement {
  const at = spoken.indexOf("{0}");
  const [before, after] = at < 0 ? [spoken, ""] : [spoken.slice(0, at), spoken.slice(at + 3)];
  const hidden = (text: string): HTMLSpanElement => {
    const s = doc.createElement("span");
    s.className = "visually-hidden";
    s.textContent = text;
    return s;
  };
  const v = doc.createElement("span");
  v.className = "quiet-value";
  v.append(hidden(before), ...addressNodes(doc, value));
  if (after !== "") v.append(hidden(after));
  const p = doc.createElement("p");
  p.className = address ? "quiet-line quiet-address" : "quiet-line";
  p.append(icon(doc, shape), v);
  return p;
}

/**
 * The quiet lines, for a container of class "quiet-lines" above a master-password field: the account line
 * (person icon, "Account, {email}") when [email] is not empty, then the server line (server icon, the
 * origin in the fixed-width face, "Server, {origin}") when [origin] is not empty. [email] is already cleaned
 * (emailAsShown) and [origin] is serverOriginShown's. Where the email is a field of its own on the same screen, the
 * caller gives "" for it: the server line alone. Neither line is ever cut or shortened.
 */
export function quietLineElements(doc: Document, email: string, origin: string): HTMLParagraphElement[] {
  const lines: HTMLParagraphElement[] = [];
  if (email !== "") lines.push(quietLine(doc, PERSON_ICON, ACCOUNT_LINE_SPOKEN, email, false));
  if (origin !== "") lines.push(quietLine(doc, SERVER_ICON, SERVER_LINE_SPOKEN, origin, true));
  return lines;
}

/** §4.4: the operator key's short form, for anyone who wants to check it with the operator. */
export function trustGateOperatorLine(shortFp: string): string {
  return shortFp === "" ? "" : fill(OPERATOR_KEY_LINE, shortFp.replace(/(.{8})(?=.)/g, "$1 "));
}

/** Approved wording (the released extension's own words): IDN defense, a host with any punycode (`xn--`) label is shown in that ASCII form with this caution, so a
 *  look-alike Unicode homograph can't masquerade as a familiar host. */
export const TRUST_GATE_PUNYCODE_CAUTION =
  "This address uses international characters, shown here in their punycode (xn--) form. Make sure it is exactly the server you intend.";

/** Approved wording (the released extension's own words): the plain-http caution; the grammar allows it only for localhost and 127.0.0.1 (development), which is not encrypted. */
export const TRUST_GATE_HTTP_CAUTION =
  "This is a plain http:// address — traffic to it is not encrypted in transit.";

/** True iff any label of the origin's host is a punycode (`xn--`) label. */
export function hasPunycodeLabel(canonicalOrigin: string): boolean {
  let host: string;
  try {
    host = new URL(canonicalOrigin).hostname;
  } catch {
    return false;
  }
  return host.split(".").some((label) => label.startsWith("xn--"));
}

/** True for a plain-http origin (canonical origins are lowercase, so a prefix test is exact). */
export function isPlainHttp(canonicalOrigin: string): boolean {
  return canonicalOrigin.startsWith("http://");
}

export interface TrustGateView {
  /** The raw origin, shown monospaced + dominant. */
  origin: string;
  heading: string;
  /** The card line ("It calls itself …"). */
  cardLine: string;
  /** The operator key's short form line ("" when it could not be computed). */
  operatorLine: string;
  body: string;
  punycodeCaution: string | null;
  httpCaution: string | null;
}

/** Assemble the gate's view model for a CANONICAL origin and the card the worker verified there. */
export function trustGateView(canonicalOrigin: string, card: { name: string; operatorShortFp: string; switching: boolean }): TrustGateView {
  return {
    origin: canonicalOrigin,
    heading: card.switching ? TRUST_GATE_HEADING_SWITCH : TRUST_GATE_HEADING,
    cardLine: trustGateCardLine(card.name),
    operatorLine: trustGateOperatorLine(card.operatorShortFp),
    body: TRUST_GATE_BODY,
    punycodeCaution: hasPunycodeLabel(canonicalOrigin) ? TRUST_GATE_PUNYCODE_CAUTION : null,
    httpCaution: isPlainHttp(canonicalOrigin) ? TRUST_GATE_HTTP_CAUTION : null,
  };
}
