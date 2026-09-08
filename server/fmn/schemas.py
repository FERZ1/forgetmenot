"""Формы запросов и ответов API."""

from __future__ import annotations

from datetime import datetime, time
from typing import Literal, Optional
from uuid import UUID

from pydantic import BaseModel, Field, field_validator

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


class HealthOut(BaseModel):
    status: Literal["ok", "degraded"]
    database: bool
    version: str
    time: datetime
