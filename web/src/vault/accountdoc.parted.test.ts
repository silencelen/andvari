import { beforeAll, describe, expect, it } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import type { AccountStateResponseV2 } from "../api/wire";
import { adAccountState } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import {
  ACCOUNT_STATE_FULL,
  type AccountDocument,
  type ContactRecord,
  DEFAULT_LIMITS,
  EMPTY_DOCUMENT,
  decodeDocument,
  encodeDocument,
  mergeDocuments,
  notWritten,
  removeContact,
  sealedChars,
  withAccepted,
  withRecovery,
  withVaultHead,
} from "./accountdoc";
import { AccountStateStore, openAccountBlob } from "./accountdocstore";

/**
 * A vault record's `parted` mark (spec 02): the place in the vault's history at which a device of the account saw two
 * histories of the vault part. Once set it must never be lost: a merge keeps the smaller of the marks present whichever
 * record it picks, a wrong value reads as parted at 0 and never drops the record, a device that advances the record keeps
 * the mark, and the size cut never sheds a marked vault.
 */

const USER = "11111111-1111-4111-8111-111111111111";
const OWNER = "22222222-2222-4222-8222-222222222222";
const VA = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const VB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const VC = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const G = "0a".repeat(32);
const G2 = "0b".repeat(32);
const H1 = "11".repeat(32);
const H2 = "22".repeat(32);
const H3 = "33".repeat(32);

/** A vault record's text; [more] is appended inside the object as written (a leading comma included). */
const rec = (seq: number, hash: string, more = "", g = G): string => `{"genesisHash":"${g}","seq":${seq},"hash":"${hash}"${more}}`;
const declined = (at: number): string => `{"owner":"${OWNER}","addSeq":1,"at":${at},"decision":"decline"}`;
const mapText = (m: Record<string, string>): string => "{" + Object.entries(m).map(([k, v]) => `"${k}":${v}`).join(",") + "}";
const docText = (seq: number, vaults: Record<string, string>, accepted: Record<string, string> = {}, tail = ""): string =>
  `{"v":2,"userId":"${USER}","seq":${seq},"vaults":${mapText(vaults)},"accepted":${mapText(accepted)}${tail}}`;

function read(text: string): AccountDocument {
  const d = decodeDocument(USER, text);
  expect(d).not.toBeNull();
  return d!.document;
}

const partedOf = (doc: AccountDocument, id: string): number | undefined => doc.vaults.get(id)?.parted;

/** Every way a vault's mark can be seen: the record's field, and the document as written and read again. */
function expectMark(doc: AccountDocument, id: string, mark: number | undefined): void {
  expect(partedOf(doc, id)).toBe(mark);
  const again = read(encodeDocument(USER, doc));
  expect(partedOf(again, id)).toBe(mark);
  if (mark === undefined) expect(again.vaults.get(id) && "parted" in again.vaults.get(id)!).toBe(false);
}

