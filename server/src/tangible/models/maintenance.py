"""Maintenance task, completion history, and chores models."""

from __future__ import annotations

from datetime import datetime
from decimal import Decimal
from typing import TYPE_CHECKING

from sqlalchemy import ForeignKey, Integer, Numeric, String, Text
from sqlalchemy.orm import Mapped, mapped_column, relationship

from tangible.db import Base
from tangible.models.base import TimestampMixin, ULIDPrimaryKey, UtcDateTime

if TYPE_CHECKING:
    from tangible.models.collection import Collection
    from tangible.models.item import Item
    from tangible.models.user import User


class MaintenanceTask(ULIDPrimaryKey, TimestampMixin, Base):
    __tablename__ = "maintenance_tasks"

    item_id: Mapped[str] = mapped_column(
        String(26),
        ForeignKey("items.id", ondelete="CASCADE"),
        nullable=False,
        index=True,
    )
    name: Mapped[str] = mapped_column(String(128), nullable=False)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    interval_days: Mapped[int | None] = mapped_column(Integer, nullable=True)
    last_completed_at: Mapped[datetime | None] = mapped_column(
        UtcDateTime, nullable=True
    )
    next_due_at: Mapped[datetime | None] = mapped_column(
        UtcDateTime, nullable=True, index=True
    )

    item: Mapped[Item] = relationship()
    completions: Mapped[list[MaintenanceCompletion]] = relationship(
        back_populates="task", cascade="all, delete-orphan"
    )


class MaintenanceCompletion(ULIDPrimaryKey, Base):
    """Immutable record of one maintenance task completion."""

    __tablename__ = "maintenance_completions"

    task_id: Mapped[str] = mapped_column(
        String(26),
        ForeignKey("maintenance_tasks.id", ondelete="CASCADE"),
        nullable=False,
        index=True,
    )
    completed_at: Mapped[datetime] = mapped_column(
        UtcDateTime, nullable=False, index=True
    )
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    cost: Mapped[Decimal | None] = mapped_column(Numeric(14, 4), nullable=True)
    currency: Mapped[str | None] = mapped_column(String(3), nullable=True)
    technician: Mapped[str | None] = mapped_column(String(128), nullable=True)
    odometer_reading: Mapped[Decimal | None] = mapped_column(Numeric(14, 2), nullable=True)
    hours_reading: Mapped[Decimal | None] = mapped_column(Numeric(10, 2), nullable=True)
    completed_by_user_id: Mapped[str | None] = mapped_column(
        String(26), ForeignKey("users.id", ondelete="SET NULL"), nullable=True
    )

    task: Mapped[MaintenanceTask] = relationship(back_populates="completions")


class Chore(ULIDPrimaryKey, TimestampMixin, Base):
    """A recurring household task not tied to a specific item."""

    __tablename__ = "chores"

    collection_id: Mapped[str | None] = mapped_column(
        String(26),
        ForeignKey("collections.id", ondelete="SET NULL"),
        nullable=True,
        index=True,
    )
    owner_user_id: Mapped[str | None] = mapped_column(
        String(26),
        ForeignKey("users.id", ondelete="SET NULL"),
        nullable=True,
        index=True,
    )
    name: Mapped[str] = mapped_column(String(128), nullable=False)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    interval_days: Mapped[int | None] = mapped_column(Integer, nullable=True)
    last_completed_at: Mapped[datetime | None] = mapped_column(
        UtcDateTime, nullable=True
    )
    next_due_at: Mapped[datetime | None] = mapped_column(
        UtcDateTime, nullable=True, index=True
    )

    # Opaque key supplied by the client (the Android offline queue) so a retry
    # after a lost response does not create the chore twice.
    idempotency_key: Mapped[str | None] = mapped_column(
        String(128), nullable=True, unique=True, index=True
    )

    collection: Mapped[Collection | None] = relationship()
    owner: Mapped[User | None] = relationship(foreign_keys=[owner_user_id])
    completions: Mapped[list[ChoreCompletion]] = relationship(
        back_populates="chore", cascade="all, delete-orphan"
    )


class ChoreCompletion(ULIDPrimaryKey, Base):
    """Immutable record of one chore completion."""

    __tablename__ = "chore_completions"

    chore_id: Mapped[str] = mapped_column(
        String(26),
        ForeignKey("chores.id", ondelete="CASCADE"),
        nullable=False,
        index=True,
    )
    completed_at: Mapped[datetime] = mapped_column(
        UtcDateTime, nullable=False, index=True
    )
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    cost: Mapped[Decimal | None] = mapped_column(Numeric(14, 4), nullable=True)
    currency: Mapped[str | None] = mapped_column(String(3), nullable=True)
    technician: Mapped[str | None] = mapped_column(String(128), nullable=True)
    completed_by_user_id: Mapped[str | None] = mapped_column(
        String(26), ForeignKey("users.id", ondelete="SET NULL"), nullable=True
    )

    # Same purpose as Chore.idempotency_key: a retry must not count twice.
    idempotency_key: Mapped[str | None] = mapped_column(
        String(128), nullable=True, unique=True, index=True
    )

    chore: Mapped[Chore] = relationship(back_populates="completions")


class StandaloneTask(ULIDPrimaryKey, TimestampMixin, Base):
    """A one-off task not tied to any specific item, scoped to a collection."""

    __tablename__ = "standalone_tasks"

    collection_id: Mapped[str] = mapped_column(
        String(26),
        ForeignKey("collections.id", ondelete="CASCADE"),
        nullable=False,
        index=True,
    )
    item_id: Mapped[str | None] = mapped_column(
        String(26),
        ForeignKey("items.id", ondelete="SET NULL"),
        nullable=True,
        index=True,
    )
    title: Mapped[str] = mapped_column(String(128), nullable=False)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    due_at: Mapped[datetime | None] = mapped_column(
        UtcDateTime, nullable=True, index=True
    )
    completed_at: Mapped[datetime | None] = mapped_column(
        UtcDateTime, nullable=True, index=True
    )
    completed_by_user_id: Mapped[str | None] = mapped_column(
        String(26), ForeignKey("users.id", ondelete="SET NULL"), nullable=True
    )
    created_by_user_id: Mapped[str | None] = mapped_column(
        String(26), ForeignKey("users.id", ondelete="SET NULL"), nullable=True
    )
    assigned_to_user_id: Mapped[str | None] = mapped_column(
        String(26), ForeignKey("users.id", ondelete="SET NULL"), nullable=True
    )

    collection: Mapped[Collection] = relationship()
    item: Mapped[Item | None] = relationship(foreign_keys="[StandaloneTask.item_id]")


class MaintenanceTaskConsumable(Base):
    """Links a maintenance task to an item it depletes when completed."""

    __tablename__ = "maintenance_task_consumables"

    task_id: Mapped[str] = mapped_column(
        String(26),
        ForeignKey("maintenance_tasks.id", ondelete="CASCADE"),
        primary_key=True,
    )
    item_id: Mapped[str] = mapped_column(
        String(26),
        ForeignKey("items.id", ondelete="CASCADE"),
        primary_key=True,
    )
    depletion_quantity: Mapped[int] = mapped_column(Integer, default=1, nullable=False)
