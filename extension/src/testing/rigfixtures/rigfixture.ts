// A test file made up for rigfaults.test.ts, which runs it under node --test in a child process: it proves that the
// rigs' shared afterEach and after (rigchecks.ts) turn a fault a rig recorded into a failed test, and leave a clean test
// alone. The environment variable RIG_FIXTURE picks the case. It is not a .test.ts file, so the suite's own pattern
// never runs it, and nothing here is shipped.
import { strict as assert } from "node:assert";
import { after, afterEach, test } from "node:test";

type Listener = (msg: unknown, sender: unknown, sendResponse: (r: unknown) => void) => unknown;
type Life = { life: { onMessage: { listeners: Listener[] }; onAlarm: { listeners: ((alarm: unknown) => unknown)[] } }; popup: (msg: unknown) => Promise<unknown>; alarm: (name: string) => Promise<void> };
type Port = { onMessage: { addListener: (l: (m: unknown) => void) => void }; postMessage: (m: unknown) => void };

/** Throws [e] from a timer [ms] from now, in no test's own code: nothing catches it. */
function throwFromATimer(e: Error, ms = 0): void {
  setTimeout(() => {
    throw e;
  }, ms);
}
/** A worker harness test that passes: a life that starts and answers. */
const cleanWorkerTest = (World: new () => { start: () => Promise<Life> }) => async () => {
  const w = await new World().start();
  assert.ok((await w.popup({ type: "status" })) !== undefined);
};

/** Makes the worker life [w] answer every message as its catch on handle() does when a handler throws a TypeError. */
function answerWithTypeError(w: Life): void {
  w.life.onMessage.listeners.splice(0, w.life.onMessage.listeners.length, (_msg, _sender, sendResponse) => {
    sendResponse({ ok: false, error: "TypeError: made-up handler fault" });
    return true;
  });
}
const throwingPage = 'throw new TypeError("made-up load fault");';
const cleanPage = 'document.getElementById("made-up").textContent = "drawn";';
const at = { url: "https://example.com/", tabId: 1 };

// Made when this file loads, outside any test. What node's runner was seen to do on the Node these proofs were written
// on: it ties an unhandled rejection to a test through its promise chain's trigger, back to a promise made in that
// test, and then fails that test in its own words. A chain begun here, at file load, stays outside every test, even
// when a test adds to it, so the runner only notes its rejection, and the rigs' own checks are what must fail the test.
// If a later Node ties it differently (by where then() was called, say), the runner fails the test first, the rigs'
// words are missing from the TAP, and the two proofs that chain on this promise fail loudly. They never pass vacuously.
const outside = Promise.resolve();
/** Leaves [e] unhandled a timer turn from now: only a settle lets it land before the rigs' takes. */
function rejectAfterATurn(e: unknown): void {
  void outside
    .then(() => new Promise((r) => setTimeout(r, 0)))
    .then(() => {
      throw e;
    });
}

