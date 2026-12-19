// The in-page save banner draws each host slot (the page's host in the save offers and the not-writable offer, the
// saved login's host in the update offers) whole by the address rule inside its bdi, however long: never cut. Every
// other slot (an item's name, a username, a vault's name) is drawn and cut as before. The banner's style holds a pair
// on one line. content-ui.ts is bundled with esbuild (its imports carry no file extension) and drawn into a small
// stand-in document.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import * as esbuild from "esbuild";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import type { PendingSave } from "./messages.ts";
import { saveOfferCopy } from "./saveoffer.ts";
import { slotText } from "./slottext.ts";

class El {
  tagName: string;
  className = "";
  ownText = "";
  children: El[] = [];
  constructor(tag: string) {
    this.tagName = tag.toUpperCase();
  }
  get textContent(): string {
    return this.ownText + this.children.map((c) => c.textContent).join("");
  }
  set textContent(t: string) {
    this.ownText = t;
    this.children = [];
  }
  append(...nodes: (El | string)[]): void {
    for (const n of nodes) this.children.push(typeof n === "string" ? textNode(n) : n);
  }
  all(): El[] {
    return [this, ...this.children.flatMap((c) => c.all())];
  }
}
function textNode(t: string): El {
  const n = new El("#text");
  n.ownText = t;
  return n;
}
(globalThis as Record<string, unknown>).document = { createElement: (tag: string) => new El(tag), createTextNode: textNode };

const srcDir = fileURLToPath(new URL(".", import.meta.url));
const built = await esbuild.build({
  stdin: { contents: 'import * as ui from "./content-ui.ts";\nexport const drawn = ui;\n', resolveDir: srcDir, loader: "ts", sourcefile: "banner-entry.ts" },
  bundle: true,
  write: false,
  format: "esm",
  platform: "browser",
  logLevel: "silent",
});
const ui = (await import(`data:text/javascript;base64,${Buffer.from(built.outputFiles[0]!.text).toString("base64")}`)).drawn as Record<string, unknown>;

type Part = { text: string; hl: boolean; slot?: { open: string; value: string; close: string }; address?: true };
/** The banner's line for [p], drawn as the banner draws it (saveoffer.ts words, content-ui.ts parts); its bdi elements
 *  in order. */
function drawLine(p: PendingSave): { line: El; slots: El[] } {
  const appendParts = ui.appendParts as ((el: El, parts: Part[]) => void) | undefined;
  assert.equal(typeof appendParts, "function", "content-ui.ts draws a line's parts");
  const line = new El("div");
  appendParts!(line, saveOfferCopy(p).parts as Part[]);
  return { line, slots: line.all().filter((e) => e.tagName === "BDI") };
}

/** [bdi] holds [raw] whole, drawn by the address rule: text, span.addr-hold and wbr parts only, a break point only after
 *  "." or "/", each "." held with the character before it and each "-" with the character after it. */
function drawnWhole(bdi: El, raw: string, what: string): void {
  assert.equal(bdi.textContent, raw, `${what}: the host whole, no character added`);
  assert.ok(!bdi.textContent.includes("…"), `${what}: never cut`);
  assert.ok(bdi.ownText === "" && bdi.children.length > 1, `${what}: drawn as the address's parts`);
  bdi.children.forEach((c, i) => {
    const held = c.tagName === "SPAN" && c.className === "addr-hold";
    assert.ok(held || c.tagName === "#TEXT" || c.tagName === "WBR", `${what}: only text, held pairs and break points (${c.tagName})`);
    if (c.tagName === "WBR") assert.match(bdi.children[i - 1]?.textContent ?? "", /[./]$/, `${what}: a break point only after "." or "/"`);
    if (c.tagName === "#TEXT") assert.doesNotMatch(c.ownText, /[.-]/, `${what}: no "." or "-" outside a held pair`);
    if (held) assert.match(c.textContent, /^(?:[^.-]\.|-[^.-])$/u, `${what}: a held pair is a "." with the character before it, or a "-" with the one after it`);
  });
}

/** [bdi] holds [value] drawn as text, as every slot that is not an address is drawn. */
function drawnAsText(bdi: El, value: string, what: string): void {
  assert.equal(bdi.ownText, value, what);
  assert.equal(bdi.children.length, 0, `${what}: plain text, no parts`);
}

const LONG = "andvaripass.com.signin.account-safety.verify-login.evil.example";
const LONG_SAVED = "andvaripass.com.secure-login.account-recovery.evil.example.net";

test("the lookalike hosts are longer than a slot's cut", () => {
  assert.ok(LONG.length > 60 && LONG_SAVED.length > 60);
  assert.ok(slotText(LONG).endsWith("…"));
});

test("a new login's offer draws the page's long host whole by the address rule", () => {
  const p = { host: LONG, username: "lee", updatesItemId: null, updatesItemName: null, updatesItemUsername: null } as PendingSave;
  const { line, slots } = drawLine(p);
  assert.equal(line.textContent, fillApproved(T.SAVE_LOGIN_OFFER, LONG));
  assert.equal(slots.length, 1);
  drawnWhole(slots[0]!, LONG, "page host");
});

test("the not-writable offer draws the page's long host whole; the vault's name stays text", () => {
  const p = { host: LONG, username: "lee", updatesItemId: null, updatesItemName: null, updatesItemUsername: null, vaultName: "Team", vaultShared: true, vaultRefused: true } as PendingSave;
  const { line, slots } = drawLine(p);
  assert.equal(line.textContent, fillApproved(T.SAVE_LOGIN_VAULT_NOT_WRITABLE, LONG, "Team"));
  drawnWhole(slots[0]!, LONG, "page host");
  drawnAsText(slots[1]!, "Team", "vault name");
});

