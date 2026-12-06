// Audit 2026-09-13 H41: regression pins for the 0.26.2 (2026-08-30 audit) extension fixes that
// shipped with no test — G14 (the totp SW handler's popup-only gate) and G21 (reader-vault
// write offers). Source-text pins in the background.pins.test.ts idiom: background.ts is not
// node-importable (extensionless imports plus top-level `chrome` side effects), so the wiring
// is pinned on the shipped source and any edit to a pinned line must break THIS file first.
//
// Why G14 needs a pin of its own: the H69 test asserts only that the gate's index precedes
// recordUsage's index — but `indexOf` of a DELETED line is -1, which is less than anything, so
// removing the gate outright stayed green there. Every ordering assertion below first proves both
// anchors present.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const bg = readFileSync(new URL("./background.ts", import.meta.url), "utf-8");
const content = readFileSync(new URL("./content.ts", import.meta.url), "utf-8");
const popup = readFileSync(new URL("./popup.ts", import.meta.url), "utf-8");
const messages = readFileSync(new URL("./messages.ts", import.meta.url), "utf-8");

/** The slice of `src` from `from` to the next `to` AFTER it (searching past `from` itself, so a
 *  `to` that is a prefix of `from` — `case "` after `case "totp"` — cannot yield an empty span).
 *  Both ends asserted present and in order. */
function spanOf(src: string, from: string, to: string): string {
  const a = src.indexOf(from);
  assert.ok(a > -1, `span start missing: ${from}`);
  const b = src.indexOf(to, a + from.length);
  assert.ok(b > a, `span end missing or out of order: ${to}`);
  return src.slice(a, b);
}

/** `needle` occurs in `hay` — returning its index so ordering can be asserted on a PROVEN hit. */
function at(hay: string, needle: string, why: string): number {
  const i = hay.indexOf(needle);
  assert.ok(i > -1, `${why}: missing \`${needle}\``);
  return i;
}

// ---- G14: the totp handler egresses a live 2FA code — popup only, like every sibling ----

test("G14 — the totp SW handler refuses tab senders BEFORE it looks the item up", () => {
  const handler = spanOf(bg, 'case "totp": {', 'case "');
  const gate = at(handler, 'if (sender.tab !== undefined) return { ok: false } satisfies Res<"totp">;', "the popup-only gate");
  const lookup = at(handler, "session?.items.find((i) => i.itemId === msg.itemId)?.doc.login?.totp", "the item lookup");
  assert.ok(gate < lookup, "the gate must stand ahead of the lookup — a page must never reach the code path at all");
  // The refusal carries no code and no reason: a page probing for itemIds learns nothing from it.
  assert.ok(!handler.slice(gate, lookup).includes("error:"), "the page-sender refusal must be silent");
});

// ---- G21: a reader-vault login is never OFFERED a write the server will refuse ----

test("G21 — adoptVaultKeys records each opened vault's role beside its key, from the verified state", () => {
  // The builder is the UVK-wraps-only leaf grantkeys.ts (adoptVaultKeys); the role is the verified log's.
  const leaf = readFileSync(new URL("./grantkeys.ts", import.meta.url), "utf-8");
  const build = spanOf(leaf, "export function adoptVaultKeys(", "\n}\n");
  const keySet = at(build, "out.vaultKeys.set(vaultId, vk);", "the key record");
  const roleSet = at(build, "out.vaultRoles.set(vaultId, roleIn(s, i.userId)", "the role record");
  assert.ok(keySet < roleSet, "the role is recorded for exactly the vaults whose key was taken");
  assert.ok(!build.includes("g.role"), "never the served row's role");
  assert.ok(build.includes("return out;"), "every map leaves the builder together");
});

test("writableItem: the personal vault keeps its road; a shared vault is asked of the one write gate", () => {
  const fn = spanOf(bg, "function writableItem(it: DecryptedItem): boolean {", "\n}");
  assert.ok(fn.includes('if (session.personalVaultId !== "" && it.vaultId === session.personalVaultId) return true;'), "the personal vault");
  assert.ok(fn.includes("return sharedWriteHead(writeGateFacts(session, it.vaultId, session.logStandings?.get(it.vaultId))) !== null;"), "any other vault: the gate");
});

