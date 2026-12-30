"""The "Require 2FA" site setting is enforced by the server, not only the web app."""

from __future__ import annotations

import re

import pyotp
import pytest

from tangible.auth.deps import TWO_FACTOR_REQUIRED

_PASSWORD = "hunter22-secure"


@pytest.fixture()
def token(client) -> str:
    """Alice is signed in without two-factor, has a token, and then it becomes required."""
    client.post(
        "/api/auth/register",
        json={"username": "alice", "password": _PASSWORD, "email": "alice@example.com"},
    )
    client.post("/api/auth/login", json={"username": "alice", "password": _PASSWORD})
    raw = client.post("/api/auth/tokens", params={"name": "phone"}).json()["token"]
    r = client.put("/api/admin/system/settings", json={"updates": {"require_2fa": "true"}})
    assert r.status_code == 200, r.text
    return raw


def _enroll(client) -> None:
    secret = client.post("/api/auth/totp/setup").json()["secret"]
    r = client.post("/api/auth/totp/verify", json={"code": pyotp.TOTP(secret).now()})
    assert r.status_code == 200, r.text


# What someone who still has to set up two-factor may reach with a session.
_OPEN = {
    ("get", "/api/auth/me"),
    ("get", "/api/auth/totp"),
    ("post", "/api/auth/totp/setup"),
    ("post", "/api/auth/totp/verify"),
    ("post", "/api/auth/login"),
    ("post", "/api/auth/totp/confirm-login"),
    ("post", "/api/auth/logout"),
    ("post", "/api/auth/register"),
}


def test_every_endpoint_is_closed_until_two_factor_is_set_up(client, app, token) -> None:
    public = re.compile(
        r"/api/(healthz|readyz|version|config/public|changelog|imports/csv/template|public/share/.*|invitations/\{token\})$"
    )
    closed = 0
    for path, methods in app.openapi()["paths"].items():
        # /api/grocery only redirects old addresses to /api/lists, which is checked.
        if not path.startswith("/api/") or path.startswith("/api/grocery/"):
            continue
        for method in methods:
            if (method, path) in _OPEN or (method == "get" and public.match(path)):
                continue
            r = client.request(method, re.sub(r"\{[^}]+\}", "x", path))
            assert r.status_code == 403, f"{method} {path}: {r.status_code}"
            assert r.json()["detail"] == TWO_FACTOR_REQUIRED, f"{method} {path}"
            closed += 1
    assert closed > 100


def test_setting_up_two_factor_opens_everything_again(client, token) -> None:
    assert client.get("/api/auth/me").json()["enrollment_required"] is True
    assert client.get("/api/collections").status_code == 403
    assert client.post("/api/auth/tokens", params={"name": "new"}).status_code == 403
    _enroll(client)
    assert client.get("/api/auth/me").json()["enrollment_required"] is False
    assert client.get("/api/collections").status_code == 200


def test_tokens_stop_until_two_factor_is_set_up(client, token) -> None:
    session = dict(client.cookies)
    client.cookies.clear()
    bearer = {"Authorization": f"Bearer {token}"}
    r = client.get("/api/collections", headers=bearer)
    # 401, not 403: see require_user.
    assert (r.status_code, r.json()["detail"]) == (401, TWO_FACTOR_REQUIRED)
    r = client.post("/mcp", headers=bearer, json={})
    assert (r.status_code, r.json()["error"]) == (401, TWO_FACTOR_REQUIRED)

    client.cookies.update(session)
    _enroll(client)
    client.cookies.clear()
    assert client.get("/api/collections", headers=bearer).status_code == 200


def test_nothing_changes_while_the_setting_is_off(client, token) -> None:
    _enroll(client)
    client.put("/api/admin/system/settings", json={"updates": {"require_2fa": "false"}})
    client.post("/api/auth/logout")
    client.cookies.clear()
    client.post(
        "/api/auth/register",
        json={"username": "bob", "password": _PASSWORD, "email": "bob@example.com"},
    )
    client.post("/api/auth/login", json={"username": "bob", "password": _PASSWORD})
    assert client.get("/api/collections").status_code == 200
