"""The HTTPS server. It only answers questions; no request changes the computer, runs a program or reads a file."""

import ipaddress
import json
import os
import re
import socket
import socketserver
import ssl
import threading
import time
from http.server import BaseHTTPRequestHandler
from urllib.parse import parse_qs, urlsplit

from . import pairing
from .pairing import Refused

ALLOWED = [ipaddress.ip_network(x) for x in ("127.0.0.0/8", "::1/128", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
                                             "169.254.0.0/16", "100.64.0.0/10", "fc00::/7", "fe80::/10")]
MAX_BODY = MAX_HEAD = 16 * 1024
REQUEST_SECONDS = 15        # for the handshake and the whole question; the same again for the answer
MAX_CONNECTIONS = 128
MAX_PER_ADDRESS = 32        # several devices can share one address behind the VPN
MAX_STRANGERS = 8           # callers from outside only get a refusal and may not use up the places
COOKIE = "novrin_home"
FILE_TYPES = {".html": "text/html; charset=utf-8", ".css": "text/css; charset=utf-8", ".svg": "image/svg+xml",
              ".js": "text/javascript; charset=utf-8", ".png": "image/png", ".json": "application/json",
              ".webmanifest": "application/manifest+json", ".ico": "image/x-icon", ".webp": "image/webp",
              ".jpg": "image/jpeg", ".woff2": "font/woff2"}
# No Strict-Transport-Security: with a certificate of our own it would take away the browser's way to continue.
SECURITY_HEADERS = {
    "Content-Security-Policy": "default-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; "
                               "frame-ancestors 'none'",
    "X-Content-Type-Options": "nosniff", "X-Frame-Options": "DENY", "Referrer-Policy": "no-referrer",
    "Cross-Origin-Opener-Policy": "same-origin", "Cross-Origin-Resource-Policy": "same-origin",
    "Permissions-Policy": "camera=(), geolocation=(), microphone=()"}


def allowed(address):
    ip = ipaddress.ip_address(address.split("%")[0])
    ip = getattr(ip, "ipv4_mapped", None) or ip
    return any(ip in network for network in ALLOWED)


def web_files(folder):
    """{path: (type, content)}, read once at start. Only what is in this list can ever be asked for."""
    files = {}
    for base, folders, names in os.walk(folder or ""):
        folders[:] = [f for f in folders if not f.startswith(".") and f not in ("test", "tests", "node_modules")]
        for name in names:
            path, kind = os.path.join(base, name), FILE_TYPES.get(os.path.splitext(name)[1].lower())
            if kind and not name.startswith(".") and not os.path.islink(path):
                with open(path, "rb") as file:
                    files["/" + os.path.relpath(path, folder).replace(os.sep, "/")] = (kind, file.read())
    if "/index.html" in files:
        files["/"] = files["/index.html"]
    return files


