"""The settings file. Everything in it is optional, and so is the file."""

import json
import os
import re
import socket
from urllib.parse import urlsplit

PATH = "/etc/novrin-home/config.json"
UNIT_NAME = re.compile(r"[A-Za-z0-9:_.@\\][A-Za-z0-9:_.@\\-]*")


class ConfigError(Exception):
    pass


def slug(text):
    return re.sub(r"[^a-z0-9]+", "-", text.lower()).strip("-") or "item"


def _text(entry, key, where, default=None):
    value = entry.get(key, default)
    if not isinstance(value, str) or not value.strip():
        raise ConfigError('%s needs a "%s" with some text.' % (where, key))
    return value.strip()


def _list(data, key):
    value = data.get(key, [])
    if not isinstance(value, list):
        raise ConfigError('"%s" must be a list in [ ].' % key)
    return value


class Config:
    def __init__(self, data=None):
        data = {} if data is None else data
        if not isinstance(data, dict):
            raise ConfigError("The settings must stand in { }.")
        unknown = set(data) - {"name", "port", "bind", "backups", "services", "websites", "hide_disks", "names"}
        if unknown:
            raise ConfigError("These settings are not known: %s." % ", ".join(sorted(unknown)))
        self.name = _text(data, "name", "The settings file", socket.gethostname().split(".")[0] or "Server")
        self.port = data.get("port", 8686)
        if type(self.port) is not int or not 0 <= self.port <= 65535:
            raise ConfigError('"port" must be a number up to 65535.')
        self.bind = data.get("bind", "")   # empty: every address of this computer, IPv4 and IPv6
        if not isinstance(self.bind, str):
            raise ConfigError('"bind" must be an address in quotes.')
        self._ids = {"novrin-server"}
        self.backups = [self._backup(x) for x in _list(data, "backups")]
        self._ids = set()
        self.services = [self._service(x) for x in _list(data, "services")]
        self.websites = [self._website(x) for x in _list(data, "websites")]
        self.hide_disks = [str(x).rstrip("/") or "/" for x in _list(data, "hide_disks")]
        self.names = data.get("names", {})
        if not isinstance(self.names, dict) or not all(isinstance(x, str) for x in self.names.values()):
            raise ConfigError('"names" must look like {"sda/temp1": "Media disk"}.')

    def _new_id(self, wanted):
        result, n = wanted, 2
        while result in self._ids:
            result, n = "%s-%d" % (wanted, n), n + 1
        self._ids.add(result)
        return result

    def _backup(self, entry):
        if not isinstance(entry, dict):
            raise ConfigError('Every backup must look like {"name": "...", "path": "...", "max_age_hours": 48}.')
        name, path = _text(entry, "name", "A backup"), _text(entry, "path", "A backup")
        hours = entry.get("max_age_hours", 48)
        if type(hours) not in (int, float) or not 0 < hours < 100000:
            raise ConfigError('"max_age_hours" of the backup "%s" must be a number of hours.' % name)
        if not os.path.isabs(path):
            raise ConfigError('The path of the backup "%s" must start with /.' % name)
        return {"id": self._new_id(slug(name)), "name": name, "path": path, "max_age": int(hours * 3600)}

    def _service(self, entry):
        entry = {"unit": entry} if isinstance(entry, str) else entry
        if not isinstance(entry, dict):
            raise ConfigError('Every service must be a name like "smb.service".')
        unit = _text(entry, "unit", "A service")
        if not UNIT_NAME.fullmatch(unit):
            raise ConfigError('"%s" is not the name of a service.' % unit)
        name = _text(entry, "name", "A service", re.sub(r"\.service$", "", unit))
        return {"id": self._new_id(unit), "name": name, "unit": unit if "." in unit else unit + ".service"}

    def _website(self, entry):
        if not isinstance(entry, dict):
            raise ConfigError('Every website must look like {"name": "...", "url": "https://..."}.')
        name, url = _text(entry, "name", "A website"), _text(entry, "url", "A website")
        try:
            parts = urlsplit(url)
            good = parts.scheme in ("http", "https") and parts.hostname and (parts.port or 1)
        except ValueError:
            good = False
        if not good or re.search(r"[\x00-\x20\x7f-\U0010ffff]", url):
            raise ConfigError('"%s" is not an address of a website.' % url)
        return {"id": self._new_id(slug(name)), "name": name, "url": url}


def load(path=None):
    try:
        with open(path or PATH, encoding="utf-8") as file:
            return Config(json.load(file))
    except FileNotFoundError:
        if path:
            raise ConfigError("There is no settings file %s." % path)
        return Config()
    except OSError as error:
        raise ConfigError("The settings file %s cannot be read: %s." % (path or PATH, error.strerror))
    except (ValueError, RecursionError) as error:
        raise ConfigError("The settings file %s is not valid JSON: %s." % (path or PATH, error))
    except ConfigError as error:
        raise ConfigError("In the settings file %s: %s" % (path or PATH, error))
