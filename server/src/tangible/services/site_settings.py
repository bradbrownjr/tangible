"""Site-level settings: admin-managed DB overrides on top of env/default values.

Resolution order (highest to lowest):
  1. DB override stored in ``app_settings``
  2. Environment variable (TANGIBLE_* or set via YAML overlay)
  3. Hardcoded default

Sensitive fields are returned as ``"***"`` in the read API to avoid leaking
secrets. Passing ``"***"`` in a PUT request means "leave unchanged".
"""

from __future__ import annotations

import os
from datetime import UTC, datetime
from typing import Any

import structlog
from sqlalchemy import delete, select
from sqlalchemy.orm import Session as DBSession

from tangible.config import Settings
from tangible.models.app_setting import AppSetting
from tangible.schemas.user import MIN_PASSWORD_LENGTH

log = structlog.get_logger(__name__)

# --- Registry ---------------------------------------------------------------

class _Meta:
    __slots__ = ("default", "description", "env_var", "limits", "section", "sensitive", "type")

    def __init__(
        self,
        *,
        type: str,
        env_var: str | None,
        default: Any,
        description: str,
        sensitive: bool,
        section: str,
        limits: tuple[int, int] | None = None,
    ) -> None:
        self.type = type
        self.env_var = env_var
        self.default = default
        self.description = description
        self.sensitive = sensitive
        self.section = section
        self.limits = limits


MANAGED_SETTINGS: dict[str, _Meta] = {
    # --- Security ---
    "require_2fa": _Meta(
        type="bool",
        env_var="TANGIBLE_REQUIRE_2FA",
        default=False,
        description="Require all users to enroll in two-factor authentication before they can access the app",
        sensitive=False,
        section="security",
    ),
    "registration_enabled": _Meta(
        type="bool",
        env_var="TANGIBLE_REGISTRATION_ENABLED",
        default=False,
        description="Allow new users to self-register. The first account can always register.",
        sensitive=False,
        section="security",
    ),
    "password_min_length": _Meta(
        type="int",
        env_var="TANGIBLE_PASSWORD_MIN_LENGTH",
        default=12,
        description="Minimum password length for new or changed passwords (8 to 128)",
        sensitive=False,
        section="security",
        limits=(MIN_PASSWORD_LENGTH, 128),
    ),
    # --- Sessions ---
    "session_ttl_hours": _Meta(
        type="int",
        env_var="TANGIBLE_SESSION_TTL_HOURS",
        default=720,
        description="How long a browser login session stays valid (hours; 720 = 30 days). Applies from the next sign-in.",
        sensitive=False,
        section="sessions",
        limits=(1, 87600),
    ),
    # --- Integrations ---
    "discogs_token": _Meta(
        type="str",
        env_var="TANGIBLE_DISCOGS_TOKEN",
        default=None,
        description="Discogs personal access token. Not used by any lookup yet.",
        sensitive=True,
        section="integrations",
    ),
    "tmdb_api_key": _Meta(
        type="str",
        env_var="TANGIBLE_TMDB_API_KEY",
        default=None,
        description="The Movie Database (TMDb) API key. Not used by any lookup yet.",
        sensitive=True,
        section="integrations",
    ),
    "igdb_client_id": _Meta(
        type="str",
        env_var="TANGIBLE_IGDB_CLIENT_ID",
        default=None,
        description="IGDB (Twitch Developer) client ID. Not used by any lookup yet.",
        sensitive=False,
        section="integrations",
    ),
    "igdb_client_secret": _Meta(
        type="str",
        env_var="TANGIBLE_IGDB_CLIENT_SECRET",
        default=None,
        description="IGDB (Twitch Developer) client secret. Not used by any lookup yet.",
        sensitive=True,
        section="integrations",
    ),
    "upcitemdb_key": _Meta(
        type="str",
        env_var="TANGIBLE_UPCITEMDB_KEY",
        default=None,
        description="UPCitemdb API key. Not used by any lookup yet.",
        sensitive=True,
        section="integrations",
    ),
    "google_books_api_key": _Meta(
        type="str",
        env_var="TANGIBLE_GOOGLE_BOOKS_API_KEY",
        default=None,
        description="Google Books API key for book metadata lookups",
        sensitive=True,
        section="integrations",
    ),
    # --- Email / SMTP ---
    "smtp_host": _Meta(
        type="str",
        env_var="TANGIBLE_SMTP_HOST",
        default=None,
        description="SMTP server hostname for outgoing email notifications",
        sensitive=False,
        section="email",
    ),
    "smtp_port": _Meta(
        type="int",
        env_var="TANGIBLE_SMTP_PORT",
        default=587,
        description="SMTP server port (default 587 for STARTTLS)",
        sensitive=False,
        section="email",
        limits=(1, 65535),
    ),
    "smtp_user": _Meta(
        type="str",
        env_var="TANGIBLE_SMTP_USER",
        default=None,
        description="SMTP login username",
        sensitive=False,
        section="email",
    ),
    "smtp_password": _Meta(
        type="str",
        env_var="TANGIBLE_SMTP_PASSWORD",
        default=None,
        description="SMTP login password",
        sensitive=True,
        section="email",
    ),
    "smtp_from": _Meta(
        type="str",
        env_var="TANGIBLE_SMTP_FROM",
        default=None,
        description="From address used on outgoing emails (e.g. tangible@example.com)",
        sensitive=False,
        section="email",
    ),
    "smtp_starttls": _Meta(
        type="bool",
        env_var="TANGIBLE_SMTP_STARTTLS",
        default=True,
        description="Use STARTTLS when connecting to the SMTP server",
        sensitive=False,
        section="email",
    ),
}


