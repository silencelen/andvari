import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { KitCard } from "./KitCard";

/**
 * The web's other address lines, drawn by the address rule (QuietLines.tsx Address, addressbreak.ts): the recovery kit's
 * email and origin, and an item's saved website addresses. Neither is ever cut, and a line never ends just before a
 * "." or a "/" or just after a "-", whatever the width: a look-alike's first line never reads as a trusted address.
 */

const LOOKALIKE = "https://andvaripass.com.evil.example";
const HELD_LOOKALIKE =
  'https<span class="addr-hold">://</span><wbr/>andvaripas<span class="addr-hold">s.</span><wbr/>co<span class="addr-hold">m.</span><wbr/>evi<span class="addr-hold">l.</span><wbr/>example';
const src = (p: string): string => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf8");

beforeAll(async () => {
  await initSodium();
});

describe("the recovery kit document", () => {
  it("draws the email and the server's origin by the address rule", () => {
    const html = renderToStaticMarkup(
      createElement(KitCard, {
        secret: new Uint8Array(32).fill(7),
        email: "jordan.lee@my-vault.example",
        pin: { name: "", origin: LOOKALIKE, root: "baked", instanceId: "i" } as never,
        accountId: "a",
        nowMs: Date.UTC(2026, 0, 2),
        onConfirmed: () => {},
        onTimeout: () => {},
      }),
    );
    expect(html, "the origin, each dot held to the letter before it, a break only after a / or a .").toContain(` (${HELD_LOOKALIKE})`);
    expect(html, "the email: the dots held, the hyphen held to the letter after it").toContain(
      'jorda<span class="addr-hold">n.</span><wbr/>lee@my<span class="addr-hold">-v</span>aul<span class="addr-hold">t.</span><wbr/>example',
    );
    expect(html, "never cut").not.toContain("…");
  });
});

describe("an item's saved website addresses", () => {
  it("are drawn by the address rule, as a link and as inert text alike", () => {
    const vault = src("./Vault.tsx");
    expect(vault).toContain('<a className="link site-uri" href={href} target="_blank" rel="noreferrer" onClick={onUsed}><Address value={uri} /> ↗</a>');
    expect(vault).toContain('<span className="site-uri"><Address value={uri} /></span>');
  });
});

describe("the stylesheet", () => {
  it("lets these lines break only where the parts allow: no break-all, no cut", () => {
    const css = src("./styles.css");
    const body = (sel: string): string => {
      const at = css.indexOf(`${sel} {`);
      expect(at, sel).toBeGreaterThan(-1);
      return css.slice(at, css.indexOf("}", at));
    };
    for (const sel of [".secret-row .site-uri", ".kit-document"]) expect(body(sel), sel).not.toMatch(/break-all|text-overflow|ellipsis|line-clamp/);
    expect(body(".addr-hold")).toContain("white-space: nowrap;");
  });
});
