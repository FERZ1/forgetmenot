"""Формы запросов и ответов API."""

from __future__ import annotations

from datetime import datetime, time
from typing import Literal, Optional
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, Field, field_validator

Status = Literal["planned", "active", "done", "cancelled"]
Priority = Literal["low", "normal", "high", "critical"]
Platform = Literal["android", "windows", "other"]
# Этап 6: статьи расходов — те же, что в платёжном боте, и валюты.
SpendCategory = Literal["sub", "server", "domain", "telecom", "service", "home", "other"]
Currency = Literal["RUB", "USD", "EUR"]
# Как напоминать о записи на устройствах: звонком или тихим уведомлением.
Alert = Literal["ring", "quiet"]

MAX_TITLE = 500
MAX_BODY = 100_000
MAX_TAG = 64
MAX_TAGS = 20
MAX_CATEGORY_NAME = 60
MAX_ITEM_CATEGORIES = 20
MAX_CHECKLIST = 200
MAX_CHECKLIST_TEXT = 500
MAX_ATTACHMENTS = 20
MAX_FILENAME = 255
MAX_MIME = 127
# Потолок одного вложения. Тот же порог стоит в настройках сервера
# (MAX_ATTACHMENT_BYTES) и в Caddy — для запроса с самим файлом.
MAX_ATTACHMENT_BYTES = 25 * 1024 * 1024


class LoginRequest(BaseModel):
    login: str = Field(min_length=1, max_length=100)
    password: str = Field(min_length=1, max_length=500)
    device_name: str = Field(default="", max_length=100)
    platform: Platform = "other"


class RegisterRequest(BaseModel):
    """Регистрация из приложения. Правила логина и пароля проверяет обработчик —
    чтобы ответить понятной фразой, а не разбором схемы."""

    login: str = Field(min_length=1, max_length=100)
    password: str = Field(min_length=1, max_length=500)
    device_name: str = Field(default="", max_length=100)
    platform: Platform = "other"


class UserOut(BaseModel):
    id: UUID
    login: str
    display_name: str
    lang: Literal["ru", "en"]
    timezone: str
    quiet_enabled: bool
    quiet_from: time
    quiet_to: time


class LoginResponse(BaseModel):
    token: str
    device_id: UUID
    user: UserOut


class UserPatch(BaseModel):
    display_name: Optional[str] = Field(default=None, max_length=100)
    lang: Optional[Literal["ru", "en"]] = None
    timezone: Optional[str] = Field(default=None, max_length=64)
    quiet_enabled: Optional[bool] = None
    quiet_from: Optional[time] = None
    quiet_to: Optional[time] = None


class DeviceOut(BaseModel):
    id: UUID
    name: str
    platform: Platform
    created_at: datetime
    last_seen_at: Optional[datetime]
    expires_at: datetime
    current: bool = False


class CategoryIn(BaseModel):
    name: str = Field(min_length=1, max_length=60)
    color: str = Field(default="#2F5FC4", pattern=r"^#[0-9A-Fa-f]{6}$")
    position: int = 0


class CategoryOut(BaseModel):
    id: UUID
    name: str
    color: str
    position: int
    item_count: int = 0


class ItemIn(BaseModel):
    """Создание записи. id приходит с клиента — запись рождается офлайн."""

    id: Optional[UUID] = None
    title: str = Field(min_length=1, max_length=MAX_TITLE)
    body: str = Field(default="", max_length=MAX_BODY)
    deadline_at: Optional[datetime] = None
    status: Status = "planned"
    priority: Priority = "normal"
    parent_id: Optional[UUID] = None
    reminders: list[int] = Field(default_factory=lambda: [60, 15, 0])
    recurrence: Optional[str] = Field(default=None, max_length=200)
    category_ids: list[UUID] = Field(default_factory=list)
    tags: list[str] = Field(default_factory=list)

    @field_validator("reminders")
    @classmethod
    def clean_reminders(cls, value: list[int]) -> list[int]:
        cleaned = sorted({int(v) for v in value if 0 <= int(v) <= 60 * 24 * 30}, reverse=True)
        if len(cleaned) > 10:
            raise ValueError("больше десяти напоминаний на одну задачу — это шум, а не помощь")
        return cleaned

    @field_validator("tags")
    @classmethod
    def clean_tags(cls, value: list[str]) -> list[str]:
        return _clean_tags(value)