const which = process.env.RIG_FIXTURE;
switch (which) {
  case "worker-fault": {
    const { World } = await import("../bgharness.ts");
    test("a worker reply with a TypeError, not read", async () => {
      const w = await new World().start();
      answerWithTypeError(w);
      await w.popup({ type: "status" });
    });
    break;
  }
  case "worker-clean": {
    const { World } = await import("../bgharness.ts");
    test("a worker life that answers cleanly", async () => {
      const w = await new World().start();
      assert.ok((await w.popup({ type: "status" })) !== undefined);
    });
    break;
  }
  case "worker-unhandled": {
    const { World } = await import("../bgharness.ts");
    test("a worker harness test that leaves a rejection unhandled, landing a timer turn after it ends", async () => {
      const w = await new World().start();
      assert.ok((await w.popup({ type: "status" })) !== undefined);
      rejectAfterATurn(new TypeError("made-up rejection a turn later"));
    });
    test("the next test, clean", async () => {
      const w = await new World().start();
      assert.ok((await w.popup({ type: "status" })) !== undefined);
    });
    break;
  }
  case "worker-unhandled-odd": {
    const { World } = await import("../bgharness.ts");
    test("a worker harness test that leaves rejections unhandled whose stack is not text or cannot be read", async () => {
      await cleanWorkerTest(World)();
      // Their String() still works, so the runner's own note of each is unchanged; only their stacks are odd.
      const notText = new Error("made-up rejection whose stack is not text");
      Object.defineProperty(notText, "stack", { value: Object.create(null) });
      const unreadable = new Error("made-up rejection whose stack cannot be read");
      Object.defineProperty(unreadable, "stack", {
        get() {
          throw new RangeError("made-up stack getter fault");
        },
      });
      rejectAfterATurn(notText);
      rejectAfterATurn(unreadable);
      rejectAfterATurn("made-up rejection beside them");
    });
    test("the next test, clean", cleanWorkerTest(World));
    break;
  }
  case "pkx-fault": {
    const { PageFrame, PkxWorld } = await import("../pkxrig.ts");
    test("a passkey rig worker reply with a TypeError, not read", async () => {
      const w = await new PkxWorld().start();
      answerWithTypeError(w);
      await w.popup({ type: "status" });
    });
    test("a content script that throws while it loads, the throw caught by the test", () => {
      const f = new PageFrame({ frames: [] }, at);
      try {
        assert.throws(() => f.loadContentScript("made-up.js", 'throw new RangeError("made-up load fault");'), RangeError);
      } finally {
        f.close();
      }
    });
    break;
  }
  case "pkx-clean": {
    const { PageFrame, PkxWorld } = await import("../pkxrig.ts");
    test("a passkey rig worker life and a relay load, both clean", async () => {
      const w = await new PkxWorld().start();
      assert.ok((await w.popup({ type: "status" })) !== undefined);
      const f = new PageFrame({ frames: [] }, at);
      try {
        await f.load();
      } finally {
        f.close();
      }
    });
    break;
  }
  case "pkx-unhandled": {
    const { PageFrame } = await import("../pkxrig.ts");
    test("a content script that leaves a rejection unhandled while it loads", async () => {
      const f = new PageFrame({ frames: [] }, at);
      try {
        // Loaded from a chain begun at file load (see outside), so the runner does not tie the script's rejection to
        // this test: the rig's load check must be what fails it.
        await outside.then(() => void f.loadContentScript("made-up.js", 'Promise.reject(new URIError("made-up load rejection"));'));
      } finally {
        f.close();
      }
    });
    test("the next test, clean", async () => {
      const f = new PageFrame({ frames: [] }, at);
      try {
        await f.load();
      } finally {
        f.close();
      }
    });
    break;
  }
  case "pkx-late": {
    const { PageFrame } = await import("../pkxrig.ts");
    const f = new PageFrame({ frames: [] }, at);
    test("a passkey rig test whose page leaves a channel open", () => {
      new (f.win as unknown as { MessageChannel: new () => unknown }).MessageChannel();
      assert.equal(f.channels.length, 1, "the rig saw the channel");
    });
    // Registered after the rigs' afterEach, so it runs after it: the fault it makes after the last test is read only by
    // the rigs' after hook, which throws. The channel is left open for that hook's cleanup: an open port keeps node
    // from ending, so this file ends only if the cleanup ran.
    afterEach(() => {
      assert.throws(() => f.loadContentScript("made-up.js", 'throw new RangeError("made-up late fault");'), RangeError);
    });
    break;
  }
  case "popup-fault": {
    const { drawPopup } = await import("../popupkit.ts");
    test("a page that throws while it loads, not read", async () => {
      (await drawPopup(() => undefined, undefined, { source: throwingPage })).dispose();
    });
    break;
  }
  case "popup-clean": {
    const { drawPopup } = await import("../popupkit.ts");
    test("a page that loads cleanly", async () => {
      const p = await drawPopup(() => undefined, undefined, { source: cleanPage });
      assert.equal(p.byId("made-up").textContent, "drawn");
      p.dispose();
    });
    break;
  }
  case "popup-late": {
    const { drawPopup } = await import("../popupkit.ts");
    test("a clean test", () => {});
    // Registered after the rigs' afterEach, so it runs after it: the error it makes after the last test is read only by
    // the rigs' after hook.
    afterEach(async () => {
      (await drawPopup(() => undefined, undefined, { source: throwingPage })).dispose();
    });
    break;
  }
  case "two-faults": {
    const { World } = await import("../bgharness.ts");
    const { drawPopup } = await import("../popupkit.ts");
    test("a worker reply and a page error, both not read", async () => {
      const w = await new World().start();
      answerWithTypeError(w);
      await w.popup({ type: "status" });
      (await drawPopup(() => undefined, undefined, { source: throwingPage })).dispose();
    });
    test("the next test, clean", async () => {
      const w = await new World().start();
      assert.ok((await w.popup({ type: "status" })) !== undefined);
    });
    break;
  }
  // ---- a throw nothing catches, from a timer: the worker's, a page's, a port listener's (each made up here) ----
  case "throw-during": {
    const { World } = await import("../bgharness.ts");
    test("a worker harness test whose timer throws while the test still waits", async () => {
      await cleanWorkerTest(World)();
      throwFromATimer(new TypeError("made-up timer throw during the test"));
      await new Promise((r) => setTimeout(r, 30));
    });
    test("the next test, clean", cleanWorkerTest(World));
    break;
  }
  case "throw-ended": {
    const { World } = await import("../bgharness.ts");
    test("a worker harness test whose timer throws after its code ends", async () => {
      await cleanWorkerTest(World)();
      throwFromATimer(new TypeError("made-up timer throw after the test code ended"));
    });
    test("the next test, clean", cleanWorkerTest(World));
    break;
  }
  case "throw-last": {
    const { World } = await import("../bgharness.ts");
    test("a clean worker harness test", cleanWorkerTest(World));
    // Registered after the rigs' afterEach, so it runs after it: the throw lands after the file's last test and its
    // afterEach, where only the rigs' after hook can still read it.
    afterEach(() => throwFromATimer(new TypeError("made-up timer throw after the last test")));
    break;
  }
  case "throw-gone": {
    const { World } = await import("../bgharness.ts");
    test("a clean worker harness test, in a file whose last after hook sets a timer that throws", cleanWorkerTest(World));
    // Registered after the rigs' after hook (rigchecks.ts, loaded with the harness above), so it is the last hook to
    // run: its timer can fire only once that hook has returned, when no hook is left. No wait decides the order.
    after(() => throwFromATimer(new TypeError("made-up timer throw after every hook")));
    break;
  }
  case "throw-page": {
    const { drawPopup } = await import("../popupkit.ts");
    test("a page whose timer throws while the test still waits", async () => {
      const p = await drawPopup(() => undefined, undefined, { source: 'setTimeout(() => { throw new TypeError("made-up page timer throw"); }, 0);' });
      try {
        await p.settle(30);
      } finally {
        p.dispose();
      }
    });
    test("a page that loads cleanly", async () => {
      (await drawPopup(() => undefined, undefined, { source: cleanPage })).dispose();
    });
    break;
  }
  case "throw-port": {
    const { PkxRig, PkxWorld } = await import("../pkxrig.ts");
    test("a content script's port listener that throws while the test still waits", async () => {
      await new PkxWorld().start();
      // The worker's end of the port is taken here by a made-up listener in place of the worker's own.
      const onConnect = (globalThis as unknown as { chrome: { runtime: { onConnect: { listeners: ((p: unknown) => void)[] } } } }).chrome.runtime.onConnect;
      let workerEnd: Port | undefined;
      const real = onConnect.listeners.splice(0, onConnect.listeners.length, (p) => {
        workerEnd = p as Port;
      });
      try {
        const frame = { ports: [] as unknown[], sender: () => ({ id: "harness" }) };
        const near = (PkxRig.prototype as unknown as { connectPort: (f: unknown, name: string) => Port }).connectPort.call(undefined, frame, "made-up");
        near.onMessage.addListener(() => {
          throw new TypeError("made-up port listener throw");
        });
        workerEnd!.postMessage({ outcome: "notMine" });
        await new Promise((r) => setTimeout(r, 30));
      } finally {
        onConnect.listeners.splice(0, onConnect.listeners.length, ...real);
      }
    });
    test("the next test, clean", async () => {
      const w = await new PkxWorld().start();
      assert.ok((await w.popup({ type: "status" })) !== undefined);
    });
    break;
  }
  // ---- a page that leaves a rejection unhandled ----
  case "popup-unhandled": {
    const { drawPopup } = await import("../popupkit.ts");
    test("a page that leaves a rejection unhandled", async () => {
      // Drawn from a chain begun at file load (see outside), so the runner does not tie the page's rejection to this
      // test: the kit's own catch must be what fails it.
      const p = await outside.then(() => drawPopup(() => undefined, undefined, { source: 'Promise.reject(new TypeError("made-up page rejection"));' }));
      try {
        await p.settle(30);
      } finally {
        p.dispose();
      }
    });
    test("a page that loads cleanly", async () => {
      (await drawPopup(() => undefined, undefined, { source: cleanPage })).dispose();
    });
    break;
  }
  // ---- a listener that throws, its throw caught by the one who sent the message ----
  case "pkx-listener": {
    const { PageFrame, PkxRig } = await import("../pkxrig.ts");
    const toTab = (PkxRig.prototype as unknown as { toTab: (tabId: number, msg: unknown) => Promise<unknown> }).toTab;
    test("a content script whose runtime.onMessage listener throws, the worker's send caught", async () => {
      const f = new PageFrame({ frames: [] }, at);
      try {
        f.loadContentScript("made-up.js", 'chrome.runtime.onMessage.addListener(() => { throw new RangeError("made-up listener throw"); });');
        // As the worker's chrome.tabs.sendMessage reaches the tab (rig.toTab), its rejection caught as a worker may.
        await assert.rejects(toTab.call({ frames: [f] }, at.tabId, { type: "made-up" }), /made-up listener throw/);
      } finally {
        f.close();
      }
    });
    test("the next test, clean", async () => {
      const f = new PageFrame({ frames: [] }, at);
      try {
        await f.load();
      } finally {
        f.close();
      }
    });
    break;
  }
  case "worker-listener": {
    const { World } = await import("../bgharness.ts");
    test("a worker runtime.onMessage listener that throws, the send's rejection caught", async () => {
      const w = await new World().start();
      const listeners = w.life.onMessage.listeners;
      const real = listeners.splice(0, listeners.length, () => {
        throw new TypeError("made-up onMessage throw");
      });
      try {
        await assert.rejects(w.popup({ type: "status" }), /made-up onMessage throw/);
      } finally {
        listeners.splice(0, listeners.length, ...real);
      }
    });
    test("a worker alarms.onAlarm listener that throws, the alarm's rejection caught", async () => {
      const w = await new World().start();
      const listeners = w.life.onAlarm.listeners;
      listeners.splice(0, listeners.length, () => {
        throw new TypeError("made-up alarm throw");
      });
      await assert.rejects(w.alarm("made-up"), /made-up alarm throw/);
    });
    test("the next test, clean", cleanWorkerTest(World));
    break;
  }
  case "worker-rejects": {
    const { World } = await import("../bgharness.ts");
    test("a worker alarms.onAlarm listener that rejects, the alarm's rejection caught", async () => {
      const w = await new World().start();
      w.life.onAlarm.listeners.splice(0, w.life.onAlarm.listeners.length, async () => {
        throw new TypeError("made-up alarm rejection");
      });
      await assert.rejects(w.alarm("made-up"), /made-up alarm rejection/);
    });
    test("the next test, clean", cleanWorkerTest(World));
    break;
  }
  default:
    throw new Error(`RIG_FIXTURE has no case ${String(which)}`);
}
