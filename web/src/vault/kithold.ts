import { hkdfSha256 } from "../crypto/hkdf";
import type { OpenedAccount } from "./accountopen";
import type { FreshKit } from "./kitflow";

/**
 * A kit made from Settings that has reached its check, kept across a lock of the vault (decided on 7 December 2026):
 * after the next unlock of the same account the person is back at the check for the same kit. Only what the check needs
 * is kept (the kit's bytes and the id of its piece on the server), sealed with AES-GCM under a key derived from the
 * unlocked account's UVK each time it is needed and never kept, so while the vault is locked nothing here opens it.
 * Nothing goes to the page's storage: a reload or a closed tab ends it, as do a sign-out ({@link dropHeldKit}), another
 * account or origin, and {@link KIT_HOLD_MAX_MS}.
 */

/** How long a kit at its check is kept across locks, from the moment the kit was made. */
export const KIT_HOLD_MAX_MS = 24 * 60 * 60 * 1000;

/** The account and origin a held kit belongs to. */
export interface KitHolder {
  readonly userId: string;
  readonly origin: string;
}

interface Held {
  readonly userId: string;
  readonly origin: string;
  readonly pieceId: string | null;
  readonly madeAt: number;
  readonly iv: Uint8Array<ArrayBuffer>;
  readonly sealed: Uint8Array<ArrayBuffer>;
}

/** The unlocked account whose UVK the held kit is sealed under. */
export type UnlockedAccount = Pick<OpenedAccount, "userId" | "uvk">;

let held: Held | null = null;
// Raised by every drop and every new hold, so a seal still in flight when its kit was confirmed or given up is not kept.
let turn = 0;

/**
 * Seals the kit for its holder under a key derived from the unlocked account's UVK, replacing any kit held before.
 * [madeAt] is when this page made the kit: the time limit and a clock set back before it both end the held kit. The
 * caller keeps (and wipes) its own bytes.
 */
export async function holdKitAtCheck(who: KitHolder, unlocked: UnlockedAccount, kit: FreshKit, madeAt: number): Promise<void> {
  const mine = ++turn;
  held = null;
  if (unlocked.userId !== who.userId) return;
  const plain = new Uint8Array(kit.secret);
  try {
    const key = await heldKitKey(unlocked.uvk);
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const sealed = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv, additionalData: aad(who, kit.pieceId) }, key, plain));
    if (mine !== turn) return;
    held = { userId: who.userId, origin: who.origin, pieceId: kit.pieceId, madeAt, iv, sealed };
  } finally {
    plain.fill(0);
  }
}

/** Whether a kit waits at its check for this holder now. A held kit of another account or origin, or past its time, is ended. */
export function heldKitWaiting(who: KitHolder, nowMs: number): boolean {
  return current(who, nowMs) !== null;
}

/**
 * The held kit, opened into fresh bytes the caller wipes; null (and the held kit ended) when not this holder's or late, or
 * when [unlocked]'s UVK does not open it. With no unlocked account of this holder it is null and the held kit stays.
 */
export async function openHeldKit(who: KitHolder, unlocked: UnlockedAccount | null, nowMs: number): Promise<FreshKit | null> {
  if (unlocked === null || unlocked.userId !== who.userId) return null;
  const h = current(who, nowMs);
  if (h === null) return null;
  try {
    const key = await heldKitKey(unlocked.uvk);
    const plain = await crypto.subtle.decrypt({ name: "AES-GCM", iv: h.iv, additionalData: aad(who, h.pieceId) }, key, h.sealed);
    return { secret: new Uint8Array(plain), pieceId: h.pieceId };
  } catch {
    if (held === h) dropHeldKit();
    return null;
  }
}

/**
 * Whether a sign-in or an unlock must make a kit before the vault opens: the account's kit is not confirmed, and no kit
 * of this account waits at its check here. A waiting kit is the one owed: making another would replace its piece on the
 * server, so the entry opens the vault, which goes to that check.
 */
export function kitOwedAtEntry(recoveryConfirmed: boolean, who: KitHolder, nowMs: number): boolean {
  return !recoveryConfirmed && !heldKitWaiting(who, nowMs);
}

/** Ends the held kit: confirmed, given up, signed out. */
export function dropHeldKit(): void {
  turn++;
  held = null;
}

/** What is kept while locked, as it is kept: for tests that look into it. */
export function heldKitSealed(): Readonly<Held> | null {
  return held === null ? null : { ...held };
}

// HKDF info of the held kit's key: used for nothing else, so this key is never another use's key.
const HELD_KIT_INFO = new TextEncoder().encode("andvari/v2|held-kit");

/** heldKitKey = HKDF-SHA-256(ikm = UVK, salt = "", info = "andvari/v2|held-kit", 32), as a non-extractable AES-GCM key. */
async function heldKitKey(uvk: Uint8Array): Promise<CryptoKey> {
  const raw = (await hkdfSha256(uvk, new Uint8Array(0), HELD_KIT_INFO, 32)) as Uint8Array<ArrayBuffer>;
  try {
    return await crypto.subtle.importKey("raw", raw, { name: "AES-GCM" }, false, ["encrypt", "decrypt"]);
  } finally {
    raw.fill(0);
  }
}

function current(who: KitHolder, nowMs: number): Held | null {
  const h = held;
  if (h === null) return null;
  if (h.userId !== who.userId || h.origin !== who.origin || nowMs - h.madeAt > KIT_HOLD_MAX_MS || nowMs < h.madeAt) {
    dropHeldKit();
    return null;
  }
  return h;
}

const aad = (who: KitHolder, pieceId: string | null): Uint8Array<ArrayBuffer> => new TextEncoder().encode(`${who.origin}\n${who.userId}\n${pieceId ?? ""}`);
