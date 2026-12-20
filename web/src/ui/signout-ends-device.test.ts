import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, type Tokens } from "../api/client";
import * as tabsession from "./tabsession";
import { lockTabTokens, revokeForSignOut } from "./tabsession";

/**
 * A person's own sign-out on a browser WITHOUT the offline copy ("Sign out / use a different account" on the unlock card)
 * ends every sign-in of this browser's device at the server by the logout (spec 03 section 2: the logout ends every
 * session of the device row; the lock's end-session ends only the tab's own session), renewing once where the access
 * token has lapsed. Where it cannot send the logout, it says so. The road it is reached by is a lock first: the lock ends
 * the tab's own session by its refresh token and drops the pair, so the sign-out holds nothing to send the logout by.
 * A session an earlier run of this browser lost (closed without a lock) is on the same device row and stays live until
 * its refresh runs out unless the logout ends it.
 *
 * The fake server keeps sessions as the real one does: one session per pair, grouped by device row; a refresh rotates
 * into a new session; end-session ends the live session its refresh token names; the logout, by a live access token,
 * ends every session of that token's device row.
 */

type Sess = { device: string; access: string; refresh: string; live: boolean };

function fakeServer() {
  const sessions: Sess[] = [];
  const requests: { path: string; auth: string | null; body: unknown }[] = [];
  let n = 0;
  const mint = (device: string): Tokens => {
    n++;
    const s: Sess = { device, access: `acc-${n}`, refresh: `ref-${n}`, live: true };
    sessions.push(s);
    return { accessToken: s.access, refreshToken: s.refresh };
  };
  const resp = (status: number, body: unknown = {}) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
  vi.stubGlobal("fetch", async (url: string | URL, init?: RequestInit) => {
    const path = new URL(String(url), "http://srv.invalid").pathname;
    const auth = (init?.headers as Record<string, string> | undefined)?.["Authorization"] ?? null;
    const body = typeof init?.body === "string" ? JSON.parse(init.body) : null;
    requests.push({ path, auth, body });
    const byAccess = auth ? sessions.find((s) => `Bearer ${s.access}` === auth && s.live) : undefined;
    if (path === "/api/v1/auth/refresh") {
      const s = sessions.find((x) => x.refresh === body?.refreshToken && x.live);
      if (!s) return resp(401, { error: "session_revoked" });
      s.live = false;
      return resp(200, mint(s.device));
    }
    if (path === "/api/v1/auth/end-session") {
      const s = sessions.find((x) => x.refresh === body?.refreshToken && x.live);
      if (s) s.live = false;
      return resp(200, { ok: true });
    }
    if (path === "/api/v1/auth/logout") {
      if (!byAccess) return resp(401, { error: "unauthorized" });
      for (const x of sessions) if (x.device === byAccess.device) x.live = false;
      return resp(200, { ok: true });
    }
    if (!byAccess) return resp(401, { error: "unauthorized" });
    return resp(200, {});
  });
  return {
    requests,
    mint,
    /** Lapse an access token (the session stays; its refresh token still renews it). */
    lapseAccess(t: Tokens) {
      const s = sessions.find((x) => x.access === t.accessToken)!;
      s.access = `${s.access}-lapsed`;
    },
    liveFor: (device: string) => sessions.filter((s) => s.device === device && s.live).map((s) => s.refresh),
    logouts: () => requests.filter((r) => r.path === "/api/v1/auth/logout" && r.auth !== null),
  };
}

/** The sign-out's own read of whether its logout can go (looked up by name so this file runs on a tree without it). */
type LeavesDevice = (client: Pick<ApiClient, "getTokens"> | null) => boolean;
const signOutLeavesDevice = (tabsession as unknown as Record<string, LeavesDevice | undefined>)["signOutLeavesDevice"];

const lockOpts = { flush: null, flushWaitMs: 10, revoke: true } as const;

beforeEach(() => vi.stubGlobal("navigator", {}));
afterEach(() => vi.unstubAllGlobals());

