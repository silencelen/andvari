// node --test. The page side of passkeys: a page script in the page's own world wraps navigator.credentials.create
// and .get for publicKey requests only, and asks the extension through a relay in the content-script world. This file's
// worker answers every request "not mine", so the browser's own function always runs, with the arguments the page gave.
// A page here is an EventTarget window and a CredentialsContainer whose functions record their calls.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { installPasskeyPage, PORT_EVENT, routesToRelay } from "./passkeyhook.ts";
import { installPasskeyRelay } from "./passkeyport.ts";

type Call = { name: string; self: unknown; args: unknown[] };
type Ask = { type: string; kind: string };

function makePage() {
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
  const g = { window: win, CredentialsContainer, MessageChannel, MessageEvent, setTimeout, clearTimeout };
  const credentials = new CredentialsContainer() as { create: (...a: unknown[]) => Promise<unknown>; get: (...a: unknown[]) => Promise<unknown> };
  return { win, g, credentials, calls, own, proto: CredentialsContainer.prototype as Record<string, unknown> };
}

/** The relay, then the page script (the order the worker registers them), with the worker's answer given by [worker]. */
function bridged(worker: (ask: Ask) => Promise<unknown>, timeoutMs?: number) {
  const p = makePage();
  const asks: Ask[] = [];
  const relay = installPasskeyRelay(p.win, (ask) => {
    asks.push(ask);
    return worker(ask);
  });
  const page = installPasskeyPage(p.g, timeoutMs);
  const close = () => {
    page?.port.close();
    relay.port()?.close();
  };
  return { ...p, asks, page, relay, close };
}

const notMine = async () => ({ outcome: "notMine" });
const publicKeyCreate = () => ({ publicKey: { challenge: new Uint8Array([1, 2, 3]), rp: { name: "Example" }, user: { id: new Uint8Array([9]), name: "a", displayName: "A" }, pubKeyCredParams: [{ type: "public-key", alg: -7 }] }, signal: new AbortController().signal });
const publicKeyGet = () => ({ publicKey: { challenge: new Uint8Array([4, 5]), rpId: "example.com" } });

test("create and get with publicKey go through the relay; not mine hands the same arguments to the browser's own function", async () => {
  const b = bridged(notMine);
  try {
    assert.ok(b.page !== null, "the page script found the relay");
    const createOpts = publicKeyCreate();
    assert.equal(await b.credentials.create(createOpts), "browser-create");
    const getOpts = publicKeyGet();
    const extra = { more: 1 };
    assert.equal(await b.credentials.get(getOpts, extra), "browser-get");
    assert.deepEqual(b.asks.map((a: any) => ({ type: a.type, kind: a.kind })), [
      { type: "passkeyRequest", kind: "create" },
      { type: "passkeyRequest", kind: "get" },
    ]);
    assert.deepEqual((b.asks[1] as any).options, { rpId: "example.com", challenge: "BAU", allowCredentials: [], userVerification: null, timeout: null }, "the options cross as read, once");
    assert.ok(b.asks.every((a: any) => typeof a.token === "string"), "each ask names its own request");
    assert.equal(b.calls.length, 2);
    assert.equal(b.calls[0]!.name, "create");
    assert.equal(b.calls[0]!.self, b.credentials, "called on the page's own container");
    assert.equal(b.calls[0]!.args.length, 1);
    assert.equal(b.calls[0]!.args[0], createOpts, "the very object the page passed, signal included");
    assert.equal(b.calls[1]!.name, "get");
    assert.equal(b.calls[1]!.args[0], getOpts);
    assert.equal(b.calls[1]!.args[1], extra, "every argument, unchanged");
  } finally {
    b.close();
  }
});

