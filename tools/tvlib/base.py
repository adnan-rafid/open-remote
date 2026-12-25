import json
import os
import pathlib


class TvError(Exception):
    """Something the person can act on. The text is shown as is."""


class NeedsPairing(TvError):
    pass


class Secrets:
    """Tokens and keys per TV, kept outside the project so a TV file can be shared."""

    def __init__(self, tv_id, folder=None):
        root = pathlib.Path(folder or pathlib.Path.home() / ".open-remote")
        root.mkdir(parents=True, exist_ok=True)
        self.dir = root
        self.path = root / f"{tv_id}.json"
        self.data = json.loads(self.path.read_text("utf-8")) if self.path.exists() else {}

    def get(self, name):
        return self.data.get(name)

    def set(self, name, value):
        self.data[name] = value
        fd = os.open(self.path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(self.data, f)


class Driver:
    port = None
    pointer = False   # can move a pointer

    def __init__(self, wifi, secrets):
        self.host = wifi["host"]
        self.port = int(wifi.get("port", self.port))
        self.wifi = wifi
        self.secrets = secrets

    def pair(self, ask):
        """First-time setup. `ask(text)` shows text and returns what the person typed."""

    def open(self):
        raise NotImplementedError

    def close(self):
        pass

    def press(self, key, hold=0.0):
        """Raises KeyError when this TV has no such key."""
        raise NotImplementedError

    def move(self, dx, dy):
        raise TvError("This TV type has no pointer")

    def click(self):
        raise TvError("This TV type has no pointer")

    def text(self, s):
        raise TvError("Typing is not supported on this TV type")

    def apps(self):
        """[(id, name)]"""
        return []

    def launch(self, app):
        raise TvError("Opening apps is not supported on this TV type")
