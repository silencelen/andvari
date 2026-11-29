import { beforeAll, describe, expect, it } from "vitest";
import { ApiError, TrafficStoppedError } from "../api/client";
import { type KeyValue, memoryStorage } from "../api/devicesecret";
import type { AccountStateResponseV2 } from "../api/wire";
import { adAccountState } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { ACCOUNT_STATE_FULL, type AccountDocument, type AccountLimits, DEFAULT_LIMITS, decodeDocument, mergeDocuments, sealedChars, withAccepted } from "./accountdoc";
import { AccountStateStore, openAccountBlob } from "./accountdocstore";

const USER = "11111111-1111-4111-8111-111111111111";
const OWNER = "22222222-2222-4222-8222-222222222222";
const VA = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const VB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const VC = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const VD = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const CU = "0b8f6b0e-5a4c-4d5e-9f1a-2b3c4d5e6f70";
const G = "0a".repeat(32);
const H1 = "11".repeat(32);
const H2 = "22".repeat(32);
const FP = "ab".repeat(32);

const rec = (seq: number, hash: string, more = ""): string => `{"genesisHash":"${G}","seq":${seq},"hash":"${hash}"${more}}`;
const obj = (m: Record<string, string>): string => `{${Object.entries(m).map(([k, v]) => `"${k}":${v}`).join(",")}}`;
const docText = (seq: number, vaults: Record<string, string>, more = ""): string =>
  `{"v":2,"userId":"${USER}","seq":${seq},"vaults":${obj(vaults)},"accepted":{}${more}}`;
const CONTACT = `{"userId":"${CU}","identityPub":"dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio","label":"QWxpY2U","method":"link","verifiedAt":10,"compared":true,"madeOn":"d0000000-0000-4000-8000-000000000001"}`;

function decoded(text: string): AccountDocument {
  const d = decodeDocument(USER, text);
  expect(d).not.toBeNull();
  return d!.document;
}

function deferred(): { p: Promise<void>; resolve: () => void } {
  let resolve!: () => void;
  const p = new Promise<void>((r) => (resolve = r));
  return { p, resolve };
}

const turns = async (n = 5): Promise<void> => {
  for (let i = 0; i < n; i++) await new Promise((r) => setTimeout(r, 0));
};

class Srv {
  sealed: string | null = null;
  cas = 0;
  calls: string[] = [];
  serve: string | null = null;
  getGates: (Promise<void> | null)[] = [];
  before: ((s: Srv) => unknown) | null = null;
  after: ((s: Srv) => unknown) | null = null;
  get puts(): number {
    return this.calls.filter((c) => c === "put").length;
  }
  async accountState(): Promise<AccountStateResponseV2> {
    this.calls.push("get");
    const snap = { sealedState: this.serve ?? this.sealed, seq: this.cas };
    const g = this.getGates.shift();
    if (g) await g;
    return snap;
  }
  async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
    this.calls.push("put");
    const e = this.before?.(this);
    if (e) throw e;
    if (baseSeq !== this.cas) throw new ApiError(409, "stale_state", "stale");
    this.sealed = sealedState;
    this.cas++;
    const a = this.after?.(this);
    if (a) throw a;
    return { sealedState, seq: this.cas };
  }
}

