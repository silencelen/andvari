// node --test. The test rigs' own checks that no error goes unnoticed, each shown to find a fault a test made up, and
// to find nothing in a clean run:
// - testing/bgharness.ts counts the worker's replies whose error starts with a JavaScript error class (in every rig
//   that drives a worker life), the registrations that threw while it loaded (its load records), and a throw of a
//   worker listener where a rig calls it (runtime.onMessage and alarms.onAlarm, an alarm listener's rejected promise
//   too, and the passkey rig's runtime.onConnect, runtime.onStartup and tabs.onRemoved calls);
// - testing/popupkit.ts reads every error a drawn page's kit caught;
// - testing/pkxrig.ts records a throw, or an unhandled rejection, while a content script loads, and a throw in a
//   content script's runtime.onMessage listener.
// A throw from a timer is left to node's own runner, which fails the test whose code set the timer, or the file once
// that test has ended; the "runner:" rows below pin that.
// Each check fails a test through the rigs' one shared afterEach and after (testing/rigchecks.ts), which read it
// through its take function. The first tests here read the take functions themselves, so the faults they make leave
// nothing for afterEach. The last ones prove the hooks: they run a made-up test file (testing/rigfixtures) under
// node --test in a child process, and read its exit code and its TAP output.
import { strict as assert } from "node:assert";
import { spawn } from "node:child_process";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { callWorkerListener, expectBootRecords, expectListenerThrows, expectWorkerErrors, settle, signedInWorld, takeUnexpectedWorkerErrors, World } from "./testing/bgharness.ts";
import { drawPopup, lockedStatus, takeUnexpectedPageErrors, type Answer } from "./testing/popupkit.ts";
import { noteLoadRejection, PageFrame, PkxRig, PkxWorld, takeListenerFaults, takeLoadFaults } from "./testing/pkxrig.ts";
import { addRigCheck, gatherRigFindings } from "./testing/rigchecks.ts";

type Listener = (msg: unknown, sender: unknown, sendResponse: (r: unknown) => void) => unknown;

// ---- the made-up test files, started first so they run while the tests below do ----
const FIXTURE = fileURLToPath(new URL("./testing/rigfixtures/rigfixture.ts", import.meta.url));
type Run = { code: number | null; out: string; stopped: boolean };
/** Flags that steer a test run but do not start with --test; withoutTestFlags drops these and every flag that does. */
const RUN_ONLY_FLAGS = ["--experimental-test-coverage", "--watch"];
/**
 * [execArgv] without the flags that steer a test run: each one that starts with --test, and those in RUN_ONLY_FLAGS.
 * One written without "=" also loses the next argument when that does not start with "-": node takes a flag's value
 * from the next argument only when it does not start with "-", and a test file's process gets its runner's flags as
 * they were typed, so a value written after a space arrives as an argument of its own.
 */
function withoutTestFlags(execArgv: readonly string[]): string[] {
  const kept: string[] = [];
  for (let i = 0; i < execArgv.length; i++) {
    const a = execArgv[i];
    if (!a.startsWith("--test") && !RUN_ONLY_FLAGS.includes(a)) {
      kept.push(a);
    } else if (!a.includes("=") && i + 1 < execArgv.length && !execArgv[i + 1].startsWith("-")) {
      i++;
    }
  }
  return kept;
}
/** One function per fixture run still going, each of which sends that run's runner SIGTERM. */
const endings = new Set<() => void>();
// A run still going when this file's process exits (as with --test-force-exit) gets SIGTERM then; an exiting process
// cannot follow that up. A run still going when this process is ended by a signal is sent nothing from here: a signal
// to the whole process group (a terminal's Ctrl+C) reaches it too, but one sent to this process alone (as node's runner
// does when it is itself stopped) leaves it to end on its own.
process.on("exit", () => {
  for (const term of endings) term();
});
/** Runs the made-up test file with RIG_FIXTURE=[which] under node --test (TAP) in its own process; never rejects. */
function runFixture(which: string): Promise<Run> {
  return new Promise((resolve) => {
    // NODE_TEST_CONTEXT is how a runner tells its own children to report to it; the fixture's run reports as TAP.
    const env = { ...process.env, RIG_FIXTURE: which, NODE_TEST_CONTEXT: undefined };
    // The child gets this process's node flags, so it loads the fixture as this file was loaded, less the flags that
    // steer a test run (withoutTestFlags): it sets its own reporter, and runs every test of the fixture. NODE_OPTIONS
    // reaches it unchanged, test flags given there included.
    const flags = withoutTestFlags(process.execArgv);
    // The child runs a runner, which runs the fixture in a process of its own. Both stay in this file's process group,
    // so a Ctrl+C or a hang-up reaches them as it reaches this file. A run not closed after 120 s is stopped: its runner
    // gets SIGTERM, on which node's runner sends SIGTERM on to the fixture's process (which nothing there listens for, so
    // it ends) and exits; SIGKILL follows 10 s later if the runner has still not closed, and ends the runner alone. On
    // Windows a signal ends only the runner.
    const child = spawn(process.execPath, [...flags, "--test", "--test-reporter=tap", FIXTURE], { env, stdio: ["ignore", "pipe", "pipe"] });
    let out = "";
    child.stdout.on("data", (d) => (out += d));
    child.stderr.on("data", (d) => (out += d));
    // A stopped runner can close with a code of its own (node's runner exits 1 on SIGTERM), so the code cannot tell a
    // stopped run from one that ended by itself: this flag does.
    let stopped = false;
    let force: ReturnType<typeof setTimeout> | undefined;
    const term = (): void => {
      child.kill("SIGTERM");
    };
    endings.add(term);
    const stop = setTimeout(() => {
      stopped = true;
      term();
      force = setTimeout(() => child.kill("SIGKILL"), 10_000);
    }, 120_000);
    const done = (): void => {
      clearTimeout(stop);
      clearTimeout(force);
      endings.delete(term);
    };
    child.on("error", (e) => {
      done();
      resolve({ code: -1, out: String(e), stopped });
    });
    child.on("close", (code) => {
      done();
      resolve({ code, out, stopped });
    });
  });
}
const CASES = [
  ...["worker-fault", "worker-clean", "worker-unhandled", "pkx-fault", "pkx-clean", "pkx-unhandled", "pkx-late", "popup-fault", "popup-clean", "popup-late", "two-faults"],
  ...["throw-during", "throw-ended", "throw-last", "throw-gone", "throw-page", "throw-port", "popup-unhandled", "pkx-listener", "worker-listener"],
  "worker-rejects",
  "worker-unhandled-odd",
];
const runs = new Map(CASES.map((c) => [c, runFixture(c)]));
/**
 * The closed run of [which]. One that had to be stopped (it did not end by itself in 120 s), or that a signal ended
 * (its code is null), fails the test reading it.
 */
