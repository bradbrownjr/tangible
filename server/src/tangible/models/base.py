"""Common mixins and ID helpers."""

from __future__ import annotations

import secrets
import time
from datetime import UTC, datetime
from typing import Any

from sqlalchemy import ColumnElement, DateTime, String
from sqlalchemy.engine import Dialect
from sqlalchemy.orm import InstrumentedAttribute, Mapped, mapped_column
from sqlalchemy.types import TypeDecorator

# A small ULID-like 26-char Crockford base32 ID; sortable by time.
_CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"


def ulid_str() -> str:
    """Return a 26-char time-sortable identifier."""
    ts_ms = int(time.time() * 1000)
    rand = secrets.randbits(80)
    value = (ts_ms << 80) | rand
    out = []
    for _ in range(26):
        out.append(_CROCKFORD[value & 0x1F])
        value >>= 5
    return "".join(reversed(out))


def utcnow() -> datetime:
    return datetime.now(UTC)


def as_utc(dt: datetime | None) -> datetime | None:
    """Return ``dt`` in UTC. A naive value is taken to be UTC already."""
    if dt is None:
        return None
    if dt.tzinfo is None:
        return dt.replace(tzinfo=UTC)
    return dt.astimezone(UTC)


def nulls_last(column: InstrumentedAttribute[Any]) -> tuple[ColumnElement[Any], ...]:
    """Order by ``column`` with empty values last: ``order_by(*nulls_last(column))``.

    MySQL and MariaDB do not know ``NULLS LAST``, which SQLAlchemy's own
    ``nullslast()`` writes.
    """
    return column.is_(None), column.asc()


def completion_time(done_at: datetime | None) -> datetime:
    """When something was done: ``done_at`` from the client, but never in the future."""
    now = utcnow()
    return min(as_utc(done_at) or now, now)


class UtcDateTime(TypeDecorator[datetime]):
    """A date and time that is stored as UTC and always read back as UTC.

    SQLite and MySQL store no time zone: they drop the offset without
    converting the value, and return it naive.
    """

    impl = DateTime(timezone=True)
    cache_ok = True

    def process_bind_param(self, value: datetime | None, dialect: Dialect) -> datetime | None:
        return as_utc(value)

    def process_result_value(self, value: datetime | None, dialect: Dialect) -> datetime | None:
        return as_utc(value)


class ULIDPrimaryKey:
    """Mixin providing a 26-char string primary key."""

    id: Mapped[str] = mapped_column(String(26), primary_key=True, default=ulid_str)


class TimestampMixin:
    """Mixin adding ``created_at`` / ``updated_at`` columns."""

    created_at: Mapped[datetime] = mapped_column(
        UtcDateTime, default=utcnow, nullable=False
    )
    updated_at: Mapped[datetime] = mapped_column(
        UtcDateTime, default=utcnow, onupdate=utcnow, nullable=False
    )
