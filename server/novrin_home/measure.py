"""Turns raw numbers into the parts of /api/v1/status, with their levels. See docs/design.md for the limits."""

import http.client
import os
import shutil
import ssl
import sys
import threading
import time
import traceback
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlsplit

from . import linux
from .programs import bounded, run, as_json

ORDER = {"unknown": 0, "ok": 0, "warning": 1, "critical": 2}
VPN_ONLINE = 180
NOVRIN_BACKUP_MAX_AGE = 172800
BACKUP_LOOK_EVERY = 1800   # looking through a whole backup folder can wake a sleeping disk
BACKUP_WAIT = 5            # a longer look goes on in the background, and its result counts when it is there
STARTING_ROUNDS = 5        # an app that is still, or again, starting after so many looks (a minute each) does not run
NOT_KNOWN = "Not known"

if sys.platform == "darwin" and "NOVRIN_HOME_ROOT" not in os.environ:
    from . import mac as system
else:
    system = linux


def ask_novrin(*question):
    """(answer, when it was given): what novrin-home-ask wrote down as the administrator in the last 3 minutes, else
    what we are told ourselves."""
    path = linux.root("/run/novrin-home-ask/" + question[0])
    try:
        with open(path, encoding="utf-8", errors="replace") as file:
            written = os.fstat(file.fileno()).st_mtime
            if 0 <= time.time() - written < 180:
                return file.read(1 << 20), written
    except OSError:
        pass
    return run(["novrin-server", *question], 15), time.time()


