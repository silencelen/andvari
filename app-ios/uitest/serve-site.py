#!/usr/bin/env python3
"""The UI tests' static site: the same directory over https and over plain http, on loopback only.

usage: serve-site.py <dir> <https port> <http port> <cert.pem> <key.pem>

A POST is answered with a page that says what was submitted (field names, a digest of each value, and a
one-time code), so a form submission navigates like a real sign-in, the browser's save offer has something
to follow, and a test can check what was submitted without the page showing a value.

POST /control/vault-create|vault-delete|vault-restore?name=… let a test act as another device of the test
account (tools/uitest-seed `vault`), and POST /control/share-read-only?name=…&item=… as a second account that
shares a vault read-only with it, accepted on another device (tools/uitest-seed `share`), to see what the app
learns at its next sync. POST /control/connect-link answers with a connect link a second account made
(tools/uitest-seed `connect-link make`), for a test to hand to the app, and POST /control/connect-link-revoke
revokes it: a link is a capability, so it leaves only as that answer's body and is never logged.
POST /control/app-device-revoke has another device of the account revoke the account's signed-in iPhone
devices, the app's among them (tools/uitest-seed `app-device revoke`), and POST /control/item-delete?name=… has
it delete the one item of that name in the account's personal vault (tools/uitest-seed `item delete`). Both ports listen on loopback only and the
accounts are throwaway ones.

GET <page>.html?uitest-events serves the page with a passive event log at the end of its body (presses, focus
moves with the page's user activation and focus, window focus), so a test can read what the page saw.
"""
import functools
import hashlib
import http.server
import os
import shutil
import subprocess
import ssl
import sys
import tempfile
import threading
import time
import urllib.parse

# Listens only (capture, passive) and writes into its own line after the page's content, never over it. The
# probe lines after the events say how a focused input looks to the page (an intersection observer's view of it)
# and which verdict the extension wrote on the frame's root element.
EVENTS = """<pre id="uitest-events" style="font: 12px/1.3 monospace; white-space: pre-wrap; margin: 24px 0 0">events:</pre>
<script>
(function () {
  var out = document.getElementById("uitest-events");
  var lines = [];
  var t0 = performance.now();
  function name(t) { return t && t.id ? "#" + t.id : t && t.tagName ? t.tagName.toLowerCase() : String(t); }
  function log(s) {
    lines.push(Math.round(performance.now() - t0) + " " + s);
    if (lines.length > 16) lines.shift();
    render();
  }
  var probe = [];
  function render() {
    out.textContent = "events: " + lines.join("; ") + (probe.length ? " | probe: " + probe.join("; ") : "");
  }
  function plog(s) {
    probe.push(Math.round(performance.now() - t0) + " " + s);
    if (probe.length > 24) probe.shift();
    render();
  }
  var io = null;
  var ioTimer = 0;
  function ioStop(why) {
    if (!io) return;
    io.disconnect();
    io = null;
    clearTimeout(ioTimer);
    plog("io-end " + why);
  }
  function ioWatch(target) {
    ioStop("next");
    if (typeof IntersectionObserver !== "function") { plog("io none"); return; }
    var mine = null;
    function seen(entries) {
      if (io !== mine) return;
      entries.forEach(function (en) {
        plog("io intersecting=" + en.isIntersecting + " ratio=" + en.intersectionRatio.toFixed(2) +
          " v2=" + ("isVisible" in IntersectionObserverEntry.prototype) +
          " visible=" + (en.isVisible === undefined ? "na" : en.isVisible) +
          " hasFocus=" + document.hasFocus() + " active=" + name(document.activeElement));
      });
    }
    try {
      try {
        mine = new IntersectionObserver(seen, { threshold: [0, 0.5, 1], trackVisibility: true, delay: 100 });
      } catch (e) {
        mine = new IntersectionObserver(seen, { threshold: [0, 0.5, 1] });
      }
    } catch (e) { plog("io none"); return; }
    io = mine;
    mine.observe(target);
    ioTimer = setTimeout(function () { if (io === mine) ioStop("time"); }, 5000);
  }
  function takeSeen() {
    var v = document.documentElement.getAttribute("data-andvari-take");
    if (v === null) return;
    var known = ["noactivation", "nofocus", "unknown", "covered", "away", "shown", "unseen", "chosen", "reported", "unanswered"];
    plog("take " + (known.indexOf(v) >= 0 ? v : "other"));
  }
  takeSeen();
  new MutationObserver(takeSeen).observe(document.documentElement, { attributes: true, attributeFilter: ["data-andvari-take"] });
  ["touchstart", "pointerdown", "mousedown", "click"].forEach(function (type) {
    document.addEventListener(type, function (e) { log(type + " " + name(e.composedPath()[0])); }, { capture: true, passive: true });
  });
  document.addEventListener("focusin", function (e) {
    var ua = navigator.userActivation;
    log("focusin " + name(e.target) + " activation=" + (ua ? ua.isActive : "none") + " hasFocus=" + document.hasFocus());
    if (e.target && e.target.tagName && e.target.tagName.toLowerCase() === "input") ioWatch(e.target);
  }, true);
  document.addEventListener("focusout", function (e) {
    var t = name(e.target);
    setTimeout(function () { log("focusout " + t + " hasFocus=" + document.hasFocus() + " now=" + name(document.activeElement)); }, 0);
  }, true);
  window.addEventListener("blur", function () { log("window-blur"); ioStop("blur"); });
  window.addEventListener("focus", function () { log("window-focus"); });
})();
</script>
"""


