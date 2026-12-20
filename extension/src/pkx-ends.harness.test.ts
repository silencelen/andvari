// node --test. The passkey relay, switched on: how a request ends when the page, the lock or the clock ends it.
// - A page script whose own wait for the extension runs out hands the request on to the browser's own function and
//   tells the relay; andvari then opens no prompt for it, even when the worker's first word comes late.
// - A lock or a sign-out ends every waiting request with NotAllowedError, and the next request is served.
// - A session past its lock deadline is locked before an allow is served: nothing is signed under it.
// - A lock and a quick unlock while a request's own call is open never leave its allow standing.
// The REAL page script, relay and worker, through testing/pkxrig.ts.
import "./testing/pkxon.ts";
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as wire from "./passkeywire.ts";
import { passTime, reached } from "./testing/bgharness.ts";
import * as seam from "./testing/pkxseam.ts";
import { PkxRig, checkAssertion, createOptions, FLAG, getOptions, gotCredential, quiet, siteReads, sleep, wentToBrowser } from "./testing/pkxrig.ts";

const WAIT_MS = wire.RELAY_TIMEOUT_MS + 500;
const carried = (f: any) => f.messages().map((m: unknown) => seam.credentialIn(m)).filter((x: unknown) => x !== null);
const settled = (c: any, what: string) => reached(() => c.settled, what);
const SAM = { rpId: "example.com", userName: "sam@example.com" };
const PIN = "Tq7#kw2pZ";
/** The fake server answers a quick unlock's token refresh with the account's usual pair. */
function answerRefresh(rig: PkxRig) {
  const before = rig.server.override;
  rig.server.override = (method: string, path: string, body: { refreshToken?: string } | undefined, ...rest: unknown[]) =>
    method === "POST" && path === "/api/v1/auth/refresh"
      ? new Response(JSON.stringify({ accessToken: String(body?.refreshToken).replace(/^rt-/, "at-"), refreshToken: String(body?.refreshToken) }), { status: 200, headers: { "content-type": "application/json" } })
      : (before?.(method, path, body, ...rest) ?? null);
}

// PROVES: when the worker's first word comes later than the page script's own wait (a worker slow to start), the page
//   script hands the request on to the browser's own function, and andvari opens no prompt for it once the word
//   comes: nothing is made or sent. A request after it is served as usual.
// RED TODAY: the page script hands on without telling the relay, so the late request is taken and its prompt opens
//   (the first assertion after the hand-on).
test("a request the page script handed on after its own wait gets no prompt when the worker's first word comes late", async () => {
  const rig = await PkxRig.make();
  try {
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const send = f.chrome.runtime.sendMessage;
    f.chrome.runtime.sendMessage = (...a: unknown[]) => new Promise((resolve) => setTimeout(() => resolve(send(...a)), WAIT_MS));
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com" }));
    await settled(c, "the page script hands on after its own wait");
    assert.ok(wentToBrowser(c), `handed on to the browser's own create: ${c.how} ${String(c.value ?? c.error)}`);
    await sleep(WAIT_MS);
    await quiet(300);
    assert.equal(rig.desk.calls.length, 0, "andvari opens no prompt for a request the page handed on");
    assert.deepEqual(carried(f), [], "nothing on the port carries a credential");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing is made or sent");
    f.chrome.runtime.sendMessage = send;
    const d = f.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
    const p = await rig.desk.nth(1, "a request after it meets the prompt");
    p.answer({ kind: "deny" });
    await settled(d, "and is answered");
  } finally {
    rig.close();
  }
});

/**
 * Calls [then] once, in the very turn the page script posts its cancel on its port: the rig records each message the
 * page script posts on the page's own `asks` list just before it posts it, so a hook there runs before the relay can
 * read the cancel. Returns whether it ran.
 */
function onCancelPosted(f: any, then: () => void): () => boolean {
  const asks: unknown[] = f.asks;
  let ran = false;
  asks.push = (...items: unknown[]): number => {
    const n = Array.prototype.push.apply(asks, items);
    if (!ran && items.some((m: any) => m?.cancel === true)) {
      ran = true;
      then();
    }
    return n;
  };
  return () => ran;
}

/**
 * Resolves at the rig's next prompt call, or once the rig's quiet period has passed, whichever comes first. The rig
 * records each prompt call on its desk's `calls` list, so a hook there sees the call in the turn it comes.
 */
