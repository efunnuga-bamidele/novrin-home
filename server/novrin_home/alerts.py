"""Alerts: made, ended and opened again as docs/design.md says, and kept over a restart."""

import threading
import time

from .measure import ORDER

AT_ONCE = ("service", "backup")   # the others must be bad two measurements in a row
REOPEN_WITHIN = 1800
KEEP = 200
MONTHS = ("January February March April May June July August September October November December").split()


def size(n):
    for unit, name in ((10 ** 12, "TB"), (10 ** 9, "GB")):
        if n >= unit:
            return ("%.1f" % (n / unit) if n < 10 * unit else "%d" % (n // unit)) + " " + name
    return "%d MB" % (n // 10 ** 6)


def describe(part, item, now):
    """(title, message) in plain words."""
    name, bad = item.get("name"), item["level"] == "critical"
    if part == "disk":
        return (name + (" has almost no space left" if bad else " is almost full"),
                "%g %% is used. %s is free." % (item["percent"], size(item["free"])))
    if part == "temperature":
        limit = item["critical"] if bad else item["high"]
        limit = limit if limit is not None else 95 if bad else 80
        return name + (" is much too hot" if bad else " is hot"), "It is %g °C. The limit is %g °C." % (
            item["celsius"], limit)
    if part == "memory":
        return "Memory is " + ("full" if bad else "almost full"), "%g %% is used." % item["percent"]
    if part == "service":
        if item["kind"] == "website":
            return name + " does not answer", (item["detail"] or "No answer") + "."
        return name + " stopped", (item["detail"] or "It should be running, and it is not") + "."
    if item["last_ok"] is None:
        return "No backup yet", "%s is set up, but no backup was found." % name
    hours, day = max(1, (now - item["last_ok"]) // 3600), time.localtime(item["last_ok"])
    age = "%d days" % (hours // 24) if hours >= 48 else "%d hours" % hours if hours > 1 else "an hour"
    return "No good backup for " + age, "%s: the last good one was on %d %s." % (
        name, day.tm_mday, MONTHS[day.tm_mon - 1])


def parts_of(status):
    """[(part, source, item)] of everything that can raise an alert. `status` may hold only some of the parts."""
    result = [("disk", x["id"], x) for x in status.get("disks", ())]
    result += [("temperature", x["id"], x) for x in status.get("temperatures", ())]
    result += [("memory", "memory", status["memory"])] if "memory" in status else []
    result += [("service", x["id"], x) for x in status.get("services", ())]
    return result + [("backup", x["id"], x) for x in status.get("backups", ())]


class Alerts:
    def __init__(self, folder):
        self.folder = folder
        self.lock = threading.Lock()
        self.items = folder.read_json("alerts.json", [])   # oldest first; "peak" is the worst level it ever had
        # When alerts.json was deleted, the numbers go on after the ones the paired apps have already seen
        self.last_id = max([a["id"] for a in self.items]
                           + [d.get("seen_up_to", 0) for d in folder.read_json("devices.json", [])] + [0])
        self.before = {}   # (part, source) -> level of the last measurement

    def update(self, status, complete, now):
        """`complete`: the parts that were fully measured. What is missing from them is gone, so its alert ends."""
        with self.lock:
            changed, present = False, set()
            for part, source, item in parts_of(status):
                present.add((part, source))
                if item["level"] != "unknown":   # not known is neither good nor bad: everything stays as it is
                    changed |= self._look(part, source, item, now)
            for a in self.items:
                if a["ended"] is None and a["part"] in complete and (a["part"], a["source"]) not in present:
                    a["ended"], changed = now, True
            if changed:
                old = self.items[:-KEEP]
                self.items = [a for a in old if a["ended"] is None] + self.items[-KEEP:]
                self.folder.write_json("alerts.json", self.items)

    def _look(self, part, source, item, now):
        last = next((a for a in reversed(self.items) if (a["part"], a["source"]) == (part, source)), None)
        is_open = last is not None and last["ended"] is None
        level = item["level"]
        before = self.before.get((part, source), last["level"] if is_open else "ok")
        self.before[(part, source)] = level
        if level == "ok":
            if is_open:
                last["ended"] = now
            return is_open
        if part not in AT_ONCE:
            level = min(level, before, key=ORDER.get)
        if ORDER[level] == 0 or (is_open and level == last["level"]):
            return False
        title, message = describe(part, dict(item, level=level), now)
        recent = is_open or (last is not None and abs(now - last["ended"]) < REOPEN_WITHIN)
        if recent and ORDER[level] <= ORDER[last["peak"]]:
            last.update(level=level, title=title, message=message, ended=None)
            return True
        # New, or worse than it ever was: that deserves its own alert, so that the apps tell it.
        if is_open:
            last["ended"] = now
        self.last_id += 1
        self.items.append({"id": self.last_id, "part": part, "source": source,
                           "level": level, "peak": level, "title": title, "message": message, "started": now,
                           "ended": None})
        return True

    def latest_id(self):
        with self.lock:
            return self.last_id

    def seen_for_new_device(self):
        """A new app starts with the old alerts seen: all before the first one that is still open."""
        with self.lock:
            first_open = next((a["id"] for a in self.items if a["ended"] is None), None)
            return first_open - 1 if first_open else self.last_id

    def list(self, seen_up_to):
        """Newest first: the last 200, and older ones that are still open."""
        with self.lock:
            return [{"id": a["id"], "part": a["part"], "source": a["source"], "level": a["level"], "title": a["title"],
                     "message": a["message"], "started": a["started"], "ended": a["ended"],
                     "seen": a["id"] <= seen_up_to} for i, a in enumerate(reversed(self.items))
                    if i < KEEP or a["ended"] is None]

    def counts(self, seen_up_to):
        with self.lock:
            return {"open": sum(a["ended"] is None for a in self.items),
                    "unseen": sum(a["id"] > seen_up_to for a in self.items),
                    "latest_id": self.last_id}
