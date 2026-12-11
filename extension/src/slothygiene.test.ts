// node --test. Text another person wrote (a login's name, a username, a vault's name, the page's host) fills a slot
// of the save banner or of the toast after a save. Such text cannot reshape the sentence around it: direction controls
// and other unseen format characters are taken out, the slot is drawn inside an isolate, and it is cut at 60
// characters with an ellipsis, so the true clause after it always stands whole and last.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as T from "./copy.ts";
import * as S from "./saveoffer.ts";

const ch = (...codes: number[]): string => String.fromCharCode(...codes);
const RLO = ch(0x202e);
const fill = (t: string, ...v: string[]) => String(t).replace(/\{(\d+)\}/g, (_, i: string) => v[Number(i)]!);
const banner = (p: any): string => S.saveOfferCopy(p).parts.map((x) => x.text).join("");
const slotsOf = (parts: any[]): any[] => parts.filter((x) => x.hl === true);
const toastParts = (r: any): any[] => (S as Record<string, any>).savedToastParts?.(r) ?? [];

/** An update offer for a login named [name] with username [user] in the shared vault [vault]. */
const sharedUpdate = (name: string, user: string | null = "neo", vault = "Team"): any => ({
  host: "shop.example",
  username: user ?? "",
  updatesItemId: "item-1",
  updatesItemName: name,
  updatesItemUsername: user,
  vaultName: vault,
  vaultShared: false,
  updatesPersonal: false,
});
const CLAUSE = (vault: string) => `in the shared vault “${vault}”?`;

test("slotText is the one helper: unseen characters out, then cut at 60 with an ellipsis", () => {
  const slotText = (S as Record<string, any>).slotText;
  assert.equal(typeof slotText, "function", "saveoffer.ts exports slotText");
  const unseen = [0x202a, 0x202b, 0x202c, 0x202d, 0x202e, 0x2066, 0x2067, 0x2068, 0x2069, 0x200b, 0x200c, 0x200d, 0x200e, 0x200f, 0x2060, 0xfeff, 0x00ad];
  assert.equal(slotText("a" + ch(...unseen) + "b"), "ab");
  assert.equal(slotText("x".repeat(60)), "x".repeat(60), "60 characters stand whole");
  assert.equal(slotText("x".repeat(61)), "x".repeat(60) + "…");
  assert.equal(slotText(ch(0x200b).repeat(10) + "y".repeat(60)), "y".repeat(60), "counted after the unseen ones are out");
});

test("banner: a login's name starting with a right-to-left override cannot mirror the true clause", () => {
  const p = sharedUpdate(RLO + "shop");
  const text = banner(p);
  assert.ok(!text.includes(RLO), "no override reaches the banner");
  assert.equal(text, fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED, "shop", "neo", "shop.example", "Team"));
  assert.ok(text.endsWith(CLAUSE("Team")), "the true clause stands whole and last");
});

test("banner: zero-width and other unseen characters in a login's name are taken out", () => {
  const text = banner(sharedUpdate("sh" + ch(0x200b) + "o" + ch(0x200d, 0xfeff) + "p" + ch(0x00ad, 0x2060, 0x2066)));
  assert.equal(text, fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED, "shop", "neo", "shop.example", "Team"));
});

test("banner: a login's name of 300 characters is cut to 60 and an ellipsis; the true clause stays whole and last", () => {
  const p = sharedUpdate("n".repeat(300));
  const text = banner(p);
  assert.equal(text, fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED, "n".repeat(60) + "…", "neo", "shop.example", "Team"));
  assert.ok(text.endsWith(CLAUSE("Team")));
});

test("banner: a name holding the personal vault's words cannot stand in for the true clause; each slot is isolated", () => {
  const sly = `x in “${T.VAULT_ROW_PERSONAL}”`;
  const copy = S.saveOfferCopy(sharedUpdate(sly));
  const text = copy.parts.map((x) => x.text).join("");
  assert.ok(text.endsWith(CLAUSE("Team")), "the true shared clause stands whole and last");
  const slots = slotsOf(copy.parts);
  assert.equal(slots.length, 4, "name, username, vault");
  assert.deepEqual(
    slots.map((x) => x.slot),
    [
      { open: "", value: sly, close: "" },
      { open: "", value: "neo", close: "" },
      { open: "", value: "shop.example", close: "" },
      { open: "“", value: "Team", close: "”" },
    ],
    "every slot carries its value apart from the quotation marks, to be drawn inside an isolate",
  );
});

test("banner: a username and a shared vault's name are cleaned and cut too", () => {
  const text = banner(sharedUpdate("shop", RLO + "neo" + ch(0x200f), RLO + "Te" + ch(0x2067) + "am"));
  assert.equal(text, fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED, "shop", "neo", "shop.example", "Team"));
  const long = banner(sharedUpdate("shop", "u".repeat(300), "v".repeat(300)));
  assert.equal(long, fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED, "shop", "u".repeat(60) + "…", "shop.example", "v".repeat(60) + "…"));
});

test("banner: the page's host is cleaned and isolated as a slot", () => {
  const p = { host: RLO + "shop.example", username: "me", updatesItemId: null, updatesItemName: null, updatesItemUsername: null, vaultName: "Team", vaultShared: true };
  const copy = S.saveOfferCopy(p as any);
  assert.equal(copy.parts.map((x) => x.text).join(""), fill(T.SAVE_LOGIN_OFFER_IN_SHARED, "shop.example", "Team"));
  assert.equal((slotsOf(copy.parts)[0] as any).slot?.value, "shop.example");
});

test("toast: a shared vault's name with a right-to-left override is cleaned, and the slot is isolated", () => {
  const r = { savedShared: true, savedIn: RLO + "Team" };
  assert.equal(S.savedToast(r), fill(T.SAVED_IN_SHARED, "Team"));
  const slots = slotsOf(toastParts(r));
  assert.deepEqual(slots.map((x) => x.slot), [{ open: "“", value: "Team", close: "”" }]);
  const also = { savedShared: false, alsoMaybeIn: { shared: true, name: "w".repeat(300) + RLO } };
  assert.equal(S.savedToast(also), `${fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL)} ${fill(T.SAVED_ALSO_MAYBE_IN_SHARED, "w".repeat(60) + "…")}`);
  assert.equal(toastParts(also).map((x: any) => x.text).join(""), S.savedToast(also), "the toast's parts read as its line");
});

test("the page draws every slot of the banner, the card banner and the toast inside a bdi, as text", () => {
  const ui = readFileSync(new URL("./content-ui.ts", import.meta.url), "utf-8");
  assert.ok(ui.includes('document.createElement("bdi")'), "a bdi element isolates the slot");
  assert.ok(!/innerHTML/.test(ui.slice(ui.indexOf("function appendParts("), ui.indexOf("function appendParts(") + 800)), "text only");
  const uses = ui.split("appendParts(").length - 1;
  assert.ok(uses >= 5, `one renderer for the banner, the card banner, the result line and the toast (${uses})`);
  assert.ok(!ui.includes('msg.append(p.hl ? span("hl", p.text) : p.text)'), "no slot drawn as a bare span");
  const content = readFileSync(new URL("./content.ts", import.meta.url), "utf-8");
  assert.ok(content.includes("savedToastParts(msg)"), "the toast after a save is drawn from its parts");
});
