import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountStateResponseV2 } from "../api/wire";
import { adAccountState } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { type AccountDocument, DEFAULT_LIMITS, decodeDocument, mergeDocuments, withAccepted } from "./accountdoc";
import { AccountStateStore, openAccountBlob } from "./accountdocstore";

/**
 * A read whose merge gains a vault's parted mark that the served copy lacks (or holds larger) writes the merged
 * document back to the server once, so the mark reaches the account's other devices; a failed write-back changes
 * nothing of the read, an update's own read writes nothing back, and no mark difference means no write.
 */

const USER = "11111111-1111-4111-8111-111111111111";
const OWNER = "22222222-2222-4222-8222-222222222222";
const VA = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const VB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const G = "0a".repeat(32);
const H1 = "11".repeat(32);
const H2 = "22".repeat(32);

const rec = (seq: number, hash: string, more = ""): string => `{"genesisHash":"${G}","seq":${seq},"hash":"${hash}"${more}}`;
const docText = (seq: number, vaults: Record<string, string>): string =>
  `{"v":2,"userId":"${USER}","seq":${seq},"vaults":{${Object.entries(vaults).map(([k, v]) => `"${k}":${v}`).join(",")}},"accepted":{}}`;

function decoded(text: string): AccountDocument {
  const d = decodeDocument(USER, text);
  expect(d).not.toBeNull();
  return d!.document;
}

/** One blob with a compare-and-set counter. [serve] overrides what GET answers; [onPut] may throw before a put lands. */
class Server {
  sealed: string | null = null;
  cas = 0;
  gets = 0;
  puts = 0;
  serve: string | null = null;
  withhold = false;
  onPut: ((s: Server) => unknown) | null = null;
  async accountState(): Promise<AccountStateResponseV2> {
    this.gets++;
    return { sealedState: this.withhold ? null : (this.serve ?? this.sealed), seq: this.cas };
  }
  async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
    this.puts++;
    const e = this.onPut?.(this);
    if (e) throw e;
    if (baseSeq !== this.cas) throw new ApiError(409, "stale_state", "stale");
    this.sealed = sealedState;
    this.cas++;
    return { sealedState, seq: this.cas };
  }
}

