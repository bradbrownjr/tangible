"""Model Context Protocol (MCP) server for Tangible.

Exposes a read-only set of MCP tools so AI assistants (Claude, Copilot,
GPT, etc.) can query your inventory, maintenance history, and stock levels
in natural language.

Route:
    ``mcp_routes()`` serves the endpoint at ``/mcp``. ``run_mcp()`` must be
    entered in the FastAPI lifespan, because the SDK's session manager only
    works while its task group is running.

Auth:
    Every request needs a Bearer API token in the ``Authorization`` header.
    Configure your AI client with:
        URL:   https://<your-host>/mcp
        Token: <api token from Settings -> API Tokens>

    Tools act as the owner of that token. They never take a user ID as an
    argument, so a caller cannot ask for somebody else's data.

Tools exposed:
    - list_collections     — enumerate all readable collections
    - search_items         — full-text / filter search across items
    - get_item             — fetch one item by ID
    - list_maintenance     — list maintenance tasks for an item
    - list_due_alerts      — upcoming/overdue alerts across all collections
    - list_low_stock       — items below their minimum quantity
    - list_shopping_items  — items still to buy
"""

from __future__ import annotations

from collections.abc import AsyncIterator, Iterator
from contextlib import asynccontextmanager, contextmanager
from datetime import UTC, datetime
from typing import Any

from anyio import to_thread
from fastapi import FastAPI
from mcp.server.fastmcp import Context, FastMCP
from mcp.server.streamable_http_manager import StreamableHTTPSessionManager
from mcp.server.transport_security import TransportSecuritySettings
from sqlalchemy import func, or_, select
from sqlalchemy.orm import Session as DBSession
from starlette.requests import Request
from starlette.responses import JSONResponse, Response
from starlette.routing import BaseRoute, Route
from starlette.types import Receive, Scope, Send

from tangible.auth.deps import (
    TWO_FACTOR_REQUIRED,
    AuthContext,
    bearer_token,
    collection_role,
    two_factor_missing,
)
from tangible.auth.service import api_token_user
from tangible.config import get_settings
from tangible.db import get_engine
from tangible.models import (
    Collection,
    CollectionMembership,
    Item,
    Location,
    MaintenanceCompletion,
    MaintenanceTask,
    ShoppingItem,
    User,
)
from tangible.models.base import as_utc

_USER_ID_STATE_KEY = "tangible_mcp_user_id"
_MAX_RESULTS = 100


# ---------------------------------------------------------------------------
# Session and identity helpers (tools run outside FastAPI's dependencies)
# ---------------------------------------------------------------------------


@contextmanager
def _db_session() -> Iterator[DBSession]:
    with DBSession(get_engine(), autoflush=False, future=True) as db:
        yield db


_NO_TOKEN = "Unauthorized. Send a Tangible API token as a Bearer token."


def _token_user_id(raw_token: str) -> tuple[str | None, str]:
    """Return the ID of the user ``raw_token`` may act as, or None and the reason."""
    with _db_session() as db:
        user = api_token_user(db, raw_token=raw_token)
        if user is None or not user.is_active:
            return None, _NO_TOKEN
        if two_factor_missing(db, user, get_settings()):
            return None, TWO_FACTOR_REQUIRED
        user_id = user.id
        db.commit()  # keeps the token's last-used time
        return user_id, ""


def _caller_id(ctx: Context) -> str:
    """Return the user the current request was authenticated as."""
    request = ctx.request_context.request
    user_id = getattr(request.state, _USER_ID_STATE_KEY, None) if request else None
    if not user_id:
        raise RuntimeError("MCP tool called without an authenticated user")
    return user_id


# ---------------------------------------------------------------------------
# HTTP endpoint
# ---------------------------------------------------------------------------


