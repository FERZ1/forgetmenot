"""HTTPS-запрос к нейросети на настоящем сокете: свой сервер с самоподписанным
сертификатом на 127.0.0.1. Перенаправления, сроки, размер ответа, отказ
в подключении, непроверенный сертификат, внутренние адреса."""

from __future__ import annotations

import datetime as dt
import ipaddress
import json
import socket
import ssl
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from fmn.ai import net


def make_certificate(folder: Path) -> tuple[Path, Path]:
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "localhost")])
    now = dt.datetime.now(dt.timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(name).issuer_name(name).public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - dt.timedelta(minutes=5)).not_valid_after(now + dt.timedelta(days=1))
        .add_extension(x509.SubjectAlternativeName([
            x509.DNSName("localhost"), x509.IPAddress(ipaddress.ip_address("127.0.0.1"))]), critical=False)
        .add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
        .sign(key, hashes.SHA256())
    )
    cert_path, key_path = folder / "cert.pem", folder / "key.pem"
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    key_path.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                           serialization.NoEncryption()))
    return cert_path, key_path


class Handler(BaseHTTPRequestHandler):
    seen: list[dict] = []

    def log_message(self, *args):  # тише в выводе проверок
        pass

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length)
        Handler.seen.append({"path": self.path, "host": self.headers.get("Host"),
                             "auth": self.headers.get("Authorization"), "body": body})
        if self.path == "/v1/redirect":
            self.send_response(302)
            self.send_header("Location", "https://evil.example/steal")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if self.path == "/v1/slow":
            time.sleep(2.5)
        if self.path == "/v1/trickle":
            # Как DeepSeek: держит соединение пустыми строками, пока думает.
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            for _ in range(12):
                self.wfile.write(b"\n")
                self.wfile.flush()
                time.sleep(0.25)
            self.wfile.write(b'{"ok": true}')
            return
        payload = b"x" * (2 * 1024 * 1024) if self.path == "/v1/big" else json.dumps({"ok": True}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


class NetTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.folder = Path(tempfile.mkdtemp(prefix="fmn-ai-net-"))
        cert, key = make_certificate(cls.folder)
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        server_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        server_ctx.load_cert_chain(cert, key)
        cls.server.socket = server_ctx.wrap_socket(cls.server.socket, server_side=True)
        cls.port = cls.server.server_address[1]
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.trust = ssl.create_default_context(cafile=str(cert))

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def url(self, path: str, host: str = "localhost") -> str:
        return f"https://{host}:{self.port}/v1/{path}"

    def post(self, path: str, **kwargs):
        kwargs.setdefault("timeout", 5)
        kwargs.setdefault("private_ok", {"localhost"})
        kwargs.setdefault("context", self.trust)
        return net.post_json(self.url(path), {"Authorization": "Bearer test-key-123",
                                              "Content-Type": "application/json"}, b'{"q": 1}', **kwargs)

    def test_answer_and_callback(self):
        calls = []
        status, headers, body = self.post("chat/completions", on_connected=lambda: calls.append(1))
        self.assertEqual((status, json.loads(body)), (200, {"ok": True}))
        self.assertEqual(headers["content-type"], "application/json")
        self.assertEqual(calls, [1])
        last = Handler.seen[-1]
        self.assertEqual((last["path"], last["body"]), ("/v1/chat/completions", b'{"q": 1}'))
        self.assertEqual(last["host"], f"localhost:{self.port}")

    def test_redirect_is_not_followed(self):
        before = len(Handler.seen)
        status, headers, _ = self.post("redirect")
        self.assertEqual(status, 302)
        self.assertEqual(len(Handler.seen), before + 1)  # ключ не ушёл по перенаправлению

    def test_total_deadline(self):
        for path in ("slow", "trickle"):
            started = time.monotonic()
            with self.assertRaises(net.NetError, msg=path) as caught:
                self.post(path, timeout=1)
            self.assertEqual(caught.exception.code, "timeout")
            self.assertFalse(caught.exception.retry)
            self.assertLess(time.monotonic() - started, 2.4, path)

    def test_too_big(self):
        with self.assertRaises(net.NetError) as caught:
            self.post("big", max_bytes=1024 * 1024)
        self.assertEqual(caught.exception.code, "too_big")

    def test_closed_port_means_try_later(self):
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            free = probe.getsockname()[1]
        with self.assertRaises(net.NetError) as caught:
            net.post_json(f"https://localhost:{free}/v1/x", {}, b"{}", timeout=3, private_ok={"localhost"},
                          context=self.trust, connect_timeout=1)
        self.assertEqual(caught.exception.code, "connect")
        self.assertTrue(caught.exception.retry)

    def test_untrusted_certificate_sends_nothing(self):
        before = len(Handler.seen)
        with self.assertRaises(net.NetError) as caught:
            self.post("chat/completions", context=ssl.create_default_context())
        self.assertEqual(caught.exception.code, "tls")
        self.assertEqual(len(Handler.seen), before)

    def test_internal_address_needs_permission(self):
        with self.assertRaises(net.NetError) as caught:
            net.post_json(self.url("chat/completions", host="127.0.0.1"), {}, b"{}", timeout=3, context=self.trust)
        self.assertEqual(caught.exception.code, "private")
        status, _, _ = net.post_json(self.url("chat/completions", host="127.0.0.1"), {}, b"{}", timeout=3,
                                     context=self.trust, private_ok={"127.0.0.1"})
        self.assertEqual(status, 200)

    def test_plain_http_is_refused(self):
        with self.assertRaises(net.NetError) as caught:
            net.post_json(f"http://localhost:{self.port}/v1/x", {}, b"{}", timeout=3, private_ok={"localhost"})
        self.assertEqual(caught.exception.code, "bad_url")


if __name__ == "__main__":
    unittest.main()
