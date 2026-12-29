"""Pending invitation to join a collection."""

from __future__ import annotations

from datetime import datetime
from typing import TYPE_CHECKING

from sqlalchemy import ForeignKey, String
from sqlalchemy.orm import Mapped, mapped_column, relationship

from tangible.db import Base
from tangible.models.base import TimestampMixin, ULIDPrimaryKey, UtcDateTime

if TYPE_CHECKING:
    from tangible.models.collection import Collection
    from tangible.models.user import User


class Invitation(ULIDPrimaryKey, TimestampMixin, Base):
    __tablename__ = "invitations"

    collection_id: Mapped[str] = mapped_column(
        String(26),
        ForeignKey("collections.id", ondelete="CASCADE"),
        nullable=False,
        index=True,
    )
    role: Mapped[str] = mapped_column(String(16), nullable=False)
    token_hash: Mapped[str] = mapped_column(
        String(64), unique=True, nullable=False, index=True
    )
    email: Mapped[str | None] = mapped_column(String(255), nullable=True)
    expires_at: Mapped[datetime | None] = mapped_column(
        UtcDateTime, nullable=True
    )
    accepted_at: Mapped[datetime | None] = mapped_column(
        UtcDateTime, nullable=True
    )
    created_by: Mapped[str] = mapped_column(
        String(26),
        ForeignKey("users.id", ondelete="CASCADE"),
        nullable=False,
        index=True,
    )

    collection: Mapped[Collection] = relationship()
    inviter: Mapped[User] = relationship()
