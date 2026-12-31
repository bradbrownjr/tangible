"""Chores endpoints — recurring household tasks not tied to a specific item."""

from __future__ import annotations

import csv
import io
from datetime import UTC, datetime, timedelta

from fastapi import APIRouter, Body, Depends, Header, HTTPException, Query, Response, status
from sqlalchemy import or_, select, update
from sqlalchemy.orm import Session as DBSession

from tangible.auth.deps import AuthContext, collection_role, require_user
from tangible.db import get_session
from tangible.models import Chore, ChoreCompletion, Collection, Item
from tangible.models.base import as_utc, completion_time, nulls_last
from tangible.schemas import (
    ChoreCompletePayload,
    ChoreCompletionRead,
    ChoreCreate,
    ChoreRead,
    ChoreUpdate,
)
from tangible.schemas.maintenance import QuickChorePayload

router = APIRouter(tags=["chores"])

_EDITOR_ROLES = {"editor", "owner"}
_VIEWER_ROLES = {"viewer", "editor", "owner"}


def _require_role(
    db: DBSession, auth: AuthContext, collection_id: str, allowed: set[str]
) -> None:
    role = collection_role(db, auth.user, collection_id)
    if role is None or role not in allowed:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Forbidden")


def _check_chore_auth(db: DBSession, auth: AuthContext, chore: Chore, allowed: set[str]) -> None:
    """Authorise access to a chore, supporting both collection-scoped and standalone chores."""
    if chore.collection_id is not None:
        _require_role(db, auth, chore.collection_id, allowed)
    else:
        if chore.owner_user_id != auth.user.id:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Forbidden")


def _compute_next_due(chore: Chore) -> None:
    if chore.next_due_at is not None:
        return
    if chore.interval_days is None:
        return
    base = chore.last_completed_at or datetime.now(UTC)
    chore.next_due_at = base + timedelta(days=chore.interval_days)


def _find_replay(
    db: DBSession, auth: AuthContext, idempotency_key: str | None, collection_id: str | None
) -> Chore | None:
    """Return the chore an earlier attempt with the same key already created."""
    if not idempotency_key:
        return None
    chore = db.scalar(select(Chore).where(Chore.idempotency_key == idempotency_key))
    if chore is None:
        return None
    _check_chore_auth(db, auth, chore, _EDITOR_ROLES)
    if chore.collection_id != collection_id:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT, detail="Idempotency-Key already used"
        )
    return chore


def _is_replayed_completion(db: DBSession, idempotency_key: str | None, chore_id: str) -> bool:
    """Whether an earlier attempt with the same key already completed the chore."""
    if not idempotency_key:
        return False
    completed = db.scalar(
        select(ChoreCompletion.chore_id).where(ChoreCompletion.idempotency_key == idempotency_key)
    )
    if completed is not None and completed != chore_id:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT, detail="Idempotency-Key already used"
        )
    return completed is not None