test("an update offer draws the saved login's long host whole; the username and the item's name are drawn and cut as before", () => {
  const user = "u".repeat(80);
  // The item named after its host, as an auto-saved login is: its name is still a name, cut as before.
  const p = { host: "shop.example", username: "lee", updatesItemId: "i1", updatesItemName: LONG_SAVED, updatesItemUsername: user, updatesItemHost: LONG_SAVED, vaultShared: false, updatesPersonal: true } as PendingSave;
  const { line, slots } = drawLine(p);
  assert.equal(line.textContent, fillApproved(T.UPDATE_PASSWORD_OFFER_USER_AT_IN, slotText(LONG_SAVED), slotText(user), LONG_SAVED, T.VAULT_ROW_PERSONAL));
  assert.equal(slots.length, 4);
  drawnAsText(slots[0]!, slotText(LONG_SAVED), "item name");
  drawnAsText(slots[1]!, "u".repeat(60) + "…", "username");
  drawnWhole(slots[2]!, LONG_SAVED, "saved login's host");
  drawnAsText(slots[3]!, T.VAULT_ROW_PERSONAL, "vault");
});

test("an update offer with no saved host draws the page's long host whole in its place", () => {
  const p = { host: LONG, username: "lee", updatesItemId: "i1", updatesItemName: "Shop", updatesItemUsername: null, vaultShared: false, updatesPersonal: true } as PendingSave;
  const { line, slots } = drawLine(p);
  assert.equal(line.textContent, fillApproved(T.UPDATE_PASSWORD_OFFER_AT_IN, "Shop", LONG, T.VAULT_ROW_PERSONAL));
  drawnAsText(slots[0]!, "Shop", "item name");
  drawnWhole(slots[1]!, LONG, "page host");
});

test("the banner's words mark each host slot, and no other, as an address, whole: every road that draws them gets the rule", () => {
  const p = { host: LONG, username: "lee", updatesItemId: "i1", updatesItemName: LONG_SAVED, updatesItemUsername: "u".repeat(80), updatesItemHost: LONG_SAVED, vaultName: "Team", vaultShared: false, updatesPersonal: false } as PendingSave;
  const slots = saveOfferCopy(p).parts.filter((x) => x.hl);
  assert.deepEqual(slots.map((x) => x.address === true), [false, false, true, false], "name, username, saved host, vault");
  assert.equal(slots[2]!.slot?.value, LONG_SAVED);
  assert.equal(slots[2]!.text, LONG_SAVED);
});

/** The longest a host can be (DNS: 253 characters, labels of at most 63). */
const H253 = ["andvaripass", "com", "a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(37), "example"].join(".");

test("a host of the longest length a host can be is drawn whole, and the words after it are all there", () => {
  assert.equal(H253.length, 253);
  const p = { host: H253, username: "lee", updatesItemId: null, updatesItemName: null, updatesItemUsername: null, vaultName: "Personal", vaultShared: false } as PendingSave;
  const { line, slots } = drawLine(p);
  assert.equal(line.textContent, fillApproved(T.SAVE_LOGIN_OFFER_IN, H253, T.VAULT_ROW_PERSONAL));
  drawnWhole(slots[0]!, H253, "the longest host");
  const after = T.SAVE_LOGIN_OFFER_IN.slice(T.SAVE_LOGIN_OFFER_IN.indexOf("{0}") + 3).replace("{1}", T.VAULT_ROW_PERSONAL);
  assert.ok(line.textContent.endsWith(after), "the words after the host, and the vault, are all drawn");
});

test("nothing clips the banner's words: no height limit, hidden overflow, clamp or cut on its text, its slot or its boxes", () => {
  const src = readFileSync(new URL("./content-ui.ts", import.meta.url), "utf-8");
  const body = (sel: string): string => {
    const m = new RegExp(`(?:^|\\n)${sel.replace(/[.]/g, "\\.")}\\s*\\{([^}]*)\\}`).exec(src);
    return m === null ? "" : m[1]!;
  };
  // The text and the slot: none of these at all.
  for (const sel of [".banner .body", ".banner .hl", ".msg", ".banner .msg", ".banner bdi", ".addr-hold"]) {
    assert.doesNotMatch(body(sel), /max-height|(?:^|[\s;])height\s*:|overflow\s*:|line-clamp|text-overflow|ellipsis/, sel);
  }
  // The banner's own box rounds its corners with a hidden overflow; with no height limit it grows with its words, so it
  // cannot cut them.
  const banner = body(".banner");
  assert.ok(banner !== "", "the banner's own rule");
  assert.doesNotMatch(banner, /max-height|(?:^|[\s;])height\s*:|line-clamp|text-overflow/, ".banner");
});

test("the banner's style: the highlighted value has no cut, and a held pair stays on one line", () => {
  const src = readFileSync(new URL("./content-ui.ts", import.meta.url), "utf-8");
  const hl = /\.banner \.hl\s*\{([^}]*)\}/.exec(src);
  assert.ok(hl !== null, "a rule for the banner's highlighted value");
  assert.doesNotMatch(hl[1]!, /break-all|text-overflow|ellipsis|line-clamp/);
  assert.match(src, /\.addr-hold\s*\{\s*white-space:\s*nowrap;?\s*\}/, ".addr-hold holds its pair on one line");
});
