"""Loan model."""

from __future__ import annotations

from datetime import datetime
from typing import TYPE_CHECKING

from sqlalchemy import ForeignKey, String
from sqlalchemy.orm import Mapped, mapped_column, relationship

from tangible.db import Base
from tangible.models.base import TimestampMixin, ULIDPrimaryKey, UtcDateTime

if TYPE_CHECKING:
    from tangible.models.item import Item


class Loan(ULIDPrimaryKey, TimestampMixin, Base):
    __tablename__ = "loans"

    item_id: Mapped[str] = mapped_column(
        String(26), ForeignKey("items.id", ondelete="CASCADE"), nullable=False, index=True
    )
    contact_id: Mapped[str] = mapped_column(
        String(26), ForeignKey("contacts.id", ondelete="RESTRICT"), nullable=False, index=True
    )
    loaned_at: Mapped[datetime] = mapped_column(UtcDateTime, nullable=False)
    due_at: Mapped[datetime | None] = mapped_column(UtcDateTime, nullable=True)
    returned_at: Mapped[datetime | None] = mapped_column(UtcDateTime, nullable=True)
    notes: Mapped[str | None] = mapped_column(String(2048), nullable=True)

    item: Mapped[Item] = relationship(back_populates="loans")
