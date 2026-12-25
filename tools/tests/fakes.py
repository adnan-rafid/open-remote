"""Fake TVs that speak each protocol and write down what they were told. For tests only."""
import base64
import hashlib
import http.server
import json
import socket
import ssl
import struct
import threading
import time

from tvlib.androidtv import Link, msg, parse, secret, varint
from tvlib.ws import GUID


def wait(ready):
    """The apps say "ok" once a message is sent; the fake TV may read it a moment later."""
    end = time.time() + 15
    while not ready() and time.time() < end:
        time.sleep(0.02)


def serve(handler, wrap=None):
    l = socket.create_server(("127.0.0.1", 0))

    def loop():
        while True:
            try:
                c, _ = l.accept()
            except OSError:
                return
            threading.Thread(target=one, args=(c,), daemon=True).start()

    def one(c):
        try:
            handler(wrap(c) if wrap else c)
        except (OSError, EOFError, ssl.SSLError):
            pass
        finally:
            c.close()
    threading.Thread(target=loop, daemon=True).start()
    return l.getsockname()[1]


class WsConn:
    def __init__(self, c):
        self.f = c.makefile("rwb")
        first = self.f.readline()
        if not first:
            raise EOFError   # hung up before asking for anything
        self.path = first.split()[1].decode()
        key = ""
        while (h := self.f.readline().strip()):
            if h.lower().startswith(b"sec-websocket-key:"):
                key = h.split(b":", 1)[1].strip().decode()
        acc = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        self.f.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                      f"Sec-WebSocket-Accept: {acc}\r\n\r\n").encode())
        self.f.flush()

    def read(self, n):
        d = self.f.read(n)
        if len(d) < n:
            raise EOFError
        return d

    def recv(self):
        a, b = self.read(2)
        assert b & 128, "a client must mask its frames"
        n = b & 127
        if n == 126:
            n = struct.unpack(">H", self.read(2))[0]
        m = self.read(4)
        d = bytes(x ^ m[i & 3] for i, x in enumerate(self.read(n)))
        if a & 15 == 8:
            raise EOFError
        return d.decode()

    def send(self, o):
        d = (o if isinstance(o, str) else json.dumps(o)).encode()
        self.f.write(b"\x81" + (bytes([len(d)]) if len(d) < 126 else b"\x7e" + struct.pack(">H", len(d))) + d)
        self.f.flush()


class Samsung:
    """allow: whether the person presses Allow."""

    def __init__(self, allow=True):
        self.got, self.allow = [], allow
        self.port = serve(self.run)

    def run(self, c):
        w = WsConn(c)
        self.path = w.path
        if not self.allow:
            w.send({"event": "ms.channel.unauthorized"})
            return
        w.send({"event": "ms.channel.connect", "data": {} if "token=" in w.path else {"token": "12345678"}})
        while True:
            m = json.loads(w.recv())
            self.got.append(m["params"])
            if m["params"].get("event") == "ed.installedApp.get":
                w.send({"event": "ed.installedApp.get", "data": {"data": [{"appId": "1", "name": "One"}]}})


class Lg:
    def __init__(self):
        self.got, self.buttons = [], []
        self.input_port = serve(self.input)
        self.port = serve(self.run)

    def input(self, c):
        w = WsConn(c)
        while True:
            self.buttons.append(w.recv())

    def run(self, c):
        w = WsConn(c)
        r = json.loads(w.recv())
        assert r["type"] == "register"
        self.known = r["payload"].get("client-key")
        if not self.known:
            w.send({"id": r["id"], "type": "response", "payload": {"pairingType": "PROMPT"}})
        w.send({"id": r["id"], "type": "registered", "payload": {"client-key": "abc"}})
        while True:
            m = json.loads(w.recv())
            self.got.append((m["uri"], m["payload"]))
            p = {"returnValue": True}
            if m["uri"].endswith("getPointerInputSocket"):
                p["socketPath"] = f"ws://127.0.0.1:{self.input_port}/x"
            if m["uri"].endswith("listLaunchPoints"):
                p["launchPoints"] = [{"id": "one", "title": "One"}]
            w.send({"id": m["id"], "type": "response", "payload": p})


class Sony:
    def __init__(self, psk="1234"):
        self.got = got = []

        class H(http.server.BaseHTTPRequestHandler):
            def do_POST(self):
                b = self.rfile.read(int(self.headers["Content-Length"])).decode()
                ok = self.headers.get("X-Auth-PSK") == psk
                if self.path == "/sony/ircc":
                    got.append(b.split("<IRCCCode>")[1].split("<")[0])
                    self.send_response(200 if ok else 403)
                    out = b""
                else:
                    m = json.loads(b)["method"]
                    ok = ok or m == "getVolumeInformation"
                    self.send_response(200 if ok else 403)
                    out = json.dumps({"id": 1, "result": [[{"title": "One", "uri": "u"}]]}).encode()
                self.send_header("Content-Length", str(len(out)))
                self.end_headers()
                self.wfile.write(out)

            def log_message(self, *a):
                pass
        s = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=s.serve_forever, daemon=True).start()
        self.port = s.server_port