class Handler(http.server.SimpleHTTPRequestHandler):
    # A connection that says nothing for this long is closed, so connections a browser opens ahead of time and then
    # abandons do not pile up, and a stalled TLS handshake ends with a line in the log instead of hanging.
    timeout = 20

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path.endswith(".html") and "uitest-events" in urllib.parse.parse_qs(parsed.query, keep_blank_values=True):
            return self.with_events(parsed.path)
        return super().do_GET()

    def with_events(self, path):
        try:
            with open(self.translate_path(path), "rb") as page:
                text = page.read().decode("utf-8")
        except OSError:
            self.send_error(404)
            return
        body = (text.replace("</body>", EVENTS + "</body>", 1) if "</body>" in text else text + EVENTS).encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if self.path.startswith("/control/"):
            return self.control()
        length = int(self.headers.get("Content-Length") or 0)
        fields = urllib.parse.parse_qs(self.rfile.read(length).decode("utf-8", "replace"))
        names = ", ".join(sorted(fields)) or "nothing"
        # Each value as the first 16 hex digits of its SHA-256: a test compares them with its fixture (Fixture.digest),
        # and the page never shows a value itself.
        digests = ", ".join(
            "%s=%s" % (name, hashlib.sha256(values[0].encode("utf-8")).hexdigest()[:16]) for name, values in sorted(fields.items())
        ) or "nothing"
        # A one-time code is spent once it is submitted, so the page may show it; nothing else is echoed.
        code = (fields.get("code") or [""])[0]
        shown = "<p id=code>Code: %s</p>" % code if code.isdigit() and len(code) <= 8 else ""
        body = (
            "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'>"
            "<title>Submitted</title><h1 id=done>Submitted</h1><p id=fields>Fields: %s</p><p id=digest>Digest: %s</p>%s"
            % (names, digests, shown)
        ).encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def control(self):
        parsed = urllib.parse.urlparse(self.path)
        query = urllib.parse.parse_qs(parsed.query)
        name = (query.get("name") or [""])[0]
        item = (query.get("item") or [""])[0]
        account = [os.environ["UITEST_SERVER_ORIGIN"], os.environ["UITEST_EMAIL"], os.environ["UITEST_PASSWORD"]]
        vault_action = {"/control/vault-create": "create", "/control/vault-delete": "delete", "/control/vault-restore": "restore"}.get(parsed.path)
        if vault_action and name:
            args = ["vault", vault_action] + account + [name]
        elif parsed.path == "/control/share-read-only" and name and item:
            args = ["share"] + account + [name, item]
        elif parsed.path == "/control/connect-link":
            return self.connect_link(account)
        elif parsed.path == "/control/connect-link-revoke":
            args = ["connect-link", "revoke"] + account
        elif parsed.path == "/control/app-device-revoke":
            args = ["app-device", "revoke"] + account
        elif parsed.path == "/control/item-delete" and name:
            args = ["item", "delete"] + account + [name]
        elif parsed.path == "/control/item-delete":
            # No name: a wrong request, and the tool is not run.
            self.send_error(400, explain="item-delete needs a name")
            return
        else:
            self.send_error(404)
            return
        command = ["java", "-jar", os.environ["UITEST_SEED_JAR"]] + args
        try:
            # Each sign-in or enrollment is a key derivation, slow on a runner busy with the simulator: the share makes three.
            done = subprocess.run(command, capture_output=True, text=True, timeout=300)
            ok, out = done.returncode == 0, (done.stdout + done.stderr)[-2000:]
        except subprocess.TimeoutExpired:
            ok, out = False, "timed out"
        sys.stderr.write("control %s %r: %s\n" % (parsed.path, name, "ok" if ok else out))
        body = out.encode()
        self.send_response(200 if ok else 500)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def connect_link(self, account):
        # The seed tool writes the link into a file of a folder made for this request alone (owner-only), never on its
        # output; the link leaves only as this answer's body, is not logged, and the folder goes with the request.
        folder = tempfile.mkdtemp(prefix="uitest-link-")
        try:
            command = ["java", "-jar", os.environ["UITEST_SEED_JAR"], "connect-link", "make"] + account + [os.path.join(folder, "link")]
            try:
                # Its sign-in and enrollment are key derivations, slow on a runner busy with the simulator, as the share's are.
                done = subprocess.run(command, capture_output=True, text=True, timeout=300)
                ok, out = done.returncode == 0, (done.stdout + done.stderr)[-2000:]
            except subprocess.TimeoutExpired:
                ok, out = False, "timed out"
            body = out.encode()
            if ok:
                try:
                    with open(os.path.join(folder, "link"), "rb") as f:
                        body = f.read().strip()
                except OSError:
                    body = b""
                if not body:
                    ok, out = False, "the seed tool wrote no link"
                    body = out.encode()
        finally:
            shutil.rmtree(folder, ignore_errors=True)
        sys.stderr.write("control /control/connect-link: %s\n" % ("ok" if ok else out))
        self.send_response(200 if ok else 500)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def end_headers(self):
        self.send_header("Cache-Control", "no-store")
        super().end_headers()


