"""Add chores.idempotency_key so a retried create does not make a second chore.

Revision ID: 0005_chore_idempotency_key
Revises: 0004_retro_security
Create Date: 2026-12-29
"""

from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0005_chore_idempotency_key"
down_revision: str | None = "0004_retro_security"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    # 0001 builds a new database from the current models, so the column is
    # already there on a fresh install.
    columns = {c["name"] for c in sa.inspect(op.get_bind()).get_columns("chores")}
    if "idempotency_key" in columns:
        return

    op.add_column("chores", sa.Column("idempotency_key", sa.String(128), nullable=True))
    op.create_index("ix_chores_idempotency_key", "chores", ["idempotency_key"], unique=True)


def downgrade() -> None:
    op.drop_index("ix_chores_idempotency_key", table_name="chores")
    op.drop_column("chores", "idempotency_key")
