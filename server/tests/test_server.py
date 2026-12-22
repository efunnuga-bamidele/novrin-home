import contextlib
import io
import os
import socket
import threading
import time
from unittest import mock

from helpers import ServerCase, fixture, pairing, server, store


def shape(test, wanted, value, where="$"):
    """The same keys and the same types; null is always possible, and 1 may stand for 1.0."""
    if value is None or wanted is None:
        return
    if isinstance(wanted, dict):
        test.assertEqual(set(wanted), set(value), where)
        for key in wanted:
            shape(test, wanted[key], value[key], where + "." + key)
    elif isinstance(wanted, list):
        test.assertIsInstance(value, list, where)
        for item in value if wanted else []:
            shape(test, wanted[0], item, where + "[]")
    else:
        test.assertIsInstance(value, (int, float) if isinstance(wanted, float) else type(wanted), where)
        test.assertEqual(isinstance(wanted, bool), isinstance(value, bool), where)


class Pairing(ServerCase):
    def test_fixture(self):
        f = fixture("pairing")
        self.assertEqual(pairing.normalise(f["typed_code"]), f["code"])
        self.assertEqual(pairing.normalise(" oil0-1 "), "01101")
        self.assertEqual(pairing.app_proof(f["code"], f["fingerprint"], f["name"]), f["app_proof"])
        self.assertEqual(pairing.server_proof(f["code"], f["fingerprint"], f["token"]), f["server_proof"])
        self.assertEqual(pairing.link("10.66.0.1", 8686, f["fingerprint"], f["code"]), f["link"])
        self.assertIn("?h=fd00::1&", pairing.link("[fd00::1]", 1, "f", "c"))

    def attempt(self, proof="0" * 64):
        return self.call("POST", "/api/v1/pair", {"name": "x", "proof": proof})

    def proof(self, code):
        return pairing.app_proof(code, self.certificate[1], "x")

    def test_used_expired_missing(self):
        self.refused(self.attempt(), 403, "code_expired")
        code = pairing.new_code(self.folder, time.time())
        self.assertEqual(self.attempt(self.proof(code))[0], 200)
        self.refused(self.attempt(self.proof(code)), 403, "code_expired")
        code = pairing.new_code(self.folder, time.time() - 601)
        self.refused(self.attempt(self.proof(code)), 403, "code_expired")

    def test_five_wrong_tries_in_parallel(self):
        code = pairing.new_code(self.folder, time.time())
        answers = []
        threads = [threading.Thread(target=lambda: answers.append(self.attempt()[1]["error"]["code"])) for _ in range(20)]
        [t.start() for t in threads]
        [t.join() for t in threads]
        self.assertEqual(sorted(answers), ["too_many_tries"] * 15 + ["wrong_code"] * 5)
        self.refused(self.attempt(self.proof(code)), 429, "too_many_tries")
        self.assertEqual(self.devices.all(), [])

    def test_no_secret_is_kept_or_printed(self):
        printed = io.StringIO()
        with contextlib.redirect_stdout(printed), contextlib.redirect_stderr(printed):
            answer, headers = self.pair("Phone\n\u202e")
            self.call("GET", "/api/v1/status?token=" + answer["token"], headers=headers)
        kept = b""
        for name in os.listdir(self.folder.path):
            with open(self.folder.file(name), "rb") as file:
                kept += file.read()
        self.assertNotIn(answer["token"].encode(), kept)
        self.assertNotIn(answer["token"], printed.getvalue())
        self.assertEqual(self.devices.all()[0]["name"], "Phone")


