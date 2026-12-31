"""Add chore_completions.idempotency_key so a retried completion counts once.

Revision ID: 0006_chore_completion_key
Revises: 0005_chore_idempotency_key
Create Date: 2026-12-31
"""

from __future__ import annotations

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0006_chore_completion_key"
down_revision: str | None = "0005_chore_idempotency_key"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    # 0001 builds a new database from the current models, so the column is
    # already there on a fresh install.
    columns = {c["name"] for c in sa.inspect(op.get_bind()).get_columns("chore_completions")}
    if "idempotency_key" in columns:
        return

    op.add_column("chore_completions", sa.Column("idempotency_key", sa.String(128), nullable=True))
    op.create_index(
        "ix_chore_completions_idempotency_key", "chore_completions", ["idempotency_key"], unique=True
    )


def downgrade() -> None:
    op.drop_index("ix_chore_completions_idempotency_key", table_name="chore_completions")
    op.drop_column("chore_completions", "idempotency_key")
