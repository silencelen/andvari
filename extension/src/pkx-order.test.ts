// node --test. The passkey page script and relay, as build.mjs bundles them, meet in either order. The worker registers
// the relay first, but Chrome runs the page's own world first at document_start (Chrome 149): the page script then
// offers its port again when the relay says it listens. A page here is the rig's stand-in frame (testing/pkxrig.ts),
// with a worker that answers every request "not mine".
// Change an assertion only with a written security review.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { createOptions, PageFrame, wentToBrowser } from "./testing/pkxrig.ts";

/** No worker: every request is answered "not mine", and recorded; a request's runtime port goes nowhere. */
function noWorker() {
  const sent: unknown[] = [];
  const port = () => ({ postMessage() {}, disconnect() {}, onMessage: { addListener() {} }, onDisconnect: { addListener() {} } });
  return { frames: [] as unknown[], sent, w: { send: async (m: unknown) => (sent.push(m), { outcome: "notMine" }) }, connectPort: port };
}

test("the page script first, then the relay (Chrome's order): the relay takes the page script's port, create and get are wrapped, and a request reaches the worker", async () => {
  const rig = noWorker();
  const f = new PageFrame(rig as any, { url: "https://login.example.com/", tabId: 21 });
  await f.loadPageFirst();
  assert.notEqual(f.proto.create, f.own.create, "create is wrapped");
  assert.notEqual(f.proto.get, f.own.get, "get is wrapped");
  const c = f.call("create", createOptions({ rpId: "example.com" }));
  await c.promise;
  assert.equal(rig.sent.length, 1, "the request reached the worker");
  assert.ok(wentToBrowser(c), "not mine: the browser's own function answered");
  f.close();
});

test("on a frame that is not a secure context, the page script first, then the relay: nothing is wrapped and nothing reaches the worker", async () => {
  const rig = noWorker();
  const f = new PageFrame(rig as any, { url: "http://login.example.com/", tabId: 22 });
  await f.loadPageFirst();
  assert.equal(f.proto.create, f.own.create, "create is the browser's own");
  assert.equal(f.proto.get, f.own.get, "get is the browser's own");
  assert.deepEqual(rig.sent, []);
  f.close();
});