class Api(ServerCase):
    def test_answers_look_like_the_fixtures(self):
        _, token = self.pair()
        monitor = self.server.monitor
        service = {"id": "i", "name": "I", "kind": "app", "detail": None}
        monitor.alerts.update({"services": [dict(service, level="critical")]}, (), 5)
        monitor.alerts.update({"services": [dict(service, level="ok")]}, (), 6)
        for back in range(5):
            monitor.history.add(int(time.time()) - back * 60, dict.fromkeys(store.COLUMNS, 1.5))
        for path, name in (("status", "status"), ("history?hours=1", "history"), ("alerts", "alerts")):
            status, answer = self.call("GET", "/api/v1/" + path, headers=token)
            self.assertEqual(status, 200)
            shape(self, fixture(name), answer)
        self.assertEqual(answer["alerts"][0]["seen"], False)
        self.assertEqual(self.headers["Cache-Control"], "no-store")
        self.call("POST", "/api/v1/alerts/seen", {"up_to": 99}, token)
        self.assertEqual(self.call("GET", "/api/v1/status", headers=token)[1]["alerts"],
                         {"open": 0, "unseen": 0, "latest_id": 1})
        self.assertEqual(self.devices.all()[0]["seen_up_to"], 1)
        self.assertEqual(self.call("GET", "/api/v1/hello")[1], {"app": "novrin-home", "api": 1})
        for hours in ("0", "721", "x", "", "-1"):
            self.refused(self.call("GET", "/api/v1/history?hours=" + hours, headers=token), 400, "bad_request")

    def test_devices(self):
        (first, one), (second, two) = self.pair("One"), self.pair("Two")
        devices = self.call("GET", "/api/v1/devices", headers=one)[1]["devices"]
        self.assertEqual([(d["name"], d["this_one"]) for d in devices], [("One", True), ("Two", False)])
        self.assertEqual(set(devices[0]), {"id", "name", "added", "last_seen", "this_one"})
        self.refused(self.call("POST", "/api/v1/devices/remove", {"id": "nobody"}, one), 404, "not_found")
        self.assertEqual(self.call("POST", "/api/v1/devices/remove", {"id": second["device_id"]}, one)[0], 200)
        self.refused(self.call("GET", "/api/v1/status", headers=two), 401, "unauthorized")
        store.Devices(self.folder).remove(first["device_id"])   # what `forget` does in another process
        self.refused(self.call("GET", "/api/v1/status", headers=one), 401, "unauthorized")

    def test_a_full_disk_fails_no_request(self):
        _, token = self.pair()
        self.devices.saved_at -= 1000
        with mock.patch.object(self.folder, "write", side_effect=OSError(28, "No space left on device")) as write:
            for _ in range(3):
                self.assertEqual(self.call("GET", "/api/v1/status", headers=token)[0], 200)
        self.assertEqual(write.call_count, 1)   # the next try is in 5 minutes, not with every request

    def test_cookie_and_origin(self):
        code = pairing.new_code(self.folder, time.time())
        body = {"name": "Browser", "code": code[:5].lower() + " - " + code[5:]}
        self.refused(self.call("POST", "/api/v1/login", body, {"Origin": "https://evil.example"}), 403, "wrong_origin")
        status, answer = self.call("POST", "/api/v1/login", body, {"Origin": self.origin})
        self.assertEqual((status, set(answer)), (200, {"device_id", "server_name"}))
        cookie = self.headers["Set-Cookie"]
        for word in ("HttpOnly", "Secure", "SameSite=Strict", "Path=/", "Max-Age=31536000"):
            self.assertIn(word, cookie)
        cookie = {"Cookie": "a=b; " + cookie.split(";")[0]}
        self.assertEqual(self.call("GET", "/api/v1/status", headers=cookie)[0], 200)
        for origin in ({}, {"Origin": "https://evil.example"}, {"Origin": "null"}):
            self.refused(self.call("POST", "/api/v1/logout", {}, dict(cookie, **origin)), 403, "wrong_origin")
        self.assertEqual(self.call("POST", "/api/v1/logout", {}, dict(cookie, Origin=self.origin))[0], 200)
        self.assertIn("Max-Age=0", self.headers["Set-Cookie"])
        self.refused(self.call("GET", "/api/v1/status", headers=cookie), 401, "unauthorized")

    def test_bad_requests(self):
        path = "/api/v1/pair"
        self.refused(self.call("POST", path, raw=b"x" * 16385), 413, "too_large")
        self.refused(self.call("POST", path, raw=b"x" * 2000000), 413, "too_large")
        for raw in (b"x" * 16384, b"[]", b"[" * 9000, b"\xff", b'{"name":"\\ud800","proof":"a"}', b'{"name":1,"proof":"a"}'):
            self.refused(self.call("POST", path, raw=raw), 400, "bad_request")
        self.refused(self.call("POST", path, {}, {"Content-Type": "text/plain"}), 400, "bad_request")
        self.refused(self.call("GET", "/", headers={"X": "y" * 20000}), 400, "bad_request")
        self.refused(self.call("DELETE", "/"), 400, "bad_request")
        self.refused(self.call("GET", "/api/v1/status"), 401, "unauthorized")
        self.refused(self.call("GET", path), 404, "not_found")

    def test_only_home(self):
        for address in ("127.0.0.1", "10.1.2.3", "172.31.0.1", "192.168.1.1", "169.254.1.1", "100.127.0.1", "::1",
                        "fd00::1", "fe80::1%en0", "::ffff:192.168.1.1"):
            self.assertTrue(server.allowed(address), address)
        for address in ("8.8.8.8", "172.32.0.1", "100.128.0.1", "2001:db8::1", "::ffff:8.8.8.8", "0.0.0.0"):
            self.assertFalse(server.allowed(address), address)
        with mock.patch.object(server, "allowed", lambda address: False):
            self.refused(self.call("GET", "/api/v1/hello", headers={"X-Forwarded-For": "10.0.0.1"}), 403, "not_home_network")

    def test_files_and_headers(self):
        web = os.path.join(self.temp, "web")
        os.makedirs(web + "/css")
        for name in ("index.html", "css/a.css", ".hidden.js", "notes.md"):
            open(os.path.join(web, name), "w").close()
        os.symlink(self.folder.file("server.pem"), web + "/key.json")
        self.assertEqual(set(server.web_files(web)), {"/", "/index.html", "/css/a.css"})
        self.assertEqual(self.call("GET", "/"), (200, b"<p>page</p>"))
        self.assertTrue(self.headers["Content-Security-Policy"].startswith("default-src 'self';"))
        self.assertNotIn("unsafe", self.headers["Content-Security-Policy"])
        self.assertEqual(self.headers["X-Content-Type-Options"], "nosniff")
        self.assertEqual(self.headers["Server"], "novrin-home")
        for path in ("/../state/server.pem", "/%2e%2e/state/server.pem", "//etc/passwd", "/server.pem"):
            self.refused(self.call("GET", path), 404, "not_found")

    def test_slow_callers_block_nobody_and_are_ended(self):
        with mock.patch.object(server, "REQUEST_SECONDS", 1.5):
            silent = [socket.create_connection(("127.0.0.1", self.port)) for _ in range(20)]
            dripping = self.context().wrap_socket(socket.create_connection(("127.0.0.1", self.port)))
            started = time.monotonic()
            self.assertEqual(self.call("GET", "/api/v1/hello")[0], 200)
            self.assertLess(time.monotonic() - started, 1)
            with self.assertRaises(OSError):
                while time.monotonic() - started < 6:
                    dripping.send(b"G")
                    time.sleep(0.1)
            self.assertLess(time.monotonic() - started, 5)
            [s.close() for s in silent + [dripping]]
        many = [socket.create_connection(("127.0.0.1", self.port)) for _ in range(40)]
        time.sleep(0.3)
        self.assertLessEqual(self.server.places.get("127.0.0.1", 0), server.MAX_PER_ADDRESS)
        [s.close() for s in many]