class Limited:
    """The question as a file that ends the connection after `left` bytes."""

    def __init__(self, file, left):
        self.file, self.left = file, left

    def readline(self, limit):
        line = self.file.readline(min(limit, self.left + 1))
        self.left -= len(line)
        if self.left < 0:
            raise Refused(400, "bad_request", "The head of the request is too long.")
        return line

    def close(self):
        self.file.close()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def handle(self):
        # One request for each connection: no left-over bytes, no idle connections, no races when closing them.
        self.close_connection, self.command = True, None
        self.requestline, self.request_version = "", "HTTP/1.1"
        try:
            if not allowed(self.client_address[0]):
                raise Refused(403, "not_home_network", "This server only answers at home and over the VPN.")
            self.body_file, self.rfile = self.rfile, Limited(self.rfile, MAX_HEAD)
            self.handle_one_request()
        except Refused as error:
            self.refuse(error)

    def do_GET(self):
        self.answer("GET")

    def do_POST(self):
        self.answer("POST")

    def answer(self, method):
        try:
            try:
                url = urlsplit(self.path)
            except ValueError:
                raise Refused(400, "bad_request", "This address makes no sense.")
            call = CALLS.get((method, url.path))
            if call:
                self.device = None
                body = self.body() if method == "POST" else None
                if url.path not in WITHOUT_TOKEN:
                    self.device = self.who()
                call(self, body, url)
            elif method == "GET" and url.path in self.server.files:
                kind, content = self.server.files[url.path]
                self.send(200, content, kind, "no-cache")
            else:
                raise Refused(404, "not_found", "There is nothing here.")
        except Refused as error:
            self.refuse(error)
        except OSError as error:
            if isinstance(error, (ConnectionError, ssl.SSLError, socket.timeout)):
                raise
            self.broken(error)
        except Exception as error:
            self.broken(error)

    def broken(self, error):
        print("A request failed: %s" % type(error).__name__, flush=True)   # the text could hold something secret
        self.refuse(Refused(500, "server_error", "The server made a mistake. Try again."))

    # --- reading the question ---

    def body(self):
        lengths = self.headers.get_all("Content-Length") or []
        if len(lengths) != 1 or not re.fullmatch(r"[0-9]{1,15}", lengths[0]) or "Transfer-Encoding" in self.headers:
            raise Refused(400, "bad_request", "The request must say how long it is.")
        if int(lengths[0]) > MAX_BODY:
            raise Refused(413, "too_large", "The request is too big.")
        if self.headers.get_content_type() != "application/json" or "Content-Type" not in self.headers:
            raise Refused(400, "bad_request", "The request must be JSON.")
        try:
            body = json.loads(self.body_file.read(int(lengths[0])).decode("utf-8"))
        except (ValueError, RecursionError):
            raise Refused(400, "bad_request", "The request is not valid JSON.")
        if not isinstance(body, dict):
            raise Refused(400, "bad_request", "The request must be a JSON object.")
        return body

    def own_origin(self):
        return "https://" + re.sub(r":443$", "", self.headers.get("Host", "").lower())

    def who(self):
        """The device of the token or cookie. A cookie is sent by the browser on its own, so a POST with it must also
        come from our own page."""
        header = self.headers.get("Authorization")
        if header is not None:
            token = header[7:].strip() if header[:7].lower() == "bearer " else ""
        else:
            match = re.search(r"(?:^|;)\s*%s=([A-Za-z0-9_-]+)" % COOKIE, self.headers.get("Cookie", ""))
            token = match.group(1) if match else ""
            if token and self.command == "POST" and self.headers.get("Origin", "").lower() != self.own_origin():
                raise Refused(403, "wrong_origin", "This request did not come from the page of this server.")
        device = self.server.devices.find(token) if token else None
        if not device:
            raise Refused(401, "unauthorized", "This app is not paired with the server any more. Pair it again.")
        return device

    @staticmethod
    def text(body, key, longest):
        value = body.get(key)
        try:
            if not isinstance(value, str) or not value.strip() or len(value.encode("utf-8")) > longest:
                raise ValueError
        except ValueError:   # also half characters that are no text (UnicodeEncodeError)
            raise Refused(400, "bad_request", '"%s" is missing or too long.' % key)
        return value

    # --- the calls ---

    def hello(self, body, url):
        self.reply({"app": "novrin-home", "api": 1})

    def pair(self, body, url):
        name, proof = self.text(body, "name", 200), self.text(body, "proof", 200)
        mark = self.server.fingerprint
        code = pairing.use_code(self.server.folder, lambda c: pairing.same(pairing.app_proof(c, mark, name), proof),
                                time.time())
        device_id, token = self.add_device(name)
        self.reply({"token": token, "device_id": device_id, "server_name": self.server.monitor.config.name,
                    "proof": pairing.server_proof(code, mark, token)})

    def login(self, body, url):
        if "Origin" in self.headers and self.headers["Origin"].lower() != self.own_origin():
            raise Refused(403, "wrong_origin", "This request did not come from the page of this server.")
        name, typed = self.text(body, "name", 200), pairing.normalise(self.text(body, "code", 200))
        pairing.use_code(self.server.folder, lambda c: pairing.same(c, typed), time.time())
        device_id, token = self.add_device(name)
        self.reply({"device_id": device_id, "server_name": self.server.monitor.config.name}, self.cookie(token, 31536000))

    def add_device(self, name):
        name = re.sub(r"[\x00-\x1f\x7f-\x9f\u2028-\u202e\u2066-\u2069]+", " ", name).strip() or "App"
        result = self.server.devices.add(name, self.server.monitor.alerts.seen_for_new_device())
        print("Paired with: %s" % ascii(name), flush=True)
        return result

    @staticmethod
    def cookie(token, seconds):
        return {"Set-Cookie": "%s=%s; Max-Age=%d; Path=/; Secure; HttpOnly; SameSite=Strict" % (COOKIE, token, seconds)}

    def logout(self, body, url):
        self.server.devices.remove(self.device["id"])
        self.reply({"ok": True}, self.cookie("", 0))

    def status(self, body, url):
        self.reply(self.server.monitor.status(self.device["seen_up_to"]))

    def history(self, body, url):
        hours = parse_qs(url.query, keep_blank_values=True).get("hours", ["24"])[-1]
        if not re.fullmatch(r"[0-9]{1,3}", hours) or not 1 <= int(hours) <= 720:
            raise Refused(400, "bad_request", '"hours" must be a number from 1 to 720.')
        self.reply(self.server.monitor.history.read(int(hours), int(time.time())))

    def alerts(self, body, url):
        self.reply({"alerts": self.server.monitor.alerts.list(self.device["seen_up_to"])})

    def alerts_seen(self, body, url):
        up_to = body.get("up_to")
        if type(up_to) is not int or up_to < 0:
            raise Refused(400, "bad_request", '"up_to" must be the number of an alert.')
        # Not beyond the newest one, or alerts that do not exist yet would already count as seen.
        self.server.devices.mark_seen(self.device["id"], min(up_to, self.server.monitor.alerts.latest_id()))
        self.reply({"ok": True})

    def devices(self, body, url):
        self.reply({"devices": [{"id": d["id"], "name": d["name"], "added": d["added"], "last_seen": d["last_seen"],
                                 "this_one": d["id"] == self.device["id"]} for d in self.server.devices.all()]})

    def devices_remove(self, body, url):
        device_id = self.text(body, "id", 100)
        if not self.server.devices.remove(device_id):
            raise Refused(404, "not_found", "There is no such device.")
        self.reply({"ok": True}, self.cookie("", 0) if device_id == self.device["id"] else None)

    # --- answering ---

    def reply(self, value, headers=None, status=200):
        self.send(status, json.dumps(value, ensure_ascii=False, allow_nan=False).encode("utf-8"),
                  "application/json; charset=utf-8", "no-store", headers)

    def refuse(self, error):
        self.reply({"error": {"code": error.code, "message": error.message}}, status=error.status)

    def send(self, status, content, kind, cache, headers=None):
        self.server.guard.extend(self.connection)
        self.send_response(status)
        for key, value in dict(SECURITY_HEADERS, **(headers or {})).items():
            self.send_header(key, value)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(content)))
        self.send_header("Cache-Control", cache)
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(content)

    def send_error(self, code, message=None, explain=None):   # called by the base class for a question it cannot read
        self.refuse(Refused(400, "bad_request", "The server does not understand this request."))

    def version_string(self):
        return "novrin-home"

    def log_message(self, format, *args):   # requests are not logged at all
        pass