class ItemPatch(BaseModel):
    title: Optional[str] = Field(default=None, min_length=1, max_length=MAX_TITLE)
    body: Optional[str] = Field(default=None, max_length=MAX_BODY)
    deadline_at: Optional[datetime] = None
    clear_deadline: bool = False
    status: Optional[Status] = None
    priority: Optional[Priority] = None
    reminders: Optional[list[int]] = None
    recurrence: Optional[str] = Field(default=None, max_length=200)
    category_ids: Optional[list[UUID]] = None
    tags: Optional[list[str]] = None


class ItemOut(BaseModel):
    id: UUID
    title: str
    body: str
    deadline_at: Optional[datetime]
    status: Status
    priority: Priority
    parent_id: Optional[UUID]
    reminders: list[int]
    recurrence: Optional[str]
    created_at: datetime
    updated_at: datetime
    completed_at: Optional[datetime]
    deleted_at: Optional[datetime]
    rev: int
    category_ids: list[UUID] = Field(default_factory=list)
    tags: list[str] = Field(default_factory=list)
    urgency: str = "none"


class ItemList(BaseModel):
    items: list[ItemOut]
    total: int


# ------------------------------------------------------------- синхронизация
# Время в синхронизации — всегда с часовым поясом: устройство в поездке и
# сервер в другом поясе обязаны понимать одно и то же мгновение.

MAX_CHANGES = 200
MAX_DELETIONS = 500
MAX_ACKS = 500


def _clean_tags(value: list[str]) -> list[str]:
    """Теги без пробелов по краям и без повторов: «ПК» и «пк» — один тег."""
    cleaned: list[str] = []
    seen: set[str] = set()
    for tag in value:
        tag = " ".join(tag.split())
        if not tag:
            continue
        if len(tag) > MAX_TAG:
            raise ValueError(f"тег длиннее {MAX_TAG} символов")
        if tag.casefold() not in seen:
            seen.add(tag.casefold())
            cleaned.append(tag)
    if len(cleaned) > MAX_TAGS:
        raise ValueError(f"больше {MAX_TAGS} тегов на одной записи")
    return cleaned


def _clean_name(value: str) -> str:
    """Имя без управляющих символов и лишних пробелов."""
    cleaned = " ".join("".join(ch for ch in value if ch.isprintable() or ch == " ").split())
    if not cleaned:
        raise ValueError("пустое имя")
    return cleaned


class ChecklistEntry(BaseModel):
    """Пункт чек-листа. Порядок — по position, при равенстве — по id."""

    id: UUID
    text: str = Field(min_length=1, max_length=MAX_CHECKLIST_TEXT)
    done: bool = False
    position: int = Field(default=0, ge=0, le=1_000_000)

    @field_validator("text")
    @classmethod
    def clean_text(cls, value: str) -> str:
        return _clean_name(value)


class AttachmentMeta(BaseModel):
    """Описание вложения. Само содержимое передаётся отдельным запросом
    (PUT /api/v1/attachments/{id}) и проверяется по размеру и sha256."""

    id: UUID
    name: str = Field(min_length=1, max_length=MAX_FILENAME)
    mime: str = Field(default="application/octet-stream", max_length=MAX_MIME)
    size: int = Field(ge=1, le=MAX_ATTACHMENT_BYTES)
    sha256: str = Field(pattern=r"^[0-9a-f]{64}$")
    created_at: AwareDatetime

    @field_validator("name")
    @classmethod
    def clean_filename(cls, value: str) -> str:
        # Путь отбрасывается: имя нужно только для показа и для сохранения файла.
        return _clean_name(value.replace("\\", "/").rsplit("/", 1)[-1])

    @field_validator("mime")
    @classmethod
    def clean_mime(cls, value: str) -> str:
        value = value.strip().lower()
        if not value or any(ch.isspace() for ch in value) or "/" not in value:
            return "application/octet-stream"
        return value


