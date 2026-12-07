// node --test. What each manifest may ask the browser for. A new permission is a decision, not a side effect: Chrome
// disables an installed extension whose update asks for a permission with a warning until the person accepts it, and
// Firefox asks again too. So each manifest asks for nothing beyond what main ships (manifest.json,
// manifest.firefox.json) and what the Safari build already needed before its card-fill rework (manifest.safari.json:
// nativeMessaging, for the andvari app's handler). Adding one means adding it here, in the same change.
import { strict as assert } from "node:assert";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { test } from "node:test";

type PermissionKey = "permissions" | "optional_permissions" | "host_permissions" | "optional_host_permissions";

const ALLOWED: Record<string, Record<PermissionKey, readonly string[]>> = {
  // As on main, with the host permission moved to the public instance (design 2026-11-15 §12.2: it covers
  // https://vault.andvaripass.com, and other servers are optional permissions).
  "manifest.json": {
    permissions: ["storage", "activeTab", "scripting", "alarms", "offscreen", "contextMenus"],
    optional_permissions: [],
    host_permissions: ["https://vault.andvaripass.com/*"],
    optional_host_permissions: ["https://*/*", "http://localhost/*", "http://127.0.0.1/*"],
  },
  // As on main, the same move. (Firefox MV3 host permissions are granted by the person, site by site, so the broad
  // patterns there are what Chrome's optional_host_permissions are.)
  "manifest.firefox.json": {
    permissions: ["storage", "activeTab", "scripting", "alarms", "clipboardWrite", "contextMenus"],
    optional_permissions: [],
    host_permissions: ["https://vault.andvaripass.com/*", "https://*/*", "http://localhost/*", "http://127.0.0.1/*"],
    optional_host_permissions: [],
  },
  // Not on main: the Safari build as this branch had it before the card-fill rework (3e6e212e).
  "manifest.safari.json": {
    permissions: ["storage", "activeTab", "scripting", "alarms", "nativeMessaging"],
    optional_permissions: [],
    host_permissions: ["https://*/*", "http://localhost/*", "http://127.0.0.1/*"],
    optional_host_permissions: [],
  },
};

const manifest = (file: string): Record<string, unknown> => JSON.parse(readFileSync(new URL(`../${file}`, import.meta.url), "utf8")) as Record<string, unknown>;

test("each manifest asks for no permission beyond the ones listed here", () => {
  for (const [file, allowed] of Object.entries(ALLOWED)) {
    const m = manifest(file);
    for (const key of Object.keys(allowed) as PermissionKey[]) {
      const asked = m[key] ?? [];
      assert.ok(Array.isArray(asked), `${file}: ${key} is a list`);
      for (const p of asked) assert.ok(allowed[key].includes(p as string), `${file} asks for ${key} "${String(p)}", which is not listed`);
    }
    // No other kind of ask either: a key this test does not know is a new kind of permission.
    for (const key of Object.keys(m)) {
      if (/permission/i.test(key)) assert.ok(key in allowed, `${file}: an unknown permission key "${key}"`);
    }
  }
});

// Firefox before 126 reports no origin for a message from a frame, so card fill there fills no card into a payment
// frame; Firefox reads the add-on's data collection declaration from 140 on (Firefox for Android from 142). The add-on
// installs on no Firefox older than 140, where every frame reports its origin and the browser shows what it collects.
test("the Firefox add-on installs only on Firefox 140 or later, where every frame reports its origin", () => {
  const gecko = (manifest("manifest.firefox.json").browser_specific_settings as { gecko: Record<string, unknown> }).gecko;
  assert.equal(gecko.strict_min_version, "140.0");
});

// Mozilla signs a new add-on only with a data collection declaration, and every later version keeps it. The extension
// sends the server what signs a person in, and their email address.
test("the Firefox add-on declares the data it sends: what signs a person in, and what names them", () => {
  const gecko = (manifest("manifest.firefox.json").browser_specific_settings as { gecko: Record<string, unknown> }).gecko;
  // The add-on's id never changes (a changed id is a new add-on: every install would stop updating). It is pinned by its
  // SHA-256, so the test holds it without repeating it; every other key is pinned as it is.
  const { id, ...rest } = gecko;
  assert.equal(createHash("sha256").update(String(id)).digest("hex"), "51ec53fecef6afdbc359301e6c0e77960cd109e1e69dce3bc09b13b1aba2f3fb");
  assert.deepEqual(rest, {
    strict_min_version: "140.0",
    update_url: "https://vault.andvaripass.com/downloads/firefox-updates.json",
    data_collection_permissions: { required: ["authenticationInfo", "personallyIdentifyingInfo", "financialAndPaymentInfo", "websiteContent"] },
  });
  for (const file of ["manifest.json", "manifest.safari.json"]) {
    assert.ok(!JSON.stringify(manifest(file)).includes("data_collection_permissions"), `${file}: a Firefox key only`);
  }
});

// The vault stores cards, so the add-on also declares payment information; it reads the pages it fills, so it declares
// website content too (as the Chrome form does). The names come from the add-ons linter's own
// schema (version 10.14.0), read from the installed package.
test("the Firefox add-on declares exactly four required data kinds, each one the linter knows", () => {
  const gecko = (manifest("manifest.firefox.json").browser_specific_settings as { gecko: { data_collection_permissions: { required: string[] } } }).gecko;
  assert.deepEqual(gecko.data_collection_permissions.required, ["authenticationInfo", "personallyIdentifyingInfo", "financialAndPaymentInfo", "websiteContent"]);
  const linter = readFileSync(new URL("../node_modules/addons-linter/dist/addons-linter.js", import.meta.url), "utf8");
  const found = /"CommonDataCollectionPermission":\{"anyOf":\[\{"type":"string","enum":(\[[^\]]*\])/.exec(linter);
  assert.ok(found, "the linter schema holds the data kinds");
  const known = JSON.parse(found[1]) as string[];
  for (const kind of gecko.data_collection_permissions.required) {
    assert.ok(known.includes(kind), `${kind} is a data kind of the linter`);
  }
});

test("the frame tree is not asked for: card fill reads each frame's ancestor origins instead", () => {
  for (const file of Object.keys(ALLOWED)) {
    const m = manifest(file);
    for (const key of ["permissions", "optional_permissions"]) {
      const asked = (m[key] ?? []) as string[];
      assert.ok(!asked.includes("webNavigation"), `${file} ${key}`);
      assert.ok(!asked.includes("tabs"), `${file} ${key}: tabs reads every tab's address`);
    }
  }
});
