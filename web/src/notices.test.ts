// The open-source notices file (assets/notices/NOTICES.txt, made by scripts/gen-notices.py) lists
// every package the web vault ships: each entry of package-lock.json that is not a development
// dependency must have its own line, with the version the lock pins, in the web vault's section.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

const read = (f: string): string => readFileSync(fileURLToPath(new URL(f, import.meta.url)), "utf-8");

function section(notices: string, title: string): string[] {
  const lines = notices.split("\n");
  const start = lines.indexOf(`== ${title} ==`);
  expect(start, `no section ${title}`).toBeGreaterThanOrEqual(0);
  const out: string[] = [];
  for (const line of lines.slice(start + 1)) {
    if (line.startsWith("== ")) break;
    out.push(line);
  }
  return out;
}

describe("open-source notices", () => {
  it("lists every production package of the web vault's lock", () => {
    const lock = JSON.parse(read("../package-lock.json")) as {
      packages: Record<string, { version?: string; dev?: boolean; link?: boolean; name?: string }>;
    };
    const listed = section(read("../../assets/notices/NOTICES.txt"), "Web vault");
    const shipped = Object.entries(lock.packages).filter(([key, e]) => key !== "" && !e.dev && !e.link);
    expect(shipped.length).toBeGreaterThan(0);
    for (const [key, e] of shipped) {
      const name = e.name ?? key.slice(key.lastIndexOf("node_modules/") + "node_modules/".length);
      const id = `${name}@${e.version}  `;
      expect(listed.some((line) => line.startsWith(id)), `${name}@${e.version} is missing from the notices file`).toBe(true);
    }
  });
});
