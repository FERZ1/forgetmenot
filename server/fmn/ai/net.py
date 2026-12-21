"""Как сервер ходит к нейросетям: один HTTPS-запрос POST, без лишних библиотек.

Почему не urllib, как у Telegram:

* **Адрес проверяется.** Только https, без логина в адресе, без параметров. Имя
  сервера разрешается один раз, и все его адреса должны быть публичными:
  иначе адрес «своего сервера» ИИ можно было бы направить во внутреннюю сеть
  VPS (база, служебные адреса облака). Соединение идёт ровно на проверенный
  адрес — подменить его между проверкой и подключением через DNS нельзя.
  Исключение — имена из AI_PRIVATE_HOSTS: их владелец сервера разрешил сам
  (например, домашний ИИ через Tailscale).
* **Перенаправления не выполняются.** Ключ не уйдёт на чужой адрес.
* **Два срока.** Подключение — секунды: выключенный компьютер не держит очередь.
  Ответ — минуты, и это общий срок на весь ответ, а не на каждый кусок: пустые
  строки, которыми некоторые провайдеры держат соединение, его не продлевают.
* **Сертификат проверяется всегда.** Не прошёл — запрос не уходит.

Ни запрос, ни ответ, ни ключ здесь не журналируются.
"""

from __future__ import annotations

import http.client
import ipaddress
import socket
import ssl
import time
from dataclasses import dataclass
from typing import Callable, Iterable, Optional
from urllib.parse import urlsplit

CONNECT_TIMEOUT = 10.0
MAX_RESPONSE = 4 * 1024 * 1024
CHUNK = 64 * 1024


class NetError(Exception):
    """Сбой связи. code — короткий код для журнала, message — для человека."""

    def __init__(self, code: str, message: str, retry: bool):
        super().__init__(message)
        self.code = code
        self.message = message
        self.retry = retry


@dataclass(frozen=True)
class Target:
    host: str
    port: int
    path: str


def check_url(url: str) -> Target:
    """Разобрать адрес провайдера. ValueError — с объяснением для человека."""
    url = (url or "").strip()
    if len(url) > 300:
        raise ValueError("Адрес длиннее 300 знаков.")
    try:
        parts = urlsplit(url)
        port = parts.port or 443
    except ValueError as exc:
        raise ValueError("Это не похоже на адрес.") from exc
    if parts.scheme != "https":
        raise ValueError("Нужен адрес https:// — без шифрования ключ ушёл бы открытым текстом.")
    if not parts.hostname:
        raise ValueError("В адресе нет имени сервера.")
    if parts.username or parts.password:
        raise ValueError("Логин и пароль в адресе не нужны: ключ вписывается отдельно.")
    if parts.query or parts.fragment:
        raise ValueError("Адрес — без «?» и «#»: только сервер и путь, например https://ai.example.com/v1")
    try:
        host = parts.hostname.encode("idna").decode("ascii").lower()
    except UnicodeError as exc:
        raise ValueError("Имя сервера не удалось разобрать.") from exc
    return Target(host=host, port=port, path=parts.path.rstrip("/"))


def _public(address: str) -> bool:
    ip = ipaddress.ip_address(address.split("%", 1)[0])
    if isinstance(ip, ipaddress.IPv6Address) and ip.ipv4_mapped is not None:
        ip = ip.ipv4_mapped
    return ip.is_global and not ip.is_multicast


def resolve(host: str, port: int, private_ok: Iterable[str] = ()) -> list[str]:
    """Адреса сервера. Внутренние — только для имён, разрешённых владельцем."""
    try:
        infos = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
    except (socket.gaierror, UnicodeError) as exc:
        raise NetError("dns", "Адрес сервера не найден (DNS).", retry=True) from exc
    addresses = list(dict.fromkeys(info[4][0] for info in infos))
    if not addresses:
        raise NetError("dns", "Адрес сервера не найден (DNS).", retry=True)
    if host not in set(private_ok) and not all(_public(a) for a in addresses):
        raise NetError(
            "private",
            "Адрес ведёт во внутреннюю сеть — такие запрещены. Владелец сервера может разрешить имя в AI_PRIVATE_HOSTS.",
            retry=False,
        )
    return addresses


