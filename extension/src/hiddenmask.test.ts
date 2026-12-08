// A hidden password in the popup's item view draws the same eight dots whatever its length, is read as the field's
// own name and hidden rather than as dots, and Show does not move the row. A card row is read by its network and last
// four in words, never by its dots.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf-8");
const popup = read("./popup.ts");
const EIGHT = "•".repeat(8);

const between = (from: string, to: string) => popup.slice(popup.indexOf(from), popup.indexOf(to, popup.indexOf(from)));

// Every sheet the popup loads, comments out, in the order they load.
const sheets = [read("../popup.css"), read("../popup.safari.css")].map((s) => s.replace(/\/\*[\s\S]*?\*\//g, " ")).join("\n");
/** Every selector of every sheet, a selector list taken apart, with its block; combinators spaced one way. */
const rules = [...sheets.matchAll(/([^{}]+)\{([^{}]*)\}/g)].flatMap((m) =>
  m[1]!.split(",").map((s) => ({ selector: s.replace(/\s*([>+~])\s*/g, " $1 ").replace(/\s+/g, " ").trim(), body: m[2]! })),
);
/** A selector's last compound: the element it styles. */
const lastCompound = (selector: string): string => selector.split(/ [>+~] | /).pop()!;
const hasClass = (compound: string, cls: string): boolean => new RegExp(`\\.${cls}(?![\\w-])`).test(compound);
/** What [body] sets [prop] to, every time, in order. */
const setsOf = (body: string, prop: string): string[] =>
  [...body.matchAll(new RegExp(`(?:^|;)\\s*${prop}\\s*:\\s*([^;]+)`, "g"))].map((m) => m[1]!.trim());
/** Every declaration block that styles what [selector] names: the selector itself, and any longer one ending in it
 *  (`.detail .detail-row` styles a .detail-row too), in every sheet, joined in order. */
const rulesOf = (selector: string): string =>
  rules
    .filter((r) => r.selector === selector || r.selector.endsWith(` ${selector}`))
    .map((r) => r.body)
    .join(";");
/** What the last of those blocks gives [prop]: the one that holds, since a later rule of the same selector wins. */
const lastOf = (selector: string, prop: string): string | undefined => setsOf(rulesOf(selector), prop).at(-1);
/** Every rule whose selector names [cls] anywhere: the element itself, or one inside or beside it. */
const touching = (cls: string) => rules.filter((r) => r.selector.split(/ [>+~] | /).some((c) => hasClass(c, cls)));
/** Whether [selector] can reach only an element inside a .detail-row (a row's child or descendant). */
const onlyInRow = (selector: string): boolean => {
  const parts = selector.split(" ");
  const last = parts.lastIndexOf(lastCompound(selector));
  const before = parts.slice(0, last);
  if (before.at(-1) === "+" || before.at(-1) === "~") return false;
  return before.some((c) => hasClass(c, "detail-row"));
};

type El = Record<string, unknown>;
const kids = (e: El): El[] => (e.children as El[] | undefined) ?? [];
const attr = (e: El, name: string): string | null => (e.getAttribute as (n: string) => string | null)(name);
/** What a screen reader reads of [e]: its text and its children's, in order, leaving out what is aria-hidden. */
const readOut = (e: El): string =>
  attr(e, "aria-hidden") === "true" ? "" : [String(e.textContent ?? ""), ...kids(e).map(readOut)].filter(Boolean).join(" ");
const find = (e: El, ok: (x: El) => boolean): El | undefined => {
  if (ok(e)) return e;
  for (const k of kids(e)) {
    const hit = find(k, ok);
    if (hit) return hit;
  }
  return undefined;
};
const fire = (e: El, type: string) => (e.fire as (t: string) => Promise<unknown>)(type);

const SHOWN = "pw-a1";
const login = { itemId: "l1", name: "Mail", username: null, uris: [], siteMatch: false, hasTotp: false, readOnly: true };
const card = (itemId: string, name: string, subtitle: string) => ({ itemId, name, subtitle, hasNumber: subtitle !== T.CARD_SUBTITLE_NO_NUMBER, hasExpiry: false, hasCvv: false, hasName: false });
const cards = [card("c1", "Everyday", "Visa ••4242"), card("c2", "Spare", "Card ••4242"), card("c3", "Blank", T.CARD_SUBTITLE_NO_NUMBER)];

/** An open vault with one login and three cards, whose worker shows the login's value on an explicit Show. */
const answer: Answer = (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url: "https://vault.example", trustedStore: true, block: null };
    case "status":
      return { ...lockedStatus, unlocked: true, count: 1, email: "alice@example.com" };
    case "matches":
      return { locked: false, matches: [] };
    case "allItems":
      return { locked: false, items: [login] };
    case "cardItems":
      return { locked: false, items: cards };
    case "cardFillOffers":
      return { fillable: false, origin: null, frames: [], pageFormOnly: false };
    case "reveal":
      return { ok: true, secret: { password: SHOWN } };
    default:
      return undefined;
  }
};

