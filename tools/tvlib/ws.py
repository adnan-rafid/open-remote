"""A small WebSocket client (RFC 6455): text frames, ping, close. Enough for TVs."""
import base64
import hashlib
import os
import socket
import ssl
import struct
from urllib.parse import urlsplit

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def tv_tls():
    """TVs use self-signed certificates, so the chain cannot be checked."""
    c = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    c.check_hostname = False
    c.verify_mode = ssl.CERT_NONE
    return c


class WebSocket:
    def __init__(self, url, timeout=5):
        u = urlsplit(url)
        port = u.port or (443 if u.scheme == "wss" else 80)
        s = socket.create_connection((u.hostname, port), timeout)
        if u.scheme == "wss":
            s = tv_tls().wrap_socket(s, server_hostname=u.hostname)
        self.s, self.buf = s, b""
        key = base64.b64encode(os.urandom(16)).decode()
        path = (u.path or "/") + ("?" + u.query if u.query else "")
        s.sendall((f"GET {path} HTTP/1.1\r\nHost: {u.hostname}:{port}\r\nUpgrade: websocket\r\n"
                   f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        while b"\r\n\r\n" not in self.buf:
            self._fill()
        head, self.buf = self.buf.split(b"\r\n\r\n", 1)
        if b" 101 " not in head.split(b"\r\n")[0] + b" ":
            raise OSError("TV refused the connection: " + head.split(b"\r\n")[0].decode("latin1"))
        want = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest())
        if want not in head:
            raise OSError("Not a WebSocket answer")

    def _fill(self):
        d = self.s.recv(65536)
        if not d:
            raise OSError("TV closed the connection")
        self.buf += d

    def _take(self, n):
        while len(self.buf) < n:
            self._fill()
        d, self.buf = self.buf[:n], self.buf[n:]
        return d

    def _send(self, op, data):
        n = len(data)
        head = bytes([0x80 | op]) + (bytes([0x80 | n]) if n < 126 else
                                     b"\xfe" + struct.pack(">H", n) if n < 65536 else
                                     b"\xff" + struct.pack(">Q", n))
        mask = os.urandom(4)
        self.s.sendall(head + mask + bytes(b ^ mask[i & 3] for i, b in enumerate(data)))

    def send(self, text):
        self._send(1, text.encode())

    def recv(self, timeout=None):
        """Next text message."""
        self.s.settimeout(timeout)
        out = b""
        while True:
            a, b = self._take(2)
            n = b & 127
            if n == 126:
                n = struct.unpack(">H", self._take(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self._take(8))[0]
            if n > 16 << 20:
                raise OSError("Message too large")
            data, op = self._take(n), a & 15
            if op == 8:
                raise OSError("TV closed the connection")
            if op == 9:
                self._send(10, data)
            elif op in (0, 1, 2):
                out += data
                if a & 0x80:
                    return out.decode("utf-8", "replace")

    def close(self):
        try:
            self._send(8, b"")
        except OSError:
            pass
        self.s.close()
