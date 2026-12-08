import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { uncheckedTileTone } from "./Health";

const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const healthTsx = readFileSync(here("./Health.tsx"), "utf8");
const css = readFileSync(here("./styles.css"), "utf8");

describe("Health tiles: a count that is no fault is quiet", () => {
  it("logins not yet checked carry no bad tone above nought, and are good at nought", () => {
    for (const n of [1, 2, 40]) expect(uncheckedTileTone(n)).toBeUndefined();
    expect(uncheckedTileTone(0)).toBe("good");
  });

  it("the Unchecked tile takes its tone from that rule", () => {
    expect(healthTsx).toContain('<Tile label="Unchecked" value={String(staleSummary.unchecked)} tone={uncheckedTileTone(staleSummary.unchecked)} />');
    expect(healthTsx).not.toMatch(/label="Unchecked"[^\n]*"bad"/);
  });
});

describe("Health duplicates: a shared vault's name as the person typed it", () => {
  it("the chip is the vault-name chip, with no forced capitals", () => {
    expect(healthTsx).toContain('<span className="tag vault-name" style={{ color: "var(--gold-text)" }}>{vaultLabel(m.vaultId)}</span>');
    expect(css).toMatch(/\.dupe-member \.tag\.vault-name \{ text-transform: none; \}/);
  });
});