class _McpEndpoint:
    """ASGI endpoint: check the token, then hand the request to the MCP SDK."""

    # SlowAPIMiddleware looks up a route's limits by its endpoint's name.
    __name__ = "mcp_endpoint"

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        response, user_id = await self._check(Request(scope, receive))
        if response is not None:
            await response(scope, receive, send)
            return
        scope = {**scope, "state": {**scope.get("state", {}), _USER_ID_STATE_KEY: user_id}}
        manager: StreamableHTTPSessionManager = scope["app"].state.mcp_manager
        await manager.handle_request(scope, receive, send)

    async def _check(self, request: Request) -> tuple[Response | None, str | None]:
        token = bearer_token(request)
        user_id, error = (
            await to_thread.run_sync(_token_user_id, token) if token else (None, _NO_TOKEN)
        )
        if user_id is None:
            return JSONResponse(
                {"error": error},
                status_code=401,
                headers={"WWW-Authenticate": "Bearer"},
            ), None
        # Requests stand alone: there is no session to delete and no event
        # stream to open, which the MCP transport spec answers with 405.
        if request.method != "POST":
            return JSONResponse(
                {"error": "Method not allowed. MCP requests use POST."},
                status_code=405,
                headers={"Allow": "POST"},
            ), None
        return None, user_id


def mcp_routes() -> list[BaseRoute]:
    """Routes for the MCP endpoint, with and without a trailing slash."""
    endpoint = _McpEndpoint()
    return [Route("/mcp", endpoint=endpoint), Route("/mcp/", endpoint=endpoint)]


@asynccontextmanager
async def run_mcp(app: FastAPI) -> AsyncIterator[None]:
    """Run the MCP session manager for the lifetime of ``app``.

    A manager can only be started once, so each app start gets a new one.
    Stateless mode checks the token on every request, not once per session.
    """
    server = build_mcp_server()
    server.streamable_http_app()  # creates the session manager
    app.state.mcp_manager = server.session_manager
    async with server.session_manager.run():
        yield


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def _readable_collection_ids(db: DBSession, user_id: str) -> list[str]:
    """Return IDs of all collections the user can read."""
    owned = db.scalars(select(Collection.id).where(Collection.owner_id == user_id)).all()
    membered = db.scalars(
        select(CollectionMembership.collection_id)
        .where(CollectionMembership.user_id == user_id)
        .distinct()
    ).all()
    all_ids = list({*owned, *membered})

    # Filter to actual viewer-or-better role (respects soft rules)
    user_obj = db.get(User, user_id)
    if user_obj is None:
        return []
    readable = []
    for cid in all_ids:
        role = collection_role(db, user_obj, cid)
        if role in {"viewer", "editor", "owner"}:
            readable.append(cid)
    return readable


def _iso(value: datetime | None) -> str | None:
    value = as_utc(value)
    return value.isoformat() if value else None


def _item_to_dict(item: Item, db: DBSession) -> dict[str, Any]:
    location = db.get(Location, item.location_id) if item.location_id else None
    return {
        "id": item.id,
        "title": item.title,
        "subtitle": item.subtitle,
        "notes": item.notes,
        "condition": item.condition,
        "quantity": item.quantity,
        "minimum_quantity": item.minimum_quantity,
        "depleted": item.depleted,
        "wanted": item.wanted,
        "purchase_price": float(item.purchase_price) if item.purchase_price else None,
        "current_value": float(item.current_value) if item.current_value else None,
        "currency": item.currency,
        "acquired_at": _iso(item.acquired_at),
        "expires_at": _iso(item.expires_at),
        "use_by_date": _iso(item.use_by_date),
        "location": location.name if location else None,
        "collection_id": item.collection_id,
        "attrs": item.attrs,
        "identifiers": item.identifiers,
    }


def _task_to_dict(task: MaintenanceTask, last_completion: MaintenanceCompletion | None) -> dict[str, Any]:
    next_due_at = as_utc(task.next_due_at)
    return {
        "id": task.id,
        "name": task.name,
        "notes": task.notes,
        "interval_days": task.interval_days,
        "next_due_at": _iso(next_due_at),
        "last_completed_at": _iso(task.last_completed_at),
        "last_completion_note": last_completion.notes if last_completion else None,
        "overdue": next_due_at is not None and next_due_at < datetime.now(UTC),
    }


