// node --test. The passkey page script and relay meet in either order (passkeyhook.ts, passkeyport.ts). The worker
// registers the relay first, but Chrome runs the page's own world first at document_start (Chrome 149): the page script
// then offers its port again, once, when the relay says it listens; in a secure context only, and within a bound.
// Change an assertion only with a written security review.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { installPasskeyPage, PORT_EVENT } from "./passkeyhook.ts";
import { installPasskeyRelay } from "./passkeyport.ts";
import { RELAY_READY_EVENT } from "./passkeyready.ts";

type Call = { name: string; self: unknown; args: unknown[] };

/** A page's world as passkeybridge.test.ts makes it, with its isSecureContext. */
function makePage(secure: boolean) {
  const calls: Call[] = [];
  class CredentialsContainer {}
  const own = {
    create(this: unknown, ...args: unknown[]) {
      calls.push({ name: "create", self: this, args });
      return Promise.resolve("browser-create");
    },
    get(this: unknown, ...args: unknown[]) {
      calls.push({ name: "get", self: this, args });
      return Promise.resolve("browser-get");
    },
  };
  for (const name of ["create", "get"] as const) {
    Object.defineProperty(CredentialsContainer.prototype, name, { value: own[name], writable: true, enumerable: true, configurable: true });
  }
  const win = new EventTarget();
  const g = { window: win, isSecureContext: secure, CredentialsContainer, MessageChannel, MessageEvent, setTimeout, clearTimeout };
  const credentials = new CredentialsContainer() as { create: (...a: unknown[]) => Promise<unknown> };
  return { win, g, credentials, calls, own, proto: CredentialsContainer.prototype as Record<string, unknown> };
}

const notMine = async () => ({ outcome: "notMine" });
const publicKeyCreate = () => ({ publicKey: { challenge: new Uint8Array([1, 2, 3]), rp: { name: "Example" }, user: { id: new Uint8Array([9]), name: "a", displayName: "A" }, pubKeyCredParams: [{ type: "public-key", alg: -7 }] } });
/** Counts the ports offered on [win] from now on that no relay took. */
function countOffers(win: EventTarget) {
  const seen = { n: 0 };
  win.addEventListener(PORT_EVENT, () => {
    seen.n++;
  });
  return seen;
}
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

test("the page script first, then the relay (Chrome's order): the page script offers its port again when the relay says it listens; create and get are wrapped, and a request goes through the relay", async () => {
  const p = makePage(true);
  assert.equal(installPasskeyPage(p.g), null, "no relay took the first offer");
  assert.equal(p.proto.create, p.own.create, "nothing is wrapped before the relay");
  const asks: unknown[] = [];
  const relay = installPasskeyRelay(p.win, async (ask) => {
    asks.push(ask);
    return { outcome: "notMine" };
  });
  assert.notEqual(relay.port(), null, "the relay took the page script's port");
  assert.notEqual(p.proto.create, p.own.create, "create is wrapped");
  assert.notEqual(p.proto.get, p.own.get, "get is wrapped");
  const opts = publicKeyCreate();
  assert.equal(await p.credentials.create(opts), "browser-create", "not mine: the browser's own function answers");
  assert.equal(asks.length, 1, "the request went through the relay");
  assert.deepEqual(p.calls.map((c) => c.name), ["create"]);
  assert.equal(p.calls[0]!.args[0], opts, "with the page's own arguments");
  relay.port()?.close();
});

test("the relay first, then the page script (the registration order): the port is taken at the first offer, and a later ready word makes no second offer", () => {
  const p = makePage(true);
  const relay = installPasskeyRelay(p.win, notMine);
  const page = installPasskeyPage(p.g);
  assert.notEqual(page, null, "taken at the first offer");
  assert.notEqual(relay.port(), null);
  const offers = countOffers(p.win);
  p.win.dispatchEvent(new Event(RELAY_READY_EVENT));
  assert.equal(offers.n, 0, "the page script offers nothing more");
  page?.port.close();
  relay.port()?.close();
});

test("outside a secure context the page script does not wait: a relay that starts after it is not offered the port, and nothing is wrapped", () => {
  const p = makePage(false);
  assert.equal(installPasskeyPage(p.g), null);
  const offers = countOffers(p.win);
  const relay = installPasskeyRelay(p.win, notMine);
  assert.equal(relay.port(), null);
  assert.equal(offers.n, 0, "no second offer");
  assert.equal(p.proto.create, p.own.create);
  assert.equal(p.proto.get, p.own.get);
});

test("the wait is bounded: a relay that starts after it is not offered the port, and nothing is wrapped", async () => {
  const p = makePage(true);
  assert.equal(installPasskeyPage(p.g, undefined, 20), null);
  await sleep(80);
  const offers = countOffers(p.win);
  const relay = installPasskeyRelay(p.win, notMine);
  assert.equal(relay.port(), null);
  assert.equal(offers.n, 0, "no offer after the bound");
  assert.equal(p.proto.create, p.own.create);
});

test("once: the first ready word ends the wait even when no relay takes the offer it brings, and a relay that starts after it is not offered the port", () => {
  const p = makePage(true);
  assert.equal(installPasskeyPage(p.g), null);
  const offers = countOffers(p.win);
  p.win.dispatchEvent(new Event(RELAY_READY_EVENT));
  assert.equal(offers.n, 1, "offered once more, and taken by no one");
  const relay = installPasskeyRelay(p.win, notMine);
  assert.equal(relay.port(), null);
  assert.equal(offers.n, 1, "no third offer");
  assert.equal(p.proto.create, p.own.create);
});
