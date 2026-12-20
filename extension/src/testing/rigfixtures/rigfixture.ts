// A test file made up for rigfaults.test.ts, which runs it under node --test in a child process: it proves that the
// rigs' shared afterEach and after (rigchecks.ts) turn a fault a rig recorded into a failed test, and leave a clean test
// alone. The environment variable RIG_FIXTURE picks the case. It is not a .test.ts file, so the suite's own pattern
// never runs it, and nothing here is shipped.
import { strict as assert } from "node:assert";
import { afterEach, test } from "node:test";

type Listener = (msg: unknown, sender: unknown, sendResponse: (r: unknown) => void) => unknown;
type Life = { life: { onMessage: { listeners: Listener[] } }; popup: (msg: unknown) => Promise<unknown> };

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
function rejectAfterATurn(e: Error): void {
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
  default:
    throw new Error(`RIG_FIXTURE has no case ${String(which)}`);
}