class AttachmentOut(BaseModel):
    id: UUID
    name: str
    mime: str
    size: int
    sha256: str
    created_at: datetime
    # Загружено ли содержимое: до этого файл виден, но скачать его ещё нельзя.
    uploaded: bool = False


MAX_HISTORY_IN = 60


class RepeatRule(BaseModel):
    """Повтор по расписанию (этап 5), подробно — fmn/recurrence.py."""

    freq: Literal["day", "week", "month", "year"]
    every: int = Field(default=1, ge=1, le=99)
    # Дни недели для freq = week: 1 — понедельник … 7 — воскресенье.
    days: list[int] = Field(default_factory=list, max_length=7)
    anchor: AwareDatetime

    @field_validator("days")
    @classmethod
    def clean_days(cls, value: list[int]) -> list[int]:
        if any(not 1 <= day <= 7 for day in value):
            raise ValueError("день недели — от 1 до 7")
        return sorted(set(value))


class HistoryEntry(BaseModel):
    """Один раз повторяющейся задачи: сделан или пропущен."""

    at: AwareDatetime
    done: bool
    when: AwareDatetime


# Потолок суммы — 100 миллионов в рублях (долларах, евро); хранится в копейках (центах).
MAX_AMOUNT = 100_000_000_00


class Money(BaseModel):
    """Сумма записи (этап 6). Платёж — открытая запись с суммой и сроком; трата —
    выполненная запись с суммой. of — у траты, записанной кнопкой «Оплачено»:
    id платежа, за который она."""

    amount: int = Field(ge=1, le=MAX_AMOUNT)
    currency: Currency = "RUB"
    category: SpendCategory = "other"
    of: Optional[UUID] = None


SERVER_FIELDS: tuple[str, ...] = ("group", "hosting", "location", "ip", "specs", "panel")


def _one_line(value: str) -> str:
    """Одна строка: управляющие символы — пробелы, пробелы подряд — один, по краям — ничего."""
    return " ".join("".join(ch if ch.isprintable() else " " for ch in value).split())


class ServerInfo(BaseModel):
    """Запись-сервер (этап 8): для чего он, у кого, где, адрес и характеристики.
    Оплата сервера — обычные сумма, срок и повтор той же записи; название — её
    заголовок, заметки — текст. Пустые поля допустимы: сервер — уже то, что поле есть."""

    group: str = Field(default="", max_length=60)
    hosting: str = Field(default="", max_length=60)
    location: str = Field(default="", max_length=60)
    ip: str = Field(default="", max_length=300)
    specs: str = Field(default="", max_length=300)
    panel: str = Field(default="", max_length=500)

    @field_validator("group", "hosting", "location", "ip", "specs")
    @classmethod
    def one_line(cls, value: str) -> str:
        return _one_line(value)

    @field_validator("panel")
    @classmethod
    def web_link(cls, value: str) -> str:
        link = value.strip()
        if not link:
            return ""
        if any(ch.isspace() or not ch.isprintable() for ch in link) or \
                not link.lower().startswith(("https://", "http://")) or len(link) < 10:
            raise ValueError("ссылка на панель хостинга — только http:// или https://")
        return link


# Провайдеры ИИ (этап 7): свой сервер с OpenAI-совместимым входом и четыре облака.
AiProvider = Literal["home", "deepseek", "glm", "gemini", "claude"]
AiMode = Literal["standard", "deep"]
AI_PROVIDERS: tuple[str, ...] = ("home", "deepseek", "glm", "gemini", "claude")
MAX_AI_PROMPT = 20_000


