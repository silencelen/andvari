// Where an address or an email may break across lines, as it is drawn. The web keeps this file at
// web/src/ui/addressbreak.ts and the extension at extension/src/addressbreak.ts; the two files are the same byte for byte,
// with no imports, so that each package uses its own copy and both draw an address by one rule.

/**
 * One part of a value as it is drawn: `text` as it stands; `hold`, characters drawn on one line whatever the width
 * (they never part); `break`, a place where the line may end (an empty break opportunity: it adds no character to what
 * is shown, read out or copied).
 */
export type AddressPart = { kind: "text"; text: string } | { kind: "hold"; text: string } | { kind: "break" };

/**
 * [value] (a server's origin, a site's address, an email) cut into the parts it is drawn in, by what may happen between
 * each two characters:
 * - never a line's end just before a "." or a "/" (so neither ever starts a line, even where a part wider than the
 *   whole line has to break inside), nor just after a "-" (so no line ends with a "-", which a reader takes for a hyphen
 *   the browser added): the two characters are held together;
 * - a line may end just after a "." or a "/" (between the two slashes of "://" it may not: the second "/" is held);
 * - anywhere else the browser's own rule stands (inside a word, only where the word cannot fit on a line).
 * So a lookalike's first line never reads as a whole trusted address ("https://andvaripass.com" over ".evil.example").
 * The characters are the value's own, in order and all of them: joined, the parts give [value] back.
 */
export function addressParts(value: string): AddressPart[] {
  const chars = Array.from(value);
  const out: AddressPart[] = [];
  let run = chars.length > 0 ? chars[0]! : "";
  let held = false;
  const push = (part: AddressPart): void => {
    const last = out[out.length - 1];
    if (part.kind === "text" && last !== undefined && last.kind === "text") last.text += part.text;
    else out.push(part);
  };
  for (let i = 1; i < chars.length; i++) {
    const a = chars[i - 1]!;
    const b = chars[i]!;
    if (b === "." || b === "/" || a === "-") {
      run += b;
      held = true;
      continue;
    }
    push({ kind: held ? "hold" : "text", text: run });
    if (a === "." || a === "/") push({ kind: "break" });
    run = b;
    held = false;
  }
  if (run !== "") push({ kind: held ? "hold" : "text", text: run });
  return out;
}

/** The value [parts] were cut from: their characters joined, breaks adding none. */
export function addressText(parts: readonly AddressPart[]): string {
  return parts.map((p) => (p.kind === "break" ? "" : p.text)).join("");
}
