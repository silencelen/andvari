import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const css = readFileSync(fileURLToPath(new URL("../popup.css", import.meta.url)), "utf8");

function block(source: string, marker: string): string {
  const start = source.indexOf(marker);
  assert.ok(start >= 0, `missing ${marker}`);
  const open = source.indexOf("{", start);
  let depth = 0;
  for (let i = open; i < source.length; i++) {
    if (source[i] === "{") depth++;
    if (source[i] === "}" && --depth === 0) return source.slice(open + 1, i);
  }
  throw new Error(`unbalanced ${marker}`);
}

function color(source: string, selector: string): string | undefined {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const body = new RegExp(`(?:^|\\n)\\s*${escaped}\\s*\\{([^}]*)\\}`).exec(source)?.[1];
  return /(?:^|;)\s*color:\s*([^;]+);/.exec(body ?? "")?.[1]?.trim();
}

function resolve(value: string, tokens: string): string {
  const name = /^var\((--[\w-]+)\)$/.exec(value)?.[1];
  if (!name) return value;
  const hex = new RegExp(`${name}:\\s*(#[0-9a-fA-F]{6})\\s*;`).exec(tokens)?.[1];
  assert.ok(hex, `missing ${name}`);
  return hex;
}

function luminance(hex: string): number {
  assert.match(hex, /^#[0-9a-fA-F]{6}$/);
  const [r, g, b] = [1, 3, 5].map((i) => {
    const c = parseInt(hex.slice(i, i + 2), 16) / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r! + 0.7152 * g! + 0.0722 * b!;
}

function contrast(fg: string, bg: string): number {
  const a = luminance(fg);
  const b = luminance(bg);
  return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

const autoLight = block(css, "@media (prefers-color-scheme: light)");
const forcedLight = block(css, ':root[data-theme="light"]');

for (const [id, base, background] of [
  ["#qu-offer-dismiss", ".link.dim", "#ebe2cf"],
  ["#autofill-grant", ".host-grant-cta", "#e7ddc6"],
] as const) {
  for (const [theme, source, selector, tokens] of [
    ["system light", autoLight, `:root:not([data-theme]) ${id}`, autoLight],
    ["chosen light", css, `:root[data-theme="light"] ${id}`, forcedLight],
  ] as const) {
    test(`${theme}: ${id} reaches 4.5:1 on its tint`, () => {
      const value = color(source, selector) ?? color(css, base);
      assert.ok(value, `missing color for ${id}`);
      const ratio = contrast(resolve(value, tokens), background);
      assert.ok(ratio >= 4.5, `${id}: ${ratio.toFixed(2)}:1 < 4.5:1`);
    });
  }
}
