"""Формы запросов и ответов API."""

from __future__ import annotations

from datetime import datetime, time
from typing import Literal, Optional
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, Field, field_validator

Status = Literal["planned", "active", "done", "cancelled"]
Priority = Literal["low", "normal", "high", "critical"]
Platform = Literal["android", "windows", "other"]

MAX_TITLE = 500
MAX_BODY = 100_000
MAX_TAG = 64


class LoginRequest(BaseModel):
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
        cleaned: list[str] = []
        for tag in value:
            tag = tag.strip()
            if not tag:
                continue
            if len(tag) > MAX_TAG:
                raise ValueError(f"тег длиннее {MAX_TAG} символов")
            if tag not in cleaned:
                cleaned.append(tag)
        return cleaned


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

    @field_validator("reminders")
    @classmethod
    def clean_reminders(cls, value: list[int]) -> list[int]:
        return _clean_reminders(value)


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