test("password, federated, otp, identity and conditional requests never reach the relay", async () => {
  const b = bridged(notMine);
  try {
    const kept: unknown[] = [
      undefined,
      {},
      { password: true },
      { federated: { providers: ["https://idp.example"] } },
      { otp: { transport: ["sms"] } },
      { identity: { providers: [] } },
      { publicKey: publicKeyGet().publicKey, password: true },
      { publicKey: publicKeyGet().publicKey, mediation: "conditional" },
      { publicKey: null },
    ];
    for (const opts of kept) {
      assert.equal(await b.credentials.get(opts), "browser-get");
      assert.equal(b.calls.at(-1)!.args[0], opts);
    }
    assert.equal(await b.credentials.create({ password: { id: "a" } }), "browser-create");
    assert.equal(b.asks.length, 0, "none of them was asked of the extension");
    for (const opts of kept) assert.equal(routesToRelay(opts), false);
    assert.equal(routesToRelay(publicKeyGet()), true);
    assert.equal(routesToRelay({ ...publicKeyGet(), mediation: "optional" }), true);
  } finally {
    b.close();
  }
});

test("a forged page message is ignored: a second port is not taken, and a reply posted on the window is not read", async () => {
  let release: () => void = () => {};
  const held = new Promise<void>((r) => (release = r));
  const b = bridged(async () => {
    await held;
    return { outcome: "notMine" };
  });
  try {
    // The page offers its own port, as the page script did.
    const forged = new MessageChannel();
    const heard: unknown[] = [];
    forged.port2.onmessage = (e) => heard.push(e.data);
    const offered = b.win.dispatchEvent(new MessageEvent(PORT_EVENT, { cancelable: true, ports: [forged.port1] }));
    assert.equal(offered, true, "the relay took one port only, the page script's");
    const pending = b.credentials.create(publicKeyCreate());
    // A made-up answer on the window, for the request the page can guess.
    for (let id = 0; id < 4; id++) b.win.dispatchEvent(new MessageEvent("message", { data: { id, outcome: "answer", credential: { id: "forged" } } }));
    await new Promise((r) => setTimeout(r, 20));
    assert.equal(b.calls.length, 0, "nothing answered while the worker had not");
    release();
    assert.equal(await pending, "browser-create");
    assert.equal(b.calls.length, 1);
    assert.deepEqual(heard, [], "the page's own port got no request");
    forged.port2.close();
  } finally {
    b.close();
  }
});

test("a relay that does not answer in time falls back to the browser's own function, once", async () => {
  const b = bridged(() => new Promise(() => {}), 30);
  try {
    const opts = publicKeyGet();
    assert.equal(await b.credentials.get(opts), "browser-get");
    assert.equal(b.calls.length, 1);
    assert.equal(b.calls[0]!.args[0], opts);
  } finally {
    b.close();
  }
  // A late reply after the fallback is not a second call.
  const late = bridged(async () => {
    await new Promise((r) => setTimeout(r, 60));
    return { outcome: "notMine" };
  }, 20);
  try {
    assert.equal(await late.credentials.create(publicKeyCreate()), "browser-create");
    await new Promise((r) => setTimeout(r, 100));
    assert.equal(late.calls.length, 1, "the late reply was dropped");
  } finally {
    late.close();
  }
});

test("an error in the relay, or any reply but not mine, falls back to the browser's own function", async () => {
  for (const worker of [
    async () => {
      throw new Error("worker gone");
    },
    async () => ({ outcome: "answer", credential: {} }),
    async () => undefined,
  ]) {
    const b = bridged(worker);
    try {
      const opts = publicKeyGet();
      assert.equal(await b.credentials.get(opts), "browser-get");
      assert.equal(b.calls.length, 1);
      assert.equal(b.calls[0]!.args[0], opts);
    } finally {
      b.close();
    }
  }
  // Options no message could carry (a function in them) still end at the browser's own call, unchanged: the page
  // script reads only the members a passkey request needs, as text; one it does not read (an extension) never crosses.
  const b = bridged(notMine);
  try {
    const opts = { publicKey: { challenge: new Uint8Array([1]), extensions: { odd: () => 1 } } };
    assert.equal(await b.credentials.get(opts), "browser-get");
    assert.equal(b.calls[0]!.args[0], opts);
  } finally {
    b.close();
  }
});

/** Waits, a macrotask at a time, until [f] holds. */
async function soon(f: () => boolean, what: string): Promise<void> {
  for (let i = 0; i < 500; i++) {
    if (f()) return;
    await new Promise((r) => setTimeout(r, 0));
  }
  throw new Error(`not reached: ${what}`);
}

