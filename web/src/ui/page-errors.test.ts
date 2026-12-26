import { createElement } from "react";
import { afterAll, describe, expect, it } from "vitest";
import * as kit from "./dom.testkit";

/**
 * Controls for the page-error watch of dom.testkit.ts. happy-dom catches a throw in the page's own timers and in its
 * event listeners and reports it only on the page (its virtual console and an "error" event on its window), so a test
 * whose page threw went on green. Each control makes the page throw once, of one kind, and passes only when the watch
 * recorded exactly that error; taking it clears it, so the watch's own check after the test stays clean.
 * The watch is read by name: on a testkit without it these fail with nothing recorded, not with a missing name.
 */
function takeRecorded(): string[] {
  const take: unknown = Reflect.get(kit, "takePageErrors");
  const taken: unknown = typeof take === "function" ? take() : [];
  return (taken as unknown[]).map((e) => (e instanceof Error ? e.message : String(e)));
}

afterAll(async () => {
  await kit.closePage();
});

describe("the page-error watch", () => {
  it("records a throw inside the page's own window.setTimeout", async () => {
    kit.openPage().setTimeout(() => {
      throw new Error("thrown in the page's own timer");
    }, 0);
    // A Node timer set after the page's 0 ms one fires after it.
    await new Promise((r) => setTimeout(r, 50));
    expect(takeRecorded()).toEqual(["thrown in the page's own timer"]);
  });

  it("records a throw inside a click handler fired through click()", async () => {
    kit.openPage();
    const onClick = (): void => {
      throw new Error("thrown in a click handler");
    };
    const drawn = await kit.draw(createElement("button", { type: "button", onClick }, "Throw"));
    await kit.click(kit.buttonNamed(drawn.page, "Throw"));
    await drawn.unmount();
    expect(takeRecorded()).toEqual(["thrown in a click handler"]);
  });
});
