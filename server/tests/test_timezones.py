"""Dates keep their time zone, whatever the database."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta, timezone

from sqlalchemy import create_engine, select
from sqlalchemy.orm import Session

from tangible.db import Base
from tangible.models import User


def _collection(client) -> str:
    r = client.post(
        "/api/auth/register",
        json={"username": "alice", "password": "hunter22-secure", "email": "alice@x.io"},
    )
    assert r.status_code == 201, r.text
    client.post("/api/auth/login", json={"username": "alice", "password": "hunter22-secure"})
    r = client.post("/api/collections", json={"name": "Home"})
    assert r.status_code == 201, r.text
    return r.json()["id"]


def _utc(value: str) -> datetime:
    parsed = datetime.fromisoformat(value)
    assert parsed.tzinfo is not None, f"{value} has no time zone"
    return parsed.astimezone(UTC)


def test_timestamps_are_sent_with_a_time_zone(client):
    collection_id = _collection(client)
    created = client.get(f"/api/collections/{collection_id}").json()["created_at"]
    assert abs(datetime.now(UTC) - _utc(created)) < timedelta(minutes=1)


def test_offset_sent_by_a_client_is_kept(client):
    collection_id = _collection(client)
    body = {"title": "Bins", "due_at": "2026-12-29T19:30:00-05:00"}
    task = client.post(f"/api/collections/{collection_id}/tasks", json=body).json()
    assert _utc(task["due_at"]) == datetime(2026, 12, 30, 0, 30, tzinfo=UTC)


def test_plain_date_stays_on_its_day(client):
    collection_id = _collection(client)
    body = {"name": "Dust", "interval_days": 7, "next_due_at": "2026-12-30"}
    chore = client.post(f"/api/collections/{collection_id}/chores", json=body).json()
    # The web and Android apps read midnight UTC as a date without a time.
    assert chore["next_due_at"] == "2026-12-30T00:00:00Z"


def test_column_stores_utc_and_filters_across_offsets(tmp_path):
    engine = create_engine(f"sqlite:///{tmp_path / 'tz.db'}")
    Base.metadata.create_all(engine)
    eastern = timezone(timedelta(hours=-5))
    login = datetime(2026, 12, 29, 19, 30, tzinfo=eastern)
    with Session(engine) as db:
        db.add(User(username="alice", last_login_at=login))
        db.commit()
        user = db.scalars(select(User).where(User.last_login_at <= login)).one()
        assert user.last_login_at == login
        assert user.last_login_at.utcoffset() == timedelta(0)
        earlier = login - timedelta(minutes=1)
        assert not db.scalars(select(User).where(User.last_login_at <= earlier)).all()
