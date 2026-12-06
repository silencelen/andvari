/**
 * The passkey page script's logic. passkey-page.ts runs it in the page's own world (registered with world "MAIN",
 * document_start, before any of the page's scripts), and only when the build's passkey switch is on (passkeyflag.ts).
 *
 * It wraps navigator.credentials.create and .get on CredentialsContainer.prototype, keeping the browser's own
 * functions. A request with a publicKey member and no other kind (no password, federated, otp, identity or digital) and
 * without mediation "conditional" is asked of the extension through the relay (passkey-relay.ts); everything else
 * goes to the browser's own function at once, with `this` and the arguments untouched. The extension's answer "not
 * mine", any other answer, an error, or no answer within RELAY_TIMEOUT_MS all end the same way: the browser's own
 * function is called with the original `this` and arguments (the page's signal included), and its promise is the
 * page's. A late answer after that is dropped.
 *
 * The channel to the relay is a MessageChannel whose far port is handed over once, at document_start, in a cancelable
 * event the relay takes (it cancels it and stops it there): no page script has run yet, so none can listen, and the
 * port that answers the page script is held by the relay alone. A port the page offers later is not taken, and the
 * page script reads nothing from the window. If the relay did not take the port, the page script wraps nothing.
 * Everything the wrapper needs (the channel's post, the timers, Reflect.apply, Promise) is taken at install, so a page
 * that replaces them later does not reach the channel.
 */

import { PORT_EVENT, RELAY_TIMEOUT_MS, type PasskeyAsk, type PasskeyReply } from "./passkeywire.ts";

export { PORT_EVENT };

/** Members of CredentialCreationOptions / CredentialRequestOptions that name a credential kind other than publicKey. */
const OTHER_KINDS = ["password", "federated", "otp", "identity", "digital"] as const;

/** True when [options] is a publicKey request the extension may be asked about. */
export function routesToRelay(options: unknown): boolean {
  if (options === null || typeof options !== "object") return false;
  const o = options as Record<string, unknown>;
  const publicKey = o.publicKey;
  if (publicKey === null || typeof publicKey !== "object") return false;
  for (const k of OTHER_KINDS) if (o[k] !== undefined) return false;
  return o.mediation !== "conditional";
}

type Fn = (...args: unknown[]) => unknown;
/** What the page script takes from the page's world: globalThis in a browser, a stand-in in the tests. */
export type PageGlobals = {
  window: { dispatchEvent(e: Event): boolean };
  CredentialsContainer?: { prototype: object };
  MessageChannel: typeof MessageChannel;
  MessageEvent: typeof MessageEvent;
  setTimeout: (f: () => void, ms: number) => unknown;
  clearTimeout: (t: never) => void;
};

/** Install the wrappers. Null when there is nothing to wrap or no relay took the channel (then nothing changed). */
export function installPasskeyPage(g: PageGlobals, timeoutMs: number = RELAY_TIMEOUT_MS): { port: MessagePort } | null {
  const proto = g.CredentialsContainer?.prototype as Record<string, unknown> | undefined;
  if (!proto || typeof proto.create !== "function" || typeof proto.get !== "function") return null;
  const channel = new g.MessageChannel();
  let taken = false;
  try {
    taken = !g.window.dispatchEvent(new g.MessageEvent(PORT_EVENT, { cancelable: true, ports: [channel.port2] }));
  } catch {
    taken = false;
  }
  if (!taken) {
    channel.port1.close();
    return null;
  }
  const port = channel.port1;
  const post = port.postMessage.bind(port) as (m: PasskeyAsk) => void;
  const apply = Reflect.apply;
  const P = Promise;
  const later = g.setTimeout;
  const cancel = g.clearTimeout as (t: unknown) => void;
  const pending = new Map<number, () => void>();
  let seq = 0;
  port.onmessage = (e: MessageEvent) => {
    const d = e.data as Partial<PasskeyReply> | null;
    if (d === null || typeof d !== "object" || typeof d.id !== "number") return;
    const settle = pending.get(d.id);
    if (!settle) return;
    pending.delete(d.id);
    // "notMine" is the only answer of this build, and anything else is treated the same: the browser's own call.
    settle();
  };

  const wrap = (kind: "create" | "get"): void => {
    const own = proto[kind] as Fn;
    const descriptor = Object.getOwnPropertyDescriptor(proto, kind);
    const wrapper = {
      [kind](this: unknown, ...args: unknown[]): unknown {
        let route = false;
        try {
          route = routesToRelay(args[0]);
        } catch {
          route = false;
        }
        if (!route) return apply(own, this, args);
        const self = this;
        return new P((resolve, reject) => {
          const fallback = (): void => {
            try {
              resolve(apply(own, self, args));
            } catch (e) {
              reject(e);
            }
          };
          const id = ++seq;
          const timer = later(() => {
            if (pending.delete(id)) fallback();
          }, timeoutMs);
          pending.set(id, () => {
            cancel(timer);
            fallback();
          });
          try {
            post({ id, kind });
          } catch {
            if (pending.delete(id)) {
              cancel(timer);
              fallback();
            }
          }
        });
      },
    }[kind]!;
    // A site that prints the function sees the browser's own text.
    Object.defineProperty(wrapper, "toString", { value: (own.toString as Fn).bind(own), writable: true, enumerable: false, configurable: true });
    Object.defineProperty(proto, kind, { value: wrapper, writable: descriptor?.writable ?? true, enumerable: descriptor?.enumerable ?? true, configurable: descriptor?.configurable ?? true });
  };
  wrap("create");
  wrap("get");
  return { port };
}
