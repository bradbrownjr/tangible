"""Retro HTTP and telnet tests, run against the real servers over sockets."""

from __future__ import annotations

import asyncio
import base64
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from urllib.parse import urlencode

import pytest

from tangible.models import (
    Chore,
    ChoreCompletion,
    Collection,
    CollectionMembership,
    Contact,
    Item,
    Loan,
    Location,
    MaintenanceCompletion,
    MaintenanceTask,
    ShoppingItem,
    StandaloneTask,
    User,
)
from tangible.retro.http import create_http_server
from tangible.retro.telnet import create_telnet_server
from tangible.security import hash_password

PASSWORD = "hunter22-secure"
XSS = '<script>alert("x")</script>'


@pytest.fixture()
def world(settings, db) -> SimpleNamespace:
    """An owner, a viewer, an editor, a stranger, and one collection."""
    settings.retro_http_bind = settings.telnet_bind = "127.0.0.1"
    settings.retro_http_port = settings.telnet_port = 0
    hashed = hash_password(PASSWORD)
    users = {
        name: User(username=name, password_hash=hashed)
        for name in ("owner", "viewer", "editor", "stranger")
    }
    users["disabled"] = User(username="disabled", password_hash=hashed, is_active=False)
    users["sso"] = User(username="sso", password_hash=None)
    db.add_all(users.values())
    db.flush()
    shed = Collection(name="Shed", owner_id=users["owner"].id)
    db.add(shed)
    db.flush()
    overdue = datetime.now(UTC) - timedelta(days=3)
    for role in ("viewer", "editor"):
        db.add(CollectionMembership(collection_id=shed.id, user_id=users[role].id, role=role))
    place = Location(collection_id=shed.id, name="Top shelf", kind="zone")
    db.add(place)
    db.flush()
    item = Item(
        collection_id=shed.id, title="Secret saw", notes=XSS, location_id=place.id, quantity=1,
        identifiers={"barcode": "12345"},
    )
    db.add(item)
    db.flush()
    rows = {
        "item": item,
        "location": place,
        "chore": Chore(
            collection_id=shed.id, name="Sweep", interval_days=7, next_due_at=overdue
        ),
        "own_chore": Chore(
            owner_user_id=users["owner"].id, name="Private chore", next_due_at=overdue
        ),
        "maintenance": MaintenanceTask(item_id=item.id, name="Oil it", next_due_at=overdue),
        "task": StandaloneTask(collection_id=shed.id, title="Fix door"),
        "wish": ShoppingItem(
            collection_id=shed.id, name="New saw", list_type="wish_list",
            wish_url="https://shop.example/saw?a=1&b=2",
        ),
    }
    db.add_all(rows.values())
    db.flush()
    db.add(ChoreCompletion(chore_id=rows["own_chore"].id, completed_at=overdue, notes="hidden"))
    db.commit()
    ids = {name: row.id for name, row in rows.items()}
    return SimpleNamespace(settings=settings, db=db, collection=shed.id, **ids)


async def _http(world, user: str, path: str, form: dict | None = None, headers: str = "") -> str:
    server = await create_http_server(world.settings)
    async with server:
        port = server.sockets[0].getsockname()[1]
        reader, writer = await asyncio.open_connection("127.0.0.1", port)
        auth = base64.b64encode(f"{user}:{PASSWORD}".encode()).decode()
        method = "GET" if form is None else "POST"
        request = f"{method} {path} HTTP/1.0\r\nAuthorization: Basic {auth}\r\n{headers}\r\n"
        writer.write((request + urlencode(form or {})).encode())
        response = await asyncio.wait_for(reader.read(), timeout=10)
        writer.close()
    world.db.expire_all()
    return response.decode("utf-8", errors="replace")


async def _telnet(world, user: str, *lines: str) -> str:
    """Sign in, send each line, and return everything the server wrote."""
    server = await create_telnet_server(world.settings)
    async with server:
        port = server.sockets[0].getsockname()[1]
        reader, writer = await asyncio.open_connection("127.0.0.1", port)
        writer.write("".join(f"{line}\n" for line in (user, PASSWORD, *lines)).encode())
        writer.write_eof()
        output = await asyncio.wait_for(reader.read(), timeout=10)
        writer.close()
    world.db.expire_all()
    return output.decode("utf-8", errors="replace")


