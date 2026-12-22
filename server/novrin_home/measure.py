"""Turns raw numbers into the parts of /api/v1/status, with their levels. See docs/design.md for the limits."""

import http.client
import os
import shutil
import ssl
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlsplit

from . import linux
from .programs import bounded, run, as_json

ORDER = {"unknown": 0, "ok": 0, "warning": 1, "critical": 2}
VPN_ONLINE = 180
NOVRIN_BACKUP_MAX_AGE = 172800
BACKUP_LOOK_EVERY = 1800   # looking through a whole backup folder can wake a sleeping disk

if sys.platform == "darwin" and "NOVRIN_HOME_ROOT" not in os.environ:
    from . import mac as system
else:
    system = linux


def ask_novrin(*question):
    """What novrin-home-ask wrote down as the administrator in the last 3 minutes, else what we are told ourselves."""
    path = linux.root("/run/novrin-home-ask/" + question[0])
    try:
        if 0 <= time.time() - os.stat(path).st_mtime < 180:
            with open(path, encoding="utf-8", errors="replace") as file:
                return file.read(1 << 20)
    except OSError:
        pass
    return run(["novrin-server", *question], 15)


def level(value, warning, critical):
    if value is None:
        return "unknown"
    return "critical" if value >= critical else "warning" if value >= warning else "ok"


def worst(levels):
    return max(["ok"] + list(levels), key=ORDER.get)


def percent(part, whole):
    return round(100.0 * part / whole, 1) if part is not None and whole else None


def whole(value):
    """A time or size from another program: a positive whole number, or None for anything else."""
    if isinstance(value, bool) or not isinstance(value, (int, float, str)):
        return None
    try:
        return int(value) if 0 < int(value) < 1 << 53 else None
    except (ValueError, OverflowError):
        return None


def backup_level(last_ok, max_age, now):
    if last_ok is None:
        return "warning"   # set up, but it never ran
    return level(now - last_ok, max_age + 1, 2 * max_age + 1)