async function promptOrQuiet(rig: PkxRig): Promise<void> {
  const calls: unknown[] = rig.desk.calls;
  if (calls.length > 0) return;
  let came: () => void = () => {};
  const prompt = new Promise<void>((r) => (came = r));
  calls.push = (...items: unknown[]): number => {
    const n = Array.prototype.push.apply(calls, items);
    came();
    return n;
  };
  try {
    await Promise.race([prompt, quiet()]);
  } finally {
    delete (calls as { push?: unknown }).push;
  }
}

// PROVES: a request that reaches the worker in the same turn as the page script gives up (its cancel is posted, the
//   relay has not read it, so the request's own port is still open) gets no prompt: the page script has handed it on
//   to the browser's own function, and nothing is made or sent. A request after it is served as usual.
// RED TODAY: the worker pairs the request with its still-open port and opens a prompt for it within microtasks, before
//   the port's close reaches it (the first assertion after the quiet period).
test("a request that reaches the worker as the page script gives up, before its port closes, gets no prompt", async () => {
  const rig = await PkxRig.make();
  try {
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const send = f.chrome.runtime.sendMessage;
    let release: () => void = () => {};
    let first: { outcome?: unknown } | undefined;
    f.chrome.runtime.sendMessage = (...a: unknown[]) =>
      new Promise((resolve) => {
        release = () => {
          const word = send(...a);
          void word.then((w: { outcome?: unknown }) => (first = w));
          resolve(word);
        };
      });
    const released = onCancelPosted(f, () => release());
    // The relay reads the cancel only once the worker is done with the request. The rig's stand-in for the prompt
    // window shows only at the prompt call, so a relay that read the cancel sooner could close the request's port
    // before a window that the worker had already opened could be seen.
    // - A first word that is not "taken" (the worker found the page script's deadline reached) ends the request: the
    //   cancel is read at once.
    // - A "taken" comes when the page script's timer fires a few milliseconds before its clock reaches the deadline it
    //   sent: a timer counts from the event loop's cached time, which can be older than the call that set it. The page
    //   script has then handed the request on and never confirms it, so a worker that waits for the confirm opens no
    //   prompt, and the word alone cannot show that it is done. A worker that does not wait for a confirm opens its
    //   prompt within a few turns, and a cancel read at once could close the port in time to hide that prompt. So the
    //   cancel is read at the first prompt call, or once the rig's quiet period has passed, whichever comes first.
    const relayPort: MessagePort = f.channels[0].port2;
    const relayRead = relayPort.onmessage!;
    // Why the hold was not let go, or null once the relay read the cancel; asserted after the quiet period.
    let held: Promise<string | null> = Promise.resolve("the relay never got the page script's cancel");
    relayPort.onmessage = (e: MessageEvent) => {
      if ((e.data as { cancel?: unknown } | null)?.cancel !== true) return void relayRead.call(relayPort, e);
      held = reached(() => first !== undefined, "the worker's first word came").then(
        async () => {
          if (first?.outcome === "taken") await promptOrQuiet(rig);
          relayRead.call(relayPort, e);
          return null;
        },
        () => `the relay's hold on the cancel was never let go: the worker's first word was ${JSON.stringify(first)} and ${rig.desk.calls.length} prompt call(s) came`,
      );
    };
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com" }));
    // The page script's own wait (RELAY_TIMEOUT_MS) is what ends the call: the settle is awaited, no sleep is guessed.
    await settled(c, "the page script hands on after its own wait");
    assert.ok(released(), "the request went to the worker as the cancel was posted");
    assert.ok(wentToBrowser(c), `handed on to the browser's own create: ${c.how} ${String(c.value ?? c.error)}`);
    await quiet();
    assert.equal(rig.desk.calls.length, 0, "andvari opens no prompt for a request the page handed on");
    assert.equal(await held, null, "the relay read the cancel once the worker was done with the request");
    assert.deepEqual(carried(f), [], "nothing on the port carries a credential");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing is made or sent");
    f.chrome.runtime.sendMessage = send;
    delete f.asks.push;
    const d = f.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
    const p = await rig.desk.nth(1, "a request after it meets the prompt");
    p.answer({ kind: "deny" });
    await settled(d, "and is answered");
  } finally {
    rig.close();
  }
});