class Server(http.server.ThreadingHTTPServer):
    """One line per failed connection (a TLS alert, a reset, a timeout) instead of a traceback."""

    def handle_error(self, request, client_address):
        error = sys.exc_info()[1]
        sys.stderr.write("%s - - [%s] connection failed (%s:%d): %s: %s\n" % (
            client_address[0], time.strftime("%d/%b/%Y %H:%M:%S"), self.name, self.server_address[1],
            type(error).__name__, error))


def main():
    directory, https_port, http_port, cert, key = sys.argv[1:6]
    handler = functools.partial(Handler, directory=directory)
    secure = Server(("127.0.0.1", int(https_port)), handler)
    secure.name = "https"
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)

    def server_name(sock, name, ctx):
        # Which name each TLS connection asked for: a name the certificate does not carry explains a rejection.
        sys.stderr.write("tls connection for %s at %s\n" % (name, time.strftime("%d/%b/%Y %H:%M:%S")))

    context.sni_callback = server_name
    # The handshake happens on the connection's own thread, at its first read: a client that connects and
    # says nothing must not hold up the accept loop.
    secure.socket = context.wrap_socket(secure.socket, server_side=True, do_handshake_on_connect=False)
    plain = Server(("127.0.0.1", int(http_port)), handler)
    plain.name = "http"
    threading.Thread(target=plain.serve_forever, daemon=True).start()
    secure.serve_forever()


if __name__ == "__main__":
    main()
