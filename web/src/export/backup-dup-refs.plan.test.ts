// The web backup writer's plan of attached files over documents a co-member of a shared vault wrote with a modified
// client: one that names one file twice, and one that names a file the server binds to an item of another vault. The plan
// takes each (item, file) once, and a file only under an item the server binds it to; what it does not take is named and
// takes no room under the 64 MiB cap. And the writer's own check of a made file is the restore's: every arrangement a
// restore refuses is caught before a backup is said to be saved.
import { describe, expect, it } from "vitest";
import type { AttachmentRef, ItemDoc } from "../api/types";
import type { VaultItem } from "../vault/store";
import type { BackupAttachmentEntry, BackupItem, BackupPayload } from "./export";
import { arrangementProblem, planFor } from "./backupDupRefsSeam";

const MIB = 1024 * 1024;
const FAMILY = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const ALPHA = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const X = "44444444-4444-4444-8444-0000000000b1";
const Y = "44444444-4444-4444-8444-0000000000b2";
const Z = "44444444-4444-4444-8444-0000000000b3";

const ref = (id: string, name: string, size: number): AttachmentRef => ({ id, name, size, fileKey: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" });

function item(itemId: string, vaultId: string, name: string, attachments: AttachmentRef[] = []): VaultItem {
  const doc = { type: "login", name, login: { username: "u", password: "p" }, attachments } as ItemDoc;
  return { itemId, vaultId, rev: 1, updatedAt: 1, formatVersion: 1, doc };
}

describe("the plan of attached files", () => {
  it("plans a file a document names twice once", () => {
    const gate = item("i-gate", FAMILY, "Garden gate", [ref(X, "plan.pdf", 10), ref(X, "plan.pdf", 10)]);
    expect(planFor([gate], new Map([["i-gate", [X]]])).pairs).toEqual([["i-gate", X]]);
  });

  it("plans a file of another vault only under its own item, whatever the order, and names the other reference", () => {
    const copy = item("i-copy", ALPHA, "Alpha copy", [ref(X, "plan.pdf", 10)]);
    const gate = item("i-gate", FAMILY, "Garden gate", [ref(X, "plan.pdf", 10)]);
    const plan = planFor([copy, gate], new Map([["i-gate", [X]], ["i-copy", []]]));
    expect(plan.pairs).toEqual([["i-gate", X]]);
    expect(plan.leftOut).toContainEqual({ itemId: "i-copy", name: "plan.pdf", reason: "other_vault" });
  });

  it("plans nothing of a file bound to no item of the plan, and names the reference", () => {
    const copy = item("i-copy", ALPHA, "Alpha copy", [ref(X, "plan.pdf", 10)]);
    const plan = planFor([copy], new Map([["i-copy", []]]));
    expect(plan.pairs).toEqual([]);
    expect(plan.leftOut).toContainEqual({ itemId: "i-copy", name: "plan.pdf", reason: "other_vault" });
  });

  it("gives a reference named twice no room under the cap twice", () => {
    const a = item("i-a", FAMILY, "A", [ref(X, "x.bin", 30 * MIB), ref(X, "x.bin", 30 * MIB)]);
    const b = item("i-b", FAMILY, "B", [ref(Y, "y.bin", 20 * MIB)]);
    const plan = planFor([a, b], new Map([["i-a", [X]], ["i-b", [Y]]]));
    expect(plan.pairs).toEqual([["i-a", X], ["i-b", Y]]);
    expect(plan.overCap).toEqual([]);
  });

  it("gives a planted reference to another vault's file no room under the cap", () => {
    const copy = item("i-copy", ALPHA, "Alpha copy", [ref(Z, "big.bin", 60 * MIB)]);
    const own = item("i-own", ALPHA, "Own", [ref(Y, "own.bin", 30 * MIB)]);
    const plan = planFor([copy, own], new Map([["i-copy", []], ["i-own", [Y]]]));
    expect(plan.pairs).toEqual([["i-own", Y]]);
    expect(plan.overCap).not.toContain("own.bin");
  });

  it("control: an item and its conflict copy in one vault are each planned", () => {
    const a = item("i-a", FAMILY, "Bank", [ref(X, "scan.pdf", 10)]);
    const b = item("i-b", FAMILY, "Bank (conflict copy)", [ref(X, "scan.pdf", 10)]);
    const plan = planFor([a, b], new Map([["i-a", [X]], ["i-b", [X]]]));
    expect(plan.pairs).toEqual([["i-a", X], ["i-b", X]]);
    expect(plan.leftOut).toEqual([]);
  });
});

// ---- the writer's own check is the restore's ----

const bItem = (itemId: string, vaultId: string, refs: AttachmentRef[]): BackupItem => ({
  itemId,
  vaultId,
  formatVersion: 1,
  updatedAt: 1,
  doc: { type: "login", name: itemId, login: { username: "u", password: "p" }, attachments: refs } as ItemDoc,
});
const entry = (section: number, attachmentId: string, itemId: string): BackupAttachmentEntry => ({ section, attachmentId, itemId, name: "f", size: 4, fileKey: "AAAA" });

function payload(items: BackupItem[], attachments: BackupAttachmentEntry[]): BackupPayload {
  return {
    v: 1,
    exportedAt: 1,
    origin: "",
    userId: "",
    identityFingerprint: "",
    vaults: [
      { vaultId: FAMILY, type: "shared", name: "Family", role: "owner" },
      { vaultId: ALPHA, type: "shared", name: "Alpha", role: "writer" },
    ],
    items,
    attachments,
    skipped: { undecryptable: [], attachmentsOverCap: [], attachmentFetchFailed: [] },
  };
}

describe("the writer's check of a made file", () => {
  const a = bItem("i-a", FAMILY, [ref(X, "f", 4)]);
  const b = bItem("i-b", FAMILY, [ref(X, "f", 4)]);
  const other = bItem("i-o", ALPHA, [ref(X, "f", 4)]);
  const bare = bItem("i-n", FAMILY, []);

  it("refuses the same (item, file) twice", () => {
    expect(arrangementProblem(payload([a], [entry(1, X, "i-a"), entry(2, X, "i-a")]), 2)).toBe("bad_payload");
  });

  it("refuses one file id under items of two vaults", () => {
    expect(arrangementProblem(payload([a, other], [entry(1, X, "i-a"), entry(2, X, "i-o")]), 2)).toBe("bad_payload");
  });

  it("refuses an entry under an item whose document does not name that file", () => {
    expect(arrangementProblem(payload([a, bare], [entry(1, X, "i-a"), entry(2, Y, "i-n")]), 2)).toBe("bad_payload");
  });

  it("refuses an entry naming no part, and one naming a part the file does not hold", () => {
    expect(arrangementProblem(payload([a], [entry(0, X, "i-a")]), 1)).toBe("bad_payload");
    expect(arrangementProblem(payload([a], [entry(2, X, "i-a")]), 1)).toBe("truncated");
  });

  it("control: takes an item and its conflict copy in one vault, each with an entry of its own", () => {
    expect(arrangementProblem(payload([a, b], [entry(1, X, "i-a"), entry(2, X, "i-b")]), 2)).toBeNull();
  });
});
