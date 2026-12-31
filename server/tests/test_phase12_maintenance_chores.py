"""Phase 12 — completion history and chores tests."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta, timezone

import pytest


def _register(client, username, password="hunter22-secure"):
    r = client.post(
        "/api/auth/register",
        json={"username": username, "password": password, "email": f"{username}@x.io"},
    )
    assert r.status_code == 201, r.text


def _login(client, username, password="hunter22-secure"):
    r = client.post("/api/auth/login", json={"username": username, "password": password})
    assert r.status_code == 200, r.text


def _setup(client, owner="alice"):
    _register(client, owner)
    _login(client, owner)
    cid = client.post("/api/collections", json={"name": "Home"}).json()["id"]
    return cid


def test_maintenance_completion_history(client) -> None:
    """complete_task records completion history with notes/cost and is paginated."""
    cid = _setup(client, "mechanic")
    iid = client.post(
        "/api/items", json={"collection_id": cid, "category": "movies.dvd", "title": "Generator"}
    ).json()["id"]
    tid = client.post(
        f"/api/items/{iid}/maintenance",
        json={"name": "Oil change", "interval_days": 90},
    ).json()["id"]

    # Complete twice with different metadata.
    r1 = client.post(
        f"/api/maintenance/{tid}/complete",
        json={"notes": "Used Mobil 1", "cost": "12.50", "currency": "USD", "technician": "self"},
    )
    assert r1.status_code == 200

    r2 = client.post(
        f"/api/maintenance/{tid}/complete",
        json={"notes": "Quick change", "odometer_reading": "1500.0", "hours_reading": "42.5"},
    )
    assert r2.status_code == 200

    # History should have 2 entries, newest first.
    h = client.get(f"/api/maintenance/{tid}/history").json()
    assert len(h) == 2
    assert h[0]["notes"] == "Quick change"
    assert h[0]["hours_reading"] == "42.50"
    assert h[1]["notes"] == "Used Mobil 1"
    assert h[1]["cost"] == "12.5000"

    # CSV export.
    r_csv = client.get(f"/api/maintenance/{tid}/history?format=csv")
    assert r_csv.status_code == 200
    assert "text/csv" in r_csv.headers["content-type"]
    assert "Oil change" not in r_csv.text  # CSV has no task name
    assert "Quick change" in r_csv.text

    # Pagination.
    h_page = client.get(f"/api/maintenance/{tid}/history?limit=1&skip=1").json()
    assert len(h_page) == 1
    assert h_page[0]["notes"] == "Used Mobil 1"


def test_chore_lifecycle(client) -> None:
    """Full chore CRUD, complete with history, and appearance in alerts."""
    cid = _setup(client, "homeowner")

    # Create
    r = client.post(
        f"/api/collections/{cid}/chores",
        json={"name": "Clean gutters", "interval_days": 180, "notes": "Spring + fall"},
    )
    assert r.status_code == 201, r.text
    chore = r.json()
    assert chore["name"] == "Clean gutters"
    assert chore["next_due_at"] is not None  # auto-computed from now + 180d

    cid2 = chore["id"]

    # List
    chores = client.get(f"/api/collections/{cid}/chores").json()
    assert any(c["id"] == cid2 for c in chores)

    # Get
    assert client.get(f"/api/chores/{cid2}").json()["name"] == "Clean gutters"

    # Patch
    r = client.patch(f"/api/chores/{cid2}", json={"notes": "Use ladder"})
    assert r.status_code == 200
    assert r.json()["notes"] == "Use ladder"

    # Not due for 180 days, so it cannot be completed yet
    r = client.post(f"/api/chores/{cid2}/complete")
    assert r.status_code == 409
    assert "Not due until" in r.json()["detail"]
    assert client.get(f"/api/chores/{cid2}/history").json() == []

    # Once it is due, complete with metadata
    overdue = (datetime.now(UTC) - timedelta(days=1)).isoformat()
    r = client.patch(f"/api/chores/{cid2}", json={"next_due_at": overdue})
    assert r.status_code == 200
    r = client.post(
        f"/api/chores/{cid2}/complete",
        json={"notes": "Done, replaced section A", "cost": "35.00", "currency": "USD"},
    )
    assert r.status_code == 200
    completed = r.json()
    assert completed["last_completed_at"] is not None
    assert completed["next_due_at"] is not None  # reset from now + 180d

    # History
    h = client.get(f"/api/chores/{cid2}/history").json()
    assert len(h) == 1
    assert h[0]["notes"] == "Done, replaced section A"
    assert h[0]["cost"] == "35.0000"

    # CSV history
    r_csv = client.get(f"/api/chores/{cid2}/history?format=csv")
    assert r_csv.status_code == 200
    assert "text/csv" in r_csv.headers["content-type"]

    # Delete
    r = client.delete(f"/api/chores/{cid2}")
    assert r.status_code == 204
    assert client.get(f"/api/chores/{cid2}").status_code == 404


def test_chore_in_alerts(client) -> None:
    """Overdue chores appear in GET /alerts."""
    cid = _setup(client, "alertuser")

    from datetime import UTC, datetime, timedelta

    past = (datetime.now(UTC) - timedelta(days=3)).isoformat()
    r = client.post(
        f"/api/collections/{cid}/chores",
        json={"name": "Test smoke detectors", "next_due_at": past},
    )
    assert r.status_code == 201
    chore_id = r.json()["id"]

    alerts = client.get("/api/alerts?within_days=30").json()
    chore_alerts = [a for a in alerts if a["kind"] == "chore_due"]
    assert any(a["id"] == f"chore-{chore_id}" for a in chore_alerts)
    matching = next(a for a in chore_alerts if a["id"] == f"chore-{chore_id}")
    assert matching["severity"] == "critical"  # past due


def test_chore_that_no_longer_repeats_has_no_alert(client) -> None:
    """It is off the list of chores, so nobody could complete it."""
    cid = _setup(client, "stopper")
    chore = _new_chore(client, cid, interval_days=7, next_due_at=_ago(days=1).isoformat())
    client.post(f"/api/chores/{chore['id']}/complete", headers={"Idempotency-Key": ""})
    alerts = client.get("/api/alerts?within_days=30").json()
    assert [a["id"] for a in alerts] == [f"chore-{chore['id']}"]
    client.patch(f"/api/chores/{chore['id']}", json={"interval_days": None})
    assert client.get(f"/api/collections/{cid}/chores").json() == []
    assert client.get("/api/alerts?within_days=30").json() == []

    # An empty key is no key.
    other = _new_chore(client, cid)
    r = client.post(f"/api/chores/{other['id']}/complete", headers={"Idempotency-Key": ""})
    assert r.status_code == 200, r.text


def test_chore_viewer_cannot_write(client) -> None:
    """Viewer can read chores but not create/complete/delete."""
    cid = _setup(client, "choreowner")
    _register(client, "choreview", "hunter22-secure")

    r = client.post(
        f"/api/collections/{cid}/chores",
        json={"name": "Mow lawn", "interval_days": 14},
    )
    assert r.status_code == 201
    chore_id = r.json()["id"]

    # Invite viewer.
    r = client.post(
        f"/api/collections/{cid}/members",
        json={"user_identifier": "choreview", "role": "viewer"},
    )
    assert r.status_code in (200, 201)

    _login(client, "choreview")

    assert client.get(f"/api/collections/{cid}/chores").status_code == 200
    assert client.get(f"/api/chores/{chore_id}").status_code == 200
    assert client.post(f"/api/chores/{chore_id}/complete").status_code == 403
    assert client.delete(f"/api/chores/{chore_id}").status_code == 403


def test_quick_chore(client) -> None:
    """POST /items/{id}/quick-chore finds-or-creates a chore and completes it."""
    cid = _setup(client, "quickuser")
    iid = client.post(
        "/api/items",
        json={"collection_id": cid, "category": "home_equipment.generator", "title": "Honda Generator"},
    ).json()["id"]

    # First call creates the chore and completes it.
    r = client.post(
        f"/api/items/{iid}/quick-chore",
        json={"chore_name": "Honda Generator — run log", "interval_days": 30},
    )
    assert r.status_code == 200
    data = r.json()
    assert data["name"] == "Honda Generator — run log"
    assert data["last_completed_at"] is not None
    assert data["next_due_at"] is not None
    chore_id = data["id"]

    # Second call reuses the same chore and adds another completion.
    r2 = client.post(
        f"/api/items/{iid}/quick-chore",
        json={"chore_name": "Honda Generator — run log", "interval_days": 30, "notes": "ran 20 min"},
    )
    assert r2.status_code == 200
    assert r2.json()["id"] == chore_id  # same chore

    history = client.get(f"/api/chores/{chore_id}/history").json()
    assert len(history) == 2

    # Viewer cannot use quick-chore.
    _register(client, "quickview", "hunter22-secure")
    client.post(
        f"/api/collections/{cid}/members",
        json={"user_identifier": "quickview", "role": "viewer"},
    )
    _login(client, "quickview")
    assert client.post(
        f"/api/items/{iid}/quick-chore",
        json={"chore_name": "Honda Generator — run log"},
    ).status_code == 403


def test_chore_create_replay_does_not_duplicate(client) -> None:
    """The Android offline queue sends the same key again when it got no answer."""
    cid = _setup(client, "replayer")
    for url in ("/api/chores", f"/api/collections/{cid}/chores"):
        headers = {"Idempotency-Key": f"key-{url}"}
        first = client.post(url, json={"name": "Clean gutters"}, headers=headers)
        again = client.post(url, json={"name": "Clean gutters"}, headers=headers)
        assert first.status_code == again.status_code == 201, again.text
        assert first.json()["id"] == again.json()["id"]
        assert len(client.get(url).json()) == 1

        # Without a key, two chores with the same name are still allowed.
        client.post(url, json={"name": "Clean gutters"})
        client.post(url, json={"name": "Clean gutters"})
        assert len(client.get(url).json()) == 3

    # One key cannot stand for chores in two different places.
    r = client.post(
        "/api/chores",
        json={"name": "Other"},
        headers={"Idempotency-Key": f"key-/api/collections/{cid}/chores"},
    )
    assert r.status_code == 409


def test_chore_replay_key_does_not_expose_another_users_chore(client) -> None:
    _setup(client, "first")
    headers = {"Idempotency-Key": "shared"}
    client.post("/api/chores", json={"name": "Private"}, headers=headers)
    client.cookies.clear()
    _register(client, "second")
    _login(client, "second")
    r = client.post("/api/chores", json={"name": "Mine"}, headers=headers)
    assert r.status_code == 403
    assert "Private" not in r.text


def _ago(**kwargs) -> datetime:
    return datetime.now(UTC) - timedelta(**kwargs)


def _new_chore(client, cid, **fields) -> dict:
    r = client.post(f"/api/collections/{cid}/chores", json={"name": "Water plants", **fields})
    assert r.status_code == 201, r.text
    return r.json()


def _when(iso: str) -> datetime:
    return datetime.fromisoformat(iso)


def test_chore_completed_offline_counts_from_when_it_was_done(client) -> None:
    cid = _setup(client, "gardener")
    chore = _new_chore(client, cid, interval_days=7, next_due_at=_ago(days=3).isoformat())
    # An offset other than UTC must not shift it.
    done = _ago(days=2).astimezone(timezone(timedelta(hours=-5)))

    r = client.post(f"/api/chores/{chore['id']}/complete", json={"completed_at": done.isoformat()})

    assert r.status_code == 200, r.text
    assert _when(r.json()["last_completed_at"]) == done
    assert _when(r.json()["next_due_at"]) == done + timedelta(days=7)
    history = client.get(f"/api/chores/{chore['id']}/history").json()
    assert [_when(h["completed_at"]) for h in history] == [done]


def test_completion_time_is_never_in_the_future(client) -> None:
    """The clock of a phone can be wrong."""
    cid = _setup(client, "fastclock")
    later = (datetime.now(UTC) + timedelta(days=400)).isoformat()
    chore = _new_chore(client, cid, interval_days=7, next_due_at=_ago(days=1).isoformat())
    done = client.post(f"/api/chores/{chore['id']}/complete", json={"completed_at": later}).json()
    assert _when(done["last_completed_at"]) <= datetime.now(UTC)

    task = client.post(f"/api/collections/{cid}/tasks", json={"title": "Fix tap"}).json()
    done = client.post(f"/api/tasks/{task['id']}/complete", json={"completed_at": later}).json()
    assert _when(done["completed_at"]) <= datetime.now(UTC)


def test_chore_completion_replay_counts_once(client) -> None:
    """The Android offline queue sends the same key again when it got no answer."""
    cid = _setup(client, "sweeper")
    for interval in (None, 1):
        # Two days ago, so that a second completion would be due and be accepted.
        chore = _new_chore(client, cid, interval_days=interval, next_due_at=_ago(days=5).isoformat())
        url = f"/api/chores/{chore['id']}/complete"
        body = {"completed_at": _ago(days=2).isoformat(), "notes": "done"}
        headers = {"Idempotency-Key": f"key-{interval}"}
        first = client.post(url, json=body, headers=headers)
        again = client.post(url, json=body, headers=headers)
        assert first.status_code == again.status_code == 200, again.text
        assert first.json() == again.json()
        assert len(client.get(f"/api/chores/{chore['id']}/history").json()) == 1

    other = _new_chore(client, cid)
    r = client.post(f"/api/chores/{other['id']}/complete", headers={"Idempotency-Key": "key-1"})
    assert r.status_code == 409


def test_chore_completion_replay_needs_access(client) -> None:
    cid = _setup(client, "choreboss")
    chore = _new_chore(client, cid)
    headers = {"Idempotency-Key": "boss"}
    client.post(f"/api/chores/{chore['id']}/complete", headers=headers)
    client.cookies.clear()
    _register(client, "stranger")
    _login(client, "stranger")
    r = client.post(f"/api/chores/{chore['id']}/complete", headers=headers)
    assert r.status_code == 403


def _complete_meanwhile(client, monkeypatch, module, url, **kwargs) -> None:
    """Let another request complete it while the next one is halfway."""
    from tangible.models.base import completion_time

    def interrupted(done_at):
        monkeypatch.setattr(module, "completion_time", completion_time)
        assert client.post(url, **kwargs).status_code == 200
        return completion_time(done_at)

    monkeypatch.setattr(module, "completion_time", interrupted)


@pytest.mark.parametrize("interval", [None, 7])
def test_chore_completed_twice_at_the_same_moment(client, monkeypatch, interval) -> None:
    from tangible.api import chores

    cid = _setup(client, "racer")
    chore = _new_chore(client, cid, interval_days=interval, next_due_at=_ago(days=1).isoformat())
    url = f"/api/chores/{chore['id']}/complete"
    _complete_meanwhile(client, monkeypatch, chores, url)
    assert client.post(url).status_code == 409
    assert len(client.get(f"/api/chores/{chore['id']}/history").json()) == 1

    # The same completion twice is not a conflict.
    chore = _new_chore(client, cid, interval_days=interval, next_due_at=_ago(days=1).isoformat())
    url = f"/api/chores/{chore['id']}/complete"
    headers = {"Idempotency-Key": "twice"}
    _complete_meanwhile(client, monkeypatch, chores, url, headers=headers)
    assert client.post(url, headers=headers).status_code == 200
    assert len(client.get(f"/api/chores/{chore['id']}/history").json()) == 1


def test_task_completed_twice_at_the_same_moment(client, monkeypatch) -> None:
    from tangible.api import tasks

    cid = _setup(client, "racer")
    task = client.post(f"/api/collections/{cid}/tasks", json={"title": "Fix tap"}).json()
    url = f"/api/tasks/{task['id']}/complete"
    first = _ago(hours=5).isoformat()
    _complete_meanwhile(client, monkeypatch, tasks, url, json={"completed_at": first})
    assert client.post(url).status_code == 409
    assert _when(client.get(f"/api/tasks/{task['id']}").json()["completed_at"]) == _when(first)


def test_late_completion_does_not_undo_a_newer_one(client) -> None:
    """Somebody else did the chore while the phone was offline."""
    cid = _setup(client, "couple")
    chore = _new_chore(client, cid, interval_days=1, next_due_at=_ago(days=9).isoformat())
    url = f"/api/chores/{chore['id']}/complete"
    newer = client.post(url, json={"completed_at": _ago(days=3).isoformat()}).json()

    r = client.post(url, json={"completed_at": _ago(days=5).isoformat()})
    assert r.status_code == 409

    # Also when the chore was made due again in between.
    client.patch(f"/api/chores/{chore['id']}", json={"next_due_at": _ago(days=8).isoformat()})
    r = client.post(url, json={"completed_at": _ago(days=5).isoformat()})
    assert r.status_code == 409
    now = client.get(f"/api/chores/{chore['id']}").json()
    assert now["last_completed_at"] == newer["last_completed_at"]


def test_two_completions_made_offline_both_count(client) -> None:
    cid = _setup(client, "daily")
    chore = _new_chore(client, cid, interval_days=1, next_due_at=_ago(days=4).isoformat())
    for days in (3, 1):
        r = client.post(
            f"/api/chores/{chore['id']}/complete",
            json={"completed_at": _ago(days=days).isoformat()},
        )
        assert r.status_code == 200, r.text
    assert len(client.get(f"/api/chores/{chore['id']}/history").json()) == 2


def test_task_completed_offline_keeps_its_time(client) -> None:
    cid = _setup(client, "tasker")
    task = client.post(f"/api/collections/{cid}/tasks", json={"title": "Fix tap"}).json()
    url = f"/api/tasks/{task['id']}/complete"
    done = _ago(hours=6)
    r = client.post(url, json={"completed_at": done.isoformat()})
    assert r.status_code == 200, r.text
    assert _when(r.json()["completed_at"]) == done
    # The Android queue relies on this one: a repeat means the task is completed.
    assert client.post(url, json={"completed_at": done.isoformat()}).status_code == 409

    # Without a body, as the web app and older Android versions send it.
    other = client.post(f"/api/collections/{cid}/tasks", json={"title": "Paint"}).json()
    r = client.post(f"/api/tasks/{other['id']}/complete")
    assert datetime.now(UTC) - _when(r.json()["completed_at"]) < timedelta(minutes=1)


@pytest.mark.parametrize(
    ("revision", "table"),
    [
        ("0005_chore_idempotency_key", "chores"),
        ("0006_chore_completion_key", "chore_completions"),
    ],
)
def test_idempotency_migration_upgrades_an_existing_database(tmp_path, revision, table) -> None:
    """The migration adds the column to an older database and keeps its rows."""
    import sqlalchemy as sa
    from alembic.migration import MigrationContext
    from alembic.operations import Operations
    from alembic.script import ScriptDirectory

    from tangible.bootstrap import _find_alembic_dir

    script = ScriptDirectory(str(_find_alembic_dir()))
    module = script.get_revision(revision).module
    engine = sa.create_engine(f"sqlite:///{tmp_path / 'old.db'}")
    with engine.begin() as conn:
        conn.execute(sa.text(f"CREATE TABLE {table} (id VARCHAR(26) PRIMARY KEY, notes TEXT)"))
        conn.execute(sa.text(f"INSERT INTO {table} VALUES ('1', 'Old row')"))
        with Operations.context(MigrationContext.configure(conn)):
            module.upgrade()
            module.upgrade()  # a second run must be harmless
        rows = conn.execute(sa.text(f"SELECT notes, idempotency_key FROM {table}")).all()
        indexes = sa.inspect(conn).get_indexes(table)
    assert rows == [("Old row", None)]
    assert [(i["name"], bool(i["unique"])) for i in indexes] == [
        (f"ix_{table}_idempotency_key", True)
    ]