const ran = async (which: string): Promise<Run> => {
  const run = await runs.get(which)!;
  assert.equal(run.stopped, false, `the ${which} run did not end by itself: it was stopped after 120 s:\n${run.out}`);
  assert.notEqual(run.code, null, `the ${which} run did not end by itself: a signal ended it:\n${run.out}`);
  return run;
};
const WORKER = "the worker answered or recorded an error the test did not expect";
const PAGE = "a page drawn in this test caught an error the test did not allow";
const LOAD = "a content script failed while it loaded";
const UNHANDLED = "unhandled promise rejection in the worker";
const LISTENER = "a content script's runtime.onMessage listener threw";
/** A rig's headline, then on its next line [line] whole, as a failed test's TAP shows them. */
const toldUnder = (headline: string, line: string): RegExp => new RegExp(`${headline}:\\n\\s*${line.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}$`, "m");
/** A rig's headline, then on its next lines [lines] whole, in that order and with nothing between them. */
const toldAllUnder = (headline: string, lines: string[]): RegExp =>
  new RegExp(`${headline}:${lines.map((l) => `\\n\\s*${l.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}`).join("")}$`, "m");

// A rig check made up here, whose take returns what is not text: the shared hooks must still tell it. Its take returns
// nothing until the test below fills it, so every other test's hooks read it as clean.
const MADE_UP = "a rig check made up by rigfaults.test.ts";
const madeUpLines: unknown[] = [];
addRigCheck({ headline: MADE_UP, take: () => madeUpLines.splice(0) as string[] });

test("worker harness: a reply whose error is a JavaScript error is found, unless the test expects it by name and count", async () => {
  const w = await new World().start();
  assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the start alone leaves nothing");
  const listeners = w.life.onMessage.listeners as Listener[];
  const real = listeners.splice(0);
  // A listener made up here: it answers as the worker's catch on handle() does when a handler throws a TypeError.
  const throwing: Listener = (_msg, _sender, sendResponse) => {
    Promise.reject(new TypeError("made-up handler fault")).catch((e: unknown) => sendResponse({ ok: false, error: String(e) }));
    return true;
  };
  try {
    listeners.push(throwing);
    const r = (await w.popup({ type: "status" })) as { error?: string };
    assert.equal(r.error, "TypeError: made-up handler fault", "the test sees an ordinary reply");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with TypeError: 1 seen, 0 expected; the first: TypeError: made-up handler fault"]);
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the count starts again after a take");

    expectWorkerErrors("TypeError", 1, "the made-up listener answers with one");
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "expected by name and count: nothing differs");

    expectWorkerErrors("TypeError", 2, "a count that is not met");
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with TypeError: 1 seen, 2 expected; the first: TypeError: made-up handler fault"]);

    expectWorkerErrors("RangeError", 1, "an error that never comes");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with RangeError: 0 seen, 1 expected"]);

    expectWorkerErrors("TypeError", 1, "expected by its own words", /^TypeError: made-up handler fault$/);
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "expected by name, count and words: nothing differs");

    expectWorkerErrors("TypeError", 1, "other words than the reply's", /^TypeError: another fault$/);
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), [
      "worker reply with TypeError matching /^TypeError: another fault$/: 0 seen, 1 expected",
      "worker reply with TypeError not matching /^TypeError: another fault$/: 1 seen, 0 expected; the first: TypeError: made-up handler fault",
    ]);

    // A refusal the worker means (an error code, not a JavaScript error) is an ordinary answer.
    listeners.splice(0, listeners.length, (_msg, _sender, sendResponse) => {
      sendResponse({ ok: false, error: "bad_credentials" });
      return true;
    });
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), []);
  } finally {
    listeners.splice(0, listeners.length, ...real);
  }
  assert.throws(() => expectWorkerErrors("Error", 1, "not a JavaScript error class"), /is not one of/);
  assert.throws(() => expectWorkerErrors("TypeError", 1, " "), /say why/);
  assert.throws(() => expectWorkerErrors("TypeError", 0, "no count"), /how many/);
  assert.throws(() => expectWorkerErrors("TypeError", 1, "words as a string", "TypeError" as unknown as RegExp), /is a RegExp/);
});

