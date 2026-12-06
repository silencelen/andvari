/**
 * The passkey relay's logic. passkey-relay.ts runs it as a content script in the extension's own (isolated) world,
 * registered at document_start before the page script (passkey-page.ts), and only when the build's passkey switch is
 * on (passkeyflag.ts).
 *
 * It takes ONE port: the first cancelable PORT_EVENT that carries one, which at document_start can only be the page
 * script's (no page script has run yet). It cancels that event and stops it on the window, so no later listener sees
 * the port, and stops listening: a port the page offers later is never taken. It reads nothing from the window.
 *
 * Each ask on that port goes to the worker as { type: "passkeyRequest", kind } (the worker takes the site from the
 * browser-set sender, never from the page), and the answer goes back on the same port. In this build the answer is
 * always "not mine": an error or a missing answer from the worker is answered "not mine" too, so the page script calls
 * the browser's own function. An ask that is not well formed gets no answer (the page script's own timer ends it).
 */
import { PORT_EVENT, type PasskeyAsk, type PasskeyReply } from "./passkeywire.ts";

export type WorkerAsk = { type: "passkeyRequest"; kind: "create" | "get" };

function isAsk(d: unknown): d is PasskeyAsk {
  if (d === null || typeof d !== "object") return false;
  const a = d as Record<string, unknown>;
  return typeof a.id === "number" && Number.isSafeInteger(a.id) && a.id > 0 && (a.kind === "create" || a.kind === "get");
}

/** Listen on [win] for the page script's port; [ask] reaches the worker. port() is the port taken, or null. */
export function installPasskeyRelay(win: EventTarget, ask: (m: WorkerAsk) => Promise<unknown>): { port(): MessagePort | null } {
  let taken: MessagePort | null = null;
  const onPort = (e: Event): void => {
    if (taken !== null) return;
    const port = (e as MessageEvent).ports?.[0];
    if (!port || !e.cancelable) return;
    taken = port;
    e.preventDefault();
    e.stopImmediatePropagation();
    win.removeEventListener(PORT_EVENT, onPort, true);
    port.onmessage = (m: MessageEvent) => void answer(port, m.data);
  };
  win.addEventListener(PORT_EVENT, onPort, true);
  return { port: () => taken };

  async function answer(port: MessagePort, data: unknown): Promise<void> {
    if (!isAsk(data)) return;
    try {
      await ask({ type: "passkeyRequest", kind: data.kind });
    } catch {
      /* the worker is gone or refused: the page uses the browser's own call */
    }
    const reply: PasskeyReply = { id: data.id, outcome: "notMine" };
    port.postMessage(reply);
  }
}
