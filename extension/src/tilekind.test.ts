// The popup's item tile says the item's kind by itself: a login keeps its first letter, a card draws the card symbol
// and a note the note symbol, at the tile's own scale; the tile is hidden from screen readers and no row names its kind.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { tileFace, CARD_SYMBOL_PATH, NOTE_SYMBOL_PATH } from "./tilekind.ts";

const popup = readFileSync(new URL("./popup.ts", import.meta.url), "utf8");

/** Material's "credit_card" and "description" symbols, drawn on a 24-unit square. */
const CARD_PATH = "M20 4H4c-1.11 0-1.99.89-1.99 2L2 18c0 1.11.89 2 2 2h16c1.11 0 2-.89 2-2V6c0-1.11-.89-2-2-2zm0 14H4v-6h16v6zm0-10H4V6h16v2z";
const NOTE_PATH = "M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z";

test("the symbols are Material's card and note paths", () => {
  assert.equal(CARD_SYMBOL_PATH, CARD_PATH);
  assert.equal(NOTE_SYMBOL_PATH, NOTE_PATH);
});

test("a login keeps its first letter, upper-cased; a nameless one falls back to the mark", () => {
  assert.deepEqual(tileFace("login", " github", 30), { letter: "G" });
  assert.deepEqual(tileFace("login", "   ", 30), { mark: true });
});

test("a card draws the card symbol at 0.40 of the 30 px tile, whatever its name", () => {
  const face = tileFace("card", "Everyday", 30);
  assert.ok("symbol" in face);
  assert.equal(face.symbol.path, CARD_PATH);
  assert.ok(Math.abs(face.symbol.size - 12) < 1e-9);
  assert.deepEqual(tileFace("card", "", 30), face);
});

test("a note draws the note symbol at 0.42 of the 30 px tile", () => {
  const face = tileFace("note", "Wifi", 30);
  assert.ok("symbol" in face);
  assert.equal(face.symbol.path, NOTE_PATH);
  assert.ok(Math.abs(face.symbol.size - 12.6) < 1e-9);
});

test("the popup's login and card rows draw their tile from tileFace, hidden from screen readers", () => {
  const rowAt = popup.indexOf("function row(it: MatchItem)");
  const cardAt = popup.indexOf("function cardRow(it: CardItem)");
  assert.ok(rowAt > -1 && cardAt > -1);
  const rowSrc = popup.slice(rowAt, popup.indexOf("\n}\n", rowAt));
  const cardSrc = popup.slice(cardAt, popup.indexOf("\n}\n", cardAt));
  assert.match(rowSrc, /tileGlyph\("login", it\.name\)/);
  assert.match(cardSrc, /tileGlyph\("card", it\.name\)/);
  const helperAt = popup.indexOf("function tileGlyph(");
  assert.ok(helperAt > -1, "popup.ts draws every tile through tileGlyph");
  const helper = popup.slice(helperAt, popup.indexOf("\n}\n", helperAt));
  assert.match(helper, /setAttribute\("aria-hidden", "true"\)/);
  assert.match(helper, /tileFace\(/);
});

test("a card row with no number draws no second line, never the kind word", () => {
  const at = popup.indexOf("function cardRow(it: CardItem)");
  const src = popup.slice(at, popup.indexOf("\n}\n", at));
  assert.match(src, /if \(it\.subtitle !== T\.CARD_SUBTITLE_NO_NUMBER\) body\.append\(name, sub\);\s*else body\.append\(name\);/);
});

test("no popup row names its kind in a word", () => {
  for (const fn of ["function row(it: MatchItem)", "function cardRow(it: CardItem)"]) {
    const at = popup.indexOf(fn);
    const src = popup.slice(at, popup.indexOf("\n}\n", at));
    assert.doesNotMatch(src, /className = "tag"/, fn);
    assert.doesNotMatch(src, /textContent = "(login|card|note|LOGIN|CARD|NOTE)"/i, fn);
  }
});
