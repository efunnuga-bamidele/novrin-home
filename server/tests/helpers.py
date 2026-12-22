import http.client
import json
import os
import ssl
import sys
import tempfile
import threading
import time
import unittest

SERVER = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FIXTURES = os.path.join(SERVER, "..", "fixtures")
sys.dont_write_bytecode = True
sys.path.insert(0, SERVER)

from novrin_home import config, pairing, server, store  # noqa: E402
from novrin_home.alerts import Alerts  # noqa: E402
from novrin_home.monitor import Monitor  # noqa: E402


def fixture(name):
    with open(os.path.join(FIXTURES, name + ".json"), encoding="utf-8") as file:
        return json.load(file)


class Case(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.temp = temporary.name
        self.bin = os.path.join(self.temp, "bin")
        os.mkdir(self.bin)
        self.set_env("PATH", self.bin + ":/usr/bin:/bin:/usr/sbin:/sbin")

    def set_env(self, key, value):
        old = os.environ.get(key)
        self.addCleanup(lambda: os.environ.pop(key, None) if old is None else os.environ.__setitem__(key, old))
        os.environ[key] = value

    def program(self, name, script):
        path = os.path.join(self.bin, name)
        with open(path, "w") as file:
            file.write("#!/bin/sh\n" + script)
        os.chmod(path, 0o755)

    def tree(self, files):
        for path, text in files.items():
            path = os.path.join(self.temp, "root", path.lstrip("/"))
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "w") as file:
                file.write(text)
        self.set_env("NOVRIN_HOME_ROOT", os.path.join(self.temp, "root"))


class ServerCase(Case):
    """A real server on a free port of 127.0.0.1, with numbers from the fixture instead of measured ones."""

    def setUp(self):
        super().setUp()
        self.folder = store.Folder(os.path.join(self.temp, "state"))
        self.certificate = store.certificate(self.folder)
        self.files = {"/": ("text/html; charset=utf-8", b"<p>page</p>")}
        self.start()

    def start(self):
        self.devices = store.Devices(self.folder)
        settings = config.Config({"name": "Test", "port": 0, "bind": "127.0.0.1"})
        monitor = Monitor(settings, Alerts(self.folder), store.History(self.folder))
        status = fixture("status")
        slow = {k: status.pop(k) for k in ("vpn", "backups", "services", "updates")}
        for k in ("api", "server_name", "version", "level", "alerts"):
            status.pop(k)
        monitor.fast, monitor.slow = status, slow
        self.server = server.Server(monitor, self.devices, self.folder, self.certificate, self.files)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, args=(0.05,), daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.origin = "https://127.0.0.1:%d" % self.port

    def context(self):
        context = ssl.create_default_context()
        context.check_hostname, context.verify_mode = False, ssl.CERT_NONE
        return context

    def call(self, method, path, body=None, headers=None, raw=None):
        connection = http.client.HTTPSConnection("127.0.0.1", self.port, timeout=10, context=self.context())
        headers = dict(headers or {})
        data = raw if raw is not None else json.dumps(body).encode() if body is not None else None
        if data is not None:
            headers.setdefault("Content-Type", "application/json")
        connection.request(method, path, data, headers)
        answer = connection.getresponse()
        self.headers, text = answer.headers, answer.read()
        connection.close()
        return answer.status, json.loads(text) if "json" in answer.headers["Content-Type"] else text

    def pair(self, name="My phone"):
        code = pairing.new_code(self.folder, time.time())
        mark = self.certificate[1]
        status, answer = self.call("POST", "/api/v1/pair", {"name": name, "proof": pairing.app_proof(code, mark, name)})
        self.assertEqual(status, 200, answer)
        self.assertEqual(answer["proof"], pairing.server_proof(code, mark, answer["token"]))
        return answer, {"Authorization": "Bearer " + answer["token"]}

    def refused(self, answer, status, code):
        self.assertEqual((answer[0], answer[1]["error"]["code"]), (status, code))
        self.assertTrue(answer[1]["error"]["message"])
