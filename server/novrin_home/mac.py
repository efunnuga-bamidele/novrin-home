"""The same functions as linux.py for a Mac. Temperatures cannot be read there without special rights."""

import ctypes
import os
import re
import time

from .linux import pretty
from .programs import run


def _sysctl(name):
    text = run(["sysctl", "-n", name], 5)
    return text.strip() if text else ""


def _int(text):
    return int(text) if text.isdigit() else None


def basics():
    booted = re.search(r"\bsec = (\d+)", _sysctl("kern.boottime"))
    booted = int(booted.group(1)) if booted else None
    return {"os": ("macOS " + _sysctl("kern.osproductversion")).strip(), "cores": _int(_sysctl("hw.logicalcpu")),
            "model": _sysctl("machdep.cpu.brand_string") or None, "booted": booted,
            "uptime_seconds": max(0, int(time.time()) - booted) if booted else None}


def load():
    return [round(x, 2) for x in os.getloadavg()]


_libc = ctypes.CDLL(None)
_host = _libc.mach_host_self()


def cpu_ticks():
    """No program tells this without waiting a second, the system call host_statistics(HOST_CPU_LOAD_INFO) does."""
    ticks, count = (ctypes.c_uint * 4)(), ctypes.c_uint(4)
    if _libc.host_statistics(_host, 3, ctypes.byref(ticks), ctypes.byref(count)) != 0:
        return None
    user, system, idle, nice = ticks
    return user + system + nice, user + system + nice + idle


def memory():
    """(total, used, swap total, swap used); used as Activity Monitor counts it: apps, system and compressed."""
    text = run(["vm_stat"], 5) or ""
    page = re.search(r"page size of (\d+)", text)
    pages = {k: int(v) for k, v in re.findall(r'^"?([^":\n]+)"?:\s+(\d+)\.$', text, re.M)}
    used = None
    try:
        used = int(page.group(1)) * (pages["Anonymous pages"] - pages["Pages purgeable"] + pages["Pages wired down"]
                                     + pages["Pages occupied by compressor"])
    except (AttributeError, KeyError):
        pass
    swap = dict(re.findall(r"(total|used) = ([\d.]+)M", _sysctl("vm.swapusage")))
    swap = {k: int(float(v) * 1024 * 1024) for k, v in swap.items()}
    return _int(_sysctl("hw.memsize")), used, swap.get("total"), swap.get("used")


def network():
    name = re.search(r"interface: (\S+)", run(["route", "-n", "get", "default"], 5) or "")
    if not name:
        return None, None, None
    for line in (run(["netstat", "-ibn", "-I", name.group(1)], 5) or "").splitlines():
        f = line.split()
        if len(f) >= 10 and "<Link" in line and f[-5].isdigit() and f[-2].isdigit():
            return name.group(1), int(f[-5]), int(f[-2])
    return name.group(1), None, None


def disks():
    """The system disk and drives under /Volumes. APFS volumes of one container share their space and count once."""
    text = run(["mount"], 5)
    if text is None:
        return None
    found = {}
    for source, path, options in re.findall(r"^(/dev/\S+) on (.+) \(([^()]*)\)$", text, re.M):
        options = options.split(", ")
        if path != "/" and (not path.startswith("/Volumes/") or {"nobrowse", "read-only"} & set(options)):
            continue
        container = re.match(r"/dev/disk\d+", source)
        key = container.group() if container and options[0] == "apfs" else source
        found.setdefault(key, {"id": path, "path": path, "filesystem": options[0], "measure": path, "pool": None,
                               "name": "System" if path == "/" else pretty(os.path.basename(path)), "all_paths": []})
        found[key]["all_paths"].append(path)
    return sorted(found.values(), key=lambda d: (d["path"] != "/", d["path"]))


def space(disk):
    s = os.statvfs(disk["measure"])
    return s.f_blocks * s.f_frsize, (s.f_blocks - s.f_bfree) * s.f_frsize, s.f_bavail * s.f_frsize


def temperatures():
    return []
