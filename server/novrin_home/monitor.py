"""Measures in the background and keeps the newest answer ready, so that no request waits for a measurement."""

import threading
import time
import traceback

from . import __version__
from .measure import Measurer, worst
from .store import COLUMNS

FAST_EVERY = 15
SLOW_EVERY = 60
NOTHING_YET = {"vpn": {"available": False, "enabled": None, "level": "unknown", "devices": []}, "backups": [],
               "services": [], "updates": {"next_run": None, "level": "unknown"}}


def compose(name, fast, slow):
    levels = [fast[x]["level"] for x in ("cpu", "memory")] + [slow[x]["level"] for x in ("vpn", "updates")]
    levels += [x["level"] for part in (fast["disks"], fast["temperatures"], slow["backups"], slow["services"])
               for x in part]
    return dict(fast, api=1, server_name=name, version=__version__, level=worst(levels), **slow)


def measure_once(config):
    """One complete measurement for `check`; the processor and the network need two looks."""
    measurer = Measurer(config)
    measurer.fast()
    slow, _ = measurer.slow()
    time.sleep(0.5)
    return dict(compose(config.name, measurer.fast()[0], slow), alerts={"open": 0, "unseen": 0, "latest_id": 0})


class Monitor:
    def __init__(self, config, alerts, history):
        self.config, self.alerts, self.history = config, alerts, history
        self.measurer = Measurer(config)
        self.stopping = threading.Event()
        self.slow = NOTHING_YET
        self.minute, self.samples = None, []

    def start(self):
        self.measurer.fast()
        time.sleep(0.2)
        self.fast_step()
        for step, seconds in ((self.fast_step, FAST_EVERY), (self.slow_step, SLOW_EVERY)):
            threading.Thread(target=self._repeat, args=(step, seconds), daemon=True).start()

    def _repeat(self, step, seconds):
        wait = seconds if step == self.fast_step else 0
        while not self.stopping.wait(wait):
            started = time.monotonic()
            try:
                step()
            except Exception:   # one bad measurement must not end all later ones
                traceback.print_exc()
            wait = max(1, seconds - (time.monotonic() - started))

    def fast_step(self):
        self.fast, complete = self.measurer.fast()
        now = self.fast["time"]
        self.alerts.update(self.fast, complete, now)
        temperatures = [t["celsius"] for t in self.fast["temperatures"]]   # the processor comes first
        sample = (self.fast["cpu"]["percent"], self.fast["memory"]["percent"], temperatures[0] if temperatures else None,
                  self.fast["network"]["received_per_second"], self.fast["network"]["sent_per_second"])
        if self.minute is not None and self.minute != now // 60:
            known = [[x for x in column if x is not None] for column in zip(*self.samples)]
            self.history.add(self.minute * 60, {c: sum(k) / len(k) for c, k in zip(COLUMNS, known) if k})
            self.samples = []
        self.minute = now // 60
        self.samples.append(sample)

    def slow_step(self):
        self.slow, complete = self.measurer.slow()
        self.alerts.update(self.slow, complete, int(time.time()))

    def status(self, seen_up_to):
        return dict(compose(self.config.name, self.fast, self.slow), alerts=self.alerts.counts(seen_up_to))