test("worker harness: a registration that throws while the worker loads is found, unless the test expects it", async () => {
  // A browser made up here, whose onInstalled takes no listener: the worker's registration of it (atLoad) throws.
  class NoInstalledWorld extends World {
    install(life: unknown) {
      super.install(life);
      (globalThis as unknown as { chrome: { runtime: Record<string, unknown> } }).chrome.runtime.onInstalled = {
        addListener: () => {
          throw new TypeError("made-up: no onInstalled here");
        },
      };
    }
  }
  const w = await new NoInstalledWorld().start();
  assert.ok((await w.popup({ type: "status" })) !== undefined, "the worker loaded the rest and answers");
  assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker load record runtime.onInstalled: 1 seen, 0 expected; the first: TypeError: made-up: no onInstalled here"]);

  expectBootRecords("runtime.onInstalled", 1, "the made-up browser has no onInstalled");
  await new NoInstalledWorld().start();
  assert.deepEqual(takeUnexpectedWorkerErrors(), [], "expected by label and count: nothing differs");
});

// ---- one declaration per name in a test ----
// A browser made up here, whose onInstalled takes no listener: each worker start leaves one load record under
// runtime.onInstalled.
class NoOnInstalledWorld extends World {
  install(life: unknown) {
    super.install(life);
    (globalThis as unknown as { chrome: { runtime: Record<string, unknown> } }).chrome.runtime.onInstalled = {
      addListener: () => {
        throw new TypeError("made-up: no onInstalled here");
      },
    };
  }
}
/** Causes one of each: a load record runtime.onInstalled, a worker reply with a TypeError, and a TypeError a page
 *  throws while it loads, whose kit is handed to [declare] before it is let go. */
async function causeOneOfEach(declare: (p: Awaited<ReturnType<typeof drawPopup>>) => void): Promise<void> {
  const w = await new NoOnInstalledWorld().start();
  const listeners = w.life.onMessage.listeners as Listener[];
  listeners.splice(0, listeners.length, (_msg, _sender, sendResponse) => {
    sendResponse({ ok: false, error: "TypeError: made-up handler fault" });
    return true;
  });
  await w.popup({ type: "status" });
  const p = await drawPopup(() => undefined, undefined, { source: 'throw new TypeError("made-up load fault");' });
  try {
    declare(p);
  } finally {
    p.dispose();
  }
}

test("rigs: a second declaration of a name in one test is refused at once, and the first stays as it was", async () => {
  expectWorkerErrors("TypeError", 1, "the made-up life answers with one", /^TypeError: made-up handler fault$/);
  assert.throws(() => expectWorkerErrors("TypeError", 2, "a second declaration of it"), /^Error: TypeError is already declared in this test$/);
  assert.throws(() => expectWorkerErrors("TypeError", 0, "a second one, with no count"), /how many/, "the arguments are checked first");
  expectBootRecords("runtime.onInstalled", 1, "the made-up browser has no onInstalled");
  assert.throws(() => expectBootRecords("runtime.onInstalled", 2, "a second declaration of it"), /^Error: runtime\.onInstalled is already declared in this test$/);
  assert.throws(() => expectBootRecords("runtime.onInstalled", 1, " "), /say why/, "the arguments are checked first");
  await causeOneOfEach((p) => {
    p.allowErrors("TypeError", 1, "the page is made to throw once while it loads");
    assert.throws(() => p.allowErrors("TypeError", 2, "a second declaration of it"), /^Error: allowErrors: TypeError is already declared in this test for this page$/);
    assert.throws(() => p.allowErrors("TypeError", 1, " "), /say why/, "the arguments are checked first");
  });
  // One of each was caused, as the first declarations say: had a refused one taken their place (a count of 2, or no
  // pattern), the shared afterEach would fail this test.
});

test("rigs: the next test may declare the same names again, since the shared afterEach ended the last test's declarations", async () => {
  expectWorkerErrors("TypeError", 1, "the made-up life answers with one", /^TypeError: made-up handler fault$/);
  expectBootRecords("runtime.onInstalled", 1, "the made-up browser has no onInstalled");
  await causeOneOfEach((p) => p.allowErrors("TypeError", 1, "the page is made to throw once while it loads"));
});

test("rigs: a take that returns what is not text is still told under its headline, and the findings never fail to join", async () => {
  madeUpLines.push(Object.create(null), 7, "made-up plain line");
  const odd = "a thrown value that cannot be shown as text ([object Object])";
  assert.deepEqual(await gatherRigFindings(), [`${MADE_UP}:\n${odd}\n7\nmade-up plain line`]);
  assert.deepEqual(await gatherRigFindings(), [], "the made-up take was read once");
});

test("worker harness: a clean run, signed in, stays clean", async () => {
  const { w } = await signedInWorld();
  await w.popup({ type: "status" });
  await settle();
  assert.deepEqual(takeUnexpectedWorkerErrors(), []);
});

