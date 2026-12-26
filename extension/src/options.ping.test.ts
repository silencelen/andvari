// node --test. The connection test on the options page, drawn against the stand-in DOM (testing/popupkit.ts): a plain
// "Test server connection" link beside the server address, its status line under it, shown only while a server can be
// dialled and never in the Safari build (that build never contacts the server).
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { drawPopup } from "./testing/popupkit.ts";
import * as T from "./copy.ts";
import { CONFIRM_SERVER_FIRST, UNREACHABLE } from "./errors.ts";

const read = (p: string): string => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf-8");
const SERVER = { url: "https://vault.example", trustedStore: true, block: null };
/** Every page drawn here, stopped when the file ends: also those whose test failed before its own dispose. */
const opened: (() => void)[] = [];
after(() => { for (const d of opened) d(); });
const fire = (e: Record<string, unknown>, type: string) => (e.fire as (type: string) => Promise<unknown>)(type);

async function optionsPage(info: unknown, ping: () => unknown, target = "chrome") {
  const page = await drawPopup((msg) => {
    switch (msg.type) {
      case "serverInfo":
        return info;
      case "ping":
        return ping();
      default:
        return undefined;
    }
  }, "../options.ts", { define: { __ANDVARI_TARGET__: JSON.stringify(target) } });
  opened.push(page.dispose);
  await page.settle(150);
  assert.deepEqual(page.errors, [], "the page loaded");
  return page;
}

test("the options page puts Test server connection beside the server address, with its status line under it", () => {
  const html = read("../options.html");
  const section = html.indexOf('aria-labelledby="server-h"');
  const at = html.indexOf('<code id="origin-now" class="origin-now">');
  const link = '<button id="ping" class="link" type="button" hidden>Test server connection</button>';
  const ping = html.indexOf(link);
  const line = html.indexOf('<p id="ping-msg" class="msg" role="status" hidden></p>');
  assert.ok(section > 0 && at > section, "the server address is in the Server section");
  assert.ok(ping > at, "the link is on the options page, after the address");
  assert.match(html.slice(at, ping), /^<code id="origin-now" class="origin-now">[^<]*<\/code>\s*$/, "right beside the address");
  assert.ok(line > ping, "the status line is under the link");
  assert.match(html.slice(ping + link.length, line), /^\s*(<\/div>\s*)?$/, "directly under it");
  assert.ok(html.indexOf("</section>", section) > line, "both in the Server section");
});

test("Test server connection says the server answered, or the words the popup used when it did not", async () => {
  let reply: () => unknown = () => ({ ok: true, serverTime: 1 });
  const page = await optionsPage(SERVER, () => reply());
  const link = page.byId("ping");
  const line = page.byId("ping-msg");
  assert.equal(link.hidden, false, "shown while a server is dialled");
  await fire(link, "click");
  await page.drawnWhen(() => line.textContent === T.SERVER_REACHABLE_DONE, "Server reachable.");
  assert.equal(line.hidden, false, "the status line shows");
  assert.ok(page.sent.some((m) => m.type === "ping"), "the worker was asked");
  reply = () => {
    throw new Error("the worker went away");
  };
  await fire(link, "click");
  await page.drawnWhen(() => line.textContent === UNREACHABLE, "unreachable when the worker throws");
  reply = () => ({ ok: false, code: "confirm_server" });
  await fire(link, "click");
  await page.drawnWhen(() => line.textContent === CONFIRM_SERVER_FIRST, "confirm the server first");
  reply = () => undefined;
  await fire(link, "click");
  await page.drawnWhen(() => line.textContent === UNREACHABLE, "unreachable when the worker does not answer");
  assert.deepEqual(page.errors, []);
  page.dispose();
});

test("the connection test shows only while a server can be dialled", async () => {
  const shown = await optionsPage(SERVER, () => ({ ok: true }));
  assert.equal(shown.byId("ping").hidden, false, "a server in force: shown");
  shown.dispose();
  const none = [
    { url: "", trustedStore: true, block: null },
    { url: "https://no-server.invalid", trustedStore: true, block: { kind: "unsettled" } },
    { url: "https://vault.example", trustedStore: true, block: { kind: "fork", origin: "https://vault.example" } },
    undefined,
  ];
  for (const info of none) {
    const page = await optionsPage(info, () => ({ ok: true }));
    assert.equal(page.byId("ping").hidden, true, `hidden for ${JSON.stringify(info)}`);
    page.dispose();
  }
});

test("the Safari options page has no connection test and never pings", async () => {
  const desktop = await optionsPage(SERVER, () => ({ ok: true }));
  assert.equal(desktop.byId("ping").hidden, false, "the desktop build shows it");
  desktop.dispose();
  const safari = await optionsPage(SERVER, () => ({ ok: true }), "safari");
  assert.equal(safari.byId("ping").hidden, true, "hidden in the Safari build");
  assert.ok(!safari.sent.some((m) => m.type === "ping"), "never pinged");
  safari.dispose();
});