// PROVES: the relay says a page script's confirm to the worker on that request's own runtime port, and only there: with
//   two requests open in one frame, a confirm for the first goes on its port alone, and a confirm for an id with no
//   open request, or a malformed one, goes nowhere and throws nothing. Each look at what the ports carried waits first
//   for a sentinel: a further request, posted on the same port after the messages looked at, until it is answered. The
//   relay reads the page script's messages in order and passes a confirm on in the turn it reads it, so by then every
//   earlier message has gone wherever the relay sends it. Control: the second request's port carries nothing until its
//   own confirm, and then carries it.
// RED TODAY: the relay does not read a confirm, so the first request's port carries nothing (the first assertion after
//   the first sentinel).
test("a confirm goes on its own request's runtime port only; one for an unknown id, or malformed, goes nowhere", async () => {
  const win = new EventTarget();
  const links: { posted: unknown[]; dropped: boolean }[] = [];
  const relay = installPasskeyRelay(
    win,
    async () => ({ outcome: "taken" }),
    () => {
      const l = { posted: [] as unknown[], dropped: false };
      links.push(l);
      return { postMessage: (m: unknown) => void l.posted.push(m), disconnect: () => void (l.dropped = true), onMessage: { addListener: () => {} }, onDisconnect: { addListener: () => {} } };
    },
  );
  const ch = new MessageChannel();
  const replies: unknown[] = [];
  ch.port2.onmessage = (e) => void replies.push(e.data);
  try {
    assert.equal(win.dispatchEvent(new MessageEvent(PORT_EVENT, { cancelable: true, ports: [ch.port1] })), false, "the relay took the port");
    const options = { rpId: "example.com", challenge: "AQID" };
    ch.port2.postMessage({ id: 1, kind: "get", options, deadline: Date.now() + 60000 });
    ch.port2.postMessage({ id: 2, kind: "get", options, deadline: Date.now() + 60000 });
    await soon(() => links.length === 2 && replies.length === 2, "both requests are open and taken");
    assert.deepEqual(replies, [{ id: 1, outcome: "taken" }, { id: 2, outcome: "taken" }]);
    // A sentinel request with the id given, posted after the messages before it, and answered: the relay has read them.
    const sentinel = async (id: number): Promise<void> => {
      ch.port2.postMessage({ id, kind: "get", options, deadline: Date.now() + 60000 });
      await soon(() => replies.some((r: any) => r?.id === id), `the sentinel ${id} is answered`);
    };
    ch.port2.postMessage({ id: 1, confirm: true });
    await sentinel(5);
    assert.deepEqual(links[0]!.posted, [{ confirm: true }], "the first request's port carried its confirm");
    assert.deepEqual(links[1]!.posted, [], "the second request's port carried nothing: the confirm went on the first's alone");
    for (const odd of [{ id: 3, confirm: true }, { id: "1", confirm: true }, { id: 1, confirm: "true" }, { id: 1, confirm: 1 }, { confirm: true }, { id: 1 }, null, "confirm", 1]) ch.port2.postMessage(odd);
    await sentinel(6);
    assert.deepEqual(links.map((l) => l.posted.length), [1, 0, 0, 0], "a confirm for an unknown id, or a malformed one, went nowhere");
    ch.port2.postMessage({ id: 2, confirm: true });
    await sentinel(7);
    assert.deepEqual(links[0]!.posted, [{ confirm: true }], "the first request's port carried its confirm, once");
    assert.deepEqual(links[1]!.posted, [{ confirm: true }], "control: the second request's port carried its own confirm");
    assert.ok(links.slice(2).every((l) => l.posted.length === 0), "the sentinels' ports carried nothing");
    assert.equal(links.length, 5, "one port for each request, the sentinels too, and no other");
    assert.ok(links.every((l) => !l.dropped), "no request's port was closed");
    assert.equal(replies.length, 5, "the page script was told only each request's first word");
  } finally {
    ch.port2.close();
    relay.port()?.close();
  }
});