test("passkey rig: its worker life's replies, and what the worker posts on a port, are counted as the harness's are", async () => {
  const w = await new PkxWorld().start();
  assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the start alone leaves nothing");
  const listeners = w.life.onMessage.listeners as Listener[];
  const real = listeners.splice(0, listeners.length, (_msg, _sender, sendResponse) => {
    sendResponse({ ok: false, error: "TypeError: made-up handler fault" });
    return true;
  });
  try {
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with TypeError: 1 seen, 0 expected; the first: TypeError: made-up handler fault"]);
  } finally {
    listeners.splice(0, listeners.length, ...real);
  }

  // A port a content script opens: the worker's end is taken here by a made-up listener in place of the worker's own.
  const onConnect = (globalThis as unknown as { chrome: { runtime: { onConnect: { listeners: ((p: unknown) => void)[] } } } }).chrome.runtime.onConnect;
  let workerEnd: { postMessage: (m: unknown) => void } | undefined;
  const realConnect = onConnect.listeners.splice(0, onConnect.listeners.length, (p) => {
    workerEnd = p as { postMessage: (m: unknown) => void };
  });
  try {
    const frame = { ports: [] as unknown[], sender: () => ({ id: "harness" }) };
    (PkxRig.prototype as unknown as { connectPort: (f: unknown, name: string) => unknown }).connectPort.call(undefined, frame, "made-up");
    workerEnd!.postMessage({ outcome: "notMine" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "a port message the worker posts today carries no error");
    workerEnd!.postMessage({ error: "RangeError: made-up port fault" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with RangeError: 1 seen, 0 expected; the first: RangeError: made-up port fault"]);
  } finally {
    onConnect.listeners.splice(0, onConnect.listeners.length, ...realConnect);
  }
});

test("popup kit: a throw while a page loads is found, unless the test allows that class with its count", async () => {
  const throwing = 'throw new TypeError("made-up load fault");';
  const found = "a page the test wrote: TypeError: made-up load fault";
  const p = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    assert.equal(p.errors.length, 1, "the kit caught it");
    assert.deepEqual(takeUnexpectedPageErrors(), [found]);
    assert.deepEqual(takeUnexpectedPageErrors(), [], "an error is told once");
  } finally {
    p.dispose();
  }

  const q = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    q.allowErrors("RangeError", 1, "another class does not allow this error, and is told when it never comes");
    assert.deepEqual(takeUnexpectedPageErrors(), [found, "a page the test wrote: RangeError: 0 caught, 1 allowed"]);
  } finally {
    q.dispose();
  }

  const r = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    r.allowErrors("TypeError", 1, "this page is made to throw once while it loads");
    assert.deepEqual(takeUnexpectedPageErrors(), [], "allowed by class and count: nothing is told");
    assert.deepEqual(takeUnexpectedPageErrors(), [], "the allowance ended with that read (one kept would now be told as never come)");
    assert.throws(() => r.allowErrors("Error", 1, "not a JavaScript error class"), /is not one of/);
    assert.throws(() => r.allowErrors("TypeError", 0, "no count"), /how many/);
    assert.throws(() => r.allowErrors("TypeError", 1, " "), /say why/);
  } finally {
    r.dispose();
  }

  const s = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    s.allowErrors("TypeError", 2, "a count that is not met");
    assert.deepEqual(takeUnexpectedPageErrors(), ["a page the test wrote: TypeError: 1 caught, 2 allowed"]);
  } finally {
    s.dispose();
  }

  // A test that empties the kit's errors hides nothing from the check, which keeps its own list.
  const t = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    t.errors.length = 0;
    assert.deepEqual(takeUnexpectedPageErrors(), [found]);
  } finally {
    t.dispose();
  }
});

test("popup kit: a page error that cannot be shown as text is still told, and the allowances still end with that read", async () => {
  const p = await drawPopup(() => undefined, undefined, { source: "throw Object.create(null);" });
  try {
    p.allowErrors("RangeError", 1, "an allowance never met: it is told once, then it ends");
    assert.deepEqual(takeUnexpectedPageErrors(), [
      "a page the test wrote: a thrown value that cannot be shown as text ([object Object])",
      "a page the test wrote: RangeError: 0 caught, 1 allowed",
    ]);
    assert.deepEqual(takeUnexpectedPageErrors(), [], "the allowance ended with that read, so the next test is not charged with it");
  } finally {
    p.dispose();
  }
});

test("popup kit: a page that loads cleanly, and the real popup, leave nothing", async () => {
  const p = await drawPopup(() => undefined, undefined, { source: 'document.getElementById("made-up").textContent = "drawn";' });
  try {
    assert.equal(p.byId("made-up").textContent, "drawn");
    assert.deepEqual(takeUnexpectedPageErrors(), []);
  } finally {
    p.dispose();
  }
  const answer: Answer = (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return { ...lockedStatus };
      default:
        return undefined;
    }
  };
  const real = await drawPopup(answer);
  try {
    await real.settle();
    assert.deepEqual(real.errors, []);
    assert.deepEqual(takeUnexpectedPageErrors(), []);
  } finally {
    real.dispose();
  }
});

// A frame with no worker behind it: enough for a load, which reaches no worker.
const frameAt = (tabId: number) => new PageFrame({ frames: [] }, { url: "https://example.com/", tabId });

test("passkey rig: a throw while the passkey relay loads is found", async () => {
  const f = frameAt(1);
  // A page made up here, whose window takes no listener: the real relay's first step while it loads throws.
  (f.win as unknown as { addEventListener: () => void }).addEventListener = () => {
    throw new TypeError("made-up: this window takes no listener");
  };
  try {
    await assert.rejects(f.load(), /made-up: this window takes no listener/, "the throw still reaches the caller");
    assert.deepEqual(takeLoadFaults(), ["passkey-relay.ts: a throw while it loaded: TypeError: made-up: this window takes no listener"]);
    assert.deepEqual(takeLoadFaults(), [], "the record starts again after a take");
  } finally {
    f.close();
  }
});