WITHOUT_TOKEN = ("/api/v1/hello", "/api/v1/pair", "/api/v1/login")
CALLS = {("GET", "/api/v1/hello"): Handler.hello, ("POST", "/api/v1/pair"): Handler.pair,
         ("POST", "/api/v1/login"): Handler.login, ("POST", "/api/v1/logout"): Handler.logout,
         ("GET", "/api/v1/status"): Handler.status, ("GET", "/api/v1/history"): Handler.history,
         ("GET", "/api/v1/alerts"): Handler.alerts, ("POST", "/api/v1/alerts/seen"): Handler.alerts_seen,
         ("GET", "/api/v1/devices"): Handler.devices, ("POST", "/api/v1/devices/remove"): Handler.devices_remove}


class Guard:
    """Ends connections that take too long in total. A timeout for each read would let a caller send one byte at a
    time for ever."""

    def __init__(self):
        self.lock = threading.Lock()
        self.ends = {}

    def extend(self, connection):
        with self.lock:
            self.ends[connection] = time.monotonic() + REQUEST_SECONDS

    def forget(self, connection):
        with self.lock:
            self.ends.pop(connection, None)

    def sweep(self):
        with self.lock:
            for connection in [c for c, end in self.ends.items() if time.monotonic() > end]:
                del self.ends[connection]
                try:   # the plain socket call: the one of ssl changes state that the other thread is using
                    socket.socket.shutdown(connection, socket.SHUT_RDWR)
                except OSError:
                    pass