test("the popup's mask is eight dots, whatever the password's length", () => {
  const mask = /const HIDDEN_MASK = "([^"]*)";/.exec(popup)?.[1];
  assert.equal(mask, EIGHT);
  assert.equal(/•{9,}/.test(popup), false, "no longer run of dots is drawn anywhere in the popup");
});

test("hiding draws the mask from the field's name alone, never from the value", () => {
  const hide = between("function maskValue(", "\n}\n");
  assert.doesNotMatch(popup, /"role", "img"/, "the hidden value has no role, so it reads as plain text, never as an image");
  assert.doesNotMatch(hide, /password|secret/i, "the reading never comes from the value, so a short and a long one read the same");
  assert.match(between("async function toggleReveal(", "\n}\n"), /maskValue\(value, T\.PASSWORD_LABEL\)/);
  assert.match(between("function renderDetail(", "if (it.hasTotp)"), /maskValue\(value, T\.PASSWORD_LABEL\)/);
});

test("a hidden value is read as its name and hidden; a hidden card number by its last four", () => {
  assert.equal(fillApproved(T.HIDDEN_SPOKEN, T.PASSWORD_LABEL), "Password, hidden");
  assert.equal(fillApproved(T.CARD_NUMBER_HIDDEN_SPOKEN, "4242"), "Card number ending in 4242");
});

