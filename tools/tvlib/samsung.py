"""Samsung Tizen TVs, 2016 and later."""
import base64
import json
import time
from urllib.parse import quote

from .base import Driver, NeedsPairing, TvError
from .ws import WebSocket

NAME = "Open Remote"
KEYS = {"power": "POWER", "home": "HOME", "back": "RETURN", "menu": "MENU", "settings": "TOOLS", "info": "INFO",
        "exit": "EXIT", "up": "UP", "down": "DOWN", "left": "LEFT", "right": "RIGHT", "ok": "ENTER",
        "volume_up": "VOLUP", "volume_down": "VOLDOWN", "mute": "MUTE", "channel_up": "CHUP", "channel_down": "CHDOWN",
        "input": "SOURCE", "play_pause": "PLAY_BACK", "stop": "STOP", "rewind": "REWIND", "forward": "FF",
        "captions": "CAPTION", "red": "RED", "green": "GREEN", "yellow": "YELLOW", "blue": "BLUE",
        **{str(n): str(n) for n in range(10)}}


class Samsung(Driver):
    port = 8002
    pointer = True
    ws = None

    def _connect(self, wait):
        name = quote(base64.b64encode(NAME.encode()).decode(), safe="")
        tls = self.port != 8001 and not self.wifi.get("plain")
        url = f"{'wss' if tls else 'ws'}://{self.host}:{self.port}/api/v2/channels/samsung.remote.control?name={name}"
        token = self.secrets.get("token")
        if token:
            url += "&token=" + quote(token)
        ws = WebSocket(url)
        end = time.time() + wait
        try:
            while time.time() < end:
                m = json.loads(ws.recv(max(0.1, end - time.time())))
                ev = m.get("event")
                if ev == "ms.channel.connect":
                    new = (m.get("data") or {}).get("token")
                    if new:
                        self.secrets.set("token", str(new))
                    self.ws = ws
                    return
                if ev == "ms.channel.unauthorized":
                    raise NeedsPairing("The TV refused this remote. On the TV: Settings > General > External Device "
                                       "Manager > Device Connection Manager > Device List, allow Open Remote.")
                if ev == "ms.channel.timeOut":
                    break
            raise NeedsPairing("Nobody pressed Allow on the TV in time")
        except TimeoutError:
            ws.close()
            raise NeedsPairing("Nobody pressed Allow on the TV in time") from None
        except TvError:
            ws.close()
            raise

    def pair(self, ask):
        ask("The TV will show a message. Choose Allow on it. Press Enter here first.")
        self._connect(60)

    def open(self):
        self._connect(8)

    def close(self):
        if self.ws:
            self.ws.close()
            self.ws = None

    def _emit(self, method, params):
        self.ws.send(json.dumps({"method": method, "params": params}))

    def _key(self, cmd, code):
        self._emit("ms.remote.control", {"Cmd": cmd, "DataOfCmd": "KEY_" + code, "Option": "false",
                                         "TypeOfRemote": "SendRemoteKey"})

    def press(self, key, hold=0.0):
        code = KEYS[key]
        if hold:
            self._key("Press", code)
            time.sleep(hold)
            self._key("Release", code)
        else:
            self._key("Click", code)

    def move(self, dx, dy):
        self._emit("ms.remote.control", {"Cmd": "Move", "Position": {"x": dx, "y": dy, "Time": "0"},
                                         "TypeOfRemote": "ProcessMouseDevice"})

    def click(self):
        self._emit("ms.remote.control", {"Cmd": "LeftClick", "TypeOfRemote": "ProcessMouseDevice"})

    def text(self, s):
        self._emit("ms.remote.control", {"Cmd": base64.b64encode(s.encode()).decode(), "DataOfCmd": "base64",
                                         "TypeOfRemote": "SendInputString"})

    def apps(self):
        self._emit("ms.channel.emit", {"event": "ed.installedApp.get", "to": "host"})
        end = time.time() + 6
        while time.time() < end:
            try:
                m = json.loads(self.ws.recv(max(0.1, end - time.time())))
            except TimeoutError:
                break
            if m.get("event") == "ed.installedApp.get":
                return [(a["appId"], a.get("name", a["appId"])) for a in m["data"]["data"]]
        return []   # some models never answer

    def launch(self, app):
        self._emit("ms.channel.emit", {"event": "ed.apps.launch", "to": "host",
                                       "data": {"action_type": "DEEP_LINK", "appId": app, "metaTag": ""}})
