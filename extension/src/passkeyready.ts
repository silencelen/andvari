/**
 * The relay's ready word, shared by the passkey page script (passkeyhook.ts) and the relay (passkeyport.ts) only. It is
 * kept out of passkeywire.ts, which the worker bundles too, so the worker's bundle does not change with it. LEAF module:
 * no chrome import, nothing runs on import.
 */

/**
 * The relay's word, said once as soon as it listens for PORT_EVENT. The two scripts are registered relay first, but
 * Chrome does not keep that order across worlds: it runs the page's own world first (Chrome 149), so the page script
 * may offer its port before any relay listens. It then offers the same port once more on this word.
 */
export const RELAY_READY_EVENT = "andvari-passkey-relay-ready";
/** How long a page script whose first offer no relay took waits for RELAY_READY_EVENT. The relay starts at
 *  document_start as well, so this is only a bound. */
export const RELAY_READY_WAIT_MS = 1000;
