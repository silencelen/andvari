// The open-source notices file (assets/notices/NOTICES.txt, made by scripts/gen-notices.py) lists
// every package the extension ships: each entry of package-lock.json that is not a development
// dependency must have its own line, with the version the lock pins, in the extension's section.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const read = (f: string): string => readFileSync(new URL(f, import.meta.url), "utf-8");

function section(notices: string, title: string): string[] {
  const lines = notices.split("\n");
  const start = lines.indexOf(`== ${title} ==`);
  assert.ok(start >= 0, `no section ${title}`);
  const out: string[] = [];
  for (const line of lines.slice(start + 1)) {
    if (line.startsWith("== ")) break;
    out.push(line);
  }
  return out;
}

function assertListsEveryShippedPackage(title: string): void {
  const lock = JSON.parse(read("../package-lock.json")) as {
    packages: Record<string, { version?: string; dev?: boolean; link?: boolean; name?: string }>;
  };
  const listed = section(read("../../assets/notices/NOTICES.txt"), title);
  const shipped = Object.entries(lock.packages).filter(([key, e]) => key !== "" && !e.dev && !e.link);
  assert.ok(shipped.length > 0);
  for (const [key, e] of shipped) {
    const name = e.name ?? key.slice(key.lastIndexOf("node_modules/") + "node_modules/".length);
    const id = `${name}@${e.version}  `;
    assert.ok(listed.some((line) => line.startsWith(id)), `${name}@${e.version} is missing from the ${title} section`);
  }
}

test("every production package of the extension's lock is in the notices file", () => {
  assertListsEveryShippedPackage("Browser extension");
});

// The iPhone app carries the Safari build of the extension inside it, so its section names the
// extension's packages too.
test("the iPhone app's section names every production package of the extension", () => {
  assertListsEveryShippedPackage("iPhone app");
});
