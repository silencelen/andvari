// The vault list's item tile says the item's kind by itself: a login keeps its first letter, a card draws the card
// symbol and a note the note symbol, in the tile's gold, hidden from screen readers. No row names its kind in a word;
// an item of a shared vault keeps the vault's name.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { family } from "../vault/fakesyncserver.testkit";
import { closePage } from "./dom.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

/** Material's "credit_card" and "description" symbols, drawn on a 24-unit square. */
const CARD_PATH = "M20 4H4c-1.11 0-1.99.89-1.99 2L2 18c0 1.11.89 2 2 2h16c1.11 0 2-.89 2-2V6c0-1.11-.89-2-2-2zm0 14H4v-6h16v6zm0-10H4V6h16v2z";
const NOTE_PATH = "M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z";

async function drawn(): Promise<DrawnVault> {
  const { bob } = await family();
  await bob.store.save(null, { type: "login", name: "mail", login: { username: "bob", password: "pw-m1" } });
  await bob.store.save(null, { type: "card", name: "Everyday", card: { number: "4242424242424242" } });
  await bob.store.save(null, { type: "note", name: "Wifi", notes: "under the router" });
  await bob.store.save(null, { type: "card", name: "Spare", card: { cardholderName: "B" } });
  await bob.store.save(null, { type: "login", name: "bare", login: { password: "pw-b1" } });
  return drawVault(bob);
}

const rowOf = (screen: DrawnVault, name: string): HTMLElement => {
  const row = [...screen.page.querySelectorAll("button.item")].find((b) => b.querySelector(".name")?.textContent === name);
  expect(row, `${name}: ${screen.text()}`).toBeDefined();
  return row as HTMLElement;
};
const tileOf = (screen: DrawnVault, name: string): HTMLElement => rowOf(screen, name).querySelector(".glyph") as HTMLElement;

describe("the item tile shows the kind", () => {
  it("a login keeps its first letter, upper-cased, and draws no symbol", async () => {
    const screen = await drawn();
    const tile = tileOf(screen, "mail");
    expect(tile.textContent).toBe("M");
    expect(tile.querySelector("svg")).toBeNull();
  }, 120_000);

  it("a card draws the card symbol at 0.40 of the 38 px tile, in the tile's colour", async () => {
    const screen = await drawn();
    const svg = tileOf(screen, "Everyday").querySelector("svg");
    expect(svg).not.toBeNull();
    expect(svg!.querySelector("path")?.getAttribute("d")).toBe(CARD_PATH);
    expect(Number(svg!.getAttribute("width"))).toBeCloseTo(38 * 0.4, 5);
    expect(Number(svg!.getAttribute("height"))).toBeCloseTo(38 * 0.4, 5);
    expect(svg!.getAttribute("fill")).toBe("currentColor");
    expect(tileOf(screen, "Everyday").textContent).toBe("");
  }, 120_000);

  it("a note draws the note symbol at 0.42 of the 38 px tile, in the tile's colour", async () => {
    const screen = await drawn();
    const svg = tileOf(screen, "Wifi").querySelector("svg");
    expect(svg).not.toBeNull();
    expect(svg!.querySelector("path")?.getAttribute("d")).toBe(NOTE_PATH);
    expect(Number(svg!.getAttribute("width"))).toBeCloseTo(38 * 0.42, 5);
    expect(svg!.getAttribute("fill")).toBe("currentColor");
    expect(tileOf(screen, "Wifi").textContent).toBe("");
  }, 120_000);

  it("screen readers skip the tile and read the row's name", async () => {
    const screen = await drawn();
    for (const name of ["mail", "Everyday", "Wifi", "bank"]) {
      expect(tileOf(screen, name).getAttribute("aria-hidden"), name).toBe("true");
      expect(rowOf(screen, name).querySelector(".name")?.textContent).toBe(name);
    }
  }, 120_000);
});

describe("no row names its kind in a word", () => {
  it("no tag of any row says login, note or card; the shared vault's name stays", async () => {
    const screen = await drawn();
    const tags = [...screen.page.querySelectorAll("button.item .tag")].map((t) => (t.textContent ?? "").trim().toLowerCase());
    expect(tags.filter((t) => t === "login" || t === "note" || t === "card")).toEqual([]);
    const shared = [...rowOf(screen, "bank").querySelectorAll(".tag")].map((t) => t.textContent);
    expect(shared).toEqual(["Family"]);
    for (const name of ["mail", "Everyday", "Wifi"]) expect(rowOf(screen, name).querySelectorAll(".tag").length, name).toBe(0);
  }, 120_000);

  it("a row with nothing of its own to say under its name draws no second line, never its kind", async () => {
    const screen = await drawn();
    for (const name of ["Wifi", "Spare", "bare"]) expect(rowOf(screen, name).querySelector(".sub"), name).toBeNull();
    const subs = [...screen.page.querySelectorAll("button.item .sub")].map((s) => (s.textContent ?? "").trim().toLowerCase());
    expect(subs.filter((t) => t === "login" || t === "card" || t === "secure note" || t === "note")).toEqual([]);
  }, 120_000);

  it("every other second line stays: the user name, the card's brand and last four", async () => {
    const screen = await drawn();
    expect(rowOf(screen, "mail").querySelector(".sub")?.textContent).toBe("bob");
    expect(rowOf(screen, "Everyday").querySelector(".sub")?.textContent).toBe("Visa ••4242");
    expect(rowOf(screen, "bank").querySelector(".sub")?.textContent).toBe("a");
  }, 120_000);
});

describe("the shared vault's chip shows the name as typed", () => {
  const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");
  const rule = (selector: string): string => {
    const at = css.indexOf(`${selector} {`);
    expect(at, `no rule ${selector}`).toBeGreaterThan(-1);
    return css.slice(at, css.indexOf("}", at));
  };

  it("a mixed-case vault name keeps its own capitals, and the chip keeps its border and size", async () => {
    const screen = await drawn();
    const chip = rowOf(screen, "bank").querySelector(".tag") as HTMLElement;
    expect(chip.textContent).toBe("Family");
    expect(chip.classList.contains("vault-name")).toBe(true);
    expect(rule(".item .tag.vault-name")).toMatch(/text-transform: none/);
    const tag = rule(".item .tag");
    expect(tag).toMatch(/font-size: 10px/);
    expect(tag).toMatch(/border: 1px solid var\(--edge\)/);
  }, 120_000);
});
