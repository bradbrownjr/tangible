"""Who may see or change what on the retro interfaces.

Uses the same roles as the main API. Every page or action that takes an ID
from the client must go through ``can_view`` or ``can_edit``.
"""

from __future__ import annotations

from sqlalchemy import ColumnElement, select
from sqlalchemy.orm import Session

from tangible.auth.deps import collection_role
from tangible.models import Chore, Collection, User


def get_user(db: Session, username: str | None) -> User | None:
    return db.scalar(select(User).where(User.username == username))


def in_users_collections(user: User) -> ColumnElement[bool]:
    """WHERE clause: collections the user owns or is a member of."""
    return (Collection.owner_id == user.id) | Collection.memberships.any(user_id=user.id)


def can_view(db: Session, user: User | None, collection_id: str | None) -> bool:
    if user is None or not collection_id:
        return False
    return collection_role(db, user, collection_id) is not None


def can_edit(db: Session, user: User | None, collection_id: str | None) -> bool:
    if user is None or not collection_id:
        return False
    return collection_role(db, user, collection_id) in {"editor", "owner"}


def can_edit_chore(db: Session, user: User | None, chore: Chore) -> bool:
    """Chores without a collection belong to one user."""
    if chore.collection_id is None:
        return user is not None and chore.owner_user_id == user.id
    return can_edit(db, user, chore.collection_id)
