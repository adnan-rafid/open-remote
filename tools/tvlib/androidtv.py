"""Android TV and Google TV through Google's own remote protocol (version 2). No debugging needed.

Every message is a protobuf with its length in front as a varint. Only the few fields used here are
encoded by hand, so no protobuf library is needed.
"""
import hashlib
import json
import pathlib
import socket
import threading

from .base import Driver, NeedsPairing, TvError
from .ws import tv_tls

KEYS = {k: v["android"] for k, v in json.loads(
    (pathlib.Path(__file__).parents[2] / "spec" / "keys.json").read_text("utf-8"))["keys"].items()}
SHORT, START_LONG, END_LONG = 3, 1, 2
FEATURES = 1 | 2 | 4 | 32 | 64 | 512   # ping, key, typing, power, volume, app links


def varint(n):
    n &= (1 << 64) - 1
    out = b""
    while n > 127:
        out += bytes([n & 127 | 128])
        n >>= 7
    return out + bytes([n])


def msg(*fields):
    """msg((number, value), ...): int, str, bytes (also a nested message)."""
    out = b""
    for num, v in fields:
        if isinstance(v, int):
            out += varint(num << 3) + varint(v)
        else:
            v = v.encode() if isinstance(v, str) else v
            out += varint(num << 3 | 2) + varint(len(v)) + v
    return out


def parse(data):
    """{number: [values]}; nested messages stay bytes."""
    out, i = {}, 0

    def vi():
        nonlocal i
        n = s = 0
        while True:
            b = data[i]
            i += 1
            n |= (b & 127) << s
            s += 7
            if b < 128:
                return n
    while i < len(data):
        tag = vi()
        kind = tag & 7
        if kind == 0:
            v = vi()
        elif kind == 2:
            n = vi()
            v, i = data[i:i + n], i + n
        elif kind in (1, 5):
            n = 8 if kind == 1 else 4
            v, i = data[i:i + n], i + n
        else:
            raise OSError("Unexpected data from the TV")
        out.setdefault(tag >> 3, []).append(v)
    return out


class Link:
    def __init__(self, host, port, cert, key):
        c = tv_tls()
        c.load_cert_chain(cert, key)
        self.s = c.wrap_socket(socket.create_connection((host, port), 5), server_hostname=host)

    def send(self, data):
        self.s.sendall(varint(len(data)) + data)

    def _byte(self):
        b = self.s.recv(1)
        if not b:
            raise OSError("TV closed the connection")
        return b[0]

    def recv(self, timeout):
        self.s.settimeout(timeout)
        n = s = 0
        while True:
            b = self._byte()
            n |= (b & 127) << s
            s += 7
            if b < 128:
                break
        out = b""
        while len(out) < n:
            d = self.s.recv(n - len(out))
            if not d:
                raise OSError("TV closed the connection")
            out += d
        return parse(out)


def rsa_numbers(der):
    from cryptography import x509
    n = x509.load_der_x509_certificate(der).public_key().public_numbers()
    return n.n, n.e


