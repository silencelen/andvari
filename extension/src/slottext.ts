/** The longest a slot's value is shown, in characters, counted after the unseen ones are taken out. */
export const SLOT_MAX = 60;

/** Direction controls and other format characters that draw nothing: embeddings and overrides, isolates, zero-width
 *  marks and joiners, the left-to-right and right-to-left marks, the word joiner, the byte order mark, the soft hyphen. */
const UNSEEN: ReadonlyArray<readonly [number, number]> = [
  [0x202a, 0x202e],
  [0x2066, 0x2069],
  [0x200b, 0x200f],
  [0x2060, 0x2060],
  [0xfeff, 0xfeff],
  [0x00ad, 0x00ad],
];

/**
 * The one rule for every slot of the save banner, the card banner and the toast after a save whose text another
 * person can write (a login's name, a username, a vault's name): the unseen format characters are taken out, so none
 * can turn the sentence around it, and what is left is cut at [SLOT_MAX] characters with an ellipsis, so it cannot push
 * the true words after it out of sight. A host is an address and is never cut: it is cleaned by slotClean and drawn by
 * the address rule, which wraps it on its own lines. The page draws the result inside an isolate
 * (content-ui.ts appendParts). Kept in a module of its own, with no imports, so that both the banner's words
 * (saveoffer.ts) and the reading of a vault's name (vaultname.ts) use the same rule.
 */
export function slotText(value: string): string {
  const kept = Array.from(slotClean(value));
  return kept.length > SLOT_MAX ? `${kept.slice(0, SLOT_MAX).join("")}…` : kept.join("");
}

/** slotText's cleaning without its cut: the unseen format characters taken out, the rest whole. For a slot that holds
 *  an address (a host), which is never cut: the page draws it by the address rule instead (content-ui.ts appendParts). */
export function slotClean(value: string): string {
  return Array.from(value)
    .filter((c) => {
      const code = c.codePointAt(0) ?? 0;
      return !UNSEEN.some(([lo, hi]) => code >= lo && code <= hi);
    })
    .join("");
}