test("passkey rig: a content script that throws, or leaves a rejection unhandled, while it loads is found", async () => {
  const f = frameAt(2);
  try {
    assert.throws(() => f.loadContentScript("made-up.js", 'throw new RangeError("made-up load fault");'), RangeError);
    assert.deepEqual(takeLoadFaults(), ["made-up.js: a throw while it loaded: RangeError: made-up load fault"]);

    // The rejection below is left unhandled on purpose: while it lands, the rig's own listener is the only one, so
    // the test runner does not fail this test for it (its listeners are put back right after).
    const runner = process.listeners("unhandledRejection");
    process.removeAllListeners("unhandledRejection");
    process.on("unhandledRejection", noteLoadRejection);
    try {
      f.loadContentScript("made-up.js", 'Promise.reject(new URIError("made-up rejection"));');
      // A rejection the test makes outside any load is not a load fault (the worker harness's own check covers it).
      void Promise.reject(new URIError("made outside a load"));
      await settle();
    } finally {
      process.removeAllListeners("unhandledRejection");
      for (const l of runner) process.on("unhandledRejection", l);
    }
    assert.deepEqual(takeLoadFaults(), ["made-up.js: an unhandled rejection while it loaded: URIError: made-up rejection"]);
  } finally {
    f.close();
  }
});

test("passkey rig: the relay and the page script, loaded cleanly in either order, leave nothing", async () => {
  const f = frameAt(3);
  const g = frameAt(4);
  try {
    await f.load();
    await g.loadPageFirst();
    await settle();
    assert.deepEqual(takeLoadFaults(), []);
  } finally {
    f.close();
    g.close();
  }
});

test("worker harness: a worker listener that throws as it is called is found, unless the test expects it by event and count", async () => {
  const w = await new World().start();
  const listeners = w.life.onMessage.listeners as Listener[];
  const alarms = w.life.onAlarm.listeners as ((alarm: unknown) => unknown)[];
  const real = listeners.splice(0);
  const realAlarms = alarms.splice(0);
  const throwing = (): never => {
    throw new TypeError("made-up onMessage throw");
  };
  try {
    listeners.push(throwing);
    await assert.rejects(w.popup({ type: "status" }), /made-up onMessage throw/, "the send still rejects as before");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker listener throw in runtime.onMessage: 1 seen, 0 expected; the first: TypeError: made-up onMessage throw"]);
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the count starts again after a take");

    // A listener that throws after another has answered: the send has settled, so the throw reached nobody.
    listeners.splice(0, listeners.length, (_msg, _sender, sendResponse) => {
      sendResponse({ ok: true });
      return true;
    }, throwing);
    assert.deepEqual(await w.popup({ type: "status" }), { ok: true }, "the test sees an ordinary reply");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker listener throw in runtime.onMessage: 1 seen, 0 expected; the first: TypeError: made-up onMessage throw"]);

    listeners.splice(0, listeners.length, throwing);
    expectListenerThrows("runtime.onMessage", 1, "the made-up listener throws once");
    await assert.rejects(w.popup({ type: "status" }), /made-up onMessage throw/);
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "expected by event and count: nothing differs");

    alarms.push(() => {
      throw new RangeError("made-up alarm throw");
    });
    await assert.rejects(w.alarm("made-up"), /made-up alarm throw/, "the alarm still rejects as before");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker listener throw in alarms.onAlarm: 1 seen, 0 expected; the first: RangeError: made-up alarm throw"]);
    expectListenerThrows("alarms.onAlarm", 2, "a count that is not met");
    await assert.rejects(w.alarm("made-up"));
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker listener throw in alarms.onAlarm: 1 seen, 2 expected; the first: RangeError: made-up alarm throw"]);
  } finally {
    listeners.splice(0, listeners.length, ...real);
    alarms.splice(0, alarms.length, ...realAlarms);
  }
  await w.alarm("autolock");
  assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the worker's own listeners, called, leave nothing");
  assert.throws(() => expectListenerThrows("runtime.onMessage", 0, "no count"), /how many/);
  assert.throws(() => expectListenerThrows("runtime.onMessage", 1, " "), /say why/);
});

test("passkey rig: a throw in a content script's runtime.onMessage listener is found, and the worker's send still rejects", async () => {
  const f = frameAt(5);
  const toTab = (PkxRig.prototype as unknown as { toTab: (tabId: number, msg: unknown) => Promise<unknown> }).toTab;
  try {
    f.loadContentScript("made-up.js", 'chrome.runtime.onMessage.addListener(() => { throw new RangeError("made-up listener throw"); });');
    await assert.rejects(toTab.call({ frames: [f] }, 5, { type: "made-up" }), /made-up listener throw/);
    assert.deepEqual(takeListenerFaults(), ["made-up.js: a throw in its runtime.onMessage listener: RangeError: made-up listener throw"]);
    assert.deepEqual(takeListenerFaults(), [], "the record starts again after a take");
    assert.deepEqual(takeLoadFaults(), [], "the script loaded cleanly: no load fault");
  } finally {
    f.close();
  }
});

test("passkey rig: a worker runtime.onConnect listener that throws as a port opens is found, and the throw still reaches the caller", async () => {
  await new PkxWorld().start();
  const onConnect = (globalThis as unknown as { chrome: { runtime: { onConnect: { listeners: ((p: unknown) => void)[] } } } }).chrome.runtime.onConnect;
  const connectPort = (PkxRig.prototype as unknown as { connectPort: (f: unknown, name: string) => unknown }).connectPort;
  const real = onConnect.listeners.splice(0, onConnect.listeners.length, () => {
    throw new TypeError("made-up onConnect throw");
  });
  try {
    const frame = { ports: [] as unknown[], sender: () => ({ id: "harness" }) };
    assert.throws(() => connectPort.call(undefined, frame, "made-up"), /made-up onConnect throw/, "the throw still reaches the caller");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker listener throw in runtime.onConnect: 1 seen, 0 expected; the first: TypeError: made-up onConnect throw"]);
  } finally {
    onConnect.listeners.splice(0, onConnect.listeners.length, ...real);
  }
});

