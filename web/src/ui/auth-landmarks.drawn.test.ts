import { act, createElement, createRef } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import * as sodium from "../crypto/sodium";
import { App } from "./App";
import { DeletionOutcomeUnknownCard } from "./DeleteAccount";
import { closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { ErrorBoundary, RENDER_FAILED_HEADING } from "./ErrorBoundary";
import type { WebContext } from "./opensession";
import { InsecureContextCard } from "./securecontext";
import { Welcome } from "./Welcome";

vi.mock("../vault/onboardflow", async (real) => ({
  ...await real<typeof import("../vault/onboardflow")>(),
  settlePin: () => new Promise(() => {}),
}));

let drawn: Drawn | undefined;

beforeAll(() => openPage());
afterEach(async () => {
  await drawn?.unmount();
  drawn = undefined;
  vi.restoreAllMocks();
});
afterAll(async () => closePage());

function expectAuthMain(page: HTMLElement): void {
  const mains = page.querySelectorAll("main");
  expect(mains).toHaveLength(1);
  expect(mains[0]?.classList.contains("auth-shell")).toBe(true);
}

describe("signed-out and replacement screens", () => {
  it("has one auth-shell main while the app loads", async () => {
    vi.spyOn(sodium, "initSodium").mockImplementation(() => new Promise(() => {}));
    drawn = await draw(createElement(App));
    expect(drawn.page.textContent).toContain("Unsealing…");
    expectAuthMain(drawn.page);
  });

  it("has one auth-shell main on the welcome screen", async () => {
    drawn = await draw(createElement(Welcome, {
      ctx: {} as WebContext, policy: null, policyError: false, onRetryPolicy: async () => {},
      mode: { fresh: true }, onReady: () => {}, onForget: () => {},
    }));
    expect(drawn.page.textContent).toContain("Checking this server…");
    expectAuthMain(drawn.page);
  });

  it("has one auth-shell main when deletion's outcome is unknown", async () => {
    drawn = await draw(createElement(DeletionOutcomeUnknownCard, { onForget: () => {}, onSignIn: () => {} }));
    expect(drawn.page.textContent).toContain("Deleting your account");
    expectAuthMain(drawn.page);
  });

  it("has one auth-shell main on the error boundary's fallback", async () => {
    const boundary = createRef<ErrorBoundary>();
    drawn = await draw(createElement(ErrorBoundary, { ref: boundary, children: createElement("div", null, "App") }));
    await act(async () => boundary.current!.setState({ failed: true }));
    expect(drawn.page.textContent).toContain(RENDER_FAILED_HEADING);
    expectAuthMain(drawn.page);
  });

  it("has one auth-shell main in an insecure context", async () => {
    drawn = await draw(createElement(InsecureContextCard));
    expect(drawn.page.textContent).toContain("this address is not a secure context");
    expectAuthMain(drawn.page);
  });
});