# --- HTTP: who can sign in ---------------------------------------------------


@pytest.mark.parametrize("user", ["disabled", "sso", "nobody"])
async def test_http_sign_in_refused(world, user) -> None:
    assert "401 Unauthorized" in await _http(world, user, "/")


async def test_http_ban_message_and_spoofed_address(world) -> None:
    for i in range(3):
        await _http(world, "nobody", "/", headers=f"X-Forwarded-For: 10.0.0.{i}\r\n")
    response = await _http(world, "owner", "/", headers="X-Forwarded-For: 10.0.0.99\r\n")
    assert "403 Forbidden" in response
    assert "Try again in" in response


# --- HTTP: who can see and change what ---------------------------------------


@pytest.mark.parametrize("user", ["owner", "viewer", "editor", "stranger"])
async def test_http_reading_needs_membership(world, user) -> None:
    for path, text in (
        (f"/collections/{world.collection}", "Secret saw"),
        (f"/items/{world.item}", "Secret saw"),
        (f"/locations/{world.location}", "Secret saw"),
        ("/search?q=saw", "Secret saw"),
        ("/tasks", "Fix door"),
        ("/chores", "Sweep"),
        ("/maintenance", "Oil it"),
        ("/lists/wish_list", "New saw"),
    ):
        response = await _http(world, user, path)
        assert "200 OK" in response, path
        assert (text in response) is (user != "stranger"), path


@pytest.mark.parametrize("user", ["owner", "editor", "viewer", "stranger"])
async def test_http_changes_need_an_editor(world, user) -> None:
    allowed = user in {"owner", "editor"}
    form = {"title": "Renamed", "name": "Added", "collection_id": world.collection}

    await _http(world, user, f"/items/{world.item}/edit", form)
    await _http(world, user, f"/tasks/{world.task}/complete", {})
    await _http(world, user, f"/chores/{world.chore}/complete", {})
    await _http(world, user, f"/maintenance/{world.maintenance}/complete", {})
    await _http(world, user, f"/lists/wish_list/{world.wish}/buy", {})
    await _http(world, user, "/items/new", {**form, "title": "Added"})
    await _http(world, user, "/tasks", {**form, "title": "Added"})
    await _http(world, user, "/lists/groceries/new", {**form, "list_type": "groceries"})

    db = world.db
    assert (db.get(Item, world.item).title == "Renamed") is allowed
    assert (db.get(StandaloneTask, world.task).completed_at is not None) is allowed
    assert (db.get(Chore, world.chore).last_completed_at is not None) is allowed
    assert (db.get(MaintenanceTask, world.maintenance).last_completed_at is not None) is allowed
    assert (db.get(ShoppingItem, world.wish).purchased_at is not None) is allowed
    for model, count in ((Item, 1), (StandaloneTask, 1), (ShoppingItem, 1)):
        assert db.query(model).count() == count + allowed, model


async def test_http_private_chore_belongs_to_its_owner(world) -> None:
    await _http(world, "editor", f"/chores/{world.own_chore}/complete", {})
    assert world.db.get(Chore, world.own_chore).last_completed_at is None
    await _http(world, "owner", f"/chores/{world.own_chore}/complete", {})
    assert world.db.get(Chore, world.own_chore).last_completed_at is not None


# --- HTTP: output ------------------------------------------------------------


async def test_http_escapes_stored_and_typed_text(world) -> None:
    collection = world.db.get(Collection, world.collection)
    collection.name = collection.description = XSS
    world.db.get(Item, world.item).title = XSS
    world.db.commit()
    for path in (
        "/",
        "/collections",
        f"/collections/{world.collection}",
        f"/items/{world.item}",
        f"/locations/{world.location}",
        "/maintenance",
        "/search?" + urlencode({"q": XSS}),
        "/lists/" + "%3Cscript%3E",
    ):
        response = await _http(world, "owner", path)
        assert "200 OK" in response, path
        assert "<script" not in response, path


async def test_http_wish_list_links(world) -> None:
    page = await _http(world, "owner", "/lists/wish_list")
    assert '<A HREF="https://shop.example/saw?a=1&amp;b=2">[link]</A>' in page
    assert 'VALUE="Buy"' in page
    world.db.get(ShoppingItem, world.wish).wish_url = "javascript:alert(1)"
    world.db.commit()
    assert 'HREF="javascript' not in await _http(world, "owner", "/lists/wish_list")


