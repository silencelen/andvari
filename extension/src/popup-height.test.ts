import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const desktop = read("../popup.css");
const safari = read("../popup.safari.css");

// The two selectors that match the popup body in these sheets: :has() contributes its argument's specificity.
function bodyLimit(...sheets: string[]): string | undefined {
  let winner: { value: string; specificity: number; important: boolean } | undefined;
  for (const sheet of sheets) {
    const text = sheet.replace(/\/\*[\s\S]*?\*\//g, "");
    for (const rule of text.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
      for (const selector of rule[1]!.split(",")) {
        const name = selector.trim().replace(/\s+/g, " ");
        const specificity = name === "body" ? 0 : name === "body:has(> .pop-head)" ? 1 : -1;
        if (specificity < 0) continue;
        for (const declaration of rule[2]!.split(";")) {
          const match = /^\s*max-height\s*:\s*(.*?)\s*(!important)?\s*$/.exec(declaration);
          if (!match) continue;
          const important = !!match[2];
          if (!winner || Number(important) > Number(winner.important) ||
              (important === winner.important && specificity >= winner.specificity)) {
            winner = { value: match[1]!, specificity, important };
          }
        }
      }
    }
  }
  return winner?.value;
}

test("the popup height limit follows specificity and source order", () => {
  assert.equal(bodyLimit("body:has(> .pop-head) { max-height: 600px }", "body { max-height: none }"), "600px");
  assert.equal(bodyLimit("body:has(> .pop-head) { max-height: 600px }", "body:has(> .pop-head) { max-height: none }"), "none");
});

test("desktop keeps its content-sized column, capped by both 600px and the viewport", () => {
  assert.equal(bodyLimit(desktop), "min(600px, 100vh)");
  assert.match(desktop, /body:has\(> \.pop-head\) \{ display: flex; flex-direction: column; max-height: 600px; \}/);
  assert.match(desktop, /body:has\(> \.pop-head\) > \.pop-scroll \{ flex: 0 1 auto; min-height: 0; overflow-y: auto; \}/);
});

test("Safari removes the desktop cap from the full-height popup sheet", () => {
  assert.equal(bodyLimit(desktop, safari), "none");
  assert.match(safari, /height:\s*100dvh/);
  assert.match(safari, /body:has\(> \.pop-head\) > \.pop-scroll\s*\{[^}]*flex:\s*1 1 auto;[^}]*overflow-y:\s*auto;/);
});
