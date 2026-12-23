// The popup's "Captured on this tab" section, read from the sheets themselves for the section as popup.ts builds it:
// the label, then the login's card, then the card's, either of them a lost capture's warning plate, and a card not
// drawn kept hidden in its place. Save and Not now share one row; two cards stand apart by the gap the popup leaves
// under its calm card; the label's words start where the popup's other labels' do; a plate's words start where a
// card's do. A lone card, the label's spacing and the section's own edges stay as they were.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";

const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf-8");
const popup = read("./popup.ts");

// Every sheet the popup loads, comments out, in the order they load.
const sheets = [read("../popup.css"), read("../popup.safari.css")].map((s) => s.replace(/\/\*[\s\S]*?\*\//g, " ")).join("\n");
/** Every selector of every sheet, a selector list taken apart, with its block; combinators spaced one way. */
const rules = [...sheets.matchAll(/([^{}]+)\{([^{}]*)\}/g)].flatMap((m) =>
  m[1]!.split(",").map((s) => ({ selector: s.replace(/\s*([>+~])\s*/g, " $1 ").replace(/\s+/g, " ").trim(), body: m[2]! })),
);

/** A box of the popup: its tag, id and classes, whether it is hidden, the box it sits in and the one just before it. */
type Box = { tag: string; id?: string; classes: string[]; hidden?: boolean; parent?: Box; prev?: Box };
type Side = "top" | "right" | "bottom" | "left";

/** Whether [compound] names [box]: a tag, an id, classes and :not([hidden]), in that order. A compound of any other
 *  shape (a pseudo-class, a pseudo-element, an attribute alone) names none, so its rule is left out. */
const names = (compound: string, box: Box): boolean => {
  const m = /^([a-z]\w*)?(#[\w-]+)?((?:\.[\w-]+)*)(:not\(\[hidden\]\))?$/.exec(compound);
  return (
    m !== null &&
    compound !== "" &&
    (m[1] === undefined || m[1] === box.tag) &&
    (m[2] === undefined || m[2] === `#${box.id}`) &&
    m[3]!.split(".").slice(1).every((c) => box.classes.includes(c)) &&
    (m[4] === undefined || box.hidden !== true)
  );
};
/** Whether a selector, as its compounds and combinators, reaches [box]. */
const reaches = (parts: string[], box: Box | undefined): boolean => {
  if (box === undefined || !names(parts.at(-1)!, box)) return false;
  if (parts.length === 1) return true;
  const joint = parts.at(-2)!;
  const rest = parts.slice(0, joint === ">" || joint === "+" || joint === "~" ? -2 : -1);
  if (joint === ">") return reaches(rest, box.parent);
  if (joint === "+") return reaches(rest, box.prev);
  const next = (b: Box): Box | undefined => (joint === "~" ? b.prev : b.parent);
  for (let b = next(box); b !== undefined; b = next(b)) if (reaches(rest, b)) return true;
  return false;
};
/** A selector's weight in the cascade: ids, then classes and attributes (one inside :not counts as itself), then tags. */
const weight = (s: string): number =>
  10000 * (s.match(/#/g) ?? []).length + 100 * (s.match(/[.[]/g) ?? []).length + s.split(" ").filter((c) => /^[a-z]/.test(c)).length;
/** One side of a shorthand of one to four words. */
const sideOf = (words: string[], side: Side): string | undefined => {
  const [top, right = top, bottom = top, left = right] = words;
  return { top, right, bottom, left }[side];
};
/** What the sheets give [box] for [prop], or for one [side] of it, as the cascade picks: the last declaration of the
 *  heaviest selector that reaches it; [none] where nothing does. */
const cascade = (box: Box, prop: string, side?: Side, none = "0"): string => {
  let won = { weight: -1, value: none };
  for (const r of rules) {
    if (!reaches(r.selector.split(" "), box)) continue;
    for (const d of r.body.split(";")) {
      const at = d.indexOf(":");
      if (at < 0) continue;
      const name = d.slice(0, at).trim();
      const words = d.slice(at + 1).trim().split(/\s+/);
      const value =
        side === undefined ? (name === prop ? words.join(" ") : undefined) : name === `${prop}-${side}` ? words[0] : name === prop ? sideOf(words, side) : undefined;
      if (value !== undefined && weight(r.selector) >= won.weight) won = { weight: weight(r.selector), value };
    }
  }
  return won.value;
};
const px = (v: string): number => (v === "0" ? 0 : v.endsWith("px") ? Number(v.slice(0, -2)) : NaN);
/** How far from the popup's edge [box]'s content starts: the margin, border and padding at the start of it and of every
 *  box it sits in. */
const inset = (box: Box | undefined): number => {
  if (box === undefined) return 0;
  const border = cascade(box, "border").split(" ")[0]!;
  return inset(box.parent) + px(cascade(box, "margin", "left")) + (/^\d/.test(border) ? px(border) : 0) + px(cascade(box, "padding", "left"));
};

// The unlocked view, at the inner edge of the popup's body: the edge every inset below counts from (Safari's sheet
// centers the body and pads it by the safe area, which moves every box alike).
const unlocked: Box = { tag: "section", id: "unlocked", classes: ["unlocked"] };
const section: Box = { tag: "div", id: "captured-tab", classes: [], parent: unlocked };
const label: Box = { tag: "div", id: "captured-tab-label", classes: ["section-label"], parent: section };
// The quick unlock offer, right under the section.
const offer: Box = { tag: "div", id: "qu-offer", classes: ["qu-offer"], parent: unlocked, prev: section };
// Two of the popup's other labels, each in a box at the popup's edge.
const thisSite: Box = { tag: "div", id: "site-label", classes: ["section-label"], parent: { tag: "div", id: "vault-scroll", classes: ["vault-scroll"], parent: unlocked } };
const saveIn: Box = { tag: "div", id: "save-vault-label", classes: ["section-label"], parent: { tag: "div", id: "save-vault", classes: ["save-vault"], parent: unlocked } };

type Look = "calm" | "plate";
/** A card of the section after [prev]: the calm card, or a lost capture's warning plate; hidden where it is not drawn. */
const slot = (look: Look, prev: Box, hidden: boolean): Box => ({ tag: "div", classes: look === "calm" ? ["qu-offer"] : ["msg", "err"], hidden, parent: section, prev });
/** The login's card and then the card's, after the label; [hide] is the one not drawn. */
const cards = (login: Look, card: Look, hide: "none" | "login" | "card" = "none") => {
  const first = slot(login, label, hide === "login");
  return { first, second: slot(card, first, hide === "card") };
};

test("Save and Not now share one row in a captured-tab card, Save first: Save takes its own width, not the row's", () => {
  const row: Box = { tag: "div", classes: ["qu-acts"], parent: cards("calm", "calm", "card").first };
  const save: Box = { tag: "button", classes: ["primary", "sm"], parent: row };
  assert.equal(cascade(row, "display"), "flex", "the presses stand side by side in their row");
  assert.equal(cascade(row, "flex-wrap"), "wrap", "the row still wraps at large text");
  assert.equal(cascade(save, "width", undefined, "auto"), "auto", "Save takes its own width, so Not now stays beside it");
  const presses = popup.slice(popup.indexOf("function tabCapturePresses("), popup.indexOf("function tabCaptureLoginParts("));
  const saveAt = presses.indexOf("press(primary.text, true");
  assert.ok(saveAt >= 0 && saveAt < presses.indexOf("press(T.NOT_NOW, false"), "Save is drawn first, Not now after it");
});

test("two stacked cards in the captured-tab section stand 12px apart, the calm card's own gap, whatever look each has", () => {
  const gap = cascade({ tag: "div", classes: ["qu-offer"] }, "margin", "bottom");
  assert.equal(gap, "12px", "a calm card leaves 12px under it");
  for (const [login, card] of [["calm", "calm"], ["plate", "calm"], ["calm", "plate"], ["plate", "plate"]] as const) {
    const what = `the login's ${login} over the card's ${card}`;
    const { first, second } = cards(login, card);
    assert.equal(cascade(first, "margin", "top"), "0", `${what}: the first keeps its place under the label`);
    assert.equal(cascade(first, "margin", "bottom"), "0", `${what}: the first keeps no margin under it`);
    assert.equal(cascade(second, "margin", "top"), gap, `${what}: the second stands ${gap} under the first`);
    assert.equal(cascade(second, "margin", "bottom"), "0", `${what}: the last keeps no margin under it`);
  }
});

test("the captured-tab label's words start 14px from the popup's edge, where This site's and Save in's do", () => {
  assert.deepEqual([inset(thisSite), inset(saveIn)], [14, 14], "the popup's other labels start their words 14px in");
  assert.equal(inset(label), 14, "the captured-tab label starts its words 14px in");
});

test("a lost capture's plate in the captured-tab section starts its words where a calm card does", () => {
  const calm = cards("calm", "calm", "card").first;
  const plate = cards("plate", "calm", "card").first;
  assert.equal(inset(calm), 29, "a calm card's words start 29px in");
  assert.equal(inset(plate), inset(calm), "a plate's words start where a calm card's do");
  assert.equal(cascade(plate, "padding", "top"), cascade(calm, "padding", "top"), "and as far under its top edge");
});

test("a lone card keeps its place under the label, and the label, the section and the offer under it their spacing", () => {
  const lone = [["calm", "calm", "card"], ["plate", "calm", "card"], ["calm", "calm", "login"], ["plate", "calm", "login"], ["calm", "plate", "login"]] as const;
  for (const [login, card, hide] of lone) {
    const { first, second } = cards(login, card, hide);
    const shown = hide === "card" ? first : second;
    const what = hide === "card" ? `the login's ${login} alone` : `the card's ${card} alone, the login's ${login} hidden before it`;
    assert.equal(cascade(shown, "margin", "top"), "0", `${what} sits right under the label`);
    assert.equal(cascade(shown, "margin", "bottom"), "0", `${what} keeps no margin under it`);
  }
  assert.equal(cascade(label, "padding", "top"), "0", "the label keeps no padding over it");
  assert.equal(cascade(label, "padding", "bottom"), "4px", "the label keeps 4px under it");
  assert.equal(cascade(section, "margin"), "10px 16px 2px", "the section keeps its own margins");
  assert.equal(cascade(offer, "margin"), "10px 16px 2px", "the quick unlock offer under it keeps its own");
});
