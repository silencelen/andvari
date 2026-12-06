import assert from "node:assert/strict";
import { test } from "node:test";
import { BUILD_TARGET, CHROME_STORE_BUILD, selfUpdateChannelAllowed } from "./buildtarget.ts";

test("unbundled source defaults to the chrome target, not its store build", () => {
  assert.equal(BUILD_TARGET, "chrome");
  assert.equal(CHROME_STORE_BUILD, false);
});

test("the store-distributed builds (Safari, the Chrome Web Store build) drop the self-update channel", () => {
  assert.equal(selfUpdateChannelAllowed("chrome"), true);
  assert.equal(selfUpdateChannelAllowed("firefox"), true);
  assert.equal(selfUpdateChannelAllowed("safari"), false);
  // The Chrome Web Store updates its own installs: no poll, no banner, no zip to unpack over the folder.
  assert.equal(selfUpdateChannelAllowed("chrome", true), false);
  // The sideloaded Chrome zip keeps the channel, and Firefox (signed by Mozilla, updated through its update_url, with
  // the banner beside it) keeps it whatever the flag says.
  assert.equal(selfUpdateChannelAllowed("chrome", false), true);
  assert.equal(selfUpdateChannelAllowed("firefox", true), true);
  assert.equal(selfUpdateChannelAllowed("firefox", false), true);
  assert.equal(selfUpdateChannelAllowed("safari", false), false);
});