def attempt(work, otherwise):
    """work(), or `otherwise` when it fails: one broken part must not keep all the others at their old numbers."""
    try:
        return work()
    except Exception:
        traceback.print_exc()
        return otherwise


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
        self.last_ticks = self.last_traffic = None
        # What was there last time stays visible as "not known" while there is no answer. None: never had one
        self.known_disks, self.known_temperatures, self.known_devices, self.known_apps = [], [], None, None
        self.starting = {}          # app id -> for each of the last looks, whether it was starting
        self.units_starting = {}    # the same for the services of config.json
        self.failed = {}            # website id -> tries without an answer
        self.backup_times = {}      # backup id -> (looked at, result)
        self.backup_looks = {}      # backup id -> (started, thread) of a look that is not done
        self.backup_wait = BACKUP_WAIT
        self.backups_seen = set()   # the ids whose folder was there at least once

    def name(self, key, default):
        return self.config.names.get(key, default)

    # --- quick numbers, every few seconds ---

    def fast(self):
        basics = attempt(system.basics, dict.fromkeys(("os", "uptime_seconds", "booted", "cores", "model")))
        load = attempt(system.load, None)
        ticks, before = attempt(system.cpu_ticks, None), self.last_ticks
        self.last_ticks = ticks
        busy = None
        if ticks and before and ticks[1] > before[1]:
            busy = min(100.0, max(0.0, percent(ticks[0] - before[0], ticks[1] - before[1])))
        total, used, swap_total, swap_used = attempt(system.memory, (None,) * 4)
        used_percent = percent(used, total)
        temperatures, found = [], attempt(system.temperatures, None)
        for t in found or []:
            limits = 80 if t["high"] is None else t["high"], 95 if t["critical"] is None else t["critical"]
            temperatures.append(dict(t, name=self.name(t["id"], t["name"]), level=level(t["celsius"], *limits)))
        if found is None:
            temperatures = [dict(t, celsius=None, level="unknown") for t in self.known_temperatures]
        self.known_temperatures = temperatures
        mounts = attempt(system.disks, None)
        if mounts is None:
            disks = [dict(d, total=None, used=None, free=None, percent=None, level="unknown") for d in self.known_disks]
        else:
            disks = [self.disk(d) for d in mounts if not set(d["all_paths"]) & set(self.config.hide_disks)]
        self.known_disks = disks
        return {
            "time": int(time.time()), "os": basics["os"],
            "uptime_seconds": basics["uptime_seconds"], "booted": basics["booted"],
            "cpu": {"percent": busy, "cores": basics["cores"], "load": load, "model": basics["model"],
                    "level": "unknown" if busy is None else "ok"},   # a busy processor is not a fault
            "memory": {"total": total, "used": used, "percent": used_percent, "swap_total": swap_total,
                       "swap_used": swap_used, "level": level(used_percent, 90, 97)},
            "network": attempt(self.traffic, dict.fromkeys(("received_per_second", "sent_per_second", "interface"))),
            "disks": disks,
            "temperatures": temperatures,
        }, {"memory"} | ({"disk"} if mounts is not None else set()) | ({"temperature"} if found is not None else set())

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

    def unknown(self):
        """The slow parts before they are measured. The apps take an empty list for "there is none", so everything
        that is or may be there gets a row that says "not known"."""
        return {"vpn": self.no_vpn_answer(None, None) if has_novrin_server() else NO_VPN,
                "backups": ([self.own_backup(None, 0)] if has_novrin_server() else []) + self.unknown_backups(),
                "services": self.finish(self.unknown_apps() + self.unknown_services("service")
                                        + self.unknown_services("website")),
                "updates": {"next_run": None, "level": "unknown"}}

    def unknown_services(self, kind):
        return [{"id": x["id"], "name": x["name"], "kind": kind, "running": None, "detail": NOT_KNOWN}
                for x in (self.config.services if kind == "service" else self.config.websites)]

    def finish(self, services):
        for s in services:
            s["name"] = self.name(s["id"], s["name"])
            s["level"] = {True: "ok", False: "critical", None: "unknown"}[s["running"]]
        return services

    def slow(self):
        now, unknown = int(time.time()), self.unknown()
        apps, apps_known = attempt(self.apps, (self.unknown_apps(), False))
        overview = attempt(lambda: as_json(ask_novrin("overview", "--json")[0]), None)
        overview = overview if isinstance(overview, dict) else {}
        updates = overview.get("autoupdate")
        next_run = updates.get("next_run") if isinstance(updates, dict) else None
        next_run = next_run if isinstance(next_run, str) and next_run else None
        services = self.finish(apps + attempt(self.units, self.unknown_services("service"))
                               + attempt(self.websites, self.unknown_services("website")))
        return {"vpn": attempt(self.vpn, unknown["vpn"]), "services": services,
                "backups": attempt(lambda: self.backups(overview.get("backup"), now), unknown["backups"]),
                "updates": {"next_run": next_run, "level": "ok" if next_run else "unknown"},
                }, {"backup"} | ({"service"} if apps_known else set())

    def unknown_apps(self):
        if self.known_apps is None and has_novrin_server():
            return [{"id": "novrin-server", "name": "Apps of Novrin Server", "kind": "app", "running": None,
                     "detail": NOT_KNOWN}]
        return [dict(a, running=None, detail=NOT_KNOWN) for a in self.known_apps or []]

    def apps(self):
        if not has_novrin_server():
            return [], True
        answer = as_json(ask_novrin("list", "--json")[0])
        if isinstance(answer, dict):
            answer = answer.get("apps")
        if not isinstance(answer, list):
            return self.unknown_apps(), False
        apps, starting = [], {}
        for a in answer:
            key = (a.get("id") or a.get("name")) if isinstance(a, dict) else None
            if not isinstance(key, str) or a.get("on") is not True or a.get("soon"):
                continue
            name = a["name"] if isinstance(a.get("name"), str) and a["name"] else key
            units = a.get("units") if isinstance(a.get("units"), list) else []
            states = [u.get("active") if isinstance(u, dict) else None for u in units]
            # systemd also says "activating" while it waits to start a crashed app again
            looks = starting[key] = (self.starting.get(key, []) + ["activating" in states])[-2 * STARTING_ROUNDS:]
            again = looks[-1] and looks.count(True) >= STARTING_ROUNDS
            states = [{"active": True, "inactive": False, "failed": False}.get(s) if isinstance(s, str) else
                      s if isinstance(s, bool) else None for s in states]
            stopped = states.count(False)
            running = False if stopped or again else True if states and None not in states else None
            detail = "It is starting again and again" if again else NOT_KNOWN if running is None else None
            if stopped and len(states) > 1:
                detail = "%d of %d parts are not running" % (stopped, len(states))
            apps.append({"id": key, "name": linux.pretty(name) if name == key else name, "kind": "app",
                         "running": running, "detail": detail})
        self.known_apps, self.starting = apps, starting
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
            looks = self.units_starting[u["id"]] = (self.units_starting.get(u["id"], []) + [active == "activating"])[-2 * STARTING_ROUNDS:]
            if state.get("LoadState") == "not-found":
                detail = "There is no service with this name"
            elif active == "activating" and state.get("SubState") == "auto-restart":
                running, detail = False, "It stops again and again"
            elif active == "activating" and looks.count(True) >= STARTING_ROUNDS:
                running, detail = False, "It does not get past starting"
            elif active in ("activating", "deactivating"):
                detail = "Starting" if active == "activating" else "Stopping"
            elif running is None:
                detail = NOT_KNOWN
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

    def no_vpn_answer(self, enabled, count):
        """There is a VPN, but nobody said which devices it has. An empty list would mean that there are none."""
        names = self.known_devices or ["%d device%s" % (count, "s" * (count > 1)) if count else "VPN devices"]
        return {"available": True, "enabled": enabled, "level": "unknown" if enabled is None else "ok",
                "devices": [{"name": name, "last_seen": None, "online": None} for name in names]}

    def vpn(self):
        if not has_novrin_server():
            return NO_VPN
        text, asked = ask_novrin("vpn", "status")
        values = dict(line.split("=", 1) for line in (text or "").splitlines() if "=" in line)
        enabled = {"yes": True, "true": True, "1": True, "no": False, "false": False, "0": False}.get(
            values.get("enabled", "").strip())
        devices = {}   # in the order of the answer; keys and addresses in it are not looked at
        for key, value in values.items():
            if key.startswith("peer.") and key.count(".") >= 2:
                name, field = key[5:].rsplit(".", 1)
                devices.setdefault(name, (None, None))   # no handshake is told while the VPN is down
                if field == "handshake" and value.strip():
                    seen = whole(value.strip())   # 0: never; and "now" is when the answer was given, not when it is read
                    devices[name] = seen, seen is not None and abs(asked - seen) <= VPN_ONLINE
        if not devices and values.get("devices", "").strip() != "0":
            return self.no_vpn_answer(enabled, whole(values.get("devices", "").strip()))
        self.known_devices = [self.name(name, linux.pretty(name)) for name in devices]
        return {"available": True, "enabled": enabled, "level": "unknown" if enabled is None else "ok", "devices": [
            {"name": name, "last_seen": seen, "online": online}
            for name, (seen, online) in zip(self.known_devices, devices.values())]}

    def own_backup(self, own, now):
        """The row of Novrin Server's own backup, or None when none is set up."""
        row = {"id": "novrin-server", "name": self.name("novrin-server", "Novrin Server backup"), "targets": [],
               "last_ok": None, "max_age": NOVRIN_BACKUP_MAX_AGE, "level": "unknown", "detail": None}
        targets = own.get("targets") if isinstance(own, dict) else None
        # Without the administrator's rights the targets are null, but the time of the last good one is there
        if isinstance(targets, list) or (isinstance(own, dict) and whole(own.get("last_ok"))):
            row["targets"] = [t for t in targets or [] if isinstance(t, str)]
            row["last_ok"] = whole(own.get("last_ok"))
            if row["last_ok"] is not None or own.get("last_ok") in (None, 0):
                row["level"] = backup_level(row["last_ok"], row["max_age"], now)
                if own.get("stale") is True:
                    row["level"] = worst([row["level"], "warning"])
        return None if targets == [] else row   # an empty list means: no backup is set up

    def backup(self, b, last, level, detail):
        return {"id": b["id"], "name": self.name(b["id"], b["name"]), "targets": [b["path"]], "last_ok": last,
                "max_age": b["max_age"], "level": level, "detail": detail}

    def unknown_backups(self):
        return [self.backup(b, None, "unknown", NOT_KNOWN) for b in self.config.backups]

    def backups(self, own, now):
        row = self.own_backup(own, now) if has_novrin_server() else None
        result = [row] if row else []
        for b in self.config.backups:
            last, problem = self.look(b)
            last = min(last, now) if last else None
            result.append(self.backup(b, last, "unknown" if problem else backup_level(last, b["max_age"], now), problem))
        return result

    def look(self, b):
        """(time of the newest file or None, why that is not known or None)."""
        key, now = b["id"], time.monotonic()
        looked, answer = self.backup_times.get(key, (None, None))
        if key not in self.backup_looks and (looked is None or not 0 <= now - looked < BACKUP_LOOK_EVERY):
            def go():
                result = None, "The folder could not be looked through"
                try:
                    result = newest_file(b["path"])
                finally:
                    # A folder that is not there costs nothing to look for, so that is done again every time
                    self.backup_times[key] = None if result[1] == MISSING else time.monotonic(), result
                    del self.backup_looks[key]
            thread = threading.Thread(target=go, daemon=True)
            self.backup_looks[key] = now, thread
            thread.start()
            thread.join(self.backup_wait)
        started = self.backup_looks.get(key, (None,))[0]
        if started is None:
            answer = self.backup_times[key][1]
        elif answer is None or answer[1] == MISSING or time.monotonic() - started > BACKUP_LOOK_EVERY:
            answer = None, "Still looking through the folder"
        if answer[1] != MISSING:
            self.backups_seen.add(key)
        elif key not in self.backups_seen:
            return None, "This folder was never there since the server started. Is the path right?"
        return answer


NO_VPN = {"available": False, "enabled": None, "level": "unknown", "devices": []}


def has_novrin_server():
    return shutil.which("novrin-server") is not None


MISSING = "The folder is not there. Is the disk connected?"


def newest_file(path):
    """(time of the newest file or None when there is none, None), or (None, why it is not known). When only a part may
    be read, the newest file can be in the other part."""
    newest, problems = None, []

    def failed(error):
        if not isinstance(error, FileNotFoundError):   # deleted while we look is no problem
            problems.append("Not everything in the folder may be read")
        elif error.filename == path:
            problems.append(MISSING)

    for folder, _, files in os.walk(path, onerror=failed):
        for name in files:
            try:
                changed = int(os.lstat(os.path.join(folder, name)).st_mtime)
            except OSError as error:
                failed(error)
                continue
            newest = changed if newest is None else max(newest, changed)
    return (None, problems[0]) if problems else (newest, None)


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
