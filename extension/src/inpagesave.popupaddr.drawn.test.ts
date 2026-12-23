// node --test. The popup's capture section (popup.ts renderTabCapture, the box with id captured-tab) names a captured
// login's site by its host, and draws that host as the page's banner draws it (content-ui.ts appendParts): by
// addressbreak.ts's rule (trustgate.ts addressNodes), whole and never cut, in the site's own highlighted run (span.hl),
// as text, held pairs (span.addr-hold, one line whatever the width) and break points (an empty element, a <wbr>). So a
// line of the host may end just after a ".", never just after a "-" (a reader takes a "-" at a line's end for one the
// browser added), and never just before a "." (the first line would read as a host of its own), even where a part wider
// than the whole card breaks inside (overflow-wrap). The username and the vault stay plain text in their runs.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as T from "./copy.ts";
import type { PendingSave } from "./messages.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

const read = (p: string): string => readFileSync(new URL(p, import.meta.url), "utf-8");

const USER = "alice@example.com";
/** A host with a hyphen: as plain text, the browser's own rule lets a line of it end just after the "-". */
const HYPHEN_HOST = "my-bank.example.co.uk";
/** HYPHEN_HOST as the address rule draws it: a held part as [text], a break point as |, text as it is. */
const HYPHEN_DRAWN = "my[-b]an[k.]|exampl[e.]|c[o.]|uk";
/** A host wider than the card, whose first label alone is wider than the whole line: as plain text it breaks inside
 *  wherever the line is full, so it may break just before a ".". */
const LONG_HOST = "accountverificationandpassword-recoveryservicecenterforcustomers.my-bank.example.co.uk";
const LONG_DRAWN = "accountverificationandpassword[-r]ecoveryservicecenterforcustomer[s.]|my[-b]an[k.]|exampl[e.]|c[o.]|uk";

/** IntersectionObserver as Firefox has it (v1): no trackVisibility, so the page builds no Save press and the popup
 *  draws the capture section. */
const IO_V1 = "class { observe() {} unobserve() {} disconnect() {} takeRecords() { return []; } }";
/** The popup in that engine: the global is set first, and popup.ts is evaluated only after (a deferred import). */
const IN_ENGINE = { source: `(globalThis as unknown as { IntersectionObserver: unknown }).IntersectionObserver = ${IO_V1};\nvoid import("../popup.ts");\n` };

/** A worker with an open vault whose active tab holds a new login for [host], with its username and the personal vault
 *  named: the section's sentence names the site, the username and the vault, each in its own run. */