type ChromeEvent = { listeners: (() => void)[] };
const chromeEvents = (): { tabs: { onRemoved: ChromeEvent }; runtime: { onStartup: ChromeEvent } } =>
  (globalThis as unknown as { chrome: { tabs: { onRemoved: ChromeEvent }; runtime: { onStartup: ChromeEvent } } }).chrome;

test("passkey rig: a worker tabs.onRemoved listener that throws as the rig closes a tab is found, and the throw still reaches the caller", async () => {
  await new PkxWorld().start();
  const onRemoved = chromeEvents().tabs.onRemoved;
  const leave = (PkxRig.prototype as unknown as { leave: (f: unknown) => Promise<void> }).leave;
  const real = onRemoved.listeners.splice(0, onRemoved.listeners.length, () => {
    throw new TypeError("made-up onRemoved throw");
  });
  try {
    const frame = { calls: [], close: () => undefined, tabId: 9 };
    await assert.rejects(leave.call({ world: { tabs: new Map() } }, frame), /made-up onRemoved throw/, "the throw still reaches the caller");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker listener throw in tabs.onRemoved: 1 seen, 0 expected; the first: TypeError: made-up onRemoved throw"]);
  } finally {
    onRemoved.listeners.splice(0, onRemoved.listeners.length, ...real);
  }
});

test("passkey rig: a worker runtime.onStartup listener that throws as the rig restarts the browser is found, and the throw still reaches the caller", async () => {
  await new PkxWorld().start();
  const onStartup = chromeEvents().runtime.onStartup;
  const restart = (PkxRig.prototype as unknown as { restart: (o: unknown) => Promise<unknown> }).restart;
  const real = onStartup.listeners.splice(0, onStartup.listeners.length, () => {
    throw new TypeError("made-up onStartup throw");
  });
  try {
    // A stand-in world whose start makes no worker life: the rig's restart reaches its onStartup calls at once.
    const rig = { world: { session: new Map(), start: async () => undefined } };
    await assert.rejects(restart.call(rig, { browserRestart: true }), /made-up onStartup throw/, "the throw still reaches the caller");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker listener throw in runtime.onStartup: 1 seen, 0 expected; the first: TypeError: made-up onStartup throw"]);
  } finally {
    onStartup.listeners.splice(0, onStartup.listeners.length, ...real);
  }
});

test("worker harness: an expectation of listener throws for an event no rig counts is refused", () => {
  assert.throws(() => expectListenerThrows("runtime.onMesage", 1, "a misspelt event"), /^Error: runtime\.onMesage is not one of runtime\.onMessage, /);
  assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the refused expectation was not kept");
});

test("worker harness and passkey rig: a thrown value that cannot be shown as text is still recorded, and is what goes on to the caller", async () => {
  const odd = Object.create(null) as object;
  assert.throws(
    () =>
      callWorkerListener("alarms.onAlarm", () => {
        throw odd;
      }),
    (e: unknown) => e === odd,
    "the value thrown is what goes on",
  );
  const shown = "a thrown value that cannot be shown as text ([object Object])";
  assert.deepEqual(takeUnexpectedWorkerErrors(), [`worker listener throw in alarms.onAlarm: 1 seen, 0 expected; the first: ${shown}`]);
  const f = frameAt(6);
  const toTab = (PkxRig.prototype as unknown as { toTab: (tabId: number, msg: unknown) => Promise<unknown> }).toTab;
  try {
    f.loadContentScript("made-up.js", "chrome.runtime.onMessage.addListener(() => { throw Object.create(null); });");
    await assert.rejects(toTab.call({ frames: [f] }, 6, { type: "made-up" }), (e: unknown) => e !== null && typeof e === "object" && Object.getPrototypeOf(e) === null);
    assert.deepEqual(takeListenerFaults(), [`made-up.js: a throw in its runtime.onMessage listener: ${shown}`]);
  } finally {
    f.close();
  }
});

// ---- the shared hooks themselves, in a made-up test file run under node --test ----

test("fixture runs: the flags that steer a test run are left out, with a value written after a space", () => {
  assert.deepEqual(withoutTestFlags(["--test-name-pattern", "x", "--import", "y"]), ["--import", "y"], "a value after a space goes with its flag");
  assert.deepEqual(withoutTestFlags(["--test-name-pattern=x", "--import", "y"]), ["--import", "y"], "a value after = is part of the flag");
  assert.deepEqual(withoutTestFlags(["--test-only", "--import", "y", "--test-force-exit"]), ["--import", "y"], "a flag with no value takes nothing after it");
  assert.deepEqual(withoutTestFlags(["--watch", "--experimental-test-coverage", "--import", "y"]), ["--import", "y"], "the flags node's own runner leaves out");
  assert.deepEqual(withoutTestFlags(["--experimental-strip-types", "--import", "y"]), ["--experimental-strip-types", "--import", "y"], "other flags are kept");
});

test("shared hooks: a worker reply with a JavaScript error fails the test that did not read it; a clean file passes", async () => {
  const fault = await ran("worker-fault");
  assert.notEqual(fault.code, 0, fault.out);
  assert.match(fault.out, /^not ok 1 - a worker reply with a TypeError, not read$/m, fault.out);
  assert.ok(fault.out.includes(WORKER) && fault.out.includes("TypeError: made-up handler fault"), fault.out);
  const clean = await ran("worker-clean");
  assert.equal(clean.code, 0, clean.out);
  assert.match(clean.out, /^ok 1 - a worker life that answers cleanly$/m, clean.out);
});

