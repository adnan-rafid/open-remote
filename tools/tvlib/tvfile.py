"""Reads and checks TV files. See spec/tv-file.md."""
import json
import pathlib
import re

KEYS = json.loads((pathlib.Path(__file__).parents[2] / "spec" / "keys.json").read_text("utf-8"))["keys"]
DRIVERS = ("androidtv", "adb", "samsung", "lg", "sony")
SECRET = re.compile(r"token|client.?key|psk|password|secret", re.I)


def problems(tv):
    """Everything wrong with a TV file, in plain words. Empty when it is fine."""
    out = []
    if not isinstance(tv, dict):
        return ["The file must hold one JSON object"]
    if tv.get("format") != 1:
        out.append("format must be 1")
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,40}", str(tv.get("id", ""))):
        out.append("id must be lower-case letters, digits and dashes")
    if not str(tv.get("name", "")).strip():
        out.append("name is missing")
    if not any(tv.get(k) is not None for k in ("wifi", "bluetooth", "ir")):
        out.append("needs at least one of wifi, bluetooth, ir")
    if tv.get("power", "hold") not in ("tap", "hold", "menu"):
        out.append("power must be tap, hold or menu")
    w = tv.get("wifi")
    if w is not None:
        if w.get("driver") not in DRIVERS:
            out.append(f"wifi.driver must be one of {', '.join(DRIVERS)}")
        if not re.fullmatch(r"[A-Za-z0-9.-]+", str(w.get("host", ""))):
            out.append("wifi.host must be an IP address or a host name, without a port")
        if w.get("scancodes") and not w.get("key_input"):
            out.append("scancodes need key_input")
        if w.get("key_input") and not re.fullmatch(r"/dev/input/event\d+", w["key_input"]):
            out.append("key_input must look like /dev/input/event0")
        out += _keys("wifi.scancodes", w.get("scancodes") or {}, lambda v: isinstance(v, int) and 0 < v < 768)
    ir = tv.get("ir")
    if ir is not None:
        kind = ir.get("protocol")
        checks = {"nec": _byte, "samsung": _byte, "rc5": _byte, "rc6": _byte,
                  "sirc": lambda v: bool(re.fullmatch(r"(12|15|20):\d+:\d+", str(v))),
                  "raw": lambda v: isinstance(v, list) and len(v) % 2 == 1 and all(isinstance(n, int) and n > 0 for n in v)}
        if kind not in checks:
            out.append("ir.protocol must be nec, samsung, sirc, rc5, rc6 or raw")
        else:
            if kind in ("nec", "samsung", "rc5", "rc6") and _int(ir.get("address")) is None:
                out.append("ir.address is missing or not a number")
            if not ir.get("keys"):
                out.append("ir.keys is empty")
            out += _keys("ir.keys", ir.get("keys") or {}, checks[kind])
    for a in tv.get("apps") or []:
        if not a.get("name") or not a.get("open"):
            out.append("each app needs name and open")

    def walk(o, path):
        for k, v in (o.items() if isinstance(o, dict) else []):
            if SECRET.search(k):
                out.append(f"{path}{k} looks like a secret. Secrets never go in a TV file")
            walk(v, f"{path}{k}.")
    walk(tv, "")
    return out


def _int(v):
    try:
        return int(v, 0) if isinstance(v, str) else None
    except ValueError:
        return None


def _byte(v):
    n = _int(v)
    return n is not None and 0 <= n <= 255


def _keys(where, table, ok):
    out = [f"{where}: unknown key name {k}" for k in table if k not in KEYS]
    return out + [f"{where}.{k}: bad value {v!r}" for k, v in table.items() if k in KEYS and not ok(v)]


def load(path):
    tv = json.loads(pathlib.Path(path).read_text("utf-8"))
    p = problems(tv)
    if p:
        raise ValueError(f"{path}:\n  " + "\n  ".join(p))
    return tv