function worker(host: string): Answer {
  const pending: PendingSave = { host, username: USER, updatesItemId: null, updatesItemName: null, updatesItemUsername: null, vaultName: T.VAULT_ROW_PERSONAL, vaultShared: false, offerSeq: 41 };
  return (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return { ...lockedStatus, unlocked: true, count: 1, email: USER, unsavedCaptures: 1 };
      case "matches":
        return { locked: false, matches: [] };
      case "allItems":
      case "cardItems":
        return { locked: false, items: [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "pendingSave":
        return { pending: { ...pending } };
      case "pendingCardSaveView":
        return { pending: null };
      default:
        return undefined;
    }
  };
}

type El = Record<string, unknown>;
type Drawn = Awaited<ReturnType<typeof drawPopup>>;
/** What is put in [e]: elements, and a text appended as a string, taken as a text node. */
const kids = (e: El): El[] => ((e.children as unknown[] | undefined) ?? []).map((k) => (typeof k === "string" ? { textContent: k } : (k as El)));
const own = (e: El, k: string): unknown => (k in e ? e[k] : undefined);
const textOwn = (e: El): string => String(own(e, "textContent") ?? "");

/** Every element the popup made or reached, and everything put in them, depth first. */
function all(p: Drawn): El[] {
  const seen = new Set<El>();
  const out: El[] = [];
  const walk = (e: El): void => {
    if (seen.has(e)) return;
    seen.add(e);
    out.push(e);
    for (const k of kids(e)) walk(k);
  };
  for (const e of [...p.reached().map((id) => p.byId(id)), ...p.created(), ...p.placed()]) walk(e);
  return out;
}
const under = (e: El): El[] => [e, ...kids(e).flatMap(under)];
/** The highlighted runs (span.hl) the section's box (id captured-tab) holds now: nothing drawn earlier and since replaced. */
function runs(p: Drawn): El[] {
  const box = all(p).find((e) => own(e, "id") === "captured-tab");
  return box === undefined ? [] : under(box).filter((e) => own(e, "className") === "hl");
}
/** The characters [e] shows: its own text and every part's, joined with nothing between (the parts add none). */
const shown = (e: El): string => textOwn(e) + kids(e).map(shown).join("");
/** What the popup put in [e], as drawn: a held part as [text], a break point (an empty element) as |, text as it is. */
function drawnOf(e: El): string {
  return kids(e)
    .map((c) => {
      if (own(c, "className") === "addr-hold") return `[${textOwn(c)}]`;
      assert.equal(own(c, "className") ?? "", "", `a part is text, a held span or a break point, not .${String(own(c, "className"))}`);
      return textOwn(c) === "" ? "|" : textOwn(c);
    })
    .join("");
}
/** The rule for [selector] in [css], up to its closing brace. */
function ruleBody(css: string, selector: string): string {
  const start = css.indexOf(`${selector} {`);
  assert.ok(start >= 0, `a rule for ${selector}`);
  return css.slice(start, css.indexOf("}", start));
}

async function drawnIn(host: string): Promise<Drawn> {
  const p = await drawPopup(worker(host), "../popup.ts", IN_ENGINE);
  await p.settle(200);
  assert.deepEqual(p.errors, [], "the popup loaded");
  return p;
}
/** The run showing [host] in the section now, if any. */
const runOf = (p: Drawn, host: string): El | undefined => runs(p).find((e) => shown(e) === host);
/** Waits until the section's sentence is written, with a run showing [host]. It resolves to nothing, and the run is
 *  looked up after it: a stand-in element answers every name, "then" too, so an async helper that returned one would
 *  never settle (its promise takes the element for a promise and waits on a "then" that never calls back). */
const sentenceShows = (p: Drawn, host: string): Promise<void> => p.drawnWhen(() => runOf(p, host) !== undefined, `the section's run of ${host}`);

test("the capture card holds each hyphen of the site's host with the character after it, so no line of the host ends with a hyphen", async () => {
  const p = await drawnIn(HYPHEN_HOST);
  try {
    await sentenceShows(p, HYPHEN_HOST);
    const run = runOf(p, HYPHEN_HOST)!;
    assert.equal(drawnOf(run), HYPHEN_DRAWN, "the host's run holds the address rule's parts (text, held pairs, break points), not one plain text");
    for (const c of kids(run)) {
      if (textOwn(c).includes("-")) assert.ok(own(c, "className") === "addr-hold" && !textOwn(c).endsWith("-"), `a "-" held with the character after it: ${JSON.stringify(textOwn(c))}`);
    }
    assert.equal(shown(run), HYPHEN_HOST, "the parts add no character and cut none");
    const others = runs(p).filter((e) => e !== run);
    assert.ok(others.some((e) => textOwn(e) === USER), "the username's run");
    assert.ok(others.every((e) => kids(e).length === 0), "the username and the vault stay plain text in their runs");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the capture card holds each dot of a host wider than the card with the character before it, so no line of the host starts with a dot, even where a part wider than the line breaks inside", async () => {
  const p = await drawnIn(LONG_HOST);
  try {
    await sentenceShows(p, LONG_HOST);
    const run = runOf(p, LONG_HOST)!;
    assert.equal(drawnOf(run), LONG_DRAWN, "the long host's run holds the address rule's parts (text, held pairs, break points), not one plain text");
    const parts = kids(run);
    parts.forEach((c, i) => {
      const held = own(c, "className") === "addr-hold";
      if (textOwn(c).includes(".")) assert.ok(held && /^[^.]\.$/.test(textOwn(c)), `a "." held with the character before it: ${JSON.stringify(textOwn(c))}`);
      if (!held && textOwn(c) === "") assert.ok(textOwn(parts[i - 1] ?? {}).endsWith("."), 'a break point only right after a "."');
    });
    const breaks = parts.filter((c) => own(c, "className") !== "addr-hold" && textOwn(c) === "").length;
    assert.equal(breaks, Array.from(LONG_HOST).filter((ch) => ch === ".").length, 'a break point after every ".": a part narrower than the line wraps there, never inside');
    assert.equal(shown(run), LONG_HOST, "the whole host, never cut");
    const css = read("../popup.css");
    assert.match(css, /\.addr-hold \{\s*white-space: nowrap;\s*\}/, "a held pair is one line whatever the width");
    const hl = ruleBody(css, "#captured-tab .hl");
    assert.match(hl, /overflow-wrap: (?:anywhere|break-word)/, "only a part wider than the whole line breaks inside");
    assert.ok(!/break-all|text-overflow|ellipsis|line-clamp|white-space:\s*nowrap/.test(hl), "the run cuts nothing and keeps its break points");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});
