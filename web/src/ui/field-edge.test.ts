import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * A field's edge: every input, textarea and select draws its border in --field-edge, which stands
 * at 3 to 1 at least (WCAG 2, a control's boundary) against the card it sits on (--bg-raised) and
 * against its own fill (--bg-input), in both themes, each read from styles.css itself. The
 * extension's popup holds the same token at the same values (token-lockstep.test.ts).
 */
const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");

function tokenBlock(from: number): Record<string, string> {
  const open = css.indexOf("{", from);
  const close = css.indexOf("}", open);
  const map: Record<string, string> = {};
  for (const m of css.slice(open + 1, close).matchAll(/(--[\w-]+):\s*(#[0-9a-fA-F]{3,8})\s*;/g)) map[m[1]!] = m[2]!.toLowerCase();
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
  return 0.2126 * chan[0]! + 0.7152 * chan[1]! + 0.0722 * chan[2]!;
}

function ratio(a: string, b: string): number {
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

const EDGE_MIN = 3;

describe("a field's edge can be seen", () => {
  it("--field-edge is #857857 in the light theme and #80714f in the dark", () => {
    expect(light["--field-edge"]).toBe("#857857");
    expect(dark["--field-edge"]).toBe("#80714f");
  });

  for (const [theme, map] of [["dark", dark], ["light", light]] as const) {
    for (const ground of ["--bg-raised", "--bg-input"] as const) {
      it(`${theme} --field-edge ≥ ${EDGE_MIN}:1 against ${ground}`, () => {
        expect(map[ground], ground).toMatch(/^#[0-9a-f]{3,8}$/);
        expect(ratio(map["--field-edge"]!, map[ground]!)).toBeGreaterThanOrEqual(EDGE_MIN);
      });
    }
  }

  it("inputs, textareas and selects draw their border in var(--field-edge)", () => {
    const at = css.indexOf("\ninput, textarea, select {");
    expect(at).toBeGreaterThan(-1);
    const rule = css.slice(at, css.indexOf("}", at));
    expect(rule).toMatch(/border:\s*1px solid var\(--field-edge\)/);
  });
});

/**
 * A focused field draws the same ring as every press (button:focus-visible): a 2 px outline in
 * --focus, 2 px outside the field, and no 14 % halo. The ring sits on the page (--bg) or on a card
 * (--bg-raised), so it stands at 3 to 1 at least against both, in both themes.
 */
describe("a focused field draws the focus ring", () => {
  it("input, textarea and select take outline 2px solid var(--focus), offset 2px, no box-shadow halo", () => {
    const at = css.indexOf("\ninput:focus, textarea:focus, select:focus {");
    expect(at).toBeGreaterThan(-1);
    const rule = css.slice(at, css.indexOf("}", at));
    expect(rule).toMatch(/outline:\s*2px solid var\(--focus\)/);
    expect(rule).toMatch(/outline-offset:\s*2px/);
    expect(rule).toMatch(/border-color:\s*var\(--focus\)/);
    expect(rule).not.toMatch(/box-shadow/);
    expect(rule).not.toMatch(/outline:\s*none/);
    expect(css).not.toMatch(/0 0 0 3px rgba\(208,\s*169,\s*74,\s*0\.14\)/);
  });

  for (const [theme, map] of [["dark", dark], ["light", light]] as const) {
    for (const ground of ["--bg", "--bg-raised"] as const) {
      it(`${theme} --focus ≥ ${EDGE_MIN}:1 against ${ground}`, () => {
        expect(map["--focus"], "--focus").toMatch(/^#[0-9a-f]{3,8}$/);
        expect(map[ground], ground).toMatch(/^#[0-9a-f]{3,8}$/);
        expect(ratio(map["--focus"]!, map[ground]!)).toBeGreaterThanOrEqual(EDGE_MIN);
      });
    }
  }
});