class AiRequest(BaseModel):
    """Запрос к ИИ из задачи (этап 7). Пишет его устройство; новый id — новый
    запрос: поменяли текст, выбрали другую модель или нажали «Спросить ещё раз».
    provider пустой — модель по умолчанию из настроек пользователя."""

    prompt: str = Field(min_length=1, max_length=MAX_AI_PROMPT)
    provider: Optional[AiProvider] = None
    id: UUID
    at: AwareDatetime
    # 0.8.1: deep — глубокий анализ своей нейросетью, с рассуждениями; облака его не
    # замечают. Нет поля — приложение до 0.8.1: у того же запроса режим остаётся прежним.
    mode: AiMode = "standard"

    @field_validator("prompt")
    @classmethod
    def not_blank(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("пустой запрос к ИИ")
        return value


class AiAnswer(BaseModel):
    """Последний полученный ответ — с запросом, на который он отвечал."""

    request_id: UUID
    prompt: str
    text: str
    provider: AiProvider
    model: str
    finish: Literal["stop", "length"]
    at: AwareDatetime
    tokens_in: Optional[int] = None
    tokens_out: Optional[int] = None


class AiResult(BaseModel):
    """Что сервер сделал с запросом. Пишет только сервер, устройство его не присылает."""

    request_id: UUID
    status: Literal["queued", "running", "waiting", "done", "failed"]
    error: Optional[str] = None
    provider: Optional[AiProvider] = None
    updated_at: AwareDatetime
    answer: Optional[AiAnswer] = None


def _clean_reminders(value: list[int]) -> list[int]:
    cleaned = sorted({int(v) for v in value if 0 <= int(v) <= 60 * 24 * 30}, reverse=True)
    if len(cleaned) > 10:
        raise ValueError("больше десяти напоминаний на одну задачу — это шум, а не помощь")
    return cleaned


class SyncItemIn(BaseModel):
    """Запись так, как её видит устройство."""

    id: UUID
    title: str = Field(min_length=1, max_length=MAX_TITLE)
    body: str = Field(default="", max_length=MAX_BODY)
    deadline_at: Optional[AwareDatetime] = None
    status: Status = "planned"
    priority: Priority = "normal"
    reminders: list[int] = Field(default_factory=list)
    created_at: AwareDatetime
    completed_at: Optional[AwareDatetime] = None
    deleted_at: Optional[AwareDatetime] = None
    # Поля этапа 4. Пусто (None) — устройство о них не знает (старая версия
    # приложения): сервер оставляет их как есть. В базе (base) None значит
    # «пусто»: до этапа 4 этих полей не было ни у кого.
    category_ids: Optional[list[UUID]] = Field(default=None, max_length=MAX_ITEM_CATEGORIES)
    tags: Optional[list[str]] = Field(default=None, max_length=MAX_TAGS * 2)
    checklist: Optional[list[ChecklistEntry]] = Field(default=None, max_length=MAX_CHECKLIST)
    attachments: Optional[list[AttachmentMeta]] = Field(default=None, max_length=MAX_ATTACHMENTS)
    # Поля этапа 5. Повтор: поля нет вовсе — устройство о нём не знает (сервер
    # оставляет как есть), null — «не повторяется». История: нет поля — не знает.
    repeat: Optional[RepeatRule] = None
    history: Optional[list[HistoryEntry]] = Field(default=None, max_length=MAX_HISTORY_IN)
    # Поля этапа 6. Сумма: поля нет — устройство о суммах не знает (сервер
    # оставляет как есть), null — «без суммы». Как напоминать: нет поля — не знает.
    money: Optional[Money] = None
    alert: Optional[Alert] = None
    # Поле этапа 7. Запрос к ИИ: поля нет — устройство о нём не знает, null — запроса нет.
    ai: Optional[AiRequest] = None
    # Поле этапа 8. Сервер: поля нет — устройство о серверах не знает, null — это не сервер.
    server: Optional[ServerInfo] = None
    # Поле 0.10.0. Закреплена ли запись наверху списков — на всех устройствах. Поля нет —
    # устройство о закреплении не знает (сервер оставляет как есть), null — не закреплена.
    pinned: Optional[bool] = None

    @field_validator("reminders")
    @classmethod
    def clean_reminders(cls, value: list[int]) -> list[int]:
        return _clean_reminders(value)

    @field_validator("tags")
    @classmethod
    def clean_tags(cls, value: Optional[list[str]]) -> Optional[list[str]]:
        return None if value is None else _clean_tags(value)

    @field_validator("category_ids")
    @classmethod
    def unique_categories(cls, value: Optional[list[UUID]]) -> Optional[list[UUID]]:
        return None if value is None else list(dict.fromkeys(value))

    @field_validator("checklist")
    @classmethod
    def unique_checklist(cls, value: Optional[list[ChecklistEntry]]) -> Optional[list[ChecklistEntry]]:
        if value is None:
            return None
        ids = [entry.id for entry in value]
        if len(ids) != len(set(ids)):
            raise ValueError("повторяется id пункта чек-листа")
        return value

    @field_validator("attachments")
    @classmethod
    def unique_attachments(cls, value: Optional[list[AttachmentMeta]]) -> Optional[list[AttachmentMeta]]:
        if value is None:
            return None
        ids = [entry.id for entry in value]
        if len(ids) != len(set(ids)):
            raise ValueError("повторяется id вложения")
        return value


class SyncChange(BaseModel):
    """Правка записи с устройства.

    base — запись в том виде, в каком устройство получило её от сервера
    последний раз (по ней сервер понимает, что именно поменяло устройство);
    base_rev — её ревизия, 0 для записи, которой сервер ещё не видел.
    force — взять версию устройства целиком, без слияния. Телефон им не
    пользуется: «оставить эту» в конфликте он передаёт базой, равной нынешней
    версии сервера, а после сброса сервера выгружает данные обычными правками
    без базы — разошедшееся приходит человеку на выбор, а не затирается.
    """

    item: SyncItemIn
    base: Optional[SyncItemIn] = None
    base_rev: int = Field(default=0, ge=0)
    force: bool = False


class SyncDeletion(BaseModel):
    """Удаление навсегда (из корзины)."""

    id: UUID
    base_rev: int = Field(default=0, ge=0)
    force: bool = False


AckAction = Literal["shown", "done", "snooze", "open", "dismiss"]


class AckIn(BaseModel):
    """Реакция на звонок: по ней звонок гаснет на остальных устройствах."""

    item_id: UUID
    fire_at: AwareDatetime
    offset_min: int = Field(ge=0, le=60 * 24 * 30)
    action: AckAction
    snooze_until: Optional[AwareDatetime] = None
    acted_at: AwareDatetime


class AckBatch(BaseModel):
    acks: list[AckIn] = Field(default_factory=list, max_length=MAX_ACKS)


class SyncCategoryIn(BaseModel):
    """Категория так, как её видит устройство. Правки категорий не спорят:
    последняя доехавшая до сервера побеждает — их немного, и правит их один человек."""

    id: UUID
    name: str = Field(min_length=1, max_length=MAX_CATEGORY_NAME)
    color: str = Field(default="#2F5FC4", pattern=r"^#[0-9A-Fa-f]{6}$")
    position: int = Field(default=0, ge=0, le=10_000)

    @field_validator("name")
    @classmethod
    def clean_category_name(cls, value: str) -> str:
        return _clean_name(value)

    @field_validator("color")
    @classmethod
    def upper_color(cls, value: str) -> str:
        return value.upper()


class SyncCategoryOut(BaseModel):
    id: UUID
    name: str
    color: str
    position: int


CategoryOutcome = Literal["ok", "duplicate", "gone", "rejected"]


class CategoryResult(BaseModel):
    """Что стало с правкой категории.

    ok — принята; duplicate — категория с таким именем уже есть под другим id
    (category — она): устройство переводит свои записи на неё, а свою убирает;
    gone — удаление выполнено (или категории уже не было); rejected — правка
    некорректна (detail — почему).
    """

    id: UUID
    result: CategoryOutcome
    category: Optional[SyncCategoryOut] = None
    detail: Optional[str] = None


class QuietIn(BaseModel):
    """Тихие часы, изменённые на устройстве: они общие для всех устройств."""

    quiet_enabled: bool
    quiet_from: time
    quiet_to: time


class SyncRequest(BaseModel):
    # Отпечаток экземпляра сервера, с которым устройство синхронизировалось
    # раньше; пусто — первая синхронизация.
    instance_id: Optional[str] = Field(default=None, max_length=64)
    settings: Optional[QuietIn] = None
    cursor: Optional[str] = Field(default=None, max_length=100)
    changes: list[SyncChange] = Field(default_factory=list, max_length=MAX_CHANGES)
    deletions: list[SyncDeletion] = Field(default_factory=list, max_length=MAX_DELETIONS)
    acks: list[AckIn] = Field(default_factory=list, max_length=MAX_ACKS)
    limit: int = Field(default=200, ge=1, le=500)
    # Категории: версия списка, которую устройство уже видело (пусто — не видело
    # ни одной), и его правки. Правки категорий применяются раньше правок
    # записей: новая запись может ссылаться на только что созданную категорию.
    categories_tag: Optional[str] = Field(default=None, max_length=40)
    category_changes: list[SyncCategoryIn] = Field(default_factory=list, max_length=100)
    category_deletions: list[UUID] = Field(default_factory=list, max_length=100)


class SyncItemOut(BaseModel):
    id: UUID
    title: str
    body: str
    deadline_at: Optional[datetime]
    status: Status
    priority: Priority
    reminders: list[int]
    created_at: datetime
    updated_at: datetime
    completed_at: Optional[datetime]
    deleted_at: Optional[datetime]
    rev: int
    # Имя устройства, которое меняло запись последним, — для выбора версии в конфликте.
    updated_by: Optional[str] = None
    category_ids: list[UUID] = Field(default_factory=list)
    tags: list[str] = Field(default_factory=list)
    checklist: list[ChecklistEntry] = Field(default_factory=list)
    attachments: list[AttachmentOut] = Field(default_factory=list)
    repeat: Optional[RepeatRule] = None
    history: list[HistoryEntry] = Field(default_factory=list)
    money: Optional[Money] = None
    alert: Alert = "ring"
    ai: Optional[AiRequest] = None
    ai_result: Optional[AiResult] = None
    server: Optional[ServerInfo] = None
    pinned: bool = False


SyncOutcome = Literal["ok", "merged", "conflict", "gone", "rejected"]


class SyncResult(BaseModel):
    """Что стало с одной правкой устройства.

    ok — принята как есть; merged — слита с чужими правками, item — итог;
    conflict — не принята, item — версия сервера (пусто, если запись удалили
    навсегда на другом устройстве); gone — удаление навсегда выполнено;
    rejected — правка некорректна (detail — почему).
    """

    id: UUID
    result: SyncOutcome
    rev: Optional[int] = None
    item: Optional[SyncItemOut] = None
    detail: Optional[str] = None


class SyncSettings(BaseModel):
    """Общие для всех устройств настройки пользователя."""

    timezone: str
    quiet_enabled: bool
    quiet_from: time
    quiet_to: time


class SyncResponse(BaseModel):
    instance_id: str
    # true — устройство синхронизировалось с другим экземпляром базы: правки
    # не приняты, нужно выгрузить всё заново (без базы) и начать приём с нуля.
    reset: bool = False
    results: list[SyncResult] = Field(default_factory=list)
    deletion_results: list[SyncResult] = Field(default_factory=list)
    items: list[SyncItemOut] = Field(default_factory=list)
    deleted: list[UUID] = Field(default_factory=list)
    cursor: str
    more: bool = False
    settings: SyncSettings
    category_results: list[CategoryResult] = Field(default_factory=list)
    # Весь список категорий — только когда он поменялся с categories_tag
    # устройства; иначе пусто. Категория, которой нет в присланном списке, удалена.
    categories: Optional[list[SyncCategoryOut]] = None
    categories_tag: str = ""


class AckOut(BaseModel):
    action: AckAction
    acted_at: datetime
    snooze_until: Optional[datetime] = None
    device: Optional[str] = None


class AckState(BaseModel):
    """Состояние звонка с точки зрения сервера — его опрашивает звонящее устройство."""

    gone: bool = False
    status: Optional[Status] = None
    deleted: bool = False
    rev: Optional[int] = None
    acks: list[AckOut] = Field(default_factory=list)
