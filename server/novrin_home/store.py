"""Everything that is kept: small JSON files, the certificate, and the history in SQLite. All of it 0600 in a 0700 folder."""

import contextlib
import fcntl
import hashlib
import hmac
import json
import math
import os
import re
import secrets
import sqlite3
import ssl
import sys
import tempfile
import threading
import time

from .programs import run

SERVICE_FOLDER = "/var/lib/novrin-home"
KEEP_DAYS = 30
MAX_POINTS = 300


class StateError(Exception):
    pass


def default_folder():
    if os.environ.get("STATE_DIRECTORY"):
        return os.environ["STATE_DIRECTORY"].split(":")[0]
    if os.path.lexists(SERVICE_FOLDER):   # installed as a system service: its folder is the right one, not our own
        if os.access(SERVICE_FOLDER, os.W_OK):
            return SERVICE_FOLDER
        raise StateError("The server runs as a system service here. Put sudo in front of the command.")
    if sys.platform == "darwin":
        return os.path.expanduser("~/Library/Application Support/Novrin Home Server")
    return os.path.expanduser("~/.local/state/novrin-home")


class Folder:
    """The state folder. `pair` and `forget` may run as root beside a server that has its own user, so new files
    are given to the owner of the folder, and changes to shared files happen under one lock."""

    def __init__(self, path):
        self.path = path
        try:
            os.makedirs(path, 0o700, exist_ok=True)
            self.owner = os.stat(path)
            if self.owner.st_uid == os.geteuid():
                os.chmod(path, 0o700)
        except OSError as error:
            raise StateError("The folder %s cannot be used: %s." % (path, error.strerror))

    def file(self, name):
        return os.path.join(self.path, name)

    def _give(self, fd):
        if os.geteuid() == 0 and self.owner.st_uid != 0:
            os.fchown(fd, self.owner.st_uid, self.owner.st_gid)

    @contextlib.contextmanager
    def lock(self):
        flags = os.O_RDWR | os.O_NOFOLLOW | os.O_CLOEXEC
        try:
            fd = os.open(self.file("lock"), flags | os.O_CREAT | os.O_EXCL, 0o600)
            self._give(fd)
        except FileExistsError:
            fd = os.open(self.file("lock"), flags)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX)
            yield
        finally:
            os.close(fd)

    def write(self, name, data):
        fd, temporary = tempfile.mkstemp(prefix=".new-", dir=self.path)   # made 0600, never through a link
        try:
            with os.fdopen(fd, "wb") as file:
                self._give(fd)
                file.write(data)
                file.flush()
                os.fsync(fd)
            os.replace(temporary, self.file(name))
        except BaseException:
            os.unlink(temporary)
            raise

    def write_json(self, name, value):
        self.write(name, json.dumps(value, indent=1).encode())

    def read_json(self, name, default):
        try:
            with os.fdopen(os.open(self.file(name), os.O_RDONLY | os.O_NOFOLLOW), "rb") as file:
                return json.loads(file.read())
        except FileNotFoundError:
            return default
        except (OSError, ValueError) as error:   # not taken as empty: the next change would wipe all paired apps
            raise StateError("The file %s cannot be read (%s)." % (self.file(name), type(error).__name__))

    def remove(self, name):
        with contextlib.suppress(FileNotFoundError):
            os.unlink(self.file(name))


# --- certificate ---

CERTIFICATE = "server.pem"   # key and certificate in one file, so that there is never one without the other
OPENSSL_SETTINGS = """[req]
distinguished_name = name
x509_extensions = extensions
prompt = no
[name]
CN = Novrin Home
[extensions]
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature
extendedKeyUsage = serverAuth
subjectAltName = DNS:novrin-home
"""


def certificate(folder):
    """(path, fingerprint). Made on first use."""
    with folder.lock():
        path = folder.file(CERTIFICATE)
        if not os.path.exists(path):
            with tempfile.TemporaryDirectory(prefix=".new-", dir=folder.path) as work:
                key, cert, settings = (os.path.join(work, x) for x in ("key", "cert", "settings"))
                with open(settings, "w") as file:
                    file.write(OPENSSL_SETTINGS)
                if run(["openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-pkeyopt",
                        "ec_param_enc:named_curve", "-out", key], 30) is None or \
                   run(["openssl", "req", "-new", "-x509", "-sha256", "-days", "7300", "-config", settings,
                        "-key", key, "-out", cert], 30) is None:
                    raise StateError("The certificate could not be made. Is the program openssl installed?")
                with open(key) as k, open(cert) as c:
                    folder.write(CERTIFICATE, (k.read() + c.read()).encode())
        try:
            with open(path) as file:
                pem = re.search(r"-----BEGIN CERTIFICATE-----.+?-----END CERTIFICATE-----", file.read(), re.S)
            return path, hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem.group())).hexdigest()
        except (OSError, ValueError, AttributeError):
            raise StateError("The certificate %s cannot be read." % path)


