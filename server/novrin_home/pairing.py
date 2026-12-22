"""The pairing code: made by `pair` on the server's own screen, used once by an app.

`pair` leaves the code in code.json in the state folder (0600, given to the server's user), and the running server
looks there when an app comes. So `sudo novrin-home-server pair` works beside a server with its own user, needs no
second way into the server, and only who may read the server's keys can make a code. The code has to be there in
readable form because it is the key of the proofs; it is gone after its use and worthless after 10 minutes."""

import hashlib
import hmac
import secrets
from urllib.parse import quote

ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
LIFETIME = 600
MAX_TRIES = 5


class Refused(Exception):
    def __init__(self, status, code, message):
        super().__init__(message)
        self.status, self.code, self.message = status, code, message


def normalise(typed):
    text = "".join(typed.split()).replace("-", "").upper()
    return text.translate(str.maketrans("OIL", "011"))


def _proof(code, *parts):
    return hmac.new(code.encode(), "|".join(parts).encode(), hashlib.sha256).hexdigest()


def app_proof(code, fingerprint, name):
    return _proof(code, "novrin-home-pair-v1", fingerprint, name)


def server_proof(code, fingerprint, token):
    return _proof(code, "novrin-home-server-v1", fingerprint, token)


def same(a, b):
    return hmac.compare_digest(a.encode("utf-8", "replace"), b.encode("utf-8", "replace"))


def link(host, port, fingerprint, code):
    return "novrinhome://pair?h=%s&p=%d&f=%s&c=%s" % (quote(host.strip("[]"), safe=":"), port, fingerprint, code)


def new_code(folder, now):
    code = "".join(secrets.choice(ALPHABET) for _ in range(10))
    with folder.lock():
        folder.write_json("code.json", {"code": code, "expires": int(now) + LIFETIME, "tries": 0})
    return code


def use_code(folder, matches, now):
    """The code when matches(code) is true, else Refused. Reading, comparing and counting happen under one lock, so
    many tries at the same time are counted one by one, and a restart does not reset the count."""
    with folder.lock():
        state = folder.read_json("code.json", None)
        if state is None or not 0 < state["expires"] - now <= LIFETIME:
            folder.remove("code.json")
            raise Refused(403, "code_expired", "This code is not valid any more. Make a new one on the server.")
        if state["tries"] >= MAX_TRIES:
            raise Refused(429, "too_many_tries", "There were too many wrong tries. Make a new code on the server.")
        if not matches(state["code"]):
            state["tries"] += 1
            folder.write_json("code.json", state)
            raise Refused(403, "wrong_code", "This code is wrong. Look at the server and type it again.")
        folder.remove("code.json")
        return state["code"]