// PROVES: a request the worker takes while the page script still waits, whose "taken" reaches the page script only
//   after it gave up (handed the request on and posted its cancel), gets no prompt: the page script's call stands at
//   the browser's own function, and nothing is made or sent. A request after it is served as usual.
// RED TODAY: the worker opens the prompt as soon as it has paired the request with its open port, whatever the page
//   does later (the first assertion after the quiet period).
test("a request the worker took in time, whose first word reaches the page after it gave up, gets no prompt", async () => {
  const rig = await PkxRig.make();
  try {
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const send = f.chrome.runtime.sendMessage;
    let reply: () => void = () => {};
    f.chrome.runtime.sendMessage = (...a: unknown[]) => {
      const word = send(...a);
      return new Promise((resolve) => (reply = () => resolve(word)));
    };
    const replied = onCancelPosted(f, () => reply());
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com" }));
    // The page script's own wait (RELAY_TIMEOUT_MS) is what ends the call: the settle is awaited, no sleep is guessed.
    await settled(c, "the page script hands on after its own wait");
    assert.ok(replied(), "the worker's first word was let go as the cancel was posted");
    assert.deepEqual(f.relayed.length, 1, "the request reached the worker at once");
    assert.ok(wentToBrowser(c), `handed on to the browser's own create: ${c.how} ${String(c.value ?? c.error)}`);
    await quiet();
    assert.equal(rig.desk.calls.length, 0, "andvari opens no prompt for a request the page handed on");
    assert.deepEqual(f.browserCalls.length, 1, "the page's call went to the browser's own create, once");
    assert.deepEqual(carried(f), [], "nothing on the port carries a credential");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing is made or sent");
    f.chrome.runtime.sendMessage = send;
    delete f.asks.push;
    const d = f.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
    const p = await rig.desk.nth(1, "a request after it meets the prompt");
    p.answer({ kind: "deny" });
    await settled(d, "and is answered");
  } finally {
    rig.close();
  }
});

/**
 * A frame whose page script reads its clock as the worker's clock plus what [shift] returns at each read. The page
 * script keeps the clock function it finds when it is wired, as the frame loads, so Date.now is stubbed for that wiring
 * only and put back as soon as the frame is ready. While it is in place the stub is process-wide: the worker, the relay
 * and this test read it too.
 */
async function frameOnShiftedClock(rig: PkxRig, shift: () => number): Promise<any> {
  const now = Date.now;
  Date.now = () => now() + shift();
  try {
    return await rig.frame({ url: "https://login.example.com/join" });
  } finally {
    Date.now = now;
  }
}

// GUARDS (passes on the old code too): the page script's own wait (RELAY_TIMEOUT_MS) is what ends a request whose
//   first word is held, whatever the page's clock does during that wait: with the clock set back 20 s, and with it set
//   forward 20 s, once the page script has asked, the call settles at the browser's own create no earlier than
//   RELAY_TIMEOUT_MS and well before the 20 s a clock set back would add. A wait that ended when the page's clock
//   reached the deadline would end at once when the clock is set forward, and 20 s late when it is set back. A
//   regression pin, not a red-first test.
test("the page script hands a request on at its own wait, whatever the page's clock does during the wait", async () => {
  // A timer counts in whole milliseconds from the event loop's cached time, so by this test's own measure the hand-on
  // can come a little before RELAY_TIMEOUT_MS has passed: Node's timers were measured to fire at most about 1 ms early.
  const EARLY_MS = 1;
  const rig = await PkxRig.make();
  try {
    for (const move of [-20_000, 20_000]) {
      const how = move < 0 ? "set back" : "set forward";
      // The page's clock runs with the worker's until the page script has asked.
      let shift = 0;
      const f = await frameOnShiftedClock(rig, () => shift);
      const send = f.chrome.runtime.sendMessage;
      // The request reaches the worker and the worker's first word is held: only the page script's own wait ends the
      // call.
      f.chrome.runtime.sendMessage = (...a: unknown[]) => {
        void send(...a);
        return new Promise(() => {});
      };
      const start = performance.now();
      const c = f.call("create", createOptions(SAM));
      // The moment the call settles, taken where the rig marks it.
      let done = false;
      let at = Number.NaN;
      Object.defineProperty(c, "settled", {
        get: () => done,
        set: (v: boolean) => {
          done = v;
          if (v) at = performance.now();
        },
        enumerable: true,
        configurable: true,
      });
      await reached(() => f.asks.some((m: any) => m?.kind === "create"), `${how}: the page script asks`);
      // The page's clock moves while the page script waits.
      shift = move;
      await settled(c, `${how}: the page script hands on after its own wait`);
      assert.ok(wentToBrowser(c), `${how}: handed on to the browser's own create: ${c.how} ${String(c.value ?? c.error)}`);
      const took = at - start;
      assert.ok(took >= wire.RELAY_TIMEOUT_MS - EARLY_MS, `${how}: not before its own wait ran out (${took.toFixed(1)} ms)`);
      // The upper bound only has to show that the page did not wait out a clock set back by 20 s. It leaves 10 s on top
      // of the page's own wait, so a machine that stalls for a while does not fail the test with nothing wrong.
      assert.ok(took <= wire.RELAY_TIMEOUT_MS + 10_000, `${how}: well before a clock set back by 20 s would end the wait (${took.toFixed(1)} ms)`);
      assert.equal(f.relayed.length, 1, `${how}: the request reached the worker`);
    }
  } finally {
    rig.close();
  }
});

