"""User-related schemas."""

from __future__ import annotations

from datetime import datetime

from pydantic import BaseModel, ConfigDict, EmailStr, Field

# The shortest password ever accepted. "password_min_length" can only raise this.
MIN_PASSWORD_LENGTH = 8


class UserBase(BaseModel):
    username: str = Field(min_length=3, max_length=64)
    email: EmailStr | None = None
    display_name: str | None = Field(default=None, max_length=128)


class UserCreate(UserBase):
    password: str = Field(min_length=MIN_PASSWORD_LENGTH, max_length=255)
    is_admin: bool = False


class UserRead(UserBase):
    model_config = ConfigDict(from_attributes=True)

    id: str
    is_admin: bool
    is_active: bool
    locale: str | None = None
    last_login_at: datetime | None
    created_at: datetime
    enrollment_required: bool = False