test("§12.2 rule 4 — a changed password for a shared-vault match is the notice, never a write", () => {
  const cap = spanOf(bg, "async function capturedCredential(", "\nasync function ");
  assert.ok(cap.includes("const updatable = existing !== undefined && writableItem(existing) ? existing : shared;"));
  assert.ok(cap.includes("updatesItemId: updatable?.itemId ?? null,"));
  const offer = readFileSync(new URL("./saveoffer.ts", import.meta.url), "utf-8");
  // The notice's return must stand inside the notice's own block, not anywhere in the file.
  const notice = spanOf(offer, "if (sharedLoginNotice(p)) {", "\n  }\n");
  assert.ok(notice.includes('return { parts, primary: T.OK, action: "save" };'), "the notice's one button only closes it");
});

test("§12.2 rule 4 — commitPendingSave refuses a shared-vault update and lands an unnamed match as a NEW personal item", () => {
  const commit = spanOf(bg, "async function commitPendingSave(", "\nasync function ");
  const override = at(commit, 'if (decision.kind === "update" && !writableItem(decision.target)) {', "the personal-only override");
  assert.ok(commit.includes('if (frozenTarget !== undefined) return { res: { ok: false, code: "shared_vault", error: "the login is in a shared vault" }, wrote: false };'));
  const suppress = at(commit, 'if (decision.kind === "suppress") {', "the suppress branch");
  assert.ok(override < suppress, "the override runs before any branch consumes the decision");
});

test("G21 — linkUri and setTotp both refuse a reader-vault item", () => {
  // (The page TOTP-add target that also carried this gate is gone with the page otpauth lane —
  // security review 2026-10, root cause E; totppage.pins.test.ts pins its absence.)
  const link = spanOf(bg, "async function linkUri(", "\n}");
  const linkGate = at(link, 'if (!writableItem(it)) return { ok: false, error: "read-only vault" };', "linkUri gate");
  const linkPut = at(link, "putExisting(it, doc)", "linkUri push");
  assert.ok(linkGate < linkPut, "linkUri refuses BEFORE it builds and pushes the doc");

  const set = spanOf(bg, "async function setTotp(", "\n}");
  const setGate = at(set, 'if (!writableItem(target)) return { ok: false, code: "read_only", error: "read-only vault" };', "setTotp gate");
  const setWrite = at(set, "writeTotp(target, msg.totp)", "setTotp write");
  assert.ok(setGate < setWrite, "setTotp refuses BEFORE the write");
});

test("G21 — MatchItem carries readOnly so the page-side surfaces suppress the offers at the source", () => {
  assert.ok(messages.includes("readOnly: boolean;"), "messages.ts: the flag is part of the MatchItem contract");
  const toMatch = spanOf(bg, "function toMatchItem(", "\n}");
  assert.ok(toMatch.includes("readOnly: !writableItem(it),"), "the SW computes it from the same gate");
  // Security review 2026-10 (root cause B): the in-page "Link <item> to <host>?" offer followed the
  // in-page search-all fill, which is gone — and a page-overlayable one-tap WRITE that binds an item
  // to the page's host was itself clickjackable. No in-page surface links a site any more.
  assert.ok(!content.includes('type: "linkUri"'), "content.ts: no in-page 'link this site' offer at all");
  assert.ok(popup.includes("} else if (!it.readOnly) {"), "popup.ts: no TOTP paste-add affordance for a read-only item");
});

test("G21 — vaultRoles survives a service-worker restart (persisted with the session snapshot)", () => {
  const persist = spanOf(bg, "function persistSession(): Promise<void> {", "\nfunction ");
  assert.ok(persist.includes("vaultRoles: Object.fromEntries(session.vaultRoles),"), "written to the snapshot");
  const load = spanOf(bg, "function ensureLoaded(): Promise<void> {", "\nfunction ");
  // Read back for the personal vault; a shared vault's role is the verified state's, judged again at the restore.
  assert.ok(load.includes("vaultRoles: snapKeys.vaultRoles,"), "read back with the keys judged at the restore");
  const judged = spanOf(bg, "async function snapshotKeysJudged(", "\n}\n");
  assert.ok(judged.includes("const role = roles.get(id);"), "the personal vault's role read back from the snapshot");
});
