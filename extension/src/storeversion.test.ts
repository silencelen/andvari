// node --test. The Chrome Web Store build's four-part version (storeversion.ts) and how the rest of the extension
// meets it: the update check and the stored offer compare four parts either way, and no page shows the fourth part.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { chromeStoreManifest, chromeStoreVersion, chromeStoreVersionProblem } from "./storeversion.ts";
import { readUpdateOffer, UPDATE_ORIGIN } from "./updateoffer.ts";
import { isNewerVersion } from "./version.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf8");

test("the store version is the release's three parts and a fourth from 1 to 65535", () => {
  assert.equal(chromeStoreVersion("1.0.0", 1), "1.0.0.1");
  assert.equal(chromeStoreVersion("1.0.0", 2), "1.0.0.2");
  assert.equal(chromeStoreVersion("0.30.0", 65535), "0.30.0.65535");
  for (const [release, part] of [["1.0.0.1", 1], ["1.0", 1], ["1.0.0-rc", 1], ["01.0.0", 1], ["1.0.70000", 1], ["1.0.0", 0], ["1.0.0", 65536], ["1.0.0", 1.5], ["1.0.0", -1]] as const) {
    assert.throws(() => chromeStoreVersion(release, part), undefined, `${release} ${part}`);
  }
});

test("the store manifest says the four parts and shows the release, every other key as it was", () => {
  const m = { manifest_version: 3, name: "andvari", version: "1.0.0", description: "d", permissions: ["storage"] };
  const s = chromeStoreManifest(m, 1);
  assert.deepEqual(Object.keys(s), ["manifest_version", "name", "version", "version_name", "description", "permissions"]);
  assert.equal(s.version, "1.0.0.1");
  assert.equal(s.version_name, "1.0.0");
  assert.deepEqual({ ...s, version: m.version, version_name: undefined }, { ...m, version_name: undefined });
  assert.throws(() => chromeStoreManifest({ ...m, version_name: "x" }, 1), /version_name/);
});

test("a store package whose first three parts are not the release's is refused, and so is a wrong fourth or name", () => {
  assert.equal(chromeStoreVersionProblem({ version: "1.0.0.1", version_name: "1.0.0" }, "1.0.0", 1), null);
  assert.equal(chromeStoreVersionProblem({ version: "1.0.0.2", version_name: "1.0.0" }, "1.0.0", 2), null);
  for (const [built, why] of [
    [{ version: "1.0.1.1", version_name: "1.0.0" }, "another release"],
    [{ version: "0.30.0.1", version_name: "1.0.0" }, "an older release"],
    [{ version: "1.0.0", version_name: "1.0.0" }, "three parts"],
    [{ version: "1.0.0.1.1", version_name: "1.0.0" }, "five parts"],
    [{ version: "1.0.0.2", version_name: "1.0.0" }, "another fourth part"],
    [{ version: "1.0.0.1", version_name: "1.0.0.1" }, "the four parts shown"],
    [{ version: "1.0.0.1" }, "nothing shown"],
    [{}, "no version"],
    [null, "no manifest"],
  ] as const) {
    assert.notEqual(chromeStoreVersionProblem(built, "1.0.0", 1), null, why);
  }
  assert.notEqual(chromeStoreVersionProblem({ version: "1.0.0.1.1", version_name: "1.0.0.1" }, "1.0.0.1", 1), null, "a four-part release");
});

test("the update check compares four parts either way: the store build is neither older nor newer than it should be", () => {
  // A store build (1.0.0.1) and the release it packages (1.0.0): the store build is not offered its own release.
  assert.equal(isNewerVersion("1.0.0", "1.0.0.1"), false);
  assert.equal(isNewerVersion("1.0.0.1", "1.0.0"), true);
  // The next release is newer than the store build, and the store build is not newer than the next release.
  assert.equal(isNewerVersion("1.0.1", "1.0.0.1"), true);
  assert.equal(isNewerVersion("1.0.0.1", "1.0.1"), false);
  // The second store package of a release is newer than the first; a later sideloaded release is newer than both.
  assert.equal(isNewerVersion("1.0.0.2", "1.0.0.1"), true);
  assert.equal(isNewerVersion("1.0.0.1", "1.0.0.2"), false);
  assert.equal(isNewerVersion("1.0.0.2", "1.0.1"), false);
  assert.equal(isNewerVersion("1.1.0", "1.0.0.9"), true);
  assert.equal(isNewerVersion("1.0.0.1", "1.0.0.1"), false);
});

test("a stored offer is read with four parts on either side", () => {
  const offer = (latest: string) => ({ latest, chromeUrl: "/downloads/a.zip", firefoxUrl: null });
  const D = UPDATE_ORIGIN;
  assert.equal(readUpdateOffer(offer("1.0.0"), "1.0.0.1", D), null, "the release the store build packages");
  assert.equal(readUpdateOffer(offer("1.0.0.1"), "1.0.0.1", D), null, "the same store build");
  assert.equal(readUpdateOffer(offer("1.0.0.1"), "1.0.1", D), null, "a later sideloaded release is not offered an older store build");
  assert.equal(readUpdateOffer(offer("1.0.0.1"), "1.0.0.2", D), null);
  assert.deepEqual(readUpdateOffer(offer("1.0.1"), "1.0.0.1", D), { latest: "1.0.1", chromeUrl: `${D}/downloads/a.zip`, firefoxUrl: null });
  assert.deepEqual(readUpdateOffer(offer("1.0.0.2"), "1.0.0.1", D)?.latest, "1.0.0.2");
  assert.deepEqual(readUpdateOffer(offer("1.0.0.1"), "1.0.0", D)?.latest, "1.0.0.1");
});

test("the client header is the manifest's version: the store build sends its four parts, which the server takes", () => {
  const bg = read("./background.ts");
  assert.ok(bg.includes("const clientHeader = (): string => `extension/${chrome.runtime.getManifest().version}`;"));
});

/** A worker at a server in force, offering an update the store build must not show. */
const worker: Answer = (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url: UPDATE_ORIGIN, trustedStore: true, block: null };
    case "status":
      return lockedStatus;
    case "updateStatus":
      return { current: "1.0.0.1", latest: "1.0.1", chromeUrl: "/downloads/a.zip", firefoxUrl: null, quietReason: null };
    default:
      return undefined;
  }
};

for (const entry of ["../popup.ts", "../options.ts"]) {
  test(`${entry.slice(3)} of the store build never shows the fourth version part`, async () => {
    const p = await drawPopup(worker, entry, {
      define: { __ANDVARI_CHROME_STORE__: "true" },
      manifest: { version: "1.0.0.1", version_name: "1.0.0", manifest_version: 3 },
    });
    try {
      await p.settle(150);
      assert.deepEqual(p.errors, [], "the page loaded");
      for (const id of p.reached()) assert.ok(!textOf(p.byId(id)).includes("1.0.0.1"), `${id} shows the four parts`);
      // Neither page shows a version today; one that comes to show it reads version_name.
      assert.equal(p.manifestReads(), 0, "the page reads no version from its manifest");
    } finally {
      p.dispose();
    }
  });
}