async def test_http_redirect_cannot_add_headers(world) -> None:
    form = {"name": "x", "collection_id": world.collection, "list_type": "a\r\nX-Evil: 1"}
    response = await _http(world, "owner", "/lists/groceries/new", form)
    assert "302 Found" in response
    assert "\r\nX-Evil" not in response


# --- Telnet ------------------------------------------------------------------


@pytest.mark.parametrize("user", ["disabled", "sso"])
async def test_telnet_sign_in_refused(world, user) -> None:
    output = await _telnet(world, user)
    assert "INVALID LOGIN" in output
    assert "MAIN MENU" not in output


async def test_telnet_lists_overdue_chores_and_maintenance(world) -> None:
    output = await _telnet(world, "owner", "4", "CHORE", "0", "MAINT", "0")
    assert "Sweep" in output
    assert "Oil it" in output
    assert "OVERDUE" in output


@pytest.mark.parametrize("user", ["editor", "viewer"])
async def test_telnet_changes_need_an_editor(world, user) -> None:
    allowed = user == "editor"
    adjusted = await _telnet(world, user, "1", "ITEM 12345", "ADJ", "1", "9")
    assert ("READ-ONLY" in adjusted) is not allowed
    assert (world.db.get(Item, world.item).quantity == 9) is allowed
    await _telnet(world, user, "4", "CHORE", "1", "COMPLETE", "", "")
    assert (world.db.get(Chore, world.chore).last_completed_at is not None) is allowed
    await _telnet(world, user, "4", "MAINT", "1", "COMPLETE", "", "", "", "", "")
    assert (world.db.get(MaintenanceTask, world.maintenance).last_completed_at is not None) is allowed
    await _telnet(world, user, "5", "LIST", "1", "BUY")
    assert (world.db.get(ShoppingItem, world.wish).purchased_at is not None) is allowed
    added = await _telnet(world, user, "2", "ADD")
    assert ("No collections you can add to" in added) is not allowed


async def test_telnet_chore_history_hides_other_users_chores(world) -> None:
    assert "Private chore" in await _telnet(world, "owner", "7", "CHORE", "0")
    assert "Private chore" not in await _telnet(world, "editor", "7", "CHORE", "0")


async def test_telnet_reports_and_locations(world) -> None:
    world.db.add(
        MaintenanceCompletion(task_id=world.maintenance, completed_at=datetime.now(UTC))
    )
    world.db.commit()
    assert "Secret saw" in await _telnet(world, "owner", "7", "MAINT", "0")
    locations = await _telnet(world, "owner", "6", "BROWSE", "1", "0")
    assert "Top shelf" in locations
    assert "Secret saw" in locations
    assert "Secret saw" in await _telnet(world, "owner", "1", "FIND saw", "0")


async def test_telnet_loan_out_and_return(world) -> None:
    owner_id = world.db.get(Collection, world.collection).owner_id
    world.db.add(Contact(owner_id=owner_id, name="Pat Borrower"))
    world.db.commit()
    output = await _telnet(world, "owner", "3", f"LOAN {world.item}", "pat", "1", "", "")
    assert "CHECKOUT RECORDED" in output
    loan = world.db.query(Loan).one()
    loan.due_at = datetime.now(UTC) - timedelta(days=5)
    world.db.commit()
    output = await _telnet(world, "owner", "3", "HOLD", "1", "RET", "Y")
    assert "OVR" in output
    assert "OVERDUE 5 DAY(S)" in output
    assert "ITEM RETURNED" in output
    world.db.expire_all()
    assert world.db.query(Loan).one().returned_at is not None


async def test_telnet_adds_an_item(world) -> None:
    lines = ("2", "ADD", "1", "Chisel", "4", "top shelf", "GOOD", "999", "sharp", "Y")
    await _telnet(world, "owner", *lines)
    item = world.db.query(Item).filter_by(title="Chisel").one()
    assert (item.quantity, item.location_id, item.condition) == (4, world.location, "GOOD")
    assert item.identifiers == {"barcode": "999"}