describe("the person's own sign-out without the offline copy ends every sign-in of this browser's device, or says it could not", () => {
  it("CONTROL: holding its pair, the sign-out sends the logout by the tab's access token, and the lost session ends with it", async () => {
    const srv = fakeServer();
    srv.mint("browser"); // the session an earlier run of this browser lost
    const pair = srv.mint("browser");
    const tab = new ApiClient("", { ...pair });
    expect(srv.liveFor("browser"), "presence: the lost session is live before the sign-out").toEqual(["ref-1", "ref-2"]);
    expect(signOutLeavesDevice?.(tab), "with a pair the logout can go, so nothing is said").not.toBe(true);
    expect(await revokeForSignOut(tab, null)).toBe(true);
    expect(srv.logouts().map((r) => r.auth)).toEqual([`Bearer ${pair.accessToken}`]);
    expect(srv.liveFor("browser")).toEqual([]);
  });

  it("CONTROL: with the access token lapsed, the sign-out renews once and sends the logout by the renewed token", async () => {
    const srv = fakeServer();
    srv.mint("browser");
    const pair = srv.mint("browser");
    srv.lapseAccess(pair);
    const tab = new ApiClient("", { ...pair });
    expect(await revokeForSignOut(tab, null)).toBe(true);
    expect(srv.requests.map((r) => r.path)).toEqual(["/api/v1/auth/logout", "/api/v1/auth/refresh", "/api/v1/auth/logout"]);
    expect(srv.requests[1]!.body).toEqual({ refreshToken: pair.refreshToken });
    // The first logout goes by the lapsed token and is refused; the second by the renewed one.
    expect(srv.logouts().map((r) => r.auth)).toEqual([`Bearer ${pair.accessToken}`, "Bearer acc-3"]);
    expect(srv.liveFor("browser")).toEqual([]);
  });

  it("after a lock, the sign-out sends the logout and the lost session ends, or the sign-out says the device's other sign-ins stay", async () => {
    const srv = fakeServer();
    srv.mint("browser"); // the session an earlier run of this browser lost
    const tab = new ApiClient("", srv.mint("browser"));
    // The lock: end-session by the tab's own refresh token, and the pair dropped.
    const { revoked } = await lockTabTokens(tab, lockOpts);
    expect(await revoked, "presence: the lock ended the tab's own session").toBe(true);
    expect(srv.requests.map((r) => r.path)).toEqual(["/api/v1/auth/end-session"]);
    expect(srv.liveFor("browser"), "presence: the lost session is live after the lock").toEqual(["ref-1"]);
    // "Sign out / use a different account": App's sign-out reads whether its logout can go, then ends.
    const says = signOutLeavesDevice?.(tab) === true;
    await revokeForSignOut(tab, revoked);
    const ended = srv.logouts().length > 0 && srv.liveFor("browser").length === 0;
    const sent = srv.requests.map((r) => r.path).join(", ");
    expect(
      ended || says,
      `no logout was sent by the sign-out (requests: ${sent}); the lost session ${srv.liveFor("browser").join(", ")} is still live, and nothing says so`,
    ).toBe(true);
  });

  it("App's sign-out reads that before its end, and its card then says so", () => {
    const app = readFileSync(fileURLToPath(new URL("./App.tsx", import.meta.url)), "utf8");
    const start = app.indexOf("const signOut = useCallback");
    const end = app.indexOf("const lockChannelRef = ", start);
    expect(start, "App's signOut moved: update this pin").toBeGreaterThan(-1);
    expect(end, "lockChannelRef moved: update this pin").toBeGreaterThan(start);
    const signOut = app.slice(start, end);
    const read = signOut.indexOf("signOutLeavesDevice(clientRef.current)");
    expect(read, "App's sign-out never reads whether its logout can go").toBeGreaterThan(-1);
    expect(read).toBeLessThan(signOut.indexOf("await revokeForSignOut("));
    expect(signOut, "App's sign-out card never says the device's other sign-ins stay").toContain("SIGN_OUT_DEVICE_NOT_ENDED");
    expect(signOut, "the read is not limited to the person's own sign-out").toContain("const deviceLeft = own && signOutLeavesDevice(clientRef.current);");
    expect(signOut, "the device line is not limited to a confirmed end of this tab's session with no other end line").toContain(
      "if (deviceLeft && revoked && !keptStays && !keptDropped) line = [line, SIGN_OUT_DEVICE_NOT_ENDED]",
    );
    // Each pinned line stands once in the file: a second copy, a comment included, would keep a pin green after the line went.
    for (const pin of [
      "signOutLeavesDevice(clientRef.current)",
      "const deviceLeft = own && signOutLeavesDevice(clientRef.current);",
      "if (deviceLeft && revoked && !keptStays && !keptDropped) line = [line, SIGN_OUT_DEVICE_NOT_ENDED]",
    ]) {
      expect(app.split(pin).length - 1, `pinned once in App.tsx: ${pin}`).toBe(1);
    }
  });
});
