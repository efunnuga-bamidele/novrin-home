#!/usr/bin/env python3
"""A pretend home server for tests: python3 fake-server.py <folder> <fixtures> [address]

Makes its certificate in <folder> when there is none, prints its port, and answers as docs/design.md says.
<folder>/mode changes how it behaves (see MODES); a status.json or alerts.json in <folder> goes before the shared one; <folder>/log gets one line for everything that reaches it.
"""
import hashlib, hmac, json, os, socket, ssl, subprocess, sys, threading, time
from http.server import BaseHTTPRequestHandler, HTTPServer
from socketserver import ThreadingMixIn

MODES = "ok refused redirect garbage error outside badproof expired many other new hang big"
folder, fixtures = sys.argv[1], sys.argv[2]
address = sys.argv[3] if len(sys.argv) > 3 else "127.0.0.1"
CODE, TOKEN = "7K3QMX9T2B", "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
key, cert, lock = os.path.join(folder, "key.pem"), os.path.join(folder, "cert.pem"), threading.Lock()


def read(name):
    own = os.path.join(folder, name)
    with open(own if os.path.exists(own) else os.path.join(fixtures, name), encoding="utf-8") as f:
        return json.load(f)


def mode():
    try:
        with open(os.path.join(folder, "mode")) as f:
            return f.read().strip()
    except OSError:
        return "ok"


def log(line):
    with lock, open(os.path.join(folder, "log"), "a") as f:
        f.write(line + "\n")


if not os.path.exists(cert):
    subprocess.run(["/usr/bin/openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", key], check=True, capture_output=True)
    subprocess.run(["/usr/bin/openssl", "req", "-x509", "-new", "-sha256", "-key", key, "-days", "3650", "-subj", "/CN=novrin-home", "-out", cert], check=True, capture_output=True)
with open(cert) as f:
    fingerprint = hashlib.sha256(ssl.PEM_cert_to_DER_cert(f.read())).hexdigest()
tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
tls.load_cert_chain(cert, key)
devices = [{"id": "mac", "name": "This computer", "added": 1766400000, "last_seen": 1766412000, "this_one": True},
           {"id": "phone", "name": "Phone", "added": 1766300000, "last_seen": 1766411000, "this_one": False}]
alerts = read("alerts.json")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 20

    def setup(self):
        log("connect")
        try:
            self.request = tls.wrap_socket(self.request, server_side=True)
        except (OSError, ssl.SSLError):
            log("handshake refused")
            raise
        if self.request.session_reused:
            log("resumed")
        super().setup()

    def log_message(self, *a):
        pass

    def answer(self, body, code=200, headers=()):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        for k, v in headers:
            self.send_header(k, v)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def fail(self, code, name, message="No."):
        self.answer({"error": {"code": name, "message": message}}, code)

    def handle_any(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        m, path = mode(), self.path
        log("request %s %s token=%s" % (self.command, path, "yes" if self.headers.get("Authorization") else "no"))
        if m == "hang":
            time.sleep(15)
        if m == "redirect":
            return self.answer(b"", 302, [("Location", "https://%s:%d/stolen" % self.server.server_address[:2])])
        if m == "garbage":
            return self.answer(b"<html>Welcome to your router</html>")
        if m == "big":
            # Without a length, so that only counting helps
            self.send_response(200)
            self.send_header("Connection", "close")
            self.end_headers()
            return self.wfile.write(b" " * 3_000_000)
        if m == "error":
            return self.fail(500, "broken", "The disk list could not be read.")
        if m == "outside":
            return self.fail(403, "not_home_network")
        if path == "/api/v1/hello":
            return self.answer({"app": "something" if m == "other" else "novrin-home", "api": 2 if m == "new" else 1})
        if path == "/api/v1/pair":
            if m in ("expired", "many"):
                return self.fail(403 if m == "expired" else 429, "code_expired" if m == "expired" else "too_many_tries")
            sent = json.loads(body)
            want = hmac.new(CODE.encode(), ("novrin-home-pair-v1|%s|%s" % (fingerprint, sent["name"])).encode(), hashlib.sha256).hexdigest()
            if not hmac.compare_digest(want, sent["proof"]):
                return self.fail(403, "wrong_code")
            proof = hmac.new(b"0000000000" if m == "badproof" else CODE.encode(), ("novrin-home-server-v1|%s|%s" % (fingerprint, TOKEN)).encode(), hashlib.sha256).hexdigest()
            return self.answer({"token": TOKEN, "device_id": "mac", "server_name": "novrin-server", "proof": proof})
        if m == "refused" or self.headers.get("Authorization") != "Bearer " + TOKEN:
            return self.fail(401, "unauthorized")
        if self.command == "POST" and self.headers.get("Content-Type") != "application/json":
            return self.fail(400, "bad_request")
        if path == "/api/v1/status":
            return self.answer(read("status.json"))
        if path.startswith("/api/v1/history?hours="):
            return self.answer(read("history.json"))
        if path == "/api/v1/alerts":
            return self.answer(read("alerts.json") if os.path.exists(os.path.join(folder, "alerts.json")) else alerts)
        if path == "/api/v1/alerts/seen":
            for a in alerts["alerts"]:
                a["seen"] = a["seen"] or a["id"] <= json.loads(body)["up_to"]
            return self.answer({})
        if path == "/api/v1/devices":
            return self.answer({"devices": devices})
        if path == "/api/v1/devices/remove":
            devices[:] = [d for d in devices if d["id"] != json.loads(body)["id"]]
            return self.answer({})
        if path == "/api/v1/logout":
            return self.answer({})
        self.fail(404, "not_found")

    do_GET = do_POST = handle_any


class Server(ThreadingMixIn, HTTPServer):
    daemon_threads = True
    address_family = socket.AF_INET6 if ":" in address else socket.AF_INET

    def server_bind(self):
        # Without the name lookup of HTTPServer, which can take seconds
        self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.socket.bind(self.server_address)
        self.server_address = self.socket.getsockname()

    def handle_error(self, *a):
        pass


# The port is asked for again after a restart, so that the same address answers
wanted = os.path.join(folder, "port")
port = int(open(wanted).read()) if os.path.exists(wanted) else 0
server = Server((address, port), Handler)
with open(wanted, "w") as f:
    f.write(str(server.server_address[1]))
print("%d %s" % (server.server_address[1], fingerprint), flush=True)
# Gone when the program that started it is gone
threading.Thread(target=lambda: (sys.stdin.read(), os._exit(0)), daemon=True).start()
server.serve_forever()
