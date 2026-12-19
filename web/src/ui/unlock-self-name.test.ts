import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * Design §4.5: the server's display name is marked "(as the server names itself)" for a pin made at the Trust Gate (a
 * typed address). The sign-in and unlock cards' "Master password for … on …" line once named the server without the
 * mark (the walk's unlock cards, D and E parts). Now neither card names the server by its name: the field is labelled
 * "Master password" alone and the server stands above it by its full address (QuietLines.tsx). Where the name still
 * shows, shownName keeps the mark.
 */
const welcome = readFileSync(fileURLToPath(new URL("./Welcome.tsx", import.meta.url)), "utf8");

describe("the password label names neither the account nor the server, and §4.5's mark stays where the name still shows", () => {
  it("both master-password labels are the field's name alone; shownName still marks a typed address's name", () => {
    expect([...welcome.matchAll(/<Field label=\{MASTER_PASSWORD\}>/g)]).toHaveLength(2);
    expect(welcome).not.toContain("MASTER_PASSWORD_FOR");
    const shown = welcome.slice(welcome.indexOf("export function shownName("), welcome.indexOf("export function shownName(") + 250);
    expect(shown).toContain('return pin.root === "trust_gate" ? `${name} ${AS_THE_SERVER_NAMES_ITSELF}` : name;');
  });
});