describe("the parted mark in the merge", () => {
  it("a mark held only by this device's copy stays when the served record is picked", () => {
    const local = read(docText(1, { [VA]: rec(3, H1, `,"parted":2`) }));
    const served = read(docText(2, { [VA]: rec(5, H2) }));
    const m = mergeDocuments(local, served);
    expect(m.document.vaults.get(VA)!.hash).toBe(H2);
    expectMark(m.document, VA, 2);
    expect(m.anomalies).toEqual([]);
  });

  it("a mark held only by the served copy stays when this device's record is picked", () => {
    const local = read(docText(2, { [VA]: rec(7, H1) }));
    const served = read(docText(1, { [VA]: rec(4, H2, `,"parted":4`) }));
    const m = mergeDocuments(local, served);
    expect(m.document.vaults.get(VA)!.seq).toBe(7);
    expectMark(m.document, VA, 4);
  });

  it("where both copies hold a mark the smaller stays, whichever record is picked and in either order", () => {
    const local = read(docText(2, { [VA]: rec(9, H1, `,"parted":8`) }));
    const served = read(docText(1, { [VA]: rec(6, H2, `,"parted":3`) }));
    expectMark(mergeDocuments(local, served).document, VA, 3);
    expectMark(mergeDocuments(served, local).document, VA, 3);
  });

  it("where neither copy holds a mark no mark appears, and the document is written byte for byte as before", () => {
    const local = docText(3, { [VA]: rec(2, H1, `,"x":1`) });
    const served = docText(2, { [VA]: rec(4, H2), [VB]: rec(1, H3) });
    const m = mergeDocuments(read(local), read(served));
    expectMark(m.document, VA, undefined);
    expectMark(m.document, VB, undefined);
    expect(encodeDocument(USER, m.document)).toBe(
      `{"v":2,"userId":"${USER}","seq":3,"contacts":{},"contactTombstones":{},"vaults":{"${VA}":${rec(4, H2)},"${VB}":${rec(1, H3)}},"accepted":{}}`,
    );
    const canonical = `{"v":2,"userId":"${USER}","seq":3,"contacts":{},"contactTombstones":{},"vaults":{"${VA}":${rec(2, H1, `,"x":1`)}},"accepted":{}}`;
    expect(encodeDocument(USER, read(canonical))).toBe(canonical);
  });
});

describe("the parted mark in every case of the pick", () => {
  it("the served record wins by its seq while this device's copy holds the mark", () => {
    const local = read(docText(1, { [VA]: rec(2, H1, `,"parted":1`) }));
    const served = read(docText(1, { [VA]: rec(3, H2) }));
    const m = mergeDocuments(local, served);
    expect(m.document.vaults.get(VA)).toMatchObject({ seq: 3, hash: H2 });
    expectMark(m.document, VA, 1);
    expect(m.anomalies).toEqual([]);
  });

  it("this device's record stays because the genesis hashes differ while the served copy holds the mark", () => {
    const local = read(docText(1, { [VA]: rec(2, H1) }));
    const served = read(docText(1, { [VA]: rec(9, H2, `,"parted":5`, G2) }));
    const m = mergeDocuments(local, served);
    expect(m.document.vaults.get(VA)).toMatchObject({ genesisHash: G, seq: 2, hash: H1 });
    expectMark(m.document, VA, 5);
    expect(m.anomalies).toEqual([{ kind: "vault_genesis_mismatch", local: local.vaults.get(VA), served: served.vaults.get(VA) }]);
  });

  it("where the genesis hashes differ and both copies hold a mark, this device's record stays with the smaller mark", () => {
    for (const [mine, theirs] of [[3, 5], [5, 3]]) {
      const local = read(docText(1, { [VA]: rec(2, H1, `,"parted":${mine}`) }));
      const served = read(docText(1, { [VA]: rec(9, H2, `,"parted":${theirs}`, G2) }));
      const m = mergeDocuments(local, served);
      expect(m.document.vaults.get(VA)).toMatchObject({ genesisHash: G, seq: 2, hash: H1 });
      expectMark(m.document, VA, 3);
      expect(m.anomalies).toEqual([{ kind: "vault_genesis_mismatch", local: local.vaults.get(VA), served: served.vaults.get(VA) }]);
    }
  });

  it("where the genesis hashes differ and only this device's copy holds a mark, the record stays with its mark", () => {
    const local = read(docText(1, { [VA]: rec(2, H1, `,"parted":3`) }));
    const served = read(docText(1, { [VA]: rec(9, H2, "", G2) }));
    const m = mergeDocuments(local, served);
    expect(m.document.vaults.get(VA)).toMatchObject({ genesisHash: G, seq: 2, hash: H1 });
    expectMark(m.document, VA, 3);
    expect(m.anomalies).toEqual([{ kind: "vault_genesis_mismatch", local: local.vaults.get(VA), served: served.vaults.get(VA) }]);
  });

  it("this device's record wins by its seq while the served copy holds the mark", () => {
    const local = read(docText(1, { [VA]: rec(5, H1) }));
    const served = read(docText(1, { [VA]: rec(3, H2, `,"parted":2`) }));
    const m = mergeDocuments(local, served);
    expect(m.document.vaults.get(VA)).toMatchObject({ seq: 5, hash: H1 });
    expectMark(m.document, VA, 2);
    expect(m.anomalies).toEqual([]);
  });

  it("a forked record (the same seq, another hash) keeps a mark held on this device's side", () => {
    const local = read(docText(1, { [VA]: rec(4, H1, `,"parted":2`) }));
    const served = read(docText(1, { [VA]: rec(4, H2) }));
    const m = mergeDocuments(local, served);
    expect(m.document.vaults.get(VA)!.hash).toBe(H1);
    expectMark(m.document, VA, 2);
    expect(m.anomalies).toEqual([{ kind: "vault_record_fork", local: local.vaults.get(VA), served: served.vaults.get(VA) }]);
  });

  it("a forked record (the same seq, another hash) takes a mark held on the served side", () => {
    const local = read(docText(1, { [VA]: rec(4, H1) }));
    const served = read(docText(1, { [VA]: rec(4, H2, `,"parted":4`) }));
    const m = mergeDocuments(local, served);
    expect(m.document.vaults.get(VA)!.hash).toBe(H1);
    expectMark(m.document, VA, 4);
    expect(m.anomalies).toEqual([{ kind: "vault_record_fork", local: local.vaults.get(VA), served: served.vaults.get(VA) }]);
  });
});