def check_reachable_name(url: str, private_ok: Iterable[str] = ()) -> Target:
    """Проверка при сохранении настроек: адрес правильный и не ведёт внутрь.
    Недоступный сейчас сервер (выключенный компьютер) — не ошибка."""
    target = check_url(url)
    try:
        resolve(target.host, target.port, private_ok)
    except NetError as exc:
        if exc.code == "private":
            raise ValueError(exc.message) from exc
    return target


def post_json(
    url: str,
    headers: dict[str, str],
    body: bytes,
    *,
    timeout: float,
    private_ok: Iterable[str] = (),
    context: Optional[ssl.SSLContext] = None,
    on_connected: Optional[Callable[[], None]] = None,
    connect_timeout: float = CONNECT_TIMEOUT,
    max_bytes: int = MAX_RESPONSE,
) -> tuple[int, dict[str, str], bytes]:
    """Отправить POST и дождаться ответа целиком: (статус, заголовки, тело).

    NetError — когда до провайдера не достучались или ответ не дошёл. Ответ
    с ошибкой (401, 503…) — не исключение: его разбирает providers.
    """
    try:
        target = check_url(url)
    except ValueError as exc:
        raise NetError("bad_url", str(exc), retry=False) from exc
    addresses = resolve(target.host, target.port, private_ok)
    ctx = context or ssl.create_default_context()
    deadline = time.monotonic() + timeout

    conn: Optional[http.client.HTTPSConnection] = None
    tls_failed = False
    for address in addresses:
        candidate = http.client.HTTPSConnection(target.host, target.port, timeout=connect_timeout, context=ctx)
        # Подключаемся к проверенному адресу, а имя сервера идёт в TLS и Host:
        # повторного разрешения имени (и подмены адреса) между проверкой и подключением нет.
        candidate._create_connection = (  # type: ignore[attr-defined]
            lambda addr, t, src, _ip=address: socket.create_connection((_ip, target.port), t, src)
        )
        try:
            candidate.connect()
        except ssl.SSLCertVerificationError:
            tls_failed = True
            candidate.close()
            continue
        except (OSError, ssl.SSLError):
            candidate.close()
            continue
        conn = candidate
        break
    if conn is None:
        if tls_failed:
            raise NetError("tls", "Сертификат сервера не прошёл проверку — запрос не отправлен.", retry=True)
        raise NetError("connect", "Сервер не отвечает — не удалось подключиться.", retry=True)

    try:
        if on_connected is not None:
            on_connected()
        # Сокет — своей ссылкой: если сервер закрывает соединение после ответа,
        # http.client отдаёт его ответу и обнуляет conn.sock.
        sock = conn.sock
        assert sock is not None
        sock.settimeout(max(1.0, deadline - time.monotonic()))
        conn.request("POST", target.path or "/", body=body, headers=dict(headers))
        response = conn.getresponse()
        chunks: list[bytes] = []
        size = 0
        while True:
            left = deadline - time.monotonic()
            if left <= 0:
                raise NetError("timeout", f"Ответа не было {int(timeout // 60) or 1} мин — запрос прерван.",
                               retry=False)
            if not response.isclosed():  # дочитанный ответ закрывает сокет сам
                sock.settimeout(left)
            chunk = response.read1(CHUNK)  # не дольше одного чтения из сокета
            if not chunk:
                break
            size += len(chunk)
            if size > max_bytes:
                raise NetError("too_big", "Ответ слишком большой — прерван.", retry=False)
            chunks.append(chunk)
        found = {k.lower(): v for k, v in response.getheaders()}
        return response.status, found, b"".join(chunks)
    except NetError:
        raise
    except (socket.timeout, TimeoutError) as exc:
        raise NetError("timeout", f"Ответа не было {int(timeout // 60) or 1} мин — запрос прерван.",
                       retry=False) from exc
    except (http.client.HTTPException, OSError) as exc:
        raise NetError("broken", "Связь оборвалась во время ответа.", retry=True) from exc
    finally:
        conn.close()
