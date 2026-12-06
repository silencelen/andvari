/**
 * A login's passkey stays in the personal vault (spec 08). Which vault is the personal one comes from the account
 * (its personal vault id), never from a vault's name or a served label.
 *
 * A passkey is a WELL-TYPED `login.passkey` record (spec 02 §3.3, the shape rule of
 * `spec/test-vectors/itemdoc-passkey.json`): an object whose `credentialId`, `rpId`, `userHandle`, `userName` and
 * `privateKey` are strings, whose `alg` and `createdAt` are integers, and whose `rpName` and `userDisplayName` are absent,
 * null or strings. Values are never judged. Any other value there is no passkey: it is an unknown key and travels as one.
 * Nothing here runs when a document is opened; a document is never refused for what its `passkey` holds.
 */
import type { ItemDoc } from "../api/types";

type Obj = Record<string, unknown>;

const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);
const isStr = (v: unknown): v is string => typeof v === "string";
const isInt = (v: unknown): v is number => typeof v === "number" && Number.isSafeInteger(v);
const optStr = (o: Obj, k: string): boolean => !(k in o) || o[k] === null || isStr(o[k]);

/**
 * The `login.passkey` record when it is well-typed, else null (no passkey, whatever the key holds). The item's type is
 * not asked: any item may hold a `login`, and the shared engine reads a record there on every type, so this does too.
 */
export function passkeyOf(doc: ItemDoc): Obj | null {
  const login: unknown = doc.login;
  if (!isObj(login)) return null;
  const p = login.passkey;
  if (!isObj(p)) return null;
  for (const k of ["credentialId", "rpId", "userHandle", "userName", "privateKey"]) if (!isStr(p[k])) return null;
  if (!isInt(p.alg) || !isInt(p.createdAt)) return null;
  if (!optStr(p, "rpName") || !optStr(p, "userDisplayName")) return null;
  return p;
}

/** Whether the login holds anything at all under `passkey` (a passkey or any other value but null). */
export function holdsPasskeyKey(doc: ItemDoc): boolean {
  const login: unknown = doc.login;
  return isObj(login) && "passkey" in login && login.passkey !== undefined && login.passkey !== null;
}

/** One text per record, the same for two records that hold the same keys and values in any order. */
function canonical(v: unknown): string {
  if (Array.isArray(v)) return `[${v.map(canonical).join(",")}]`;
  if (isObj(v)) {
    return `{${Object.keys(v)
      .sort()
      .map((k) => `${JSON.stringify(k)}:${canonical(v[k])}`)
      .join(",")}}`;
  }
  return JSON.stringify(v) ?? "null";
}

/** A key for the login's passkey: equal for two logins holding the same record, null where it holds none. */
export function passkeyKey(doc: ItemDoc): string | null {
  const p = passkeyOf(doc);
  return p === null ? null : canonical(p);
}

/** A login of the personal vault holding a passkey, refused a move ([move]) or a copy into another vault. */
export class PasskeyStaysPersonalError extends Error {
  constructor(readonly move: boolean) {
    super(move ? "a login with a passkey is not moved out of the personal vault" : "a login with a passkey is not copied out of the personal vault");
    this.name = "PasskeyStaysPersonalError";
  }
}

/**
 * The document of an item of [from] as it is written into [to] ([personal]: the account's personal vault, null or
 * empty when none is in force). Out of the personal vault into any other vault, a login holding a passkey throws
 * {@link PasskeyStaysPersonalError} (before anything is written: callers ask this first); with no personal vault in
 * force it cannot be told where the login comes from, so it throws for every other vault, as every other road refuses
 * then. From another vault into the personal vault, a passkey is left out and nothing else changes. Every other road
 * returns [doc] itself.
 */
export function docAcrossVaults(doc: ItemDoc, from: string, to: string, personal: string | null, move: boolean): ItemDoc {
  if (from === to || passkeyOf(doc) === null) return doc;
  if (personal === null || personal === "" || from === personal) throw new PasskeyStaysPersonalError(move);
  if (to !== personal) return doc;
  const login: Obj = { ...(doc.login as Obj) };
  delete login.passkey;
  return { ...doc, login: login as ItemDoc["login"] };
}
