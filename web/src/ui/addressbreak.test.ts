// Where an address or an email may break across lines (addressbreak.ts): a line ends only after a "." or a "/", never
// just before one and never at a "-"; the parts keep every character of the value, in order. The extension keeps the same
// file byte for byte.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { type AddressPart, addressParts, addressText } from "./addressbreak";

/** The parts as one string: a hold in brackets, a break as "|". */
const drawn = (parts: readonly AddressPart[]): string => parts.map((p) => (p.kind === "break" ? "|" : p.kind === "hold" ? `[${p.text}]` : p.text)).join("");

/** The lines [parts] could be drawn on if the line ends at the breaks [at] (indexes into the breaks, in order). */
function linesBrokenAt(parts: readonly AddressPart[], at: ReadonlySet<number>): string[] {
  const lines = [""];
  let n = 0;
  for (const p of parts) {
    if (p.kind === "break") {
      if (at.has(n)) lines.push("");
      n++;
    } else lines[lines.length - 1] += p.text;
  }
  return lines;
}

describe("addressParts", () => {
  it("an origin breaks only after its slashes and dots, each dot held to the letter before it", () => {
    expect(drawn(addressParts("https://vault.andvaripass.com"))).toBe("https[://]|vaul[t.]|andvaripas[s.]|com");
  });

  it("a lookalike's first line never reads as the trusted address: at every choice of breaks, no line is https://andvaripass.com", () => {
    const parts = addressParts("https://andvaripass.com.evil.example");
    const breaks = parts.filter((p) => p.kind === "break").length;
    for (let mask = 0; mask < 1 << breaks; mask++) {
      const at = new Set([...Array(breaks).keys()].filter((k) => (mask >> k) & 1));
      const lines = linesBrokenAt(parts, at);
      expect(lines, lines.join(" / ")).not.toContain("https://andvaripass.com");
      for (const line of lines.slice(1)) expect(line.startsWith(".") || line.startsWith("/"), line).toBe(false);
    }
  });

  it("no line ends with a -: each - is held to the character after it, a run of them too", () => {
    expect(drawn(addressParts("https://andvari-pass.com"))).toBe("https[://]|andvari[-p]as[s.]|com");
    expect(drawn(addressParts("xn--bcher-kva.example"))).toBe("xn[--b]cher[-k]v[a.]|example");
    expect(drawn(addressParts("a-.b"))).toBe("a[-.]|b");
  });

  it("the second slash of :// is held, so no line ends between the two", () => {
    expect(drawn(addressParts("http://h:8443/p"))).toBe("http[://]|h:844[3/]|p");
  });

  it("an email breaks only after its dots; the @ is the browser's", () => {
    expect(drawn(addressParts("jordan.lee@example.com"))).toBe("jorda[n.]|lee@exampl[e.]|com");
  });

  it("every character of the value, in order, is kept: joined, the parts give it back", () => {
    for (const v of ["", ".", "/", "-", "--", "a", "https://vault.andvaripass.com", "http://xn--80ak6aa92e.com:8080", "a--b..c//d", "😀.x-😀"]) {
      expect(addressText(addressParts(v)), v).toBe(v);
    }
  });

  it("the extension's copy is the same file byte for byte", () => {
    const here = readFileSync(fileURLToPath(new URL("./addressbreak.ts", import.meta.url)), "utf8");
    const there = readFileSync(fileURLToPath(new URL("../../../extension/src/addressbreak.ts", import.meta.url)), "utf8");
    expect(there).toBe(here);
  });
});
