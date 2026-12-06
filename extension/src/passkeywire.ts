/**
 * What the passkey page script (passkey-page.ts, the page's world) and the passkey relay (passkey-relay.ts, the
 * content-script world) say to each other. LEAF module: no chrome import, nothing runs on import.
 */

/** The cancelable event that hands the page script's port to the relay, once, at document_start. */
export const PORT_EVENT = "andvari-passkey-port";
/** How long the page script waits for the extension before it calls the browser's own function. */
export const RELAY_TIMEOUT_MS = 2000;

/** Page script → relay. The options stay with the page script; the relay carries only what kind of call it is. */
export type PasskeyAsk = { id: number; kind: "create" | "get" };
/** Relay → page script. The only answer of this build. */
export type PasskeyReply = { id: number; outcome: "notMine" };