class AndroidTv:
    """Shows a code like a real TV and checks the secret the client works out from it."""

    def __init__(self, folder):
        from tvlib.androidtv import AndroidTv as Client
        from tvlib.base import Secrets
        me = Client({"host": "x"}, Secrets("server", folder))
        me._make_cert()
        self.cert, self.key = me._files()
        self.got, self.pongs, self.code, self.client_cert = [], 0, None, None

    def start(self, client_cert):
        from cryptography import x509
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(self.cert, self.key)
        ctx.verify_mode = ssl.CERT_REQUIRED
        ctx.load_verify_locations(client_cert)

        def num(path):
            n = x509.load_pem_x509_certificate(path.read_bytes()).public_key().public_numbers()
            return n.n, n.e
        self.c, self.s = num(client_cert), num(self.cert)
        wrap = lambda c: ctx.wrap_socket(c, server_side=True)
        self.pair_port, self.port = serve(self.pair, wrap), serve(self.run, wrap)

    @staticmethod
    def link(c):
        l = Link.__new__(Link)
        l.s = c
        return l

    def pair(self, c):
        l, ok = self.link(c), ((1, 2), (2, 200))
        assert parse(l.recv(5)[10][0])[1] == [b"atvremote"]
        l.send(msg(*ok, (11, b"")))
        l.recv(5)[20]
        l.send(msg(*ok, (20, b"")))
        l.recv(5)[30]
        tail = "A1B2"
        h = hashlib.sha256()
        for v in (*self.c, *self.s):
            h.update(v.to_bytes((v.bit_length() + 7) // 8, "big"))
        h.update(bytes.fromhex(tail))
        self.code = h.hexdigest()[:2] + tail
        l.send(msg(*ok, (31, b"")))
        got = parse(l.recv(20)[40][0])[1][0]
        good = got == secret(self.c, self.s, self.code)
        l.send(msg((1, 2), (2, 200 if good else 402), (41, msg((1, got)))))

    def run(self, c):
        l = self.link(c)
        l.send(msg((1, msg((1, 1023), (2, msg((1, "Fake")))))))
        assert parse(l.recv(5)[1][0])[1][0] & 2
        l.send(msg((2, msg((1, 1023)))))
        l.recv(5)[2]
        l.send(msg((8, msg((1, 7), (2, 1)))))
        self.pongs += parse(l.recv(5)[9][0])[1] == [7]
        l.send(msg((40, msg((1, 1)))))
        l.send(msg((21, msg((1, 5), (2, 6)))))
        l.send(msg((50, msg((6, 100), (7, 20), (8, 1)))))
        while True:
            self.got.append(l.recv(30))


class Adb:
    """A device with network debugging. Does not know the key at first, so it asks for it and checks it."""
    DEVICES = 'N: Name="Test Mouse"\nH: Handlers=mouse0 event3 \nB: REL=103\n\n'

    def __init__(self, abi="arm64-v8a"):
        self.abi, self.streams, self.problems, self.offered = abi, {}, [], False
        self.port = serve(self.run)

    def run(self, c):
        def need(n):
            d = b""
            while len(d) < n:
                p = c.recv(n - len(d))
                if not p:
                    raise EOFError
                d += p
            return d

        def read():
            cmd, a, b, n, total, magic = struct.unpack("<6I", need(24))
            d = need(n)
            if total != sum(d) or magic != cmd ^ 0xFFFFFFFF:
                self.problems.append("bad packet")
            return struct.pack("<I", cmd), a, b, d

        def send(cmd, a, b, d=b""):
            v = struct.unpack("<I", cmd)[0]
            c.sendall(struct.pack("<6I", v, a, b, len(d), sum(d), v ^ 0xFFFFFFFF) + d)

        if read()[0] != b"CNXN":
            self.problems.append("no hello")
        token = bytes(range(20))
        send(b"AUTH", 1, 0, token)
        _, kind, _, sig = read()
        if kind != 2:
            self.problems.append("no signature")
        send(b"AUTH", 1, 0, token)
        _, kind, _, d = read()
        self.offered = kind == 3
        raw = base64.b64decode(d.split(b" ")[0])
        words, inv = struct.unpack("<2I", raw[:8])
        n, rr = (int.from_bytes(raw[i:i + 256], "little") for i in (8, 264))
        e = struct.unpack("<I", raw[520:])[0]
        if words != 64 or n * inv % 2**32 != 2**32 - 1 or rr != pow(2, 4096, n) or not d.endswith(b"\0"):
            self.problems.append("bad public key")
        prefix = bytes.fromhex("3021300906052b0e03021a05000414")
        want = b"\0\1" + b"\xff" * (256 - 3 - 35) + b"\0" + prefix + token
        if pow(int.from_bytes(sig, "big"), e, n).to_bytes(256, "big") != want:
            self.problems.append("bad signature")
        send(b"CNXN", 0x01000000, 4096, b"device::\0")
        names = {}
        while True:
            cmd, a, b, d = read()
            if cmd == b"OPEN":
                s = d.rstrip(b"\0").decode()
                names[a] = s
                send(b"OKAY", a + 100, a)
                out = self.DEVICES if "proc/bus" in s else self.abi if "getprop" in s else None
                if out:
                    send(b"WRTE", a + 100, a, out.encode())
                    send(b"CLSE", a + 100, a)
            elif cmd == b"WRTE":
                self.streams.setdefault(names[a], []).append(d)
                send(b"OKAY", b, a)