// PROVES: the relay passes on no ask whose deadline is there but is not a finite number (a string, NaN, an infinity,
//   null): it opens no request port for it, asks the worker nothing and answers nothing, so the page script's own
//   timer ends it. Control: an ask with a finite deadline, posted after them on the same port, goes to the worker with
//   its deadline as sent; the relay reads the page script's messages in order, so it had read the others by then.
// RED TODAY: the relay does not read the deadline: it passes every one of those asks on, and no deadline with them
//   (the first assertion after the control ask is answered).
test("the relay drops an ask whose deadline is there but is not a finite number", async () => {
  const win = new EventTarget();
  const asked: any[] = [];
  let links = 0;
  const relay = installPasskeyRelay(
    win,
    async (m) => {
      asked.push(m);
      return { outcome: "notMine" };
    },
    () => {
      links += 1;
      return { postMessage: () => {}, disconnect: () => {}, onMessage: { addListener: () => {} }, onDisconnect: { addListener: () => {} } };
    },
  );
  const ch = new MessageChannel();
  const replies: unknown[] = [];
  ch.port2.onmessage = (e) => void replies.push(e.data);
  try {
    assert.equal(win.dispatchEvent(new MessageEvent(PORT_EVENT, { cancelable: true, ports: [ch.port1] })), false, "the relay took the port");
    const options = { rpId: "example.com", challenge: "AQID" };
    const ahead = Date.now() + 60000;
    const odd: [number, unknown][] = [[1, String(ahead)], [2, Number.NaN], [3, Number.POSITIVE_INFINITY], [4, Number.NEGATIVE_INFINITY], [5, null]];
    for (const [id, deadline] of odd) ch.port2.postMessage({ id, kind: "get", options, deadline });
    ch.port2.postMessage({ id: 6, kind: "get", options, deadline: ahead });
    await soon(() => replies.length > 0, "the control ask is answered");
    assert.deepEqual(asked.map((m) => m.deadline), [ahead], "only the control ask went to the worker, with its deadline as sent");
    assert.equal(links, 1, "a request port was opened for the control ask alone");
    assert.deepEqual(replies, [{ id: 6, outcome: "notMine" }], "only the control ask was answered");
  } finally {
    ch.port2.close();
    relay.port()?.close();
  }
});

