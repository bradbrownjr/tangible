"""MCP endpoint tests: real JSON-RPC calls through the mounted app."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta

import pytest

PASSWORD = "hunter22-secure"

TOOLS = {
    "list_collections",
    "search_items",
    "get_item",
    "list_maintenance",
    "list_due_alerts",
    "list_low_stock",
    "list_shopping_items",
}


def _token(client, username: str) -> str:
    """Register a user, sign in, and return an API token."""
    client.post(
        "/api/auth/register",
        json={"username": username, "password": PASSWORD, "email": f"{username}@test.example"},
    )
    r = client.post("/api/auth/login", json={"username": username, "password": PASSWORD})
    assert r.status_code == 200, r.text
    r = client.post("/api/auth/tokens", params={"name": "mcp-test"})
    assert r.status_code == 201, r.text
    client.cookies.clear()
    return r.json()["token"]


def _rpc(client, token: str | None, method: str, params: dict | None = None, url: str = "/mcp"):
    headers = {"Accept": "application/json, text/event-stream"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    return client.post(
        url,
        json={"jsonrpc": "2.0", "id": 1, "method": method, "params": params or {}},
        headers=headers,
    )


def _call(client, token: str, tool: str, **arguments):
    """Call a tool and return its decoded results as a list."""
    r = _rpc(client, token, "tools/call", {"name": tool, "arguments": arguments})
    assert r.status_code == 200, r.text
    result = r.json()["result"]
    assert not result.get("isError"), result
    return [json.loads(block["text"]) for block in result["content"]]


@pytest.fixture()
def alice(client) -> dict:
    """A user with one collection holding an item, a task and a shopping entry."""
    token = _token(client, "alice")
    auth = {"Authorization": f"Bearer {token}"}

    def post(path: str, body: dict) -> dict:
        r = client.post(f"/api{path}", json=body, headers=auth)
        assert r.status_code in {200, 201}, r.text
        return r.json()

    cid = post("/collections", {"name": "Workshop"})["id"]
    item = post(
        "/items",
        {
            "collection_id": cid,
            "category": "movies.dvd",
            "title": "Table saw",
            "quantity": 1,
            "minimum_quantity": 2,
        },
    )
    overdue = (datetime.now(UTC) - timedelta(days=2)).isoformat()
    post(
        f"/items/{item['id']}/maintenance",
        {"name": "Change blade", "interval_days": 90, "next_due_at": overdue},
    )
    post("/lists", {"collection_id": cid, "name": "Saw blade", "list_type": "hardware"})
    user_id = client.get("/api/auth/me", headers=auth).json()["id"]
    return {"token": token, "collection": cid, "item": item["id"], "user_id": user_id}


@pytest.mark.parametrize("token", [None, "not-a-real-token"])
@pytest.mark.parametrize("url", ["/mcp", "/mcp/"])
def test_bad_token_is_rejected(client, token, url) -> None:
    r = _rpc(client, token, "tools/list", url=url)
    assert r.status_code == 401
    assert r.headers["www-authenticate"] == "Bearer"


def test_get_needs_a_token_too(client) -> None:
    assert client.get("/mcp").status_code == 401
    assert client.get("/mcp/").status_code == 401


def test_get_with_token_is_method_not_allowed(client, alice) -> None:
    r = client.get("/mcp", headers={"Authorization": f"Bearer {alice['token']}"})
    assert r.status_code == 405
    assert r.headers["allow"] == "POST"


def test_session_cookie_is_not_enough(client, alice) -> None:
    client.post("/api/auth/login", json={"username": "alice", "password": PASSWORD})
    assert client.get("/api/auth/me").status_code == 200
    assert _rpc(client, None, "tools/list").status_code == 401


def test_revoked_token_is_rejected(client, alice) -> None:
    auth = {"Authorization": f"Bearer {alice['token']}"}
    token_id = client.get("/api/auth/tokens", headers=auth).json()[0]["id"]
    assert client.delete(f"/api/auth/tokens/{token_id}", headers=auth).status_code == 204
    assert _rpc(client, alice["token"], "tools/list").status_code == 401


@pytest.mark.parametrize("url", ["/mcp", "/mcp/"])
def test_tools_never_ask_for_a_user(client, alice, url) -> None:
    r = _rpc(client, alice["token"], "tools/list", url=url)
    assert r.status_code == 200, r.text
    tools = {t["name"]: t["inputSchema"]["properties"] for t in r.json()["result"]["tools"]}
    assert set(tools) == TOOLS
    for properties in tools.values():
        assert not {"user_id", "ctx"} & set(properties)


def test_every_tool_returns_the_callers_data(client, alice) -> None:
    token = alice["token"]
    [collection] = _call(client, token, "list_collections")
    assert (collection["name"], collection["item_count"]) == ("Workshop", 1)
    assert [i["title"] for i in _call(client, token, "search_items", query="saw")] == ["Table saw"]
    assert _call(client, token, "get_item", item_id=alice["item"])[0]["title"] == "Table saw"
    [task] = _call(client, token, "list_maintenance", item_id=alice["item"])
    assert (task["name"], task["overdue"]) == ("Change blade", True)
    alerts = {a["kind"] for a in _call(client, token, "list_due_alerts")}
    assert alerts == {"maintenance_due", "low_stock"}
    assert [i["title"] for i in _call(client, token, "list_low_stock")] == ["Table saw"]
    assert [i["name"] for i in _call(client, token, "list_shopping_items")] == ["Saw blade"]


def test_another_user_sees_nothing_even_when_naming_the_owner(client, alice) -> None:
    mallory = _token(client, "mallory")
    owner = {"user_id": alice["user_id"]}
    for tool in TOOLS - {"get_item", "list_maintenance"}:
        assert _call(client, mallory, tool, **owner) == [], tool
    scoped = {"collection_id": alice["collection"], **owner}
    assert _call(client, mallory, "search_items", **scoped) == []
    r = _rpc(
        client, mallory, "tools/call",
        {"name": "get_item", "arguments": {"item_id": alice["item"], **owner}},
    )
    assert "Table saw" not in r.text
    r = _rpc(
        client, mallory, "tools/call",
        {"name": "list_maintenance", "arguments": {"item_id": alice["item"], **owner}},
    )
    assert "Access denied" in r.text
    assert "Change blade" not in r.text


def test_negative_limit_does_not_return_everything(client, alice) -> None:
    assert len(_call(client, alice["token"], "search_items", limit=-1)) == 1