// PROVES: the page script's ask carries the end of its wait read on the page's clock, and the worker decides by its own
//   clock: with the page's clock set back 20 s, that end has passed on the worker's clock and the worker answers "not
//   mine"; with it set forward 20 s, it is still ahead and the worker answers "taken". The worker's first word is held
//   from the page script, so when the clock is set forward the page script never confirms the request: it hands it on
//   at its own wait, and no prompt opens.
// RED TODAY: the page script's ask carries no deadline (the assertion on the ask's deadline).
test("the page script's deadline is read on the page's clock, and the worker decides by its own clock", async () => {
  const rig = await PkxRig.make();
  try {
    for (const shift of [-20_000, 20_000]) {
      const how = shift < 0 ? "set back" : "set forward";
      const f = await frameOnShiftedClock(rig, () => shift);
      const send = f.chrome.runtime.sendMessage;
      // The request reaches the worker and the worker's first word is held: only the page script's own wait ends the
      // call.
      let first: { outcome?: unknown } | undefined;
      f.chrome.runtime.sendMessage = (...a: unknown[]) => {
        const word = send(...a);
        void word.then((w: { outcome?: unknown }) => (first = w));
        return new Promise(() => {});
      };
      const asked = Date.now();
      const c = f.call("create", createOptions(SAM));
      await settled(c, `${how}: the page script hands on after its own wait`);
      assert.ok(wentToBrowser(c), `${how}: handed on to the browser's own create: ${c.how} ${String(c.value ?? c.error)}`);
      assert.equal(f.relayed.length, 1, `${how}: the request reached the worker`);
      const ask = f.asks.find((m: any) => m?.kind === "create");
      assert.ok(Math.abs(ask?.deadline - (asked + shift + wire.RELAY_TIMEOUT_MS)) < 1000, `${how}: the ask's deadline is read on the page's clock: ${ask?.deadline}`);
      await reached(() => first !== undefined, `${how}: the worker's first word came`);
      assert.equal(first?.outcome, shift > 0 ? "taken" : "notMine", `${how}: the worker decides by its own clock`);
      await quiet();
      assert.equal(rig.desk.calls.length, 0, `${how}: andvari opens no prompt for a request the page handed on`);
      assert.deepEqual(carried(f), [], `${how}: nothing on the port carries a credential`);
      assert.deepEqual(rig.newPasskeysSent(), [], `${how}: nothing is made or sent`);
    }
  } finally {
    rig.close();
  }
});

// PROVES: a lock while a request's prompt is open refuses it with NotAllowedError, and refuses a request queued
//   behind it; neither gets a credential, and nothing is handed on. A sign-out does the same. After each, a new
//   request is served at once (a locked call, denied here, or handed on when signed out).
// RED TODAY: nothing ends a waiting request at a lock; the page keeps waiting (the first settle).
test("a lock or a sign-out ends every waiting request with NotAllowedError, and the next request is served", async () => {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    let n = 0;
    for (const how of ["lock", "signOut"] as const) {
      const f = await rig.frame({ url: "https://login.example.com/" });
      const g = await rig.frame({ url: "https://shop.example.com/" });
      const c = f.call("get", getOptions({ rpId: "example.com" }));
      const p = await rig.desk.nth(++n, `the prompt (${how})`);
      assert.equal(p.call.locked, false, "the vault is open");
      const q = g.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
      await quiet(100);
      const r = await rig.w.popup({ type: how });
      assert.equal(r?.ok, true, `${how}: ${JSON.stringify(r)}`);
      await settled(c, `${how}: the request in the prompt ends`);
      assert.equal(c.how, "rejected", `${how}: refused`);
      assert.equal(c.error?.name, "NotAllowedError", `${how}: with NotAllowedError`);
      await settled(q, `${how}: the queued request ends`);
      assert.equal(q.error?.name, "NotAllowedError", `${how}: the queued request is refused too`);
      assert.deepEqual([...f.browserCalls, ...g.browserCalls], [], `${how}: nothing handed on`);
      assert.deepEqual([...carried(f), ...carried(g)], [], `${how}: no credential`);
      assert.equal(rig.desk.calls.length, n, `${how}: no prompt for the queued request`);
      // The next request is served at once: a locked call denied here, or (signed out) handed on with no prompt.
      rig.desk.auto = (call: seam.PromptCall) => (call.locked ? { kind: "deny" } : null);
      const h = f.call("get", getOptions({ rpId: "example.com" }));
      await settled(h, `${how}: the next request is served`);
      assert.ok(wentToBrowser(h), `${how}: the next request goes on to the browser's own get: ${h.how} ${String(h.value ?? h.error)}`);
      rig.desk.auto = null;
      n = rig.desk.calls.length;
      const u = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
      assert.equal(u?.ok, true, `unlock again: ${JSON.stringify(u)}`);
    }
  } finally {
    rig.close();
  }
});