# ---------------------------------------------------------------------------
# MCP server factory
# ---------------------------------------------------------------------------

def build_mcp_server() -> FastMCP:
    """Build and return a configured FastMCP instance."""

    mcp = FastMCP(
        "Tangible",
        instructions=(
            "You have access to the user's Tangible home inventory. "
            "Use these tools to answer questions about what they own, "
            "maintenance history, stock levels, and upcoming due dates."
        ),
        stateless_http=True,
        json_response=True,
        # The SDK's default only accepts localhost. Host names are already
        # checked by TrustedHostMiddleware, and every request needs a token.
        transport_security=TransportSecuritySettings(enable_dns_rebinding_protection=False),
    )

    # ------------------------------------------------------------------
    # Tool: list_collections
    # ------------------------------------------------------------------

    @mcp.tool(
        description="List all collections the user can access. Returns id, name, description."
    )
    def list_collections(ctx: Context) -> list[dict]:
        """Return all readable collections for the token owner."""
        user_id = _caller_id(ctx)
        with _db_session() as db:
            cids = _readable_collection_ids(db, user_id)
            rows = db.scalars(select(Collection).where(Collection.id.in_(cids))).all()
            return [
                {
                    "id": c.id,
                    "name": c.name,
                    "description": c.description,
                    "item_count": db.scalar(
                        select(func.count(Item.id)).where(
                            Item.collection_id == c.id, Item.archived_at.is_(None)
                        )
                    ) or 0,
                }
                for c in rows
            ]

    # ------------------------------------------------------------------
    # Tool: search_items
    # ------------------------------------------------------------------

    @mcp.tool(
        description=(
            "Search items across the user's collections. "
            "Pass a query string for full-text search. "
            "Optionally filter by collection_id, include_archived, or depleted. "
            "Returns up to 50 results."
        )
    )
    def search_items(
        ctx: Context,
        query: str = "",
        collection_id: str = "",
        include_archived: bool = False,
        depleted: bool | None = None,
        wanted: bool | None = None,
        limit: int = 50,
    ) -> list[dict]:
        user_id = _caller_id(ctx)
        with _db_session() as db:
            cids = _readable_collection_ids(db, user_id)
            if collection_id:
                if collection_id not in cids:
                    return []
                cids = [collection_id]
            if not cids:
                return []

            stmt = select(Item).where(Item.collection_id.in_(cids))
            if not include_archived:
                stmt = stmt.where(Item.archived_at.is_(None))
            if depleted is not None:
                stmt = stmt.where(Item.depleted.is_(depleted))
            if wanted is not None:
                stmt = stmt.where(Item.wanted.is_(wanted))
            if query:
                q = f"%{query}%"
                stmt = stmt.where(
                    or_(
                        Item.title.ilike(q),
                        Item.subtitle.ilike(q),
                        Item.notes.ilike(q),
                    )
                )
            stmt = stmt.order_by(Item.title).limit(max(1, min(limit, _MAX_RESULTS)))
            items = db.scalars(stmt).all()
            return [_item_to_dict(i, db) for i in items]

    # ------------------------------------------------------------------
    # Tool: get_item
    # ------------------------------------------------------------------

    @mcp.tool(
        description="Fetch full details of a single item by its ID."
    )
    def get_item(ctx: Context, item_id: str) -> dict | None:
        user_id = _caller_id(ctx)
        with _db_session() as db:
            item = db.get(Item, item_id)
            if item is None:
                return None
            cids = _readable_collection_ids(db, user_id)
            if item.collection_id not in cids:
                return None
            return _item_to_dict(item, db)

    # ------------------------------------------------------------------
    # Tool: list_maintenance
    # ------------------------------------------------------------------

    @mcp.tool(
        description=(
            "List maintenance tasks for an item. "
            "Includes interval, next due date, last completed date, and whether overdue."
        )
    )
    def list_maintenance(ctx: Context, item_id: str) -> list[dict] | str:
        user_id = _caller_id(ctx)
        with _db_session() as db:
            item = db.get(Item, item_id)
            if item is None:
                return "Item not found."
            cids = _readable_collection_ids(db, user_id)
            if item.collection_id not in cids:
                return "Access denied."

            tasks = db.scalars(
                select(MaintenanceTask)
                .where(MaintenanceTask.item_id == item_id)
                .order_by(MaintenanceTask.next_due_at.is_(None), MaintenanceTask.next_due_at)
            ).all()

            result = []
            for task in tasks:
                last = db.scalar(
                    select(MaintenanceCompletion)
                    .where(MaintenanceCompletion.task_id == task.id)
                    .order_by(MaintenanceCompletion.completed_at.desc())
                )
                result.append(_task_to_dict(task, last))
            return result

    # ------------------------------------------------------------------
    # Tool: list_due_alerts
    # ------------------------------------------------------------------

    @mcp.tool(
        description=(
            "Return upcoming and overdue alerts (maintenance, expiry, use-by, low-stock) "
            "across all the user's collections. "
            "within_days controls how far ahead to look (default 30)."
        )
    )
    def list_due_alerts(ctx: Context, within_days: int = 30) -> list[dict]:
        user_id = _caller_id(ctx)
        with _db_session() as db:
            user = db.get(User, user_id)
            if user is None:
                return []
            auth = AuthContext(user=user, via="token")
            from tangible.api.inventory import _build_alerts
            alerts = _build_alerts(auth=auth, db=db, within_days=within_days)
            return [
                {
                    "id": a.id,
                    "kind": a.kind,
                    "severity": a.severity,
                    "title": a.title,
                    "due_at": _iso(a.due_at),
                    "collection_id": a.collection_id,
                    "item_id": a.item_id,
                    "details": a.details,
                }
                for a in alerts
            ]

    # ------------------------------------------------------------------
    # Tool: list_low_stock
    # ------------------------------------------------------------------

    @mcp.tool(
        description=(
            "Return items whose quantity is at or below their minimum_quantity threshold. "
            "Useful for answering 'do I have enough X?' questions."
        )
    )
    def list_low_stock(ctx: Context, collection_id: str = "") -> list[dict]:
        user_id = _caller_id(ctx)
        with _db_session() as db:
            cids = _readable_collection_ids(db, user_id)
            if collection_id:
                if collection_id not in cids:
                    return []
                cids = [collection_id]
            if not cids:
                return []

            stmt = (
                select(Item)
                .where(
                    Item.collection_id.in_(cids),
                    Item.minimum_quantity.isnot(None),
                    Item.quantity <= Item.minimum_quantity,
                    Item.archived_at.is_(None),
                )
                .order_by(Item.title)
            )
            return [_item_to_dict(i, db) for i in db.scalars(stmt).all()]

    # ------------------------------------------------------------------
    # Tool: list_shopping_items
    # ------------------------------------------------------------------

    @mcp.tool(
        description=(
            "Return pending shopping / wish-list items for the user. "
            "list_type: groceries | hardware | home_goods | wish_list — "
            "omit to return items from all list types."
        )
    )
    def list_shopping_items(ctx: Context, list_type: str = "") -> list[dict]:
        user_id = _caller_id(ctx)
        with _db_session() as db:
            cids = _readable_collection_ids(db, user_id)
            if not cids:
                return []
            stmt = (
                select(ShoppingItem)
                .where(
                    ShoppingItem.collection_id.in_(cids),
                    ShoppingItem.purchased_at.is_(None),
                )
                .order_by(ShoppingItem.created_at)
            )
            if list_type:
                stmt = stmt.where(ShoppingItem.list_type == list_type)
            rows = db.scalars(stmt).all()
            return [
                {
                    "id": str(r.id),
                    "name": r.name,
                    "quantity": r.quantity,
                    "unit": r.unit,
                    "notes": r.notes,
                    "category_slug": r.category_slug,
                    "list_type": r.list_type,
                    "wish_url": r.wish_url,
                    "wish_priority": r.wish_priority,
                    "collection_id": str(r.collection_id) if r.collection_id else None,
                }
                for r in rows
            ]

    return mcp