@router.get("/chores", response_model=list[ChoreRead])
def list_standalone_chores(
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> list[ChoreRead]:
    """List chores owned by the current user that are not tied to any collection."""
    rows = db.scalars(
        select(Chore)
        .where(
            Chore.owner_user_id == auth.user.id,
            Chore.collection_id.is_(None),
            or_(Chore.interval_days.isnot(None), Chore.last_completed_at.is_(None)),
        )
        .order_by(*nulls_last(Chore.next_due_at))
    ).all()
    return [ChoreRead.model_validate(r) for r in rows]


@router.post("/chores", response_model=ChoreRead, status_code=status.HTTP_201_CREATED)
def create_standalone_chore(
    payload: ChoreCreate,
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key", max_length=128),
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> ChoreRead:
    """Create a standalone chore not tied to any collection."""
    existing = _find_replay(db, auth, idempotency_key, None)
    if existing is not None:
        return ChoreRead.model_validate(existing)
    chore = Chore(
        owner_user_id=auth.user.id, idempotency_key=idempotency_key, **payload.model_dump()
    )
    _compute_next_due(chore)
    db.add(chore)
    db.commit()
    db.refresh(chore)
    return ChoreRead.model_validate(chore)


@router.get("/collections/{collection_id}/chores", response_model=list[ChoreRead])
def list_chores(
    collection_id: str,
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> list[ChoreRead]:
    _require_role(db, auth, collection_id, _VIEWER_ROLES)
    rows = db.scalars(
        select(Chore)
        .where(
            Chore.collection_id == collection_id,
            or_(Chore.interval_days.isnot(None), Chore.last_completed_at.is_(None)),
        )
        .order_by(*nulls_last(Chore.next_due_at))
    ).all()
    return [ChoreRead.model_validate(r) for r in rows]


@router.post(
    "/collections/{collection_id}/chores",
    response_model=ChoreRead,
    status_code=status.HTTP_201_CREATED,
)
def create_chore(
    collection_id: str,
    payload: ChoreCreate,
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key", max_length=128),
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> ChoreRead:
    _require_role(db, auth, collection_id, _EDITOR_ROLES)
    if db.get(Collection, collection_id) is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Collection not found")
    existing = _find_replay(db, auth, idempotency_key, collection_id)
    if existing is not None:
        return ChoreRead.model_validate(existing)
    chore = Chore(
        collection_id=collection_id, idempotency_key=idempotency_key, **payload.model_dump()
    )
    _compute_next_due(chore)
    db.add(chore)
    db.commit()
    db.refresh(chore)
    return ChoreRead.model_validate(chore)


@router.get("/chores/{chore_id}", response_model=ChoreRead)
def get_chore(
    chore_id: str,
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> ChoreRead:
    chore = db.get(Chore, chore_id)
    if chore is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")
    _check_chore_auth(db, auth, chore, _VIEWER_ROLES)
    return ChoreRead.model_validate(chore)


@router.patch("/chores/{chore_id}", response_model=ChoreRead)
def update_chore(
    chore_id: str,
    payload: ChoreUpdate,
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> ChoreRead:
    chore = db.get(Chore, chore_id)
    if chore is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")
    _check_chore_auth(db, auth, chore, _EDITOR_ROLES)
    for k, v in payload.model_dump(exclude_unset=True).items():
        setattr(chore, k, v)
    db.commit()
    db.refresh(chore)
    return ChoreRead.model_validate(chore)


@router.delete("/chores/{chore_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_chore(
    chore_id: str,
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> None:
    chore = db.get(Chore, chore_id)
    if chore is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")
    _check_chore_auth(db, auth, chore, _EDITOR_ROLES)
    db.delete(chore)
    db.commit()


@router.post("/chores/{chore_id}/complete", response_model=ChoreRead)
def complete_chore(
    chore_id: str,
    payload: ChoreCompletePayload | None = Body(default=None),
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key", max_length=128),
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> ChoreRead:
    chore = db.get(Chore, chore_id)
    if chore is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")
    _check_chore_auth(db, auth, chore, _EDITOR_ROLES)
    if _is_replayed_completion(db, idempotency_key, chore_id):
        # The first request may have been saved after the chore was read above.
        db.refresh(chore)
        return ChoreRead.model_validate(chore)
    p = payload or ChoreCompletePayload()
    # Everything below looks at the moment the chore was done. For a completion
    # that waited in the Android app, that is before now.
    done_at = completion_time(p.completed_at)
    last_completed_at = as_utc(chore.last_completed_at)
    # One-time chore already completed, or a recurring one completed since:
    # prevent duplicate scoreboard credit
    if last_completed_at is not None and (
        chore.interval_days is None or last_completed_at >= done_at
    ):
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="Chore already completed",
        )
    # Recurring chore not yet due
    next_due_at = as_utc(chore.next_due_at)
    if next_due_at is not None and next_due_at > done_at:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=f"Not due until {next_due_at.date().isoformat()}",
        )
    # Only if nobody completed it since it was read above.
    updated = db.execute(
        update(Chore)
        .where(
            Chore.id == chore_id,
            Chore.last_completed_at.is_(None)
            if last_completed_at is None
            else Chore.last_completed_at == last_completed_at,
        )
        .values(
            last_completed_at=done_at,
            next_due_at=done_at + timedelta(days=chore.interval_days)
            if chore.interval_days
            else None,
        )
        .execution_options(synchronize_session=False)
    )
    if updated.rowcount == 0:
        db.rollback()
        if _is_replayed_completion(db, idempotency_key, chore_id):
            return ChoreRead.model_validate(chore)
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT, detail="Chore already completed"
        )
    db.add(
        ChoreCompletion(
            chore_id=chore_id,
            completed_at=done_at,
            completed_by_user_id=auth.user.id,
            idempotency_key=idempotency_key or None,
            **p.model_dump(exclude={"completed_at"}),
        )
    )
    db.commit()
    db.refresh(chore)
    return ChoreRead.model_validate(chore)


@router.get(
    "/chores/{chore_id}/history",
    response_model=list[ChoreCompletionRead],
)
def chore_history(
    chore_id: str,
    format: str | None = Query(default=None),
    limit: int = Query(default=50, ge=1, le=500),
    skip: int = Query(default=0, ge=0),
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> list[ChoreCompletionRead] | Response:
    chore = db.get(Chore, chore_id)
    if chore is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")
    _check_chore_auth(db, auth, chore, _VIEWER_ROLES)
    rows = db.scalars(
        select(ChoreCompletion)
        .where(ChoreCompletion.chore_id == chore_id)
        .order_by(ChoreCompletion.completed_at.desc())
        .offset(skip)
        .limit(limit)
    ).all()
    completions = [ChoreCompletionRead.model_validate(r) for r in rows]

    if format == "csv":
        buf = io.StringIO()
        writer = csv.writer(buf)
        writer.writerow(["id", "chore_id", "completed_at", "notes", "cost", "currency", "technician"])
        for c in completions:
            writer.writerow([
                c.id, c.chore_id, c.completed_at.isoformat(),
                c.notes or "", c.cost or "", c.currency or "", c.technician or "",
            ])
        return Response(
            content=buf.getvalue(),
            media_type="text/csv",
            headers={"Content-Disposition": f'attachment; filename="chore-{chore_id}-history.csv"'},
        )
    return completions


@router.post("/items/{item_id}/quick-chore", response_model=ChoreRead, status_code=status.HTTP_200_OK)
def quick_chore(
    item_id: str,
    payload: QuickChorePayload,
    db: DBSession = Depends(get_session),
    auth: AuthContext = Depends(require_user),
) -> ChoreRead:
    """Find-or-create a named chore for this item's collection and complete it immediately.

    If a chore with the given name already exists in the collection it is reused.
    If it doesn't exist, one is created with the supplied interval_days.
    Either way the chore is marked complete right now.
    """
    item = db.get(Item, item_id)
    if item is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Item not found")
    _require_role(db, auth, item.collection_id, _EDITOR_ROLES)

    chore = db.scalars(
        select(Chore).where(
            Chore.collection_id == item.collection_id,
            Chore.name == payload.chore_name,
        )
    ).first()

    now = datetime.now(UTC)

    if chore is None:
        chore = Chore(
            collection_id=item.collection_id,
            name=payload.chore_name,
            interval_days=payload.interval_days,
            last_completed_at=now,
            next_due_at=(now + timedelta(days=payload.interval_days)) if payload.interval_days else None,
        )
        db.add(chore)
        db.flush()
    else:
        if payload.interval_days is not None and chore.interval_days is None:
            chore.interval_days = payload.interval_days
        chore.last_completed_at = now
        chore.next_due_at = (
            now + timedelta(days=chore.interval_days) if chore.interval_days else None
        )

    completion = ChoreCompletion(
        chore_id=chore.id,
        completed_at=now,
        notes=payload.notes,
        cost=payload.cost,
        currency=payload.currency,
        technician=payload.technician,
    )
    db.add(completion)
    db.commit()
    db.refresh(chore)
    return ChoreRead.model_validate(chore)