# --- paired apps ---

class Devices:
    """devices.json holds only the SHA-256 of each token. `forget` on the command line changes the file while the
    server runs, so it is read again whenever it changed."""

    def __init__(self, folder):
        self.folder = folder
        self.seen_at = {}   # device id -> last request; written with the next change or every 5 minutes
        self.saved_at = time.time()
        self._cache = (None, [])

    def all(self):
        try:
            s = os.stat(self.folder.file("devices.json"))
            mark = (s.st_mtime_ns, s.st_ino, s.st_size)
        except FileNotFoundError:
            return []
        if self._cache[0] != mark:
            self._cache = (mark, self.folder.read_json("devices.json", []))
        return [dict(d, last_seen=max(d["last_seen"], self.seen_at.get(d["id"], 0))) for d in self._cache[1]]

    def _change(self, change):
        with self.folder.lock():
            devices = self.folder.read_json("devices.json", [])
            for d in devices:
                d["last_seen"] = max(d["last_seen"], self.seen_at.get(d["id"], 0))
            devices, result = change(devices)
            self.folder.write_json("devices.json", devices)
        self.saved_at = time.time()
        return result

    def add(self, name, seen_up_to):
        token, now = secrets.token_urlsafe(32), int(time.time())
        device = {"id": secrets.token_hex(8), "name": name, "added": now, "last_seen": now, "seen_up_to": seen_up_to,
                  "token_sha256": hashlib.sha256(token.encode()).hexdigest()}
        self._change(lambda devices: (devices + [device], None))
        return device["id"], token

    def find(self, token):
        digest, found = hashlib.sha256(token.encode("utf-8", "replace")).hexdigest(), None
        for d in self.all():
            if hmac.compare_digest(digest, d["token_sha256"]):
                found = d
        if found:
            self.seen_at[found["id"]] = int(time.time())
            if abs(time.time() - self.saved_at) > 300:
                self.saved_at = time.time()   # also when it fails (a full disk): the next try is in 5 minutes
                self.save()
        return found

    def save(self):
        """Only the times of the last requests. No request may fail because they cannot be kept."""
        try:
            self._change(lambda devices: (devices, None))
        except (OSError, StateError) as error:
            print("The times of the last requests could not be saved: %s" % type(error).__name__, flush=True)

    def remove(self, device_id):
        return self._change(lambda devices: ([d for d in devices if d["id"] != device_id],
                                             any(d["id"] == device_id for d in devices)))

    def mark_seen(self, device_id, up_to):
        def change(devices):
            for d in devices:
                if d["id"] == device_id:
                    d["seen_up_to"] = max(d["seen_up_to"], up_to)
            return devices, None
        self._change(change)


# --- history ---

COLUMNS = ("cpu", "memory", "temperature", "received_per_second", "sent_per_second")


class History:
    def __init__(self, folder):
        self.lock = threading.Lock()
        path = folder.file("history.db")
        os.close(os.open(path, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600))
        try:
            self._open(path)
        except sqlite3.DatabaseError:   # only graphs are lost; keep the broken file for a look
            os.replace(path, path + ".broken")
            os.close(os.open(path, os.O_CREAT | os.O_RDWR, 0o600))
            self._open(path)

    def _open(self, path):
        self.db = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self.db.execute("CREATE TABLE IF NOT EXISTS points (time INTEGER PRIMARY KEY, %s)"
                        % ", ".join(c + " REAL" for c in COLUMNS))

    def add(self, now, values):
        """One point for the minute of `now`; points older than 30 days go."""
        with self.lock:
            self.db.execute("INSERT OR REPLACE INTO points VALUES (?, ?, ?, ?, ?, ?)",
                            [now // 60 * 60] + [values.get(c) for c in COLUMNS])
            self.db.execute("DELETE FROM points WHERE time < ?", (now - KEEP_DAYS * 86400,))

    def read(self, hours, now):
        """At most 300 averages. Times without any measurement (server off) are points full of nulls, so that a graph
        shows a gap; the time before the very first measurement is left out."""
        step = max(60, math.ceil(hours * 3600 / MAX_POINTS / 60) * 60)
        last = now // step * step
        first = last - (hours * 3600 // step - 1) * step
        with self.lock:
            rows = self.db.execute("SELECT time / ? * ? AS t, %s FROM points WHERE time >= ? AND time <= ? GROUP BY t"
                                   % ", ".join("avg(%s)" % c for c in COLUMNS), (step, step, first, now)).fetchall()
        found, points = {r[0]: r[1:] for r in rows}, []
        for t in range(min(found), max(found) + 1, step) if found else ():
            values = found.get(t, (None,) * 5)
            points.append(dict(zip(COLUMNS, (None if v is None else round(v, 1) if i < 3 else int(v)
                                             for i, v in enumerate(values))), time=t))
        return {"hours": hours, "step_seconds": step, "points": points}