describe("a parted value that is not an int of zero or more", () => {
  const wrong = ["-1", "1.5", "1.0", "1e3", "1E3", "3e0", "-0", `"3"`, "null", "true", "false", "[2]", `{"at":2}`, "9007199254740992", "9007199254740993", "12345678901234567"];
  for (const value of wrong) {
    it(`reads ${value} as parted at 0 and keeps the record with every other field of it`, () => {
      const d = decodeDocument(USER, docText(1, { [VA]: rec(6, H1, `,"parted":${value},"x":{"y":[1,2]}`) }));
      expect(d).not.toBeNull();
      expect(d!.dropped).toBe(0);
      const v = d!.document.vaults.get(VA)!;
      expect(v).toMatchObject({ genesisHash: G, seq: 6, hash: H1, parted: 0 });
      expect([...v.extra.keys()]).toEqual(["x"]);
      expect(encodeDocument(USER, d!.document)).toContain(`"${VA}":${rec(6, H1, `,"parted":0,"x":{"y":[1,2]}`)}`);
    });
  }

  it("reads the largest exact int as itself", () => {
    expect(partedOf(read(docText(1, { [VA]: rec(6, H1, `,"parted":9007199254740991`) })), VA)).toBe(9007199254740991);
  });

  it("reads the largest exact int as itself and the int above it as 0, side by side in one document", () => {
    const doc = read(docText(1, { [VA]: rec(6, H1, `,"parted":9007199254740991`), [VB]: rec(6, H2, `,"parted":9007199254740992`) }));
    expectMark(doc, VA, 9007199254740991);
    expectMark(doc, VB, 0);
  });

  it("with the key given twice in one record, the record stays marked with the last value", () => {
    const d = decodeDocument(USER, docText(1, { [VA]: rec(6, H1, `,"parted":2,"parted":7`) }));
    expect(d).not.toBeNull();
    expect(d!.dropped).toBe(0);
    expect(d!.document.vaults.get(VA)).toMatchObject({ genesisHash: G, seq: 6, hash: H1 });
    expectMark(d!.document, VA, 7);
  });
});

const PINNED: ContactRecord = {
  userId: "0b8f6b0e-5a4c-4d5e-9f1a-2b3c4d5e6f70",
  identityPub: "dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio",
  label: "QWxpY2U",
  method: "link",
  verifiedAt: 10,
  compared: true,
  madeOn: "d0000000-0000-4000-8000-000000000001",
  extra: new Map(),
};