def secret(client, server, code):
    """client and server are (modulus, exponent). The code's first byte checks the rest."""
    h = hashlib.sha256()
    for v in (*client, *server):
        h.update(v.to_bytes((v.bit_length() + 7) // 8, "big"))
    raw = bytes.fromhex(code)
    h.update(raw[1:])
    d = h.digest()
    if d[0] != raw[0]:
        raise TvError("That code is not right. Check it on the TV and try again.")
    return d


class AndroidTv(Driver):
    port = 6466
    link = None

    def _files(self):
        d = self.secrets.dir
        return d / "androidtv-cert.pem", d / "androidtv-key.pem"

    def _make_cert(self):
        cert, key = self._files()
        if cert.exists() and key.exists():
            return
        try:
            from cryptography import x509
            from cryptography.hazmat.primitives import hashes, serialization as ser
            from cryptography.hazmat.primitives.asymmetric import rsa
        except ImportError:
            raise TvError("Run this once first: python -m pip install cryptography") from None
        import datetime
        import os
        k = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "open-remote")])
        now = datetime.datetime.now(datetime.timezone.utc)
        c = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(k.public_key())
             .serial_number(1000).not_valid_before(now - datetime.timedelta(days=1))
             .not_valid_after(now + datetime.timedelta(days=3650)).sign(k, hashes.SHA256()))
        fd = os.open(key, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "wb") as f:
            f.write(k.private_bytes(ser.Encoding.PEM, ser.PrivateFormat.PKCS8, ser.NoEncryption()))
        cert.write_bytes(c.public_bytes(ser.Encoding.PEM))

    def pair(self, ask):
        from cryptography import x509
        self._make_cert()
        cert, key = self._files()
        l = Link(self.host, int(self.wifi.get("pair_port", self.port + 1)), cert, key)
        try:
            enc = msg((1, 3), (2, 6))   # hexadecimal, 6 characters

            def step(field, body, answer, wait=10):
                l.send(msg((1, 2), (2, 200), (field, body)))
                m = l.recv(wait)
                if m.get(2, [200])[0] != 200 or answer not in m:
                    raise TvError(f"The TV refused pairing (status {m.get(2)})")
            step(10, msg((1, "atvremote"), (2, "Open Remote")), 11)
            step(20, msg((1, enc), (3, 1)), 20)
            step(30, msg((1, enc), (2, 1)), 31)
            code = ask("Type the 6-character code shown on the TV: ").strip()
            if len(code) != 6 or any(c not in "0123456789abcdefABCDEF" for c in code):
                raise TvError("The code has 6 characters, 0-9 and A-F")
            n = x509.load_pem_x509_certificate(cert.read_bytes()).public_key().public_numbers()
            step(40, msg((1, secret((n.n, n.e), rsa_numbers(l.s.getpeercert(True)), code))), 41)
            self.secrets.set("paired", True)
        finally:
            l.s.close()

    def open(self):
        cert, key = self._files()
        if not self.secrets.get("paired") or not cert.exists():
            raise NeedsPairing("This TV is not paired yet")
        self.ready, self.muted, self.ime, self.lock = threading.Event(), None, (0, 0), threading.Lock()
        try:
            self.link = Link(self.host, self.port, cert, key)
        except OSError as e:
            if "certificate" in str(e).lower():
                raise NeedsPairing("The TV forgot this remote. Pair again.") from None
            raise
        threading.Thread(target=self._listen, args=(self.link,), daemon=True).start()
        if not self.ready.wait(8):
            self.close()
            raise NeedsPairing("The TV did not accept this remote. Pair again.")

    def close(self):
        if self.link:
            self.link.s.close()
            self.link = None

    def _send(self, *fields):
        if not self.link:
            raise OSError("Not connected")
        with self.lock:
            self.link.send(msg(*fields))

    def _listen(self, l):
        try:
            while True:
                m = l.recv(20)   # the TV pings every few seconds
                if 1 in m:
                    offered = parse(m[1][0]).get(1, [FEATURES])[0]
                    self.active = FEATURES & offered
                    self._send((1, msg((1, self.active), (2, msg((3, 1), (4, "1"), (5, "atvremote"), (6, "1.0.0"))))))
                elif 2 in m:
                    self._send((2, msg((1, self.active))))
                elif 8 in m:
                    self._send((9, msg((1, parse(m[8][0]).get(1, [0])[0]))))
                elif 40 in m:
                    self.ready.set()
                elif 50 in m:
                    self.muted = bool(parse(m[50][0]).get(8, [0])[0])
                elif 21 in m:
                    f = parse(m[21][0])
                    self.ime = f.get(1, [0])[0], f.get(2, [0])[0]
        except (OSError, IndexError):
            if self.link is l:
                self.link = None

    def press(self, key, hold=0.0):
        code = KEYS[key]
        if hold:
            self._send((10, msg((1, code), (2, START_LONG))))
            threading.Event().wait(hold)
            self._send((10, msg((1, code), (2, END_LONG))))
        else:
            self._send((10, msg((1, code), (2, SHORT))))

    def text(self, s):
        edit = msg((1, 1), (2, msg((1, len(s)), (2, len(s)), (3, s))))
        self._send((21, msg((1, self.ime[0]), (2, self.ime[1]), (3, edit))))

    def launch(self, app):
        self._send((90, msg((1, app))))   # a link, for example https://www.youtube.com
