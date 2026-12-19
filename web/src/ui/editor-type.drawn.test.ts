// The item editor's type: every field at one size, in the monospace only where a person reads characters one by one
// (the password, the one-time code setup key, the card number, the expiry and the security code); the name, username,
// website, cardholder, postal code and notes in the sans.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { Editor } from "./Vault";

const noop = (): void => {};
const login: ItemDoc = { type: "login", name: "", login: { username: "", password: "" } };
const card: ItemDoc = { type: "card", name: "", card: {} };

let screen: Drawn | null = null;
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

/** The fields (input, textarea, select) of the editor's one block whose label begins with [words]. */
function fieldsUnder(form: Element, words: string): Element[] {
  const blocks = [...form.querySelectorAll(".field")].filter((b) => (b.querySelector("label")?.textContent ?? "").trim().startsWith(words));
  expect(blocks.length, `one block is labelled "${words}"`).toBe(1);
  const fields = [...blocks[0]!.querySelectorAll("input, textarea, select")].filter((f) => (f as HTMLInputElement).type !== "file");
  expect(fields.length, `"${words}" has a field`).toBeGreaterThan(0);
  return fields;
}

function expectFaces(form: Element, mono: string[], sans: string[]): void {
  for (const words of mono) for (const f of fieldsUnder(form, words)) expect(f.classList.contains("mono"), `${words}: monospace`).toBe(true);
  for (const words of sans) for (const f of fieldsUnder(form, words)) expect(f.classList.contains("mono"), `${words}: sans`).toBe(false);
}

async function drawnEditor(initial: ItemDoc): Promise<Element> {
  screen = await draw(createElement(Editor, { initial, policy: null, ownsTarget: () => true, onSave: async () => {}, onCancel: noop }));
  const form = screen.page.querySelector("form.item-editor");
  expect(form, "the editor's form carries item-editor").not.toBeNull();
  return form!;
}

describe("the editor's faces", () => {
  it("a login: the password and the setup key in the monospace; the name, username, website and notes in the sans", async () => {
    const form = await drawnEditor(login);
    expectFaces(form, ["Password", "One-time code setup key"], ["Name", "Username", "Website", "Notes"]);
  });

  it("every label of a login's editor is a small-caps caption, the setup key's too; its hint is the empty field's placeholder", async () => {
    const form = await drawnEditor(login);
    expect([...form.querySelectorAll(".field > label.prompt")].map((l) => l.textContent), "no sentence-style label").toEqual([]);
    const [key] = fieldsUnder(form, "One-time code setup key");
    expect(form.querySelector(`label[for="${key!.id}"]`)?.textContent).toBe("One-time code setup key");
    expect((key as HTMLInputElement).value).toBe("");
    expect(key!.getAttribute("placeholder")).toBe("otpauth:// link or text (optional)");
  });

  it("a card: the number, the expiry and the security code in the monospace; the name, cardholder, postal code and notes in the sans", async () => {
    const form = await drawnEditor(card);
    expect(fieldsUnder(form, "Expiry"), "the expiry's month and year").toHaveLength(2);
    expectFaces(form, ["Card number", "Expiry", "Security code"], ["Name", "Cardholder name", "Billing ZIP", "Notes"]);
  });
});

describe("the editor's size", () => {
  const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
  /** How deep in blocks the text at [at] stands (0: the top level). */
  const depthAt = (at: number): number => {
    let d = 0;
    for (const c of css.slice(0, at)) d += c === "{" ? 1 : c === "}" ? -1 : 0;
    return d;
  };
  const SIZE = ".item-editor :is(input, textarea, select) { font-size: 16px; }";
  const MONO_SELECT = ".item-editor select.mono { font-family: var(--mono); }";

  it("every field of the editor is 16 px, at every width, after the monospace's own smaller size so it wins", () => {
    const at = css.indexOf(SIZE);
    expect(at, SIZE).toBeGreaterThan(-1);
    expect(depthAt(at), "inside no media block").toBe(0);
    const mono = css.indexOf("input.mono, textarea.mono {");
    expect(mono).toBeGreaterThan(-1);
    expect(at, "after the 13 px monospace rule, of equal weight").toBeGreaterThan(mono);
  });

  it("the expiry's selects take the monospace", () => {
    const at = css.indexOf(MONO_SELECT);
    expect(at, MONO_SELECT).toBeGreaterThan(-1);
    expect(depthAt(at)).toBe(0);
  });

  it("a kept field's mask is drawn at the field's size, so it sits where typed text would", () => {
    const at = css.indexOf(".kept-mask {");
    expect(at).toBeGreaterThan(-1);
    const rule = css.slice(at, css.indexOf("}", at));
    expect(rule).toMatch(/font-family: var\(--mono\); font-size: 16px;/);
  });

  it("no other rule names the editor", () => {
    expect(css.split(".item-editor").length - 1).toBe(2);
  });
});