describe("the write-back of a gained parted mark under hostile conditions", () => {
  let uvk: Uint8Array;
  const sealText = (text: string): string => toB64(seal(uvk, utf8(text), adAccountState(USER)));
  const onServer = (s: Srv): AccountDocument => decoded(openAccountBlob(uvk, USER, s.sealed!)!);
  beforeAll(async () => {
    await initSodium();
    uvk = randomBytes(32);
  });

  async function holding(server: Srv, text = docText(2, { [VA]: rec(5, H1, `,"parted":3`) }), storage: KeyValue = memoryStorage(), limits: AccountLimits = DEFAULT_LIMITS) {
    server.sealed = sealText(text);
    server.cas = 1;
    const store = new AccountStateStore(USER, uvk, server, storage, limits);
    expect((await store.read()).kind).toBe("ok");
    expect(server.calls).toEqual(["get"]);
    server.calls = [];
    return store;
  }

  const acceptVB = (d: AccountDocument) => withAccepted(d, { vaultId: VB, owner: OWNER, addSeq: 0, at: 1, decision: "accept" });

  it("a served copy without the mark (and without the vault's record at all) costs one get and one put, and the server and a second store then hold the mark", async () => {
    for (const older of [docText(1, { [VA]: rec(5, H1) }), docText(1, {})]) {
      const server = new Srv();
      const store = await holding(server);
      server.sealed = sealText(older);
      const r = await store.read();
      expect(server.calls).toEqual(["get", "put"]);
      expect(r.kind === "ok" && r.document.vaults.get(VA)?.parted).toBe(3);
      expect(onServer(server).vaults.get(VA)?.parted).toBe(3);
      const other = new AccountStateStore(USER, uvk, server, memoryStorage());
      const o = await other.read();
      expect(o.document.vaults.get(VA)?.parted).toBe(3);
      expect(server.puts).toBe(1);
    }
  });

  it("a served copy with a larger mark is overwritten by the smaller mark held here", async () => {
    const server = new Srv();
    const store = await holding(server);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1, `,"parted":9`) }));
    await store.read();
    expect(server.calls).toEqual(["get", "put"]);
    expect(onServer(server).vaults.get(VA)?.parted).toBe(3);
  });

  it("a mark only the served copy carries, and documents without marks, cost exactly one get and no put", async () => {
    const s1 = new Srv();
    const a = await holding(s1, docText(2, { [VA]: rec(5, H1) }));
    s1.sealed = sealText(docText(3, { [VA]: rec(5, H1, `,"parted":2`), [VB]: rec(1, H2, `,"parted":0`) }));
    const ra = await a.read();
    expect(ra.document.vaults.get(VA)?.parted).toBe(2);
    expect(s1.calls).toEqual(["get"]);
    await a.read();
    expect(s1.calls).toEqual(["get", "get"]);

    const s2 = new Srv();
    const b = await holding(s2, docText(2, { [VA]: rec(5, H1) }));
    s2.sealed = sealText(docText(1, { [VA]: rec(4, H2) }));
    await b.read();
    s2.sealed = sealText(docText(5, { [VA]: rec(9, H2), [VB]: rec(1, H1) }));
    await b.read();
    expect(s2.calls).toEqual(["get", "get"]);
  });

  const failures: [string, (s: Srv) => void, number][] = [
    ["no connection", (s) => (s.before = () => new ApiError(0, "network", "no connection")), 1],
    ["a server error", (s) => (s.before = () => new ApiError(500, "server_error", "boom")), 1],
    ["the traffic gate before sending", (s) => (s.before = () => new TrafficStoppedError("stopped", false)), 1],
    ["a conflict", (s) => (s.before = (x) => { x.sealed = sealText(docText(4, { [VA]: rec(7, H2) })); x.cas++; x.before = null; return null; }), 1],
    ["landed, answer lost", (s) => (s.after = (x) => { x.after = null; return new ApiError(0, "network", "lost"); }), 1],
    ["landed, answer dropped by the gate", (s) => (s.after = (x) => { x.after = null; return new TrafficStoppedError("stopped", true); }), 1],
  ];
  it.each(failures)("a failed write-back (%s) leaves the read's answer as without it, keeps the mark, and the next own update is written", async (_, arm, tried) => {
    const server = new Srv();
    const store = await holding(server);
    const older = docText(3, { [VA]: rec(6, H2) });
    server.sealed = sealText(older);
    arm(server);
    const expected = mergeDocuments(store.local(), decoded(older), DEFAULT_LIMITS);
    const r = await store.read();
    expect(r).toEqual({ kind: "ok", document: expected.document, anomalies: expected.anomalies, dropped: 0 });
    expect(server.puts).toBe(tried);
    expect(store.local()).toEqual(expected.document);
    expect(store.local().vaults.get(VA)?.parted).toBe(3);
    expect(store.highWater()).toBe(expected.document.seq);
    server.before = null;
    server.after = null;
    const w = await store.update(acceptVB);
    expect(w.kind).toBe("written");
    expect(onServer(server).vaults.get(VA)?.parted).toBe(3);
    expect(onServer(server).accepted.has(VB)).toBe(true);
    expect(store.highWater()).toBe(onServer(server).seq);
  });

  it("a storage that does not keep the write-back leaves the read's answer standing, and the next update is written", async () => {
    const base = memoryStorage();
    let failing = false;
    const storage: KeyValue = { get: (k) => base.get(k), set: (k, v) => { if (failing) throw new Error("full"); base.set(k, v); }, remove: (k) => base.remove(k) };
    const server = new Srv();
    const store = await holding(server, undefined, storage);
    const older = docText(3, { [VA]: rec(6, H2) });
    server.sealed = sealText(older);
    server.after = (x) => { x.after = null; failing = true; return null; };
    const expected = mergeDocuments(store.local(), decoded(older), DEFAULT_LIMITS);
    const r = await store.read();
    expect(r).toEqual({ kind: "ok", document: expected.document, anomalies: expected.anomalies, dropped: 0 });
    expect(server.puts).toBe(1);
    failing = false;
    const w = await store.update(acceptVB);
    expect(w.kind).toBe("written");
    expect(onServer(server).vaults.get(VA)?.parted).toBe(3);
  });

  it("a document that fits at its seq and not at the next sends no put and returns the read's answer as without the write-back", async () => {
    const mine = docText(9, { [VA]: rec(5, H1, `,"parted":3`) });
    const limits = { ...DEFAULT_LIMITS, sealedChars: sealedChars(decoded(mine)) };
    const server = new Srv();
    const store = await holding(server, mine, memoryStorage(), limits);
    const older = docText(9, { [VA]: rec(5, H1) });
    server.sealed = sealText(older);
    const expected = mergeDocuments(store.local(), decoded(older), limits);
    const r = await store.read();
    expect(r).toEqual({ kind: "ok", document: expected.document, anomalies: expected.anomalies, dropped: 0 });
    expect(server.calls).toEqual(["get"]);
    expect(store.local().vaults.get(VA)?.parted).toBe(3);
  });

  it("a server that answers every write with a conflict costs one put per read, and the read stays ok and marked", async () => {
    const server = new Srv();
    const store = await holding(server);
    server.serve = sealText(docText(2, { [VA]: rec(5, H1) }));
    server.before = () => new ApiError(409, "stale_state", "stale");
    for (let i = 1; i <= 3; i++) {
      const r = await store.read();
      expect(r.kind === "ok" && r.document.vaults.get(VA)?.parted).toBe(3);
      expect(server.calls.length).toBe(2 * i);
      expect(server.puts).toBe(i);
    }
  });

  it("two reads whose answers come together make at most one put each, leave the mark on the server and here, and the next update is written", async () => {
    const server = new Srv();
    const store = await holding(server);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1) }));
    const g = deferred();
    server.getGates = [g.p, g.p];
    const r1 = store.read();
    const r2 = store.read();
    await turns();
    g.resolve();
    const [a, b] = await Promise.all([r1, r2]);
    expect(server.puts).toBeGreaterThanOrEqual(1);
    expect(server.puts).toBeLessThanOrEqual(2);
    expect(a.document.vaults.get(VA)?.parted).toBe(3);
    expect(b.document.vaults.get(VA)?.parted).toBe(3);
    expect(onServer(server).vaults.get(VA)?.parted).toBe(3);
    expect(store.local().vaults.get(VA)?.parted).toBe(3);
    const before = server.puts;
    const w = await store.update(acceptVB);
    expect(w.kind).toBe("written");
    expect(server.puts).toBe(before + 1);
  });

  it("a slow answer that lands after another read wrote back lands no second write, lowers nothing, and the next update is written", async () => {
    const server = new Srv();
    const store = await holding(server);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1) }));
    const g = deferred();
    server.getGates = [null, g.p];
    const r1 = store.read();
    const r2 = store.read();
    const a = await r1;
    expect(a.document.seq).toBe(3);
    expect(server.puts).toBe(1);
    g.resolve();
    const b = await r2;
    expect(server.puts).toBe(2);
    expect(server.cas).toBe(2);
    expect(b.document.vaults.get(VA)?.parted).toBe(3);
    expect(b.document.seq).toBe(3);
    expect(store.highWater()).toBe(3);
    expect(onServer(server).seq).toBe(3);
    const w = await store.update(acceptVB);
    expect(w.kind).toBe("written");
    expect(onServer(server).seq).toBe(4);
    expect(onServer(server).vaults.get(VA)?.parted).toBe(3);
  });

  it("the write-back of an older served copy keeps the contacts, recovery record, accepted records and unknown keys held here, and the served newer record", async () => {
    const mine = docText(
      4,
      { [VA]: rec(5, H1, `,"parted":3`), [VB]: rec(2, H1) },
      `,"contacts":{"${CU}":${CONTACT}},"recovery":{"posture":"operator","fp":"${FP}","at":5},"zz":{"k":1}`,
    ).replace(`"accepted":{}`, `"accepted":{"${VC}":{"owner":"${OWNER}","addSeq":1,"at":2,"decision":"accept"}}`);
    const server = new Srv();
    const store = await holding(server, mine);
    expect(store.local().contacts.has(CU)).toBe(true);
    expect(store.local().recovery?.fp).toBe(FP);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1), [VB]: rec(9, H2), [VD]: rec(1, H2) }));
    server.cas = 7;
    await store.read();
    expect(server.puts).toBe(1);
    const s = onServer(server);
    expect(s.seq).toBe(5);
    expect(s.vaults.get(VA)?.parted).toBe(3);
    expect(s.vaults.get(VB)).toMatchObject({ seq: 9, hash: H2 });
    expect(s.vaults.has(VD)).toBe(true);
    expect(s.accepted.get(VC)?.decision).toBe("accept");
    expect(s.contacts.get(CU)?.label).toBe("QWxpY2U");
    expect(s.recovery).toMatchObject({ posture: "operator", fp: FP, at: 5 });
    expect(s.unknown.has("zz")).toBe(true);
    expect(store.local()).toEqual(s);
    expect(store.highWater()).toBe(5);
  });

  it("an update retried after a conflict makes no write-back of its own: two puts, both the update's, the mark carried", async () => {
    const server = new Srv();
    const store = await holding(server);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1) }));
    server.before = (x) => { x.before = null; x.sealed = sealText(docText(3, { [VA]: rec(6, H2) })); x.cas++; return null; };
    const w = await store.update(acceptVB);
    expect(w.kind).toBe("written");
    expect(server.calls).toEqual(["get", "put", "get", "put"]);
    expect(onServer(server).vaults.get(VA)?.parted).toBe(3);
    expect(onServer(server).accepted.has(VB)).toBe(true);
  });

  it("an update refused as full after such a read writes nothing, and the next plain read tries the write-back", async () => {
    const mine = docText(9, { [VA]: rec(5, H1, `,"parted":3`) });
    const limits = { ...DEFAULT_LIMITS, sealedChars: sealedChars(decoded(docText(10, { [VA]: rec(5, H1, `,"parted":3`) }))) };
    const server = new Srv();
    const store = await holding(server, mine, memoryStorage(), limits);
    server.sealed = sealText(docText(9, { [VA]: rec(5, H1) }));
    const w = await store.update(acceptVB);
    expect(w).toEqual({ kind: "refused", code: ACCOUNT_STATE_FULL });
    expect(server.calls).toEqual(["get"]);
    await store.read();
    expect(server.calls).toEqual(["get", "get", "put"]);
    expect(onServer(server).vaults.get(VA)?.parted).toBe(3);
  });
});
