"""Two-factor sign-in: authenticator codes, backup codes and refusals."""

from __future__ import annotations

import pyotp
import pytest

_PASSWORD = "hunter22-secure"


@pytest.fixture()
def account(client):
    """A signed-out account with two-factor on. Returns (secret, backup codes)."""
    client.post(
        "/api/auth/register",
        json={"username": "alice", "password": _PASSWORD, "email": "alice@example.com"},
    )
    client.post("/api/auth/login", json={"username": "alice", "password": _PASSWORD})
    secret = client.post("/api/auth/totp/setup").json()["secret"]
    r = client.post("/api/auth/totp/verify", json={"code": pyotp.TOTP(secret).now()})
    assert r.status_code == 200, r.text
    client.post("/api/auth/logout")
    client.cookies.clear()
    return secret, r.json()["backup_codes"]


def _ticket(client) -> str:
    r = client.post("/api/auth/login", json={"username": "alice", "password": _PASSWORD})
    assert r.status_code == 200, r.text
    assert r.json()["totp_required"] is True
    # The password alone must not sign anyone in.
    assert client.get("/api/auth/me").status_code == 401
    return r.json()["ticket"]


def _confirm(client, ticket: str, code: str):
    return client.post("/api/auth/totp/confirm-login", json={"ticket": ticket, "code": code})


def test_authenticator_code_signs_in_and_can_mint_a_token(client, account) -> None:
    secret, _ = account
    r = _confirm(client, _ticket(client), pyotp.TOTP(secret).now())
    assert r.status_code == 200, r.text
    assert r.json()["user"]["username"] == "alice"
    token = client.post("/api/auth/tokens", params={"name": "phone"})
    assert token.status_code == 201
    assert token.json()["token"]


def test_backup_code_signs_in_once(client, account) -> None:
    _, backup_codes = account
    code = backup_codes[0]
    # Typed in lower case, as a phone keyboard would.
    assert _confirm(client, _ticket(client), code.lower()).status_code == 200
    client.post("/api/auth/logout")
    client.cookies.clear()
    assert _confirm(client, _ticket(client), code).status_code == 401
    assert _confirm(client, _ticket(client), backup_codes[1]).status_code == 200


def test_wrong_code_and_bad_ticket_are_told_apart(client, account) -> None:
    """The Android app reads these messages to decide which step to show."""
    secret, _ = account
    wrong = _confirm(client, _ticket(client), "ABCDEFGHIJ")
    assert (wrong.status_code, wrong.json()["detail"]) == (401, "Invalid TOTP code")
    bad = _confirm(client, "not-a-ticket", pyotp.TOTP(secret).now())
    assert (bad.status_code, bad.json()["detail"]) == (401, "TOTP ticket expired or invalid")
    assert client.get("/api/auth/me").status_code == 401


def test_backup_code_can_make_new_backup_codes(client, account) -> None:
    _, backup_codes = account
    assert _confirm(client, _ticket(client), backup_codes[0]).status_code == 200
    r = client.post("/api/auth/totp/regenerate-backup-codes", json={"code": backup_codes[1]})
    assert r.status_code == 200, r.text
    assert backup_codes[2] not in r.json()["backup_codes"]