/** A document with a mark on two vaults, an unknown field on one of them, and a pinned contact. */
function marked(): AccountDocument {
  const d = read(docText(4, { [VA]: rec(5, H1, `,"parted":3,"zz":"keep"`), [VB]: rec(2, H2, `,"parted":0`), [VC]: rec(1, H3) }));
  return { ...d, contacts: new Map([[PINNED.userId, PINNED]]) };
}

function expectMarksKept(doc: AccountDocument): void {
  const again = read(encodeDocument(USER, doc));
  expect(partedOf(again, VA)).toBe(3);
  expect(partedOf(again, VB)).toBe(0);
  expect(partedOf(again, VC)).toBeUndefined();
  expect(again.vaults.get(VA)!.extra.get("zz")).toEqual({ t: "str", v: "keep" });
}

describe("the parted mark on every road the web app writes this document on", () => {
  const roads: [string, (d: AccountDocument) => AccountDocument][] = [
    ["advancing a marked vault's head", (d) => withVaultHead(d, VA, G, 8, H3)],
    ["recording a head for a vault not held before", (d) => withVaultHead(d, "dddddddd-dddd-4ddd-8ddd-dddddddddddd", G, 1, H1)],
    ["answering an add", (d) => withAccepted(d, { vaultId: VB, owner: OWNER, addSeq: 3, at: 7, decision: "accept" })],
    ["answering an add and recording its head", (d) => withVaultHead(withAccepted(d, { vaultId: VB, owner: OWNER, addSeq: 3, at: 7, decision: "decline" }), VB, G, 9, H3)],
    ["removing a contact", (d) => removeContact(d, PINNED.userId, 20)],
    ["recording the recovery choice", (d) => withRecovery(d, { posture: "private", fp: "none", at: 30 })],
  ];
  for (const [name, change] of roads) {
    it(`${name} keeps every mark and the record's unknown fields`, () => {
      const next = change(marked());
      expectMarksKept(next);
      expectMarksKept(mergeDocuments(next, marked()).document);
    });
  }

  it("a head advanced by this device keeps the record's mark and its unknown fields", () => {
    const next = withVaultHead(marked(), VA, G, 8, H3);
    expect(next.vaults.get(VA)).toMatchObject({ seq: 8, hash: H3, parted: 3 });
    expect(encodeDocument(USER, next)).toContain(`"${VA}":${rec(8, H3, `,"parted":3,"zz":"keep"`)}`);
  });
});

/** A server holding one blob with a compare-and-set counter. */
class OneBlobServer {
  sealed: string | null = null;
  cas = 0;
  puts = 0;
  async accountState(): Promise<AccountStateResponseV2> {
    return { sealedState: this.sealed, seq: this.cas };
  }
  async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
    this.puts++;
    if (baseSeq !== this.cas) throw new Error("stale");
    this.sealed = sealedState;
    this.cas++;
    return { sealedState, seq: this.cas };
  }
}

