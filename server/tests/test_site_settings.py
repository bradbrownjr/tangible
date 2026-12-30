"""Values saved on the admin page take effect, and bad ones are refused."""

from __future__ import annotations

import httpx
import pytest
from sqlalchemy.orm import Session as DBSession

from tangible.db import get_engine
from tangible.models.app_setting import AppSetting
from tangible.services.site_settings import MANAGED_SETTINGS, effective_settings

_PASSWORD = "hunter22-secure"
_SETTINGS = "/api/admin/system/settings"


@pytest.fixture()
def admin(client):
    client.post(
        "/api/auth/register",
        json={"username": "alice", "password": _PASSWORD, "email": "alice@example.com"},
    )
    client.post("/api/auth/login", json={"username": "alice", "password": _PASSWORD})
    return client


def _save(client, **values: str | None) -> httpx.Response:
    return client.put(_SETTINGS, json={"updates": values})


def _register(client, username: str, password: str = _PASSWORD) -> httpx.Response:
    return client.post("/api/auth/register", json={"username": username, "password": password})


def test_sign_ups_are_closed_by_default(monkeypatch) -> None:
    from tangible.config import Settings

    monkeypatch.delenv("TANGIBLE_REGISTRATION_ENABLED", raising=False)
    assert Settings().registration_enabled is False


def test_closing_sign_ups_on_the_admin_page(admin) -> None:
    assert _save(admin, registration_enabled="false").status_code == 200
    assert admin.get("/api/config/public").json()["registration_enabled"] is False
    assert _register(admin, "bob").status_code == 403
    # Clearing it goes back to the environment, which allows sign-ups here.
    assert _save(admin, registration_enabled=None).status_code == 200
    assert _register(admin, "bob").status_code == 201


def test_password_length(admin) -> None:
    assert _save(admin, password_min_length="16").status_code == 200
    assert admin.get("/api/config/public").json()["password_min_length"] == 16
    new_user = {"username": "carol", "password": _PASSWORD}
    for r in (
        _register(admin, "bob"),
        admin.post("/api/auth/users", json=new_user),
        admin.patch("/api/auth/me", json={"password": _PASSWORD}),
    ):
        assert (r.status_code, r.json()["detail"]) == (
            422,
            "Password must be at least 16 characters",
        )
    assert _register(admin, "bob", "x" * 16).status_code == 201

    assert _save(admin, password_min_length="8").status_code == 200
    assert _register(admin, "dave", "8letters").status_code == 201
    assert _register(admin, "erin", "7letter").status_code == 422


def test_session_length(admin) -> None:
    assert _save(admin, session_ttl_hours="2").status_code == 200
    r = admin.post("/api/auth/login", json={"username": "alice", "password": _PASSWORD})
    assert "Max-Age=7200" in r.headers["set-cookie"]
    assert admin.get("/api/auth/me").status_code == 200


def test_email_settings(admin, monkeypatch) -> None:
    import tangible.api.notifications as notifications
    import tangible.email as email

    seen = []
    monkeypatch.setattr(
        email, "test_smtp_connection", lambda s, to: (seen.append(s), (True, "OK"))[1]
    )
    monkeypatch.setattr(
        notifications, "send_alert_digest", lambda **kw: seen.append(kw["settings"])
    )
    assert admin.post("/api/admin/system/test-email").json()["ok"] is False
    _save(admin, smtp_host="mail.example.com", smtp_from="t@example.com", smtp_port="2525")
    assert admin.post("/api/admin/system/test-email").json()["ok"] is True

    # An account without a display name used to get a server error here.
    cid = admin.post("/api/collections", json={"name": "Pantry"}).json()["id"]
    r = admin.post(
        "/api/items",
        json={
            "collection_id": cid,
            "category": "other.generic",
            "title": "Milk",
            "use_by_date": "2020-01-01T00:00:00Z",
        },
    )
    assert r.status_code == 201, r.text
    admin.put("/api/notifications/item_use_by", json={})
    assert admin.post("/api/notifications/send-digest").json()["queued"] is True
    assert [(s.smtp_host, s.smtp_port) for s in seen] == [("mail.example.com", 2525)] * 2


def test_google_books_key(admin, monkeypatch) -> None:
    import tangible.services.metadata as metadata

    asked: list[httpx.URL] = []

    def answer(request: httpx.Request) -> httpx.Response:
        asked.append(request.url)
        return httpx.Response(200, json={})

    real = httpx.Client
    monkeypatch.setattr(
        metadata.httpx, "Client", lambda **kw: real(transport=httpx.MockTransport(answer))
    )
    _save(admin, google_books_api_key="saved-key")
    for path in ("/api/metadata/barcode", "/api/items/ai-prefill"):
        asked.clear()
        assert admin.post(path, json={"barcode": "9780140328721"}).status_code == 200
        keys = [u.params.get("key") for u in asked if u.host == "www.googleapis.com"]
        assert keys == ["saved-key"], path


@pytest.mark.parametrize(
    ("key", "value"),
    [
        ("session_ttl_hours", "0"),
        ("session_ttl_hours", "soon"),
        ("password_min_length", "4"),
        ("password_min_length", "500"),
        ("smtp_port", "70000"),
        ("registration_enabled", "maybe"),
        ("smtp_host", " "),
    ],
)
def test_bad_values_are_refused(admin, key, value) -> None:
    r = _save(admin, smtp_from="t@example.com", **{key: value})
    assert r.status_code == 422
    assert key in r.json()["detail"]
    # Nothing from the same request is saved either.
    assert all(s["source"] != "database" for s in admin.get(_SETTINGS).json())


def test_bad_values_already_saved_are_ignored(admin) -> None:
    with DBSession(get_engine()) as db:
        db.add(AppSetting(key="session_ttl_hours", value="soon"))
        db.add(AppSetting(key="password_min_length", value="0"))
        db.commit()
    r = admin.post("/api/auth/login", json={"username": "alice", "password": _PASSWORD})
    assert r.status_code == 200
    assert "Max-Age=2592000" in r.headers["set-cookie"]
    rows = {s["key"]: s for s in admin.get(_SETTINGS).json()}
    assert rows["session_ttl_hours"]["value"] == "720"
    assert rows["password_min_length"]["value"] == "12"


def test_every_managed_setting_exists_with_the_same_default(admin, settings) -> None:
    from tangible.config import Settings

    for key, meta in MANAGED_SETTINGS.items():
        assert Settings.model_fields[key].default == meta.default, key
    with DBSession(get_engine()) as db:
        assert effective_settings(db, settings) == settings