test("the drawn item view reads a hidden password as its name and hidden, never its dots; after Show as the value; after Hide as before", async () => {
  const p = await drawPopup(answer);
  try {
    await p.settle(200);
    const row = find(p.byId("all-list"), (e) => e.className === "item");
    assert.ok(row, "the login is listed");
    await fire(row, "click");
    await p.settle(40);
    const body = p.byId("detail-body");
    const value = find(body, (e) => e.className === "detail-value");
    assert.ok(value, "the item view draws the password's value");
    assert.equal(attr(value, "aria-label"), null, "a plain text span carries no name of its own, which screen readers would pass over");
    assert.equal(readOut(value), "Password, hidden");
    assert.equal(readOut(value).includes("•"), false, "no dot is read");
    const dots = kids(value).find((k) => k.textContent === EIGHT);
    assert.ok(dots, "the eight dots are drawn");
    assert.equal(attr(dots, "aria-hidden"), "true", "and kept from the screen reader");

    const toggle = find(body, (e) => (e.dataset as Record<string, string> | undefined)?.["show"] === T.BTN_SHOW);
    assert.ok(toggle, "the item view has Show");
    await fire(toggle, "click");
    await p.settle(40);
    assert.equal(readOut(value), SHOWN, "a shown value reads as itself");
    assert.equal(textOf(value), SHOWN, "and nothing else is left in its place");
    assert.equal(attr(value, "aria-label"), null);
    assert.equal(find(value, (e) => e.className === "visually-hidden"), undefined, "the hidden reading is gone");

    await fire(toggle, "click");
    await p.settle(40);
    assert.equal(readOut(value), "Password, hidden", "Hide reads it as hidden again");
    assert.equal(textOf(value).includes(SHOWN), false, "and takes the value away");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the mask has no spacing of its own and the value's area does not change width at Show", () => {
  assert.equal(rulesOf(".detail-value.secret"), "", "no letter spacing the shown value lacks");
  assert.equal(lastOf(".detail-value", "flex"), "1");
  assert.equal(lastOf(".detail-value", "white-space"), "nowrap");
});

test("a shown value wraps anywhere and the row grows, so it is never cut; a hidden one stays on one line", () => {
  assert.equal(lastOf(".detail-value[data-shown]", "white-space"), "pre-wrap");
  assert.equal(lastOf(".detail-value[data-shown]", "word-break"), "break-all");
  assert.equal(lastOf(".detail-value", "white-space"), "nowrap");
  const reveal = between("async function toggleReveal(", "\n}\n");
  assert.match(reveal, /value\.dataset\["shown"\] = "1";/);
  assert.match(reveal, /delete value\.dataset\["shown"\];/);
});

test("when a shown value wraps, Show and Hide stay where they were: the row's buttons keep to its top, the value's first line keeps its place", () => {
  assert.equal(lastOf(".detail-row", "align-items"), "flex-start", "the buttons keep to the row's top as the row grows");
  assert.ok(lastOf(".detail-row > .detail-value", "margin-top"), "a value in a row sits one fixed step below the row's top, beside the buttons' text");
  for (const selector of [".detail .acts", ".detail-value[data-shown]"]) {
    assert.equal(lastOf(selector, "align-self"), undefined, `${selector} sets no place of its own`);
    assert.equal(lastOf(selector, "margin-top"), undefined, `${selector} is not pushed down`);
  }
});

test("the hidden dots and the shown value share one line box: one font, size and line height and the same top, so Show changes only the characters", () => {
  assert.equal(lastOf(".detail-value", "font-family"), "var(--mono)");
  assert.equal(lastOf(".detail-value", "font-size"), "12.5px");
  assert.ok(lastOf(".detail-value", "line-height"), "the value sets its own line height, the same hidden and shown");
  const lineBox = ["font", "font-family", "font-size", "line-height", "letter-spacing", "vertical-align", "padding", "padding-top", "margin", "margin-top", "top", "position", "transform", "display"];
  const touched = touching("detail-value");
  assert.ok(touched.length > 0);
  for (const r of touched) {
    if (lastCompound(r.selector) !== ".detail-value") {
      // A shown value ([data-shown]), the password's own (.secret), a muted one, or the dots inside: none changes the line.
      for (const prop of lineBox) assert.deepEqual(setsOf(r.body, prop), [], `${r.selector} sets no ${prop}`);
    }
    for (const place of setsOf(r.body, "align-self")) {
      assert.ok(["flex-start", "start", "auto"].includes(place), `${r.selector} keeps the value at the row's top, not ${place}`);
    }
  }
  assert.equal(lastOf(".visually-hidden", "position"), "absolute", "the spoken line beside the dots adds no line of its own");
});

/** A vault whose one login keeps [uris]; its detail view draws its saved sites. */
const withSites = (uris: string[]): Answer => (msg) => (msg.type === "allItems" ? { locked: false, items: [{ ...login, uris }] } : answer(msg));

test("a value placed straight in its field, as No site saved and an unsafe saved site are, keeps the field's whole width at the left", async () => {
  for (const r of touching("detail-value")) {
    if (!hasClass(lastCompound(r.selector), "detail-value") || onlyInRow(r.selector)) continue;
    for (const prop of ["align-self", "justify-self", "margin", "margin-left", "margin-right", "margin-inline", "margin-inline-start", "width", "max-width"]) {
      assert.deepEqual(setsOf(r.body, prop), [], `${r.selector} reaches a value outside a row and sets no ${prop}`);
    }
  }
  for (const [uris, shown] of [[[], T.NO_SITE_SAVED], [["ftp://files.example/a"], "ftp://files.example/a"]] as const) {
    const p = await drawPopup(withSites([...uris]));
    try {
      await p.settle(200);
      const row = find(p.byId("all-list"), (e) => e.className === "item");
      assert.ok(row, "the login is listed");
      await fire(row, "click");
      await p.settle(40);
      const field = kids(p.byId("detail-body")).find((f) => kids(f).some((k) => k.textContent === shown));
      assert.ok(field, `the item view draws ${shown}`);
      assert.equal(field.className, "detail-field");
      const line = kids(field).find((k) => k.textContent === shown)!;
      assert.equal(line.className, "detail-value muted", "drawn as a value straight in the field, in no row");
      assert.deepEqual(p.errors, []);
    } finally {
      p.dispose();
    }
  }
});

test("Show and Hide take the same width, so nothing moves at Show", () => {
  const detail = between("function renderDetail(", "if (it.hasTotp)");
  assert.match(detail, /classList\.add\("reveal"\)/);
  assert.match(detail, /dataset\["show"\] = T\.BTN_SHOW/);
  assert.match(detail, /dataset\["hide"\] = T\.BTN_HIDE/);
  for (const [side, word] of [["::before", "show"], ["::after", "hide"]]) {
    const selector = `.detail .fill-btn.reveal${side}`;
    assert.equal(lastOf(selector, "content"), `attr(data-${word})`);
    assert.equal(lastOf(selector, "display"), "block");
    assert.equal(lastOf(selector, "height"), "0");
    assert.equal(lastOf(selector, "overflow"), "hidden");
    assert.equal(lastOf(selector, "visibility"), "hidden");
  }
});

test("the drawn card rows are read by their network and last four in words, never their dots; a row without them, and a login, get no reading of their own", async () => {
  const p = await drawPopup(answer);
  try {
    await p.settle(200);
    const bodyOf = (name: string): El => {
      const row = p.created().find((e) => e.className === "item card" && find(e, (x) => x.className === "name" && x.textContent === name));
      assert.ok(row, `the card ${name} is listed`);
      const body = find(row, (x) => x.className === "body");
      assert.ok(body);
      return body;
    };
    assert.equal(readOut(bodyOf("Everyday")), `Everyday ${fillApproved(T.CARD_IDENTITY_SPOKEN, "Visa", "4242")}`);
    assert.equal(readOut(bodyOf("Everyday")), "Everyday Visa ending in 4242");
    assert.equal(readOut(bodyOf("Spare")), `Spare ${fillApproved(T.CARD_IDENTITY_UNKNOWN_SPOKEN, "4242")}`);
    assert.equal(readOut(bodyOf("Spare")), "Spare Card ending in 4242");
    for (const name of ["Everyday", "Spare"]) {
      assert.equal(readOut(bodyOf(name)).includes("•"), false, `${name} reads no dot`);
      assert.ok(textOf(bodyOf(name)).includes("••4242"), `${name} keeps its dots on screen`);
    }
    assert.equal(readOut(bodyOf("Blank")), "Blank", "a card without its last four is read by its name alone");
    assert.equal(find(bodyOf("Blank"), (e) => e.className === "visually-hidden"), undefined);
    const loginRow = find(p.byId("all-list"), (e) => e.className === "item");
    assert.ok(loginRow, "the login is listed");
    assert.equal(find(loginRow, (e) => e.className === "visually-hidden"), undefined, "a login row gets no card reading");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});