class Measurer:
    def __init__(self, config):
        self.config = config
        self.basics = {}
        self.last_ticks = self.last_traffic = None
        self.known_apps = []        # so that apps stay visible as "not known" while novrin-server gives no answer
        self.failed = {}            # website id -> tries without an answer
        self.backup_times = {}      # backup id -> (looked at, result)

    def name(self, key, default):
        return self.config.names.get(key, default)

    # --- quick numbers, every few seconds ---

    def fast(self):
        basics = system.basics()
        load = system.load()
        ticks, before = system.cpu_ticks(), self.last_ticks
        self.last_ticks = ticks
        busy = None
        if ticks and before and ticks[1] > before[1]:
            busy = min(100.0, max(0.0, percent(ticks[0] - before[0], ticks[1] - before[1])))
        total, used, swap_total, swap_used = system.memory()
        used_percent = percent(used, total)
        temperatures = []
        for t in system.temperatures():
            limits = 80 if t["high"] is None else t["high"], 95 if t["critical"] is None else t["critical"]
            temperatures.append(dict(t, name=self.name(t["id"], t["name"]), level=level(t["celsius"], *limits)))
        disks = system.disks()
        return {
            "time": int(time.time()), "os": basics["os"],
            "uptime_seconds": basics["uptime_seconds"], "booted": basics["booted"],
            "cpu": {"percent": busy, "cores": basics["cores"], "load": load, "model": basics["model"],
                    "level": "unknown" if busy is None else "ok"},   # a busy processor is not a fault
            "memory": {"total": total, "used": used, "percent": used_percent, "swap_total": swap_total,
                       "swap_used": swap_used, "level": level(used_percent, 90, 97)},
            "network": self.traffic(),
            "disks": [self.disk(d) for d in disks or [] if not set(d["all_paths"]) & set(self.config.hide_disks)],
            "temperatures": temperatures,
        }, {"memory", "temperature"} | ({"disk"} if disks is not None else set())

    def traffic(self):
        name, received, sent = system.network()
        now, before = time.monotonic(), self.last_traffic
        self.last_traffic = (name, received, sent, now)
        speed = [None, None]
        if before and before[0] == name and None not in (received, sent, before[1], before[2]) and now > before[3]:
            speed = [int((new - old) / (now - before[3])) if new >= old else None
                     for new, old in ((received, before[1]), (sent, before[2]))]
        return {"received_per_second": speed[0], "sent_per_second": speed[1], "interface": name}

    def disk(self, d):
        total, used, free = bounded("disk " + d["path"], 5, lambda: system.space(d)) or (None, None, None)
        share = None if total is None else percent(used, used + free)   # like df: without the part kept for root
        return {"id": d["id"], "name": self.name(d["id"], d["name"]), "path": d["path"], "filesystem": d["filesystem"],
                "total": total, "used": used, "free": free, "percent": share, "level": level(share, 85, 95)}

    # --- slow things, in the background ---

    def slow(self):
        now = int(time.time())
        apps, apps_known = self.apps()
        overview = as_json(ask_novrin("overview", "--json"))
        overview = overview if isinstance(overview, dict) else {}
        updates = overview.get("autoupdate")
        next_run = updates.get("next_run") if isinstance(updates, dict) else None
        next_run = next_run if isinstance(next_run, str) and next_run else None
        services = apps + self.units() + self.websites()
        for s in services:
            s["name"] = self.name(s["id"], s["name"])
            s["level"] = {True: "ok", False: "critical", None: "unknown"}[s["running"]]
        return {"vpn": self.vpn(now), "backups": self.backups(overview.get("backup"), now), "services": services,
                "updates": {"next_run": next_run, "level": "ok" if next_run else "unknown"},
                }, {"backup"} | ({"service"} if apps_known else set())

    def apps(self):
        if not has_novrin_server():
            return [], True
        answer = as_json(ask_novrin("list", "--json"))
        if isinstance(answer, dict):
            answer = answer.get("apps")
        if not isinstance(answer, list):
            return [dict(a, running=None, detail="Not known") for a in self.known_apps], False
        apps = []
        for a in answer:
            key = (a.get("id") or a.get("name")) if isinstance(a, dict) else None
            if not isinstance(key, str) or a.get("on") is not True or a.get("soon"):
                continue
            name = a["name"] if isinstance(a.get("name"), str) and a["name"] else key
            units = a.get("units") if isinstance(a.get("units"), list) else []
            states = [u.get("active") if isinstance(u, dict) else None for u in units]
            states = [{"active": True, "inactive": False, "failed": False}.get(s) if isinstance(s, str) else
                      s if isinstance(s, bool) else None for s in states]
            stopped = states.count(False)
            running = False if stopped else True if states and None not in states else None
            detail = "Not known" if running is None else None
            if stopped and len(states) > 1:
                detail = "%d of %d parts are not running" % (stopped, len(states))
            apps.append({"id": key, "name": linux.pretty(name) if name == key else name, "kind": "app",
                         "running": running, "detail": detail})
        self.known_apps = apps
        return [dict(a) for a in apps], True

    def units(self):
        units = self.config.services
        if not units:
            return []
        text = run(["systemctl", "show", "--property=LoadState,ActiveState,SubState", "--"]
                   + [u["unit"] for u in units], 10)
        blocks = [dict(line.split("=", 1) for line in b.splitlines() if "=" in line)
                  for b in (text or "").strip().split("\n\n")]
        result = []
        for i, u in enumerate(units):
            state = blocks[i] if len(blocks) == len(units) else {}
            active, detail = state.get("ActiveState"), None
            running = {"active": True, "reloading": True, "inactive": False, "failed": False}.get(active)
            if state.get("LoadState") == "not-found":
                detail = "There is no service with this name"
            elif active == "activating" and state.get("SubState") == "auto-restart":
                running, detail = False, "It stops again and again"
            elif active in ("activating", "deactivating"):
                detail = "Starting" if active == "activating" else "Stopping"
            elif running is None:
                detail = "Not known"
            result.append({"id": u["id"], "name": u["name"], "kind": "service", "running": running, "detail": detail})
        return result

    def websites(self):
        sites = self.config.websites
        if not sites:
            return []
        with ThreadPoolExecutor(8) as pool:
            answers = list(pool.map(lambda s: bounded("website " + s["id"], 12, lambda: ask_website(s["url"])), sites))
        result = []
        for site, (good, detail) in zip(sites, [a or (False, "No answer") for a in answers]):
            self.failed[site["id"]] = tries = 0 if good else self.failed.get(site["id"], 0) + 1
            running = True if good else False if tries >= 2 else None
            result.append({"id": site["id"], "name": site["name"], "kind": "website", "running": running,
                           "detail": detail if running is not None else detail + ", trying again"})
        return result

    def vpn(self, now):
        if not has_novrin_server():
            return {"available": False, "enabled": None, "level": "unknown", "devices": []}
        text = ask_novrin("vpn", "status") or ""
        values = dict(line.split("=", 1) for line in text.splitlines() if "=" in line)
        enabled = {"yes": True, "true": True, "1": True, "no": False, "false": False, "0": False}.get(
            values.get("enabled", "").strip())
        devices = {}   # in the order of the answer; keys and addresses in it are not looked at
        for key, value in values.items():
            if key.startswith("peer.") and key.count(".") >= 2:
                name, field = key[5:].rsplit(".", 1)
                devices.setdefault(name, None)
                if field == "handshake":
                    devices[name] = whole(value.strip())
        return {"available": True, "enabled": enabled, "level": "unknown" if enabled is None else "ok", "devices": [
            {"name": self.name(name, linux.pretty(name)), "last_seen": seen,
             "online": seen is not None and abs(now - seen) <= VPN_ONLINE} for name, seen in devices.items()]}

    def backups(self, own, now):
        result = []
        if has_novrin_server():
            row = {"id": "novrin-server", "name": self.name("novrin-server", "Novrin Server backup"), "targets": [],
                   "last_ok": None, "max_age": NOVRIN_BACKUP_MAX_AGE, "level": "unknown"}
            targets = own.get("targets") if isinstance(own, dict) else None
            # Without the administrator's rights the targets are null, but the time of the last good one is there
            if isinstance(targets, list) or (isinstance(own, dict) and whole(own.get("last_ok"))):
                row["targets"] = [t for t in targets or [] if isinstance(t, str)]
                row["last_ok"] = whole(own.get("last_ok"))
                if row["last_ok"] is not None or own.get("last_ok") in (None, 0):
                    row["level"] = backup_level(row["last_ok"], row["max_age"], now)
                    if own.get("stale") is True:
                        row["level"] = worst([row["level"], "warning"])
            if targets != []:   # an empty list means: no backup is set up
                result.append(row)
        for b in self.config.backups:
            looked, answer = self.backup_times.get(b["id"], (None, None))
            if looked is None or not 0 <= time.monotonic() - looked < BACKUP_LOOK_EVERY:
                answer = bounded("backup " + b["id"], 60, lambda b=b: newest_file(b["path"]))
                self.backup_times[b["id"]] = (time.monotonic(), answer)
            known, last = answer or (False, None)
            last = min(last, now) if last else None
            result.append({"id": b["id"], "name": self.name(b["id"], b["name"]), "targets": [b["path"]],
                           "last_ok": last, "max_age": b["max_age"],
                           "level": backup_level(last, b["max_age"], now) if known else "unknown"})
        return result


