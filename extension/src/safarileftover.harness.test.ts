// node --test. The Safari build has no sign-in of its own: the vault is the andvari app's. A session an earlier build of
// this extension signed in with, still found in storage at a worker start, is erased locally and never sent anywhere:
// the Safari build pins no server card, so there is nothing to check an address against before a token goes out. The
// session is left to run out on the server. The real background.ts built for Safari, through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { FORMAT_KEY, STORE_FORMAT } from "./formatwipe.ts";
import { Chain, settle, World } from "./testing/bgharness.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const HOME = "https://home.example";
const OLD = "https://old.example";
// The trusted store's keys: serverurl.ts SERVER_URL_KEY, and the two the retirement reads and writes.
const KEPT_SERVER = "serverUrl";
const DONE = "safari.ownSessionRetired";
const OWED = "safari.ownSessionRevokeOwed";
const LEFT_NS = "ns.0123456789abcdef.leftover";
// The earlier build's pair: the access token and its renewal token.
const OLD_ACCESS = "at-old-left-1";
const OLD_RENEWAL = "rt-old-left-1";

type Sent = { url: string; method: string; headers: string; body: string };

/** Every string anywhere in [v] (Maps, arrays and plain objects walked). */
function strings(v: unknown, out: string[] = []): string[] {
  if (typeof v === "string") out.push(v);
  else if (v instanceof Map) for (const [k, x] of v) strings(k, out), strings(x, out);
  else if (Array.isArray(v)) for (const x of v) strings(x, out);
  else if (v !== null && typeof v === "object" && !ArrayBuffer.isView(v)) for (const x of Object.values(v)) strings(x, out);
  return out;
}

/** True when any store of the world (IndexedDB, storage.local, storage.session) holds [text]. */
function stored(wd: World, text: string): boolean {
  const w = wd as unknown as { idb: unknown; local: unknown; session: unknown };
  return [w.idb, w.local, w.session].some((s) => strings(s).some((x) => x.includes(text)));
}

/**
 * A world whose trusted store holds what an earlier Safari build left: the app's server kept, the pair whose server-side
 * end was still owed (for [owedAt]), and a namespaced record holding the same pair. Every request the worker makes is
 * recorded whole (the full address, every header, the body as sent). [answer] is how the two servers answer.
 */
function leftoverWorld(owedAt: string, answer: (url: string) => Response | null) {
  const wd = new World();
  wd.idb.set(
    "andvari-trusted",
    new Map([
      [
        "kv",
        new Map<string, unknown>([
          [FORMAT_KEY, STORE_FORMAT], // a store of this format: the start keeps it
          [KEPT_SERVER, HOME],
          [OWED, { origin: owedAt, access: OLD_ACCESS, refresh: OLD_RENEWAL }],
          [LEFT_NS, { access: OLD_ACCESS, refresh: OLD_RENEWAL }],
        ]),
      ],
    ]),
  );
  (wd as unknown as { native: unknown }).native = async (msg: { type: string }) =>
    msg.type === "appServer" ? { ok: true, type: "appServer", url: HOME, nativeSave: false } : { ok: true, type: msg.type };
  wd.serve(HOME, new Chain({ origin: HOME }));
  wd.serve(OLD, new Chain({ origin: OLD }));
  const sent: Sent[] = [];
  const install = wd.install.bind(wd);
  wd.install = (life: unknown) => {
    install(life);
    const g = globalThis as unknown as { fetch: (input: unknown, init?: { method?: string; headers?: unknown; body?: unknown }) => Promise<Response> };
    const inner = g.fetch;
    g.fetch = async (input, init = {}) => {
      const url = typeof input === "string" ? input : String((input as { url: string }).url);
      sent.push({ url, method: init.method ?? "GET", headers: JSON.stringify(init.headers ?? {}), body: typeof init.body === "string" ? init.body : String(init.body ?? "") });
      return answer(url) ?? inner(input, init);
    };
  };
  return { wd, sent };
}

/** Waits, a bounded number of rounds, until the retirement's marker is written. */
async function retired(wd: World): Promise<boolean> {
  for (let i = 0; i < 60; i++) {
    if (wd.trusted().get(DONE) === true) return true;
    await settle();
  }
  return wd.trusted().get(DONE) === true;
}

function carriesPair(sent: Sent[]): Sent[] {
  return sent.filter((s) => [s.url, s.headers, s.body].some((x) => x.includes(OLD_ACCESS) || x.includes(OLD_RENEWAL)));
}

const ok = () => new Response("ok", { status: 200 });
const refused = () => new Response(JSON.stringify({ error: "unauthorized" }), { status: 401, headers: { "content-type": "application/json" } });

test("Safari worker start: a leftover pair owed for the current address goes out in no request, to any address", async () => {
  const { wd, sent } = leftoverWorld(HOME, (url) => (url.includes("/api/v1/auth/") ? ok() : null));
  await wd.start();
  assert.equal(await retired(wd), true, "the retirement finishes");
  assert.deepEqual(carriesPair(sent), [], "no header, body or address carries either token");
  assert.equal(sent.filter((s) => s.url.includes("/api/v1/auth/")).length, 0, "no session request is made at all");
});

test("Safari worker start: a leftover pair owed for another address goes out in no request, to any address", async () => {
  const { wd, sent } = leftoverWorld(OLD, (url) => (url.includes("/api/v1/auth/") ? ok() : null));
  await wd.start();
  assert.equal(await retired(wd), true, "the retirement finishes");
  assert.deepEqual(carriesPair(sent), []);
  assert.equal(sent.filter((s) => s.url.startsWith(OLD)).length, 0, "the old address is not dialed");
});

// The servers refuse every session request, so no server's answer can be what removes the pair.
test("Safari: the leftover pair is gone from every store afterwards, and a second start finds nothing and sends nothing", async () => {
  const { wd, sent } = leftoverWorld(HOME, (url) => (url.includes("/api/v1/auth/") ? refused() : null));
  await wd.start();
  assert.equal(await retired(wd), true);
  assert.equal(wd.trusted().has(OWED), false, "nothing is owed any more");
  assert.equal(wd.trusted().has(LEFT_NS), false, "the namespaced record is erased");
  assert.equal(stored(wd, OLD_ACCESS), false, "the access token is in no store");
  assert.equal(stored(wd, OLD_RENEWAL), false, "the renewal token is in no store");
  const before = sent.length;
  await wd.start();
  await settle(60);
  assert.deepEqual(carriesPair(sent.slice(before)), [], "the second start sends neither token");
  assert.equal(sent.slice(before).filter((s) => s.url.includes("/api/v1/auth/")).length, 0, "nor any session request");
  assert.equal(stored(wd, OLD_ACCESS) || stored(wd, OLD_RENEWAL), false);
});

test("Safari: a server that refuses every request never gets a renewal attempt from the leftover pair", async () => {
  const { wd, sent } = leftoverWorld(HOME, (url) => (url.includes("/api/v1/auth/") ? refused() : null));
  await wd.start();
  const done = await retired(wd);
  assert.equal(sent.filter((s) => s.url.includes("/auth/refresh")).length, 0, "no renewal is sent");
  assert.deepEqual(carriesPair(sent), [], "the renewal token goes nowhere");
  assert.equal(done, true, "the retirement finishes without a server's word");
  assert.equal(stored(wd, OLD_RENEWAL), false);
});
