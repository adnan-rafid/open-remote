"""Finds TVs and boxes on the home network. Only looks: sends no key and changes nothing."""
import concurrent.futures as cf
import ipaddress
import json
import re
import socket
import urllib.error
import urllib.request

PORTS = {6466: "androidtv", 5555: "adb", 8001: "samsung", 8002: "samsung", 3000: "lg", 3001: "lg",
         8060: "roku", 80: None, 52323: None, 1925: None, 55000: None}


def my_network():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.0.2.1", 9))   # sends nothing, only picks the network card
        ip = s.getsockname()[0]
    finally:
        s.close()
    if not ipaddress.ip_address(ip).is_private:
        raise OSError("This computer is not on a home network")
    return ipaddress.ip_network(ip + "/24", strict=False)


def _open(ip, port, timeout=0.6):
    try:
        socket.create_connection((ip, port), timeout).close()
        return ip, port
    except OSError:
        return None


def _get(url, data=None, headers=None):
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data, headers or {}), timeout=2) as r:
            return r.read(200000).decode("utf-8", "replace")
    except (OSError, ValueError):
        return ""


def describe(ip, ports):
    """[{driver, name, model, note}] for one address, best driver first."""
    out = []
    if 6466 in ports:
        out.append({"driver": "androidtv", "name": "Android TV", "note": "pairs with a code shown on the TV"})
    if 5555 in ports:
        out.append({"driver": "adb", "name": "Android device", "note": "network debugging is on"})
    if 8001 in ports or 8002 in ports:
        d = {}
        try:
            d = json.loads(_get(f"http://{ip}:8001/api/v2/")).get("device", {})
        except ValueError:
            pass
        if d or 8002 in ports:
            out.append({"driver": "samsung", "name": d.get("name", "Samsung TV"), "model": d.get("modelName")})
    if 3000 in ports or 3001 in ports:
        out.append({"driver": "lg", "name": "LG TV"})
    if 80 in ports:
        a = _get(f"http://{ip}/sony/system", json.dumps({"method": "getInterfaceInformation", "id": 1, "params": [],
                                                         "version": "1.0"}).encode(), {"Content-Type": "application/json"})
        m = re.search(r'"modelName"\s*:\s*"([^"]+)"', a)
        if m:
            out.append({"driver": "sony", "name": "Sony TV", "model": m[1], "note": "needs IP control and a key"})
    if 8060 in ports:
        out.append({"driver": None, "name": "Roku", "note": "no Wi-Fi control here by Roku's rules, use IR"})
    if 1925 in ports:
        out.append({"driver": None, "name": "Philips TV", "note": "no driver yet"})
    if 55000 in ports:
        out.append({"driver": None, "name": "Panasonic or old Samsung TV", "note": "no driver yet"})
    return out


def scan(net=None):
    net = net or my_network()
    found = {}
    with cf.ThreadPoolExecutor(200) as ex:
        for r in ex.map(lambda a: _open(*a), [(str(ip), p) for ip in net.hosts() for p in PORTS]):
            if r:
                found.setdefault(r[0], set()).add(r[1])
        rows = ex.map(lambda i: (i, describe(i, found[i])), found)
        return sorted(((ip, d) for ip, d in rows if d), key=lambda r: ipaddress.ip_address(r[0]))