class Server(socketserver.TCPServer):
    """Like ThreadingHTTPServer, one thread for each connection, but with TLS, limits and no name lookup at start."""
    allow_reuse_address = True
    request_queue_size = 64

    def __init__(self, monitor, devices, folder, certificate, files):
        self.monitor, self.devices, self.folder, self.files = monitor, devices, folder, files
        path, self.fingerprint = certificate
        self.context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.context.minimum_version = ssl.TLSVersion.TLSv1_2
        self.context.load_cert_chain(path)
        self.guard = Guard()
        self.places, self.places_lock = {}, threading.Lock()
        bind, port = monitor.config.bind.strip("[]"), monitor.config.port
        everywhere = bind in ("", "::")
        self.address_family = socket.AF_INET6 if everywhere or ":" in bind else socket.AF_INET
        try:
            super().__init__(("::" if everywhere else bind, port), Handler)
        except OSError:
            if bind:
                raise
            self.address_family = socket.AF_INET   # a computer without IPv6
            super().__init__(("0.0.0.0", port), Handler)

    def server_bind(self):
        if self.address_family == socket.AF_INET6:
            self.socket.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
        super().server_bind()

    def service_actions(self):   # twice a second, from serve_forever
        self.guard.sweep()

    def process_request(self, request, client_address):
        place = client_address[0] if allowed(client_address[0]) else "strangers"
        limit = MAX_STRANGERS if place == "strangers" else MAX_PER_ADDRESS
        with self.places_lock:
            taken = self.places.get(place, 0)
            if taken >= limit or sum(self.places.values()) >= MAX_CONNECTIONS:
                return request.close()
            self.places[place] = taken + 1
        try:
            threading.Thread(target=self.serve_one, args=(request, client_address, place), daemon=True).start()
        except RuntimeError:   # no thread to be had
            self._leave(place)
            request.close()

    def _leave(self, place):
        with self.places_lock:
            self.places[place] -= 1
            if not self.places[place]:
                del self.places[place]

    def serve_one(self, request, client_address, place):
        """In the thread of this connection, so that a slow handshake keeps nobody else waiting."""
        connection = request
        try:
            request.settimeout(REQUEST_SECONDS)
            connection = self.context.wrap_socket(request, server_side=True, do_handshake_on_connect=False)
            self.guard.extend(connection)
            connection.do_handshake()
            Handler(connection, client_address, self)
            self._finish(connection)
        except (OSError, ValueError):
            pass   # gone, too slow, or not speaking TLS
        finally:
            self.guard.forget(connection)
            connection.close()
            self._leave(place)

    @staticmethod
    def _finish(connection):
        """Closing while the caller still sends would throw away our answer (for example "too big"), so say goodbye
        and take in the rest for a moment."""
        connection.settimeout(1)
        try:
            connection.unwrap()
        except (OSError, ValueError):
            pass
        socket.socket.shutdown(connection, socket.SHUT_WR)
        end = time.monotonic() + 2
        while time.monotonic() < end and socket.socket.recv(connection, 65536):
            pass