test("shared hooks: the passkey rig's worker replies and its content-script load faults fail their tests; a clean file passes", async () => {
  const fault = await ran("pkx-fault");
  assert.notEqual(fault.code, 0, fault.out);
  assert.match(fault.out, /^not ok 1 - a passkey rig worker reply with a TypeError, not read$/m, fault.out);
  assert.match(fault.out, /^not ok 2 - a content script that throws while it loads, the throw caught by the test$/m, fault.out);
  assert.ok(fault.out.includes(WORKER) && fault.out.includes(LOAD) && fault.out.includes("made-up.js: a throw while it loaded: RangeError: made-up load fault"), fault.out);
  const clean = await ran("pkx-clean");
  assert.equal(clean.code, 0, clean.out);
  assert.match(clean.out, /^ok 1 - a passkey rig worker life and a relay load, both clean$/m, clean.out);
});

test("shared hooks: a page error fails the test that did not read it, and one caught after the last test fails the after hook; a clean file passes", async () => {
  const fault = await ran("popup-fault");
  assert.notEqual(fault.code, 0, fault.out);
  assert.match(fault.out, /^not ok 1 - a page that throws while it loads, not read$/m, fault.out);
  assert.ok(fault.out.includes(PAGE) && fault.out.includes("a page the test wrote: TypeError: made-up load fault"), fault.out);
  const late = await ran("popup-late");
  assert.notEqual(late.code, 0, late.out);
  assert.match(late.out, /^ok 1 - a clean test$/m, "the test itself passed: the after hook found the error");
  assert.ok(late.out.includes(PAGE), late.out);
  const clean = await ran("popup-clean");
  assert.equal(clean.code, 0, clean.out);
  assert.match(clean.out, /^ok 1 - a page that loads cleanly$/m, clean.out);
});

test("shared hooks: two rigs' faults in one test are told together in that test, and the next test passes", async () => {
  const run = await ran("two-faults");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a worker reply and a page error, both not read$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.ok(run.out.includes(WORKER) && run.out.includes(PAGE), run.out);
});

// The two runs below leave a rejection unhandled in work the runner cannot tie to the test (see the fixture), so the
// runner only notes it, and the test fails only because the rigs' shared afterEach finds it.
test("shared hooks: a rejection left unhandled, landing a timer turn after the test's code ends, fails that test in the worker harness's words; the next test passes", async () => {
  const run = await ran("worker-unhandled");
  assert.notEqual(run.code, 0, run.out);
  // Not ok 1 with ok 2: the hook's settle step let the rejection land before the take, so it is told in its own test.
  assert.match(run.out, /^not ok 1 - a worker harness test that leaves a rejection unhandled, landing a timer turn after it ends$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.match(run.out, toldUnder(UNHANDLED, "TypeError: made-up rejection a turn later"), run.out);
});

test("shared hooks: rejections left unhandled whose stack is not text, or cannot be read, are each told in that test beside a plain one; the next test passes", async () => {
  const run = await ran("worker-unhandled-odd");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a worker harness test that leaves rejections unhandled whose stack is not text or cannot be read$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  const told = ["Error: made-up rejection whose stack is not text", "Error: made-up rejection whose stack cannot be read", "made-up rejection beside them"];
  assert.match(run.out, toldAllUnder(UNHANDLED, told), run.out);
});

test("shared hooks: a content script that leaves a rejection unhandled while it loads fails its test as a load fault; the next test passes", async () => {
  const run = await ran("pkx-unhandled");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a content script that leaves a rejection unhandled while it loads$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.match(run.out, toldUnder(LOAD, "made-up.js: an unhandled rejection while it loaded: URIError: made-up load rejection"), run.out);
});

test("shared hooks: when the after hook throws, the passkey rig's page channels are still closed, so the run ends and tells the fault", async () => {
  // ran() fails this test if the run was stopped after 120 s, or closed with no code (a signal ended it).
  const run = await ran("pkx-late");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^ok 1 - a passkey rig test whose page leaves a channel open$/m, run.out);
  assert.match(run.out, toldUnder(LOAD, "made-up.js: a throw while it loaded: RangeError: made-up late fault"), run.out);
});

// ---- a throw nothing catches, from a timer: what node's own runner does with it (no rig listens for one) ----
// The runs below prove the runner's own handling on the Node they were written on (Node 22). They read only what a
// later Node is not expected to word differently: the run's exit code, which test or file failed, the failure type the
// TAP gives a failed test, and the made-up throw's own words. If a later Node stops failing these runs, these tests
// fail; a rig capture (uncaughtExceptionMonitor in rigchecks.ts) is the fix then.
const escaped = (s: string): string => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
/** The TAP block under the failed test [name]: the indented lines after its "not ok" line (empty when it did not fail). */
const failedBlock = (out: string, name: string): string => new RegExp(`^not ok \\d+ - ${escaped(name)}\\n((?:[ \\t].*\\n)*)`, "m").exec(out)?.[1] ?? "";
/** The runner's own failure of the test [name] for a throw it tied to that test: in that test's own block, the failure
 *  type is an uncaught exception and the error holds the throw's words [message]. */
