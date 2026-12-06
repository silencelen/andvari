// node --test. The Chrome Web Store build (build.mjs CHROMESTORE) offers no download of its own: the store updates
// what it installed, so the popup shows no "update available" banner and no "Download & reload" link, whatever the
// worker answers. The sideloaded Chrome zip and the Firefox add-on keep the banner, drawn the same way.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import * as T from "./copy.ts";
import { PUBLIC_INSTANCE } from "./publicinstance.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

/** A worker at the public instance holding a verified offer of a newer release, with both download links. */
const offering: Answer = (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url: PUBLIC_INSTANCE.origin, trustedStore: true, block: null };
    case "status":
      return lockedStatus;
    case "updateStatus":
      return { current: "1.0.0", latest: "1.0.1", chromeUrl: "/downloads/andvari-extension-chrome-1.0.1.zip", firefoxUrl: "/downloads/andvari-1.0.1.xpi", quietReason: null };
    default:
      return undefined;
  }
};

async function drawn(define: Record<string, string>) {
  const p = await drawPopup(offering, "../popup.ts", { define });
  await p.settle(150);
  assert.deepEqual(p.errors, [], "the popup loaded");
  return p;
}

test("the Chrome store build shows no update banner and no download link, though the worker offers one", async () => {
  const p = await drawn({ __ANDVARI_CHROME_STORE__: "true" });
  try {
    assert.notEqual(p.byId("update").hidden, false, "no banner");
    assert.notEqual(p.byId("update-link").hidden, false, "no link");
    assert.notEqual(typeof p.byId("update-link").href, "string", "no address is ever set on the link");
    assert.equal(textOf(p.byId("update-text")), "", "no words of an update");
    for (const id of p.reached()) assert.ok(!textOf(p.byId(id)).includes(T.UPDATE_DOWNLOAD_RELOAD), `${id} offers no download`);
  } finally {
    p.dispose();
  }
});

test("the worker of a store build neither polls the downloads nor hands the popup a stored offer", () => {
  const bg = readFileSync(fileURLToPath(new URL("./background.ts", import.meta.url)), "utf8");
  // background.ts reaches chrome.* and is not run here: its two doors are read from the source.
  assert.match(bg, /if \(typeof __ANDVARI_TEST_SERVER__ === "string" \|\| !selfUpdateChannelAllowed\(\)\) return;/, "no poll");
  const status = bg.slice(bg.indexOf("async function updateStatus()"), bg.indexOf("const offer = readUpdateOffer("));
  assert.match(status, /if \(!selfUpdateChannelAllowed\(\)\) return \{ current, latest: null, chromeUrl: null, firefoxUrl: null, quietReason: null \};/, "no offer read");
});

for (const [name, define] of [
  ["the sideloaded Chrome build", {}],
  ["the Chrome build with the store flag off", { __ANDVARI_CHROME_STORE__: "false" }],
  ["the Firefox add-on", { __ANDVARI_TARGET__: JSON.stringify("firefox") }],
] as const) {
  test(`${name} keeps the banner and its link`, async () => {
    const p = await drawn(define);
    try {
      assert.equal(p.byId("update").hidden, false, "the banner");
      assert.ok(textOf(p.byId("update-text")).includes("1.0.1"), "names the release");
      assert.equal(p.byId("update-link").hidden, false, "the link");
      assert.equal(p.byId("update-link").textContent, T.UPDATE_DOWNLOAD_RELOAD);
      assert.ok(String(p.byId("update-link").href).startsWith(`${PUBLIC_INSTANCE.origin}/downloads/`), String(p.byId("update-link").href));
    } finally {
      p.dispose();
    }
  });
}