describe("the parted mark through the browser's account-state store", () => {
  let uvk: Uint8Array;
  const sealText = (text: string): string => toB64(seal(uvk, utf8(text), adAccountState(USER)));
  const served = (s: OneBlobServer): AccountDocument => read(openAccountBlob(uvk, USER, s.sealed!)!);
  beforeAll(async () => {
    await initSodium();
    uvk = randomBytes(32);
  });

  it("a write of the store keeps every mark on the server and in the browser", async () => {
    const server = new OneBlobServer();
    server.sealed = sealText(encodeDocument(USER, marked()));
    server.cas = 1;
    const store = new AccountStateStore(USER, uvk, server, memoryStorage());
    const w = await store.update((d) => withVaultHead(d, VA, G, 8, H3));
    expect(w.kind).toBe("written");
    expectMarksKept(served(server));
    expect(served(server).vaults.get(VA)!.seq).toBe(8);
    expectMarksKept(store.local());
  });

  it("a served copy without the mark after this browser held it merges to a document that has the mark again", async () => {
    const server = new OneBlobServer();
    server.sealed = sealText(docText(1, { [VA]: rec(5, H1, `,"parted":3`) }));
    server.cas = 1;
    const store = new AccountStateStore(USER, uvk, server, memoryStorage());
    expect((await store.read()).kind).toBe("ok");
    // Another writer drops the mark and advances the head.
    server.sealed = sealText(docText(2, { [VA]: rec(6, H2) }));
    server.cas = 2;
    const r = await store.read();
    expect(r.kind).toBe("ok");
    expect(r.document.vaults.get(VA)).toMatchObject({ seq: 6, hash: H2, parted: 3 });
    expect(partedOf(store.local(), VA)).toBe(3);
    // The read writes the merged document back once, so the server holds the mark again; a later write keeps it.
    expect(server.puts).toBe(1);
    expect(partedOf(served(server), VA)).toBe(3);
    const w = await store.update((d) => withAccepted(d, { vaultId: VB, owner: OWNER, addSeq: 0, at: 1, decision: "accept" }));
    expect(w.kind).toBe("written");
    expect(partedOf(served(server), VA)).toBe(3);
  });

  it("a change refused because only marked vaults are left to shed writes nothing and keeps every mark", async () => {
    const vaults = { [VA]: rec(1, H1, `,"parted":2`), [VB]: rec(1, H2, `,"parted":7`) };
    const accepted = { [VA]: declined(1), [VB]: declined(2) };
    const server = new OneBlobServer();
    server.sealed = sealText(docText(1, vaults, accepted));
    server.cas = 1;
    const before = server.sealed;
    // Room for the document as it is at the next seq, and not for one more record.
    const limits = { ...DEFAULT_LIMITS, sealedChars: sealedChars(read(docText(2, vaults, accepted))) };
    const store = new AccountStateStore(USER, uvk, server, memoryStorage(), limits);
    const w = await store.updateVia(
      (d) => withAccepted(d, { vaultId: VC, owner: OWNER, addSeq: 0, at: 3, decision: "accept" }),
      (p) => server.putAccountState(p.sealedState, p.baseSeq),
    );
    expect(w).toEqual({ kind: "refused", code: ACCOUNT_STATE_FULL });
    expect(server.puts).toBe(0);
    expect(server.sealed).toBe(before);
    expect(partedOf(store.local(), VA)).toBe(2);
    expect(partedOf(store.local(), VB)).toBe(7);
    expect(store.local().accepted.has(VC)).toBe(false);
  });
});

describe("the size cut and the parted mark", () => {
  it("a marked vault that would be shed first stays whole, and an unmarked one goes in its place", () => {
    const doc = read(docText(1, { [VA]: rec(1, H1, `,"parted":0`), [VB]: rec(1, H2) }, { [VA]: declined(1), [VB]: declined(2) }));
    const limits = { ...DEFAULT_LIMITS, sealedChars: sealedChars(doc) - 1 };
    const m = mergeDocuments(doc, EMPTY_DOCUMENT, limits);
    expect(m.fits).toBe(true);
    expect([...m.document.vaults.keys()]).toEqual([VA]);
    expect([...m.document.accepted.keys()]).toEqual([VA]);
    expectMark(m.document, VA, 0);
  });

  it("a document over the limit with only marked vaults left to shed sheds none of them and does not fit", () => {
    const doc = read(docText(1, { [VA]: rec(1, H1, `,"parted":2`), [VB]: rec(1, H2, `,"parted":7`) }, { [VA]: declined(1), [VB]: declined(2) }));
    const limits = { ...DEFAULT_LIMITS, sealedChars: sealedChars(doc) - 1 };
    const m = mergeDocuments(doc, EMPTY_DOCUMENT, limits);
    expect(m.fits).toBe(false);
    expect(notWritten(m)).toBe(ACCOUNT_STATE_FULL);
    expect([...m.document.vaults.keys()].sort()).toEqual([VA, VB]);
    expect([...m.document.accepted.keys()].sort()).toEqual([VA, VB]);
    expect(partedOf(m.document, VA)).toBe(2);
    expect(partedOf(m.document, VB)).toBe(7);
  });
});
