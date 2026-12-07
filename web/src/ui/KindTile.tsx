import type { ItemDoc } from "../api/types";

/** Material's "credit_card" symbol, drawn on a 24-unit square. */
export const CARD_SYMBOL_PATH = "M20 4H4c-1.11 0-1.99.89-1.99 2L2 18c0 1.11.89 2 2 2h16c1.11 0 2-.89 2-2V6c0-1.11-.89-2-2-2zm0 14H4v-6h16v6zm0-10H4V6h16v2z";
/** Material's "description" symbol, drawn on a 24-unit square. */
export const NOTE_SYMBOL_PATH = "M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z";

/** The list row's tile edge, in px (styles.css `.item .glyph`). */
const TILE = 38;

/**
 * The lit tile of a list row: a login shows its name's first letter, a card the card symbol at 0.40 of the tile and a
 * note the note symbol at 0.42, each in the tile's own colour (`--gold-bright`, by `currentColor`). The tile repeats
 * nothing a screen reader needs, so it is hidden from them and the row's name is what is read.
 */
export function KindTile({ doc }: { doc: ItemDoc }) {
  const symbol = doc.type === "card" ? { path: CARD_SYMBOL_PATH, size: TILE * 0.4 } : doc.type === "note" ? { path: NOTE_SYMBOL_PATH, size: TILE * 0.42 } : null;
  return (
    <span className="glyph" aria-hidden="true">
      {symbol === null ? (
        (doc.name || "?").charAt(0).toUpperCase()
      ) : (
        <svg width={symbol.size} height={symbol.size} viewBox="0 0 24 24" fill="currentColor" focusable="false">
          <path d={symbol.path} />
        </svg>
      )}
    </span>
  );
}
