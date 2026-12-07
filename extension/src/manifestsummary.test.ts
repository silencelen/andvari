// node --test. The three builds say one thing in their store summary: the Safari build's summary (shown in the
// iPhone's Safari settings) is the same line as the Chrome and Firefox builds'.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const SUMMARY = "Fill and save passwords from your andvari vault. Free and open source, with our server or your own.";

function description(file: string): unknown {
  return JSON.parse(readFileSync(new URL(`../${file}`, import.meta.url), "utf8")).description;
}

test("every manifest carries the one store summary", () => {
  for (const file of ["manifest.json", "manifest.firefox.json", "manifest.safari.json"]) {
    assert.equal(description(file), SUMMARY, file);
  }
});
