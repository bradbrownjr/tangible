"""Queries must also work on the databases the other tests do not run on."""

from __future__ import annotations

from pathlib import Path

import sqlalchemy as sa
from sqlalchemy.dialects import mysql

import tangible
from tangible.models import Chore
from tangible.models.base import nulls_last


def test_empty_values_come_last_without_nulls_last() -> None:
    query = sa.select(Chore.id).order_by(*nulls_last(Chore.next_due_at))
    assert "NULLS" not in str(query.compile(dialect=mysql.dialect())).upper()

    db = sa.create_engine("sqlite://")
    numbers = sa.Table("numbers", sa.MetaData(), sa.Column("n", sa.Integer))
    numbers.create(db)
    with db.begin() as conn:
        conn.execute(numbers.insert(), [{"n": 2}, {"n": None}, {"n": 1}])
        rows = conn.scalars(sa.select(numbers.c.n).order_by(*nulls_last(numbers.c.n))).all()
    assert rows == [1, 2, None]


def test_no_query_uses_nulls_last_directly() -> None:
    """MySQL and MariaDB answer it with a syntax error."""
    source = Path(tangible.__file__).parent
    found = [p.name for p in source.rglob("*.py") if ".nullslast()" in p.read_text() and p.name != "base.py"]
    assert found == []