def has_novrin_server():
    return shutil.which("novrin-server") is not None


def newest_file(path):
    """(True, time of the newest file or None when there is none), or (False, None) when it may not be read."""
    newest, denied = None, []

    def failed(error):
        if not isinstance(error, FileNotFoundError):
            denied.append(error)

    for folder, _, files in os.walk(path, onerror=failed):
        for name in files:
            try:
                changed = int(os.lstat(os.path.join(folder, name)).st_mtime)
            except OSError:
                continue
            newest = changed if newest is None else max(newest, changed)
    return (False, None) if newest is None and denied else (True, newest)


def ask_website(url):
    """Any answer but a server error counts. The certificate is not checked: homes often use their own, and
    nothing secret is sent. Redirects are not followed; they are an answer."""
    parts = urlsplit(url)
    started = time.monotonic()
    if parts.scheme == "https":
        context = ssl.create_default_context()
        context.check_hostname, context.verify_mode = False, ssl.CERT_NONE
        connection = http.client.HTTPSConnection(parts.hostname, parts.port, timeout=8, context=context)
    else:
        connection = http.client.HTTPConnection(parts.hostname, parts.port, timeout=8)
    try:
        connection.request("GET", (parts.path or "/") + ("?" + parts.query if parts.query else ""),
                           headers={"User-Agent": "novrin-home", "Connection": "close"})
        status = connection.getresponse().status
    except http.client.HTTPException:
        return False, "The answer makes no sense"
    finally:
        connection.close()
    if status >= 500:
        return False, "It answers with error %d" % status
    return True, "Answered in %d ms" % ((time.monotonic() - started) * 1000)