// PROVES: a session that passes its lock deadline while a request's prompt is open (no auto-lock alarm has fired) is
//   locked before the allow is served: the site is refused with NotAllowedError, nothing is signed, and andvari is
//   locked.
// RED TODAY: the allow reads the session as open and signs (the first assertion after the settle).
test("a session past its lock deadline is locked before an allow is served: nothing is signed", async () => {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    const f = await rig.frame({ url: "https://login.example.com/" });
    const c = f.call("get", getOptions({ rpId: "example.com" }));
    const p = await rig.desk.nth(1, "the prompt");
    assert.deepEqual(p.call.candidates.map((x) => x.accountName), ["sam@example.com"]);
    passTime(48 * 3600 * 1000);
    p.answer({ kind: "allow", choice: p.call.candidates[0]?.ref });
    await settled(c, "the request ends");
    assert.ok(!gotCredential(c), `nothing signed past the deadline: ${c.how} ${String(c.value ?? c.error)}`);
    assert.equal(c.error?.name, "NotAllowedError", "refused");
    const st = await rig.w.popup({ type: "status" });
    assert.equal(st?.unlocked, false, "andvari is locked");
  } finally {
    rig.close();
  }
});

// PROVES: after the master password typed in a request's prompt (the own call asks no more), a lock and a quick unlock
//   by the PIN while that call is open: the request is refused with NotAllowedError and no credential, verified or
//   not, reaches the site, whatever is answered in the old call.
// RED TODAY: the allow in the still-open call signs, and its credential says the person was verified (the first
//   assertion after the settle).
test("a lock and a quick unlock while a request's own call is open: refused, no credential", async () => {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    const key = rig.seeded[0];
    answerRefresh(rig);
    const en = await rig.w.popup({ type: "enrollQuickUnlock", pin: PIN });
    assert.equal(en?.ok, true, `the PIN is set: ${JSON.stringify(en)}`);
    const l = await rig.w.popup({ type: "lock" });
    assert.equal(l?.ok, true, `lock: ${JSON.stringify(l)}`);
    const f = await rig.frame({ url: "https://login.example.com/" });
    const c = f.call("get", getOptions({ rpId: "example.com", uv: "preferred", allow: Array.of(key.credentialId) }));
    const first = await rig.desk.nth(1, "the locked call");
    assert.equal(first.call.locked, true);
    const u = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
    assert.equal(u?.ok, true, `the unlock in the prompt: ${JSON.stringify(u)}`);
    first.answer({ kind: "unlocked" });
    const own = await rig.desk.nth(2, "the request's own call");
    assert.deepEqual([own.call.locked, own.call.verify], [false, false], "verified by the unlock in the prompt");
    const l2 = await rig.w.popup({ type: "lock" });
    assert.equal(l2?.ok, true, `lock: ${JSON.stringify(l2)}`);
    const q = await rig.w.popup({ type: "unlockWithPin", pin: PIN });
    assert.equal(q?.ok, true, `the quick unlock: ${JSON.stringify(q)}`);
    own.answer({ kind: "allow", choice: own.call.candidates[0]?.ref });
    await settled(c, "the request ends");
    let uv = false;
    if (gotCredential(c)) uv = ((await checkAssertion(siteReads(c.value), { rpId: "example.com", x: key.x, y: key.y })).flags & FLAG.UV) !== 0;
    assert.ok(!gotCredential(c), `no credential after a lock and a quick unlock (it said verified: ${uv})`);
    assert.equal(c.error?.name, "NotAllowedError", "refused");
    assert.deepEqual(f.browserCalls, [], "nothing handed on");
  } finally {
    rig.close();
  }
});