// PROVES: the page script confirms a request on its port once, when "taken" comes inside its wait (a second "taken"
//   adds none), and never for a request it already handed on: a "taken" that comes after its wait ran out posts no
//   confirm. Control: the same record of what it posts holds the first request's confirm.
// RED TODAY: the page script posts no confirm (the first wait after the "taken").
test("the page script confirms a taken request once inside its wait, and never after it handed the request on", async () => {
  const p = makePage();
  const posted: any[] = [];
  const near: { port: MessagePort | null } = { port: null };
  // A stand-in for the relay: it takes the page script's port and records what the page script posts on it.
  p.win.addEventListener(
    PORT_EVENT,
    (e) => {
      const port = (e as MessageEvent).ports[0]!;
      e.preventDefault();
      near.port = port;
      port.onmessage = (m) => void posted.push(m.data);
    },
    true,
  );
  // The page script's wait for the first answer runs on a timer this test holds: it ends only when the test runs it. So
  // "taken" comes inside the first request's wait however slowly the test runs, and the late request's wait ends when
  // the test says. Every other timer runs as usual.
  const PAGE_WAIT_MS = 60_000;
  const held: (() => void)[] = [];
  p.g.setTimeout = ((f: () => void, ms?: number) => (ms === PAGE_WAIT_MS ? held.push(f) : setTimeout(f, ms))) as unknown as typeof setTimeout;
  p.g.clearTimeout = ((t: unknown) => (typeof t === "number" ? void (held[t - 1] = () => {}) : clearTimeout(t as never))) as unknown as typeof clearTimeout;
  const page = installPasskeyPage(p.g, PAGE_WAIT_MS);
  try {
    assert.ok(page !== null && near.port !== null, "the page script found the stand-in");
    const relay = near.port!;
    // A sentinel on the same ports, which deliver in order: a further request, answered "taken", and its confirm
    // awaited.
    // The page script reads the relay's messages in order and posts on its port in order, so any confirm that a message
    // sent before the sentinel's "taken" caused has come by then. The sentinel is then handed on ("not mine"). Returns
    // what the page script posted before the sentinel's confirm, less the sentinel's own ask.
    const sentinel = async (): Promise<unknown[]> => {
      const from = posted.length;
      const next = p.credentials.get(publicKeyGet());
      await soon(() => posted.slice(from).some((m) => m?.kind === "get"), "the sentinel asks");
      const sid = posted.slice(from).find((m) => m?.kind === "get").id;
      relay.postMessage({ id: sid, outcome: "taken" });
      const isMark = (m: any): boolean => m?.id === sid && m?.confirm === true;
      await soon(() => posted.some(isMark), "the sentinel's confirm comes");
      const before = posted.slice(0, posted.findIndex(isMark)).filter((m) => m?.id !== sid);
      relay.postMessage({ id: sid, outcome: "notMine" });
      assert.equal(await next, "browser-get", "the sentinel is handed on");
      return before;
    };
    const inTime = p.credentials.get(publicKeyGet());
    await soon(() => posted.length === 1, "the page script asks");
    const id = posted[0].id;
    relay.postMessage({ id, outcome: "taken" });
    relay.postMessage({ id, outcome: "taken" });
    await soon(() => posted.length > 1, "the page script confirms");
    relay.postMessage({ id, outcome: "notMine" });
    assert.equal(await inTime, "browser-get", "not mine hands it on");
    assert.deepEqual((await sentinel()).slice(1), [{ id, confirm: true }], "one confirm, for that request");
    posted.length = 0;
    const late = p.credentials.get(publicKeyGet());
    await soon(() => posted.length === 1, "the page script asks again");
    // The late request's wait runs out now, before any answer for it came.
    held.at(-1)!();
    assert.equal(await late, "browser-get", "its wait ran out: handed on");
    await soon(() => posted.length === 2, "the relay is told of the hand-on");
    const lateId = posted[0].id;
    assert.deepEqual(posted[1], { id: lateId, cancel: true });
    relay.postMessage({ id: lateId, outcome: "taken" });
    relay.postMessage({ id: lateId, outcome: "notMine" });
    assert.deepEqual((await sentinel()).slice(2), [], "a taken after the hand-on posts no confirm");
    assert.equal(p.calls.length, 4, "the browser's own get ran once for each request, the two sentinels too");
  } finally {
    page?.port.close();
    near.port?.close();
  }
});

test("with no relay listening, the page script changes nothing", () => {
  const p = makePage();
  assert.equal(installPasskeyPage(p.g), null);
  assert.equal(p.proto.create, p.own.create);
  assert.equal(p.proto.get, p.own.get);
  // This page is not a secure context, so the page script waits for no relay, and one coming after it does not make it route either.
  const relay = installPasskeyRelay(p.win, notMine);
  assert.equal(p.proto.create, p.own.create);
  assert.equal(relay.port(), null);
});

test("the wrapped functions keep what sites check: name, length, descriptor, no own toString, no own property, not a constructor", () => {
  const b = bridged(notMine);
  try {
    for (const name of ["create", "get"] as const) {
      const wrapped = b.proto[name] as ((...a: unknown[]) => unknown) & { prototype?: unknown };
      assert.notEqual(wrapped, b.own[name], `${name} is wrapped`);
      assert.equal(wrapped.name, name);
      assert.equal(wrapped.length, b.own[name].length);
      assert.deepEqual(Object.getOwnPropertyNames(wrapped).filter((p) => p === "toString"), [], "no own toString");
      assert.equal(wrapped.prototype, undefined);
      assert.throws(() => Reflect.construct(wrapped, []), TypeError);
      const d = Object.getOwnPropertyDescriptor(b.proto, name)!;
      assert.deepEqual([d.writable, d.enumerable, d.configurable], [true, true, true]);
      assert.equal(Object.getOwnPropertyNames(b.credentials).length, 0, "nothing on the container itself");
    }
  } finally {
    b.close();
  }
});