const failedByRunner = (out: string, name: string, message: string): boolean => {
  const block = failedBlock(out, name);
  return /^\s*failureType: *['"]?uncaughtException['"]?$/m.test(block) && block.includes(message);
};
/** True when the one failed line of the run is the file's own: no test failed. The runner names the file by its path,
 *  as given or from its own working directory (this process's, which the child shares), with TAP's escapes ("\\" and
 *  "\#"); the name, read back, must be the fixture's path itself, spaces in it included. */
const onlyTheFileFailed = (out: string): boolean => {
  const failed = [...out.matchAll(/^not ok \d+ - (.*)$/gm)];
  return failed.length === 1 && resolve(failed[0][1].replace(/\\([\\#])/g, "$1")) === FIXTURE;
};
/** The line of the fixture that holds [words] (1-based, 0 when none): where the hook that throws them is registered. */
const fixtureLineOf = (words: string): number => readFileSync(FIXTURE, "utf8").split("\n").findIndex((l) => l.includes(words)) + 1;
/** True when one line of the run's TAP comments names the fixture at [line] and, on that same line, quotes the
 *  throw's words [error]: the runner told that throw as coming from the hook registered at that line. */
const toldFromFixtureLine = (out: string, line: number, error: string): boolean =>
  line > 0 && new RegExp(`^# .*rigfixture\\.ts:${line}:\\d+\\b.*"${escaped(error)}"`, "m").test(out);

test("runner: a timer that throws while its test still runs (the worker's, a page's, a port listener's) fails that test as an uncaught exception; the next test passes", async () => {
  for (const [which, name, error, next] of [
    ["throw-during", "a worker harness test whose timer throws while the test still waits", "made-up timer throw during the test", "the next test, clean"],
    ["throw-page", "a page whose timer throws while the test still waits", "made-up page timer throw", "a page that loads cleanly"],
    ["throw-port", "a content script's port listener that throws while the test still waits", "made-up port listener throw", "the next test, clean"],
  ] as const) {
    const run = await ran(which);
    assert.notEqual(run.code, 0, run.out);
    assert.match(run.out, new RegExp(`^not ok 1 - ${name}$`, "m"), run.out);
    assert.match(run.out, new RegExp(`^ok 2 - ${next}$`, "m"), run.out);
    assert.ok(failedByRunner(run.out, name, error), run.out);
  }
});

test("runner: a timer throw that lands after its test's code ended, while the rigs' afterEach still settles, fails that test; the next test passes", async () => {
  const run = await ran("throw-ended");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a worker harness test whose timer throws after its code ends$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.ok(failedByRunner(run.out, "a worker harness test whose timer throws after its code ends", "made-up timer throw after the test code ended"), run.out);
});

test("runner: a timer throw that lands after the file's last test and its afterEach, or after every hook, fails the run, not a test; the runner tells the throw", async () => {
  for (const [which, name, words] of [
    ["throw-last", "a clean worker harness test", "made-up timer throw after the last test"],
    ["throw-gone", "a clean worker harness test, in a file whose last after hook sets a timer that throws", "made-up timer throw after every hook"],
  ] as const) {
    const run = await ran(which);
    assert.notEqual(run.code, 0, run.out);
    assert.match(run.out, new RegExp(`^ok 1 - ${escaped(name)}$`, "m"), `the test itself passed:\n${run.out}`);
    assert.ok(onlyTheFileFailed(run.out), `the file is what fails, and no test:\n${run.out}`);
    // One line of the runner's: the fixture's hook, by the line it is registered at, and "TypeError: " then the words
    // in quotes, as the runner tells a throw (the fixture's source line reads them otherwise).
    const line = fixtureLineOf(`new TypeError("${words}")`);
    assert.ok(toldFromFixtureLine(run.out, line, `TypeError: ${words}`), `the runner tells the throw, from the hook at line ${line}:\n${run.out}`);
  }
});

test("shared hooks: a page that leaves a rejection unhandled fails its test in the popup kit's words; the next test passes", async () => {
  const run = await ran("popup-unhandled");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a page that leaves a rejection unhandled$/m, run.out);
  assert.match(run.out, /^ok 2 - a page that loads cleanly$/m, run.out);
  assert.match(run.out, toldUnder(PAGE, "a page the test wrote: TypeError: made-up page rejection"), run.out);
});

test("shared hooks: a throw in a content script's runtime.onMessage listener fails its test, though the worker's send caught it; the next test passes", async () => {
  const run = await ran("pkx-listener");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a content script whose runtime\.onMessage listener throws, the worker's send caught$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.match(run.out, toldUnder(LISTENER, "made-up.js: a throw in its runtime.onMessage listener: RangeError: made-up listener throw"), run.out);
});

test("shared hooks: a worker listener that throws as it is called fails its test, though the test caught the rejection; the next test passes", async () => {
  const run = await ran("worker-listener");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a worker runtime\.onMessage listener that throws, the send's rejection caught$/m, run.out);
  assert.match(run.out, /^not ok 2 - a worker alarms\.onAlarm listener that throws, the alarm's rejection caught$/m, run.out);
  assert.match(run.out, /^ok 3 - the next test, clean$/m, run.out);
  assert.match(run.out, toldUnder(WORKER, "worker listener throw in runtime.onMessage: 1 seen, 0 expected; the first: TypeError: made-up onMessage throw"), run.out);
  assert.match(run.out, toldUnder(WORKER, "worker listener throw in alarms.onAlarm: 1 seen, 0 expected; the first: TypeError: made-up alarm throw"), run.out);
});

test("shared hooks: a worker alarms.onAlarm listener whose promise rejects fails its test, though the test caught the alarm's rejection; the next test passes", async () => {
  const run = await ran("worker-rejects");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a worker alarms\.onAlarm listener that rejects, the alarm's rejection caught$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.match(run.out, toldUnder(WORKER, "worker listener throw in alarms.onAlarm: 1 seen, 0 expected; the first: TypeError: made-up alarm rejection"), run.out);
});
