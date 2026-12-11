// node --test. A field's edge: every popup input draws its border in --field-edge, which stands at
// 3 to 1 at least (WCAG 2, a control's boundary) against the card it sits on (--bg-raised) and
// against its own fill (--bg-input), in both themes, each read from popup.css itself. The web
// vault holds the same token at the same values (web/src/ui/token-lockstep.test.ts).
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";

const css = readFileSync(fileURLToPath(new URL("../popup.css", import.meta.url)), "utf-8");

function tokenBlock(from: number): Record<string, string> {
  const open = css.indexOf("{", from);
  const close = css.indexOf("}", open);
  const map: Record<string, string> = {};
  for (const m of css.slice(open + 1, close).matchAll(/(--[\w-]+):\s*(#[0-9a-fA-F]{3,8})\s*;/g)) map[m[1]] = m[2].toLowerCase();
  return map;
}

const dark = tokenBlock(css.indexOf(":root"));
const light = tokenBlock(css.indexOf(":root", css.indexOf("prefers-color-scheme: light")));

function luminance(hex: string): number {
  let h = hex.replace("#", "");
  if (h.length === 3) h = h.split("").map((c) => c + c).join("");
  const chan = [0, 2, 4].map((i) => {
    const c = parseInt(h.slice(i, i + 2), 16) / 255;
    return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  });
  return 0.2126 * chan[0] + 0.7152 * chan[1] + 0.0722 * chan[2];
}

function ratio(a: string, b: string): number {
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

const EDGE_MIN = 3;

test("--field-edge is #857857 in the light theme and #80714f in the dark", () => {
  assert.equal(light["--field-edge"], "#857857");
  assert.equal(dark["--field-edge"], "#80714f");
});

for (const [theme, map] of [
  ["dark", dark],
  ["light", light],
] as const) {
  for (const ground of ["--bg-raised", "--bg-input"] as const) {
    test(`${theme} --field-edge stands at ${EDGE_MIN} to 1 at least against ${ground}`, () => {
      assert.match(map[ground] ?? "", /^#[0-9a-f]{3,8}$/, ground);
      assert.ok(map["--field-edge"], "--field-edge");
      const r = ratio(map["--field-edge"], map[ground]);
      assert.ok(r >= EDGE_MIN, `--field-edge against ${ground} = ${r.toFixed(2)} (< ${EDGE_MIN})`);
    });
  }
}

test("popup inputs draw their border in var(--field-edge)", () => {
  const at = css.indexOf("\ninput {");
  assert.ok(at > -1, "input rule not found");
  const rule = css.slice(at, css.indexOf("}", at));
  assert.match(rule, /border:\s*1px solid var\(--field-edge\)/);
});

// A focused field draws the same ring as every press (button:focus-visible): a 2 px outline in
// --focus, 2 px outside the field, and no 14 % halo. The ring sits on the page (--bg) or on a card
// (--bg-raised), so it stands at 3 to 1 at least against both, in both themes.
test("input, textarea and select take outline 2px solid var(--focus), offset 2px, no box-shadow halo", () => {
  const at = css.indexOf("\ninput:focus, textarea:focus, select:focus {");
  assert.ok(at > -1, "focus rule not found");
  const rule = css.slice(at, css.indexOf("}", at));
  assert.match(rule, /outline:\s*2px solid var\(--focus\)/);
  assert.match(rule, /outline-offset:\s*2px/);
  assert.match(rule, /border-color:\s*var\(--focus\)/);
  assert.doesNotMatch(rule, /box-shadow/);
  assert.doesNotMatch(rule, /outline:\s*none/);
  assert.doesNotMatch(css, /0 0 0 3px rgba\(208,\s*169,\s*74,\s*0\.14\)/);
});

for (const [theme, map] of [
  ["dark", dark],
  ["light", light],
] as const) {
  for (const ground of ["--bg", "--bg-raised"] as const) {
    test(`${theme} --focus stands at ${EDGE_MIN} to 1 at least against ${ground}`, () => {
      assert.match(map["--focus"] ?? "", /^#[0-9a-f]{3,8}$/, "--focus");
      assert.match(map[ground] ?? "", /^#[0-9a-f]{3,8}$/, ground);
      const r = ratio(map["--focus"], map[ground]);
      assert.ok(r >= EDGE_MIN, `--focus against ${ground} = ${r.toFixed(2)} (< ${EDGE_MIN})`);
    });
  }
}
