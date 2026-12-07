/** Material's "credit_card" symbol, drawn on a 24-unit square (the web vault draws the same path). */
export const CARD_SYMBOL_PATH = "M20 4H4c-1.11 0-1.99.89-1.99 2L2 18c0 1.11.89 2 2 2h16c1.11 0 2-.89 2-2V6c0-1.11-.89-2-2-2zm0 14H4v-6h16v6zm0-10H4V6h16v2z";
/** Material's "description" symbol, drawn on a 24-unit square. */
export const NOTE_SYMBOL_PATH = "M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z";

export type TileKind = "login" | "card" | "note";
export type TileFace = { letter: string } | { mark: true } | { symbol: { path: string; size: number } };

/**
 * What an item's tile shows, for a tile of [size] px: a login its name's first letter upper-cased (the brand's mark when
 * the name is blank), a card the card symbol at 0.40 of the tile, a note the note symbol at 0.42 of it.
 */
export function tileFace(kind: TileKind, name: string, size: number): TileFace {
  if (kind === "card") return { symbol: { path: CARD_SYMBOL_PATH, size: size * 0.4 } };
  if (kind === "note") return { symbol: { path: NOTE_SYMBOL_PATH, size: size * 0.42 } };
  const initial = name.trim().charAt(0).toUpperCase();
  return initial ? { letter: initial } : { mark: true };
}