# --- Internal helpers -------------------------------------------------------

_BOOLS = {"1": True, "true": True, "yes": True, "on": True,
          "0": False, "false": False, "no": False, "off": False}


def _parse(key: str, raw: str) -> Any:
    """Return ``raw`` as the setting's type, or raise ``ValueError`` saying why not."""
    meta = MANAGED_SETTINGS[key]
    if meta.type == "bool":
        if raw.strip().lower() not in _BOOLS:
            raise ValueError(f"{key} must be true or false")
        return _BOOLS[raw.strip().lower()]
    if meta.type == "int":
        low, high = meta.limits or (None, None)
        try:
            number = int(raw)
        except ValueError:
            raise ValueError(f"{key} must be a whole number") from None
        if low is not None and not low <= number <= high:
            raise ValueError(f"{key} must be between {low} and {high}")
        return number
    if not raw.strip():
        raise ValueError(f"{key} must not be blank")
    return raw


def _overrides(db: DBSession) -> dict[str, Any]:
    """Return the usable values saved by an admin.

    A value that is not valid is skipped, so that one saved before values were
    checked cannot lock everybody out.
    """
    values: dict[str, Any] = {}
    for row in db.scalars(select(AppSetting)):
        if row.key not in MANAGED_SETTINGS:
            continue
        try:
            values[row.key] = _parse(row.key, row.value)
        except ValueError as exc:
            log.warning("site_setting_ignored", key=row.key, reason=str(exc))
    return values


def _env_source(meta: _Meta) -> str:
    """Return 'environment' if the corresponding env var is explicitly set."""
    if meta.env_var and os.environ.get(meta.env_var) is not None:
        return "environment"
    return "default"


# --- Public API -------------------------------------------------------------

def effective_settings(db: DBSession, settings: Settings) -> Settings:
    """Return ``settings`` with the values saved on the admin page applied.

    Anything in ``MANAGED_SETTINGS`` must be read from here, never from
    ``get_settings()``, or the admin page has no effect on it.
    """
    return settings.model_copy(update=_overrides(db))


def list_site_settings(db: DBSession, settings: Settings) -> list[dict]:
    """Return all managed settings with their current values and source labels."""
    overrides = _overrides(db)
    result = []
    for key, meta in MANAGED_SETTINGS.items():
        if key in overrides:
            effective = overrides[key]
            source = "database"
        else:
            effective = getattr(settings, key)
            source = _env_source(meta)

        is_set = effective is not None and effective != meta.default

        if meta.sensitive and is_set:
            display_value: str | None = "***"
        elif effective is None:
            display_value = None
        elif isinstance(effective, bool):
            display_value = "true" if effective else "false"
        else:
            display_value = str(effective)

        result.append(
            {
                "key": key,
                "value": display_value,
                "is_set": is_set,
                "source": source,
                "type": meta.type,
                "description": meta.description,
                "sensitive": meta.sensitive,
                "section": meta.section,
                "env_var": meta.env_var,
            }
        )
    return result


def apply_site_settings(db: DBSession, updates: dict[str, str | None]) -> None:
    """Upsert or delete setting overrides.

    Rules per key:
    - ``None``   → delete the DB override (revert to env/default)
    - ``"***"``  → skip (sentinel meaning "leave sensitive value unchanged")
    - any str   → upsert

    Raises ``ValueError``, and saves nothing, when a value is not valid.
    """
    for key, value in updates.items():
        if key in MANAGED_SETTINGS and value is not None and value != "***":
            _parse(key, value)
    for key, value in updates.items():
        if key not in MANAGED_SETTINGS:
            continue
        if value is None:
            db.execute(delete(AppSetting).where(AppSetting.key == key))
        elif value == "***":
            pass  # sensitive no-change sentinel
        else:
            row = db.get(AppSetting, key)
            now = datetime.now(UTC)
            if row is None:
                db.add(AppSetting(key=key, value=value, updated_at=now))
            else:
                row.value = value
                row.updated_at = now
    db.flush()
    db.commit()
