import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * The vault toolbar's three icon buttons (Import, Export, Trash) show their word beside the icon from 1024 px wide;
 * narrower, the icon alone, with the word as the tooltip and the spoken name (under 560 px they are in the "⋯" menu).
 * The word is the button's own name, so a screen reader hears it once. The health page is called "Password health".
 */

const src = (p: string): string => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf8");
const vault = src("./Vault.tsx");
const css = src("./styles.css").replace(/\/\*[\s\S]*?\*\//g, "");

/** The text from [start] to the end of the element or block that [end] closes. */
function between(text: string, start: string, end: string): string {
  const at = text.indexOf(start);
  expect(at, start).toBeGreaterThan(-1);
  const to = text.indexOf(end, at);
  expect(to, end).toBeGreaterThan(at);
  return text.slice(at, to + end.length);
}

describe("the toolbar's icon buttons carry their word", () => {
  it("Import: the word inside the button whose name and tooltip it is", () => {
    const button = between(vault, '<button type="button" className="ghost" aria-label="Import" title="Import"', "</button>");
    expect(button).toContain('<span className="tool-word">Import</span>');
  });

  it("Export: the word in the menu's trigger, beside its icon, under the trigger's name and tooltip", () => {
    const menu = between(vault, "function ExportMenu(", "\n}\n");
    expect(menu).toContain('label="Export"');
    const trigger = between(menu, "trigger={", "</>");
    expect(trigger).toMatch(/<\/svg>\s*<span className="tool-word">Export<\/span>/);
  });

  it("Trash: the word inside the button whose name and tooltip it is", () => {
    const button = between(vault, 'aria-label="Trash"', "</button>");
    expect(button).toContain('title="Trash"');
    expect(button).toContain('<span className="tool-word">Trash</span>');
  });

  it("each word appears once in the toolbar's source, and nothing else carries the class", () => {
    expect(vault.match(/className="tool-word"/g)?.length).toBe(3);
  });
});

describe("the words show from 1024 px wide only", () => {
  it("narrower than 1024 px the word is not drawn: the hiding rule stands at the top level, inside no media block", () => {
    const at = css.indexOf(".toolbar .tool-word { display: none; }");
    expect(at).toBeGreaterThan(-1);
    let depth = 0;
    for (const c of css.slice(0, at)) depth += c === "{" ? 1 : c === "}" ? -1 : 0;
    expect(depth, "outside every block").toBe(0);
    expect(css.indexOf(".toolbar .tool-word { display: none; }", at + 1), "and only once").toBe(-1);
  });

  it("from 1024 px the word is drawn beside its icon", () => {
    const wide = css.slice(css.indexOf("@media (min-width: 1024px)"));
    const rule = between(wide, ".toolbar .tool-word {", "}");
    expect(rule).toMatch(/display: inline;/);
    expect(rule).toMatch(/margin-left: 6px;/);
  });
});

describe("in the list pane (1024 px and wider) the toolbar stands in rows: the search with + New, then the three words", () => {
  const wide = (): string => css.slice(css.indexOf("@media (min-width: 1024px)"));
  it("the search takes what + New leaves of the first row", () => {
    expect(between(wide(), ".pane-list .toolbar > input {", "}")).toMatch(/flex: 1 1 0; min-width: 0;/);
  });
  it("an empty item as wide as the row ends the first row; Import, Export and Trash follow it, on the second", () => {
    const brk = between(wide(), ".pane-list .toolbar::after {", "}");
    expect(brk).toMatch(/content: "";/);
    expect(brk).toMatch(/flex: 0 0 100%;/);
    expect(brk).toMatch(/order: 1;/);
    const second = between(
      wide(),
      '.pane-list .toolbar > button[aria-label="Import"],\n  .pane-list .toolbar > .menu-wrap:has(> button[aria-label="Export"]),\n  .pane-list .toolbar > button[aria-label="Trash"] {',
      "}",
    );
    expect(second).toMatch(/order: 2;/);
    expect(second, "the gap between the rows is the second row's own").toMatch(/margin-top: 10px;/);
    expect(between(wide(), ".pane-list .toolbar {", "}"), "no gap for the empty item's line").toMatch(/row-gap: 0;/);
  });
});

describe("the health page's name", () => {
  it("the nav and the page title say Password health", () => {
    expect(vault).toContain('health: "Password health",');
    expect(src("./Health.tsx")).toContain('title="Password health"');
    expect(vault).not.toContain('"Vault health"');
  });
});
