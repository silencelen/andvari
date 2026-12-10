import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient, CLIENT_VERSION } from "./client";
import { WireApi } from "./wireclient";

/**
 * The server refuses a request that declares no client version, and one below its own major version. The web
 * vault's client sends `X-Andvari-Client: web/<this build's version>` on every call: signed in or not, JSON or
 * bytes, and on signing out.
 */

const okResp = (): Response =>
  ({ ok: true, status: 200, statusText: "200", headers: new Headers({ "Content-Type": "application/json" }), json: async () => ({}), text: async () => "{}", arrayBuffer: async () => new ArrayBuffer(0) }) as unknown as Response;

function stub(): { seen: { url: string; client: string | null }[] } {
  const seen: { url: string; client: string | null }[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string | URL, init?: RequestInit) => {
      seen.push({ url: String(url), client: new Headers(init?.headers).get("X-Andvari-Client") });
      return okResp();
    }),
  );
  return { seen };
}

const client = () => new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });

describe("the web vault's client names its version on every call", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("sends web/<version> on calls before and after signing in, on bytes, and on signing out", async () => {
    const { seen } = stub();
    const id = "0f8e2c1a-3b4d-4e5f-8a9b-0c1d2e3f4a5b";
    const c = client();
    await c.clientPolicy().catch(() => undefined);
    await c.prelogin("a@example.com").catch(() => undefined);
    await c.accountKeys().catch(() => undefined);
    await c.hibpRange("ABCDE").catch(() => undefined);
    await new WireApi(c).purgeItem(id).catch(() => undefined);
    await new WireApi(c).downloadAttachment(id).catch(() => undefined);
    await c.logout().catch(() => undefined);
    expect(seen.length).toBeGreaterThanOrEqual(7);
    for (const s of seen) expect(s.client, s.url).toBe(`web/${CLIENT_VERSION}`);
  });
});