describe("the browser writes a gained parted mark back to the server", () => {
  let uvk: Uint8Array;
  const sealText = (text: string): string => toB64(seal(uvk, utf8(text), adAccountState(USER)));
  const servedMark = (s: Server): number | undefined => decoded(openAccountBlob(uvk, USER, s.sealed!)!).vaults.get(VA)?.parted;
  beforeAll(async () => {
    await initSodium();
    uvk = randomBytes(32);
  });

  /** A store that has read [text] from [server] (a mark it only learns from the served copy writes nothing). */
  async function holding(server: Server, text = docText(2, { [VA]: rec(5, H1, `,"parted":3`) })): Promise<AccountStateStore> {
    server.sealed = sealText(text);
    server.cas = 1;
    const store = new AccountStateStore(USER, uvk, server, memoryStorage());
    expect((await store.read()).kind).toBe("ok");
    expect(server.puts).toBe(0);
    return store;
  }

  it("one read of an older served copy without the mark puts the mark on the server, and another device then reads it", async () => {
    const server = new Server();
    const store = await holding(server);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1) }));
    const r = await store.read();
    expect(r.kind).toBe("ok");
    expect(r.document.vaults.get(VA)?.parted).toBe(3);
    expect(server.puts).toBe(1);
    expect(servedMark(server)).toBe(3);
    const other = new AccountStateStore(USER, uvk, server, memoryStorage());
    const o = await other.read();
    expect(o.document.vaults.get(VA)?.parted).toBe(3);
    expect(server.puts).toBe(1);
  });

  it("a served mark larger than the one this browser holds is written back as the smaller", async () => {
    const server = new Server();
    const store = await holding(server);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1, `,"parted":5`) }));
    await store.read();
    expect(server.puts).toBe(1);
    expect(servedMark(server)).toBe(3);
  });

  it("no put where no mark is gained: equal marks, no marks, a served mark only, a served mark that is smaller", async () => {
    const same = new Server();
    const a = await holding(same);
    await a.read();
    expect(same.puts).toBe(0);

    const none = new Server();
    const b = await holding(none, docText(1, { [VA]: rec(5, H1) }));
    await b.read();
    expect(none.gets).toBe(2);
    expect(none.puts).toBe(0);

    const smaller = new Server();
    const c = await holding(smaller);
    smaller.sealed = sealText(docText(2, { [VA]: rec(5, H1, `,"parted":1`) }));
    const r = await c.read();
    expect(r.document.vaults.get(VA)?.parted).toBe(1);
    expect(smaller.puts).toBe(0);
  });

  it.each([
    ["no connection", () => new ApiError(0, "network", "no connection")],
    ["a server error", () => new ApiError(500, "server_error", "boom")],
    ["a conflict with another device's write", null],
  ] as const)("a failed write-back (%s) leaves the read as it was, keeps the mark here, and the next read tries once more", async (_, error) => {
    const server = new Server();
    const store = await holding(server);
    const older = docText(3, { [VA]: rec(6, H2) });
    server.sealed = sealText(older);
    server.onPut = (s) => {
      if (error) return error();
      // Another device writes between this browser's read and its put.
      s.sealed = sealText(docText(4, { [VA]: rec(7, H2) }));
      s.cas++;
      return null;
    };
    const expected = mergeDocuments(store.local(), decoded(older), DEFAULT_LIMITS);
    const r = await store.read();
    expect(r).toEqual({ kind: "ok", document: expected.document, anomalies: expected.anomalies, dropped: 0 });
    expect(server.puts).toBe(1);
    expect(store.local().vaults.get(VA)?.parted).toBe(3);
    expect(store.local().seq).toBe(expected.document.seq);
    server.onPut = null;
    await store.read();
    expect(server.puts).toBe(2);
    expect(servedMark(server)).toBe(3);
  });

  it("a server that takes the write and serves the older copy again costs at most one put per read", async () => {
    const server = new Server();
    const store = await holding(server);
    server.serve = sealText(docText(2, { [VA]: rec(5, H1) }));
    for (let i = 1; i <= 3; i++) {
      const r = await store.read();
      expect(r.kind).toBe("ok");
      expect(r.document.vaults.get(VA)?.parted).toBe(3);
      expect(server.gets).toBe(1 + i);
      expect(server.puts).toBe(i);
    }
  });

  it("an update whose read meets such a copy makes exactly one put, and it carries the mark", async () => {
    const server = new Server();
    const store = await holding(server);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1) }));
    const w = await store.update((d) => withAccepted(d, { vaultId: VB, owner: OWNER, addSeq: 0, at: 1, decision: "accept" }));
    expect(w.kind).toBe("written");
    expect(server.puts).toBe(1);
    expect(servedMark(server)).toBe(3);
    expect(decoded(openAccountBlob(uvk, USER, server.sealed!)!).accepted.has(VB)).toBe(true);
  });

  it("an update that changes nothing after such a read writes nothing, and the next read writes the mark back", async () => {
    const server = new Server();
    const store = await holding(server);
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1) }));
    const w = await store.update((d) => d);
    expect(w.kind).toBe("unchanged");
    expect(server.puts).toBe(0);
    expect(servedMark(server)).toBeUndefined();
    expect(store.local().vaults.get(VA)?.parted).toBe(3);
    await store.read();
    expect(server.puts).toBe(1);
    expect(servedMark(server)).toBe(3);
  });

  it("a withheld copy and a copy that does not open write nothing", async () => {
    const withheld = new Server();
    const a = await holding(withheld);
    withheld.withhold = true;
    const r = await a.read();
    expect(r.kind === "ok" && r.anomalies).toEqual([{ kind: "withheld" }]);
    expect(withheld.puts).toBe(0);

    const garbled = new Server();
    const b = await holding(garbled);
    garbled.serve = toB64(seal(randomBytes(32), utf8(docText(1, { [VA]: rec(5, H1) })), adAccountState(USER)));
    expect((await b.read()).kind).toBe("unopenable");
    expect(garbled.puts).toBe(0);
  });
});
