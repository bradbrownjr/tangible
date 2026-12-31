# Agent Guide for Tangible

This file is the persistent shared memory for any AI assistant working on
Tangible (GitHub Copilot, Claude, etc.). It captures the rules of engagement,
project-specific gotchas, and a registry of every shipped feature so that
large refactors don't silently regress them.

---

## Always / Never Memory Protocol

- If the user says **"always"**, **"never"**, **"remember"**, **"don't"** or
  similar, treat it as a permanent project rule and add it here as a clear,
  testable directive.
- If a rule is not written down in this file, assume it will be forgotten in
  the next session.
- Update / remove rules that turn out to be wrong or outdated rather than
  letting them accumulate.

## Communication Style

- Be brief. Target 1–3 sentences for simple answers.
- Action over explanation — show the change, don't narrate "I'll now…".
- No preambles, no restating the user's request, no apologies for prior
  iterations. Just fix it.
- DRY / KISS / progressive cleanup — remove dead imports / commented blocks
  as you iterate.
- Parallel tool calls when operations are independent.
- For straightforward single-file changes, proceed directly. For large or
  cross-cutting changes, present a plan + open questions + risks first and
  get alignment before writing code.
- Treat every user question as requiring a direct answer; do not silently
  skip questions to start coding.
- No emoji in code, comments, commit messages, or generated docs unless
  explicitly requested.
- No em-dashes in source code or generated text — use commas, periods,
  or parentheses.

## Engineering Principles

- **DRY** — Extract shared logic; don't duplicate.
- **SOLID** — Single-responsibility, open/closed, dependency-inversion.
- **KISS** — Clarity over cleverness. Simple, explicit, maintainable.
- Match the patterns already established in the codebase.
- Progressive cleanup — remove dead imports / commented blocks as you go.

## UI/UX Standards

The full design contract lives in `docs/DESIGN.md`. Read it before any UI
work. The rules below are the enforcement layer; the doc is the spec.

- **ALWAYS** read `docs/DESIGN.md` before adding or restructuring any
  page, component, or screen (web or Android).
- **ALWAYS** pair web UI changes with the equivalent Android change per
  the parity table in `docs/DESIGN.md`. If the Android change is out of
  scope for the current PR, open a TODO in `docs/DESIGN.md` (parity
  table row) with the file path that needs follow-up.
- **NEVER** introduce a visual pattern, component variant, or affordance
  that is not documented in `docs/DESIGN.md`. Extend the doc in the same
  PR — if it's not in the spec, it's not in the product.
- **NEVER** hardcode colors, spacing, radii, font sizes, or icon glyphs.
  Use the design tokens (`web/src/lib/styles.css`,
  `MaterialTheme.colorScheme.*`).
- **NEVER** mix design languages. Tangible is Material 3 only — no
  Bootstrap classes, no iOS HIG patterns, no inline ad-hoc styles
  pretending to be a component.
- **AFTER** any UI change, compare visually against the canonical
  reference for that page type (Collections home for index pages,
  Collection detail for detail pages). If they no longer look like
  siblings, fix it before committing.

## Implementation Discipline

- Only make changes that are directly requested or clearly necessary.
- Don't add features, refactor code, or make "improvements" beyond scope.
- Don't add docstrings, comments, or type annotations to code you didn't
  change.
- Don't add error handling for scenarios that can't happen. Validate at
  system boundaries only.
- Don't create helpers or abstractions for one-time operations.

## Subagent Usage

- Prefer subagents (e.g., `Explore`) for read-only multi-step research
  to avoid cluttering the main conversation. Safe to call in parallel.
- Specify thoroughness explicitly (quick / medium / thorough).
- Subagents are stateless — give them complete context in the prompt
  and tell them exactly what to return.

## Validate Locally Before Pushing

- CI ping-pong (push → wait → fix → push) is the slowest feedback loop.
- If a toolchain is missing locally (JDK, Android SDK, etc.), install it
  once rather than firefighting per CI run. See the local Android build
  block under "Repo-Specific Gotchas" for the one-time setup.
- Symptom of falling into the trap: "fix one error, push, new error,
  fix, push" cycle. Stop and audit holistically.

## Root-Cause Policy

- Never patch symptoms. Identify the underlying cause before fixing.
- Trace the call chain / data flow far enough to understand *why*, not just
  *where*.
- Prefer invasive-but-correct fixes over safe-but-superficial workarounds.
- After a fix, verify the symptom *and* the root cause are gone.

## Regression Check Policy

This is the bar that protects shipped features:

- **Before every commit**, mentally run `git diff --stat`. If deletions
  outnumber additions, or any single file is shrinking by more than ~50
  lines, **explicitly audit** that no shipped behavior is being removed.
- A single commit removing **200+ lines** from one file requires a written
  justification in the commit body (what was removed, why it is safe).
- Before any large file rewrite, list the named features / API routes /
  exported functions present in that file, then confirm each one survives
  the rewrite. Cross-reference against the Feature Registry below.
- **After every targeted edit, read the surrounding ~10 lines** above and
  below the change. Verify that structural markers (braces, indentation
  blocks, closing tags, closing parentheses) are still balanced and that
  no dangling fragment was left behind. This applies regardless of language.
  A structurally broken file will compile-error at a point far from the
  edit, making root-cause diagnosis slow.
- Run the full local test suite after any multi-file change or any deletion
  of a non-trivial block:
  - Server: `cd server && uv run ruff check . && uv run pytest -q`
  - Web: `cd web && npm run check && npm run build`
  - Android is CI-only in this dev environment (no JDK locally).
- After pushing, watch the CI run. A regression that goes green locally but
  red in CI is still a regression — fix forward, don't disable the check.

## Commit & Release Policy

- Imperative mood; the body explains *what* changed and *why*.
- One logical change per commit. Don't batch unrelated work.
- Never commit broken builds, failing tests, or unresolved lint errors.
- After each major feature or bug fix, commit and push once local validation passes (`git add -A && git commit && git push`).
- The user does not currently use the `Co-authored-by: Copilot` trailer.
  Don't add it unless asked.
- The user has given standing approval for changelog wording and releases while
  Tangible is not public facing yet (2026-12-29). Ask again once it is.

### Release procedure

**STOP before running any `git commit` for a release.** The CHANGELOG entry
is not optional and is not a "do it later" item. The `release.yml` workflow
reads `CHANGELOG.md` to populate the GitHub Release body -- a missing entry
means the published release has no description. If you are about to run a
release commit and `CHANGELOG.md` does not already have a `## [X.Y.Z]`
section for this version, write it first.

A new version requires four file edits, one CHANGELOG entry, and a tag
push. The `release.yml` workflow auto-publishes the GitHub Release from the
tag and the matching `## [X.Y.Z]` section of `CHANGELOG.md`.

1. Bump version in **all four files every release, no exceptions**:
   - `server/src/tangible/__init__.py` (`__version__`)
   - `server/pyproject.toml` (`version`)
   - `web/package.json` (`"version"`)
   - `android/app/build.gradle.kts` -- bump **both** `versionCode` (integer,
     increment by 1) **and** `versionName` (string, match the release tag).
     Even if no Android code changed, `versionName` must match the tag so
     `Settings → About` in the app always reflects the current release.
     Skipping this causes two user-visible problems:
     1. The app displays a stale version string (e.g. "0.25.25" while the
        release is "0.25.27").
     2. **Obtainium permanently shows a pending update** because it compares
        `versionName` in the APK against the GitHub release tag. A mismatch
        means every Obtainium user sees a false update notification that
        never resolves.
2. Add a `## [X.Y.Z] — YYYY-MM-DD` section to `CHANGELOG.md` describing the
   release in user-facing terms.
3. Commit, push, then `git tag -a vX.Y.Z -m "..." && git push origin vX.Y.Z`.
4. `release.yml` creates the GitHub Release. `release-image.yml` builds the
  multi-arch GHCR image at `:X.Y.Z`, `:X.Y`, `:X`. `android.yml` now runs on
  PRs, version tags, or manual dispatch only (not every push to `main`);
  signed APK upload requires `ANDROID_KEYSTORE_BASE64` etc. and is currently
  disabled until the user explicitly wants a release.

## Definition of Done

- Solves the validated root cause.
- Code is DRY / KISS, with no dead imports or commented-out blocks.
- Test suite passes locally for the affected component.
- `ruff check` / `svelte-check` / lint clean.
- Documentation updated (`CHANGELOG.md` for user-facing changes;
  `AGENTS.md` for new rules / gotchas; `docs/DESIGN.md` for new UI
  patterns; `README.md` only when needed). **CHANGELOG.md must be
  updated before the release commit, not after.**
- Update the user/admin guides whenever shipped behavior changes:
  `docs/user-guide.md` for web/server user workflows,
  `docs/android-user-guide.md` for Android workflows,
  `docs/admin-guide.md` for operator-facing behavior/config/upgrade notes.
  User/admin-facing features are not done until the relevant guides are caught up.
- **`CHANGELOG.md` is the source for the in-app "What's new" modal** —
  every user-facing change must land in `CHANGELOG.md` under
  `## [Unreleased]` (or the active version). The web client fetches
  `/changelog` and renders it; an out-of-date CHANGELOG ships
  out-of-date release notes to every user. Keep entries terse and
  user-oriented (no internal refactor noise).
- Committed and pushed; CI green on `main`.

## Phase Completion Guardrail ⚠️

**CRITICAL: Never change a phase from "in progress" to "✅ COMPLETE" without explicit audit:**

1. **Read the full ROADMAP section** for the phase top-to-bottom.
2. **Check for "pending", "planned", or "deferred"** — If any requirements remain in those states, the phase is NOT complete.
3. **Verify implementation** — For each listed requirement, confirm:
   - Code exists and is in the repo
   - Tests pass locally (`pytest`, `npm run check`, etc.)
   - ROADMAP, CHANGELOG, and code descriptions match
4. **Before marking done, ask the user:** "Ready to mark Phase X complete?" rather than auto-completing. This is a checkpoint to prevent premature closure (happens too easily with large multi-part phases).
5. **If in doubt, stop short** — Leave the phase "in progress" and summarize what's done vs. pending. The user will clarify scope.

This is a learned rule: Phase 10 and early Phase 11 were marked complete prematurely, causing wasted tokens on audit and rework. The guardrail prevents repeating that pattern.

---

## Project Layout

```
tangible/
├── server/              # FastAPI + SQLAlchemy + Alembic (Python 3.12, uv, ruff, pytest)
│   ├── src/tangible/
│   │   ├── api/         # Routers (auth, items, collections, sync, meta, ...)
│   │   ├── models/      # SQLAlchemy models
│   │   ├── schemas/     # Pydantic schemas
│   │   ├── importers/   # CLZ, generic CSV, JSON backup
│   │   ├── hardening.py
│   │   ├── observability.py
│   │   ├── bootstrap.py
│   │   ├── cli.py
│   │   └── main.py
│   ├── alembic/         # Migrations (shipped to /opt/tangible/share/tangible/alembic in image)
│   └── tests/           # pytest
├── web/                 # SvelteKit 3 / Svelte 5 runes / adapter-static
│   └── src/{lib,routes,app.html}
├── android/             # AGP 8.7.2, Kotlin 2.0.21, Hilt, Room, Compose
│   └── app/src/main/java/io/github/bradbrownjr/tangible/
├── docker/              # Compose examples (standard / postgres / unraid)
├── Dockerfile           # Multi-stage; runs as non-root via PUID/PGID/UMASK
├── .github/workflows/   # ci.yml, release-image.yml, android.yml, release.yml
└── CHANGELOG.md         # User-facing release notes
```

## Tech Stack Versions

- Python 3.12, FastAPI 0.115, SQLAlchemy 2, Alembic, slowapi, structlog, prometheus-client 0.21, uv 0.5.4
- Node 22.17+, SvelteKit 3, Svelte 5, TypeScript 6, adapter-static (SvelteKit options live in `web/vite.config.ts`; import shared code as `#lib/file.ts`)
- Kotlin 2.0.21, AGP 8.7.2, KSP `2.0.21-1.0.28` (KSP1 worker forced — see gotchas)
- Compose BOM 2024.11, Hilt 2.52, Room 2.6.1, WorkManager 2.10
- Docker buildx multi-arch (linux/amd64, linux/arm64) → GHCR

## CI Gates (must stay green)

`ci.yml` runs on every push and pull request.

- **CI / Server (lint + tests)** — `uv run ruff check .` clean, `uv run pytest -q` all passing.
- **CI / Web (check + build)** — `npm run check` 0 errors, `npm run build` succeeds.
- **CI / Dependency audit** — `pip-audit` + `npm audit` (soft-fail today; tighten later).
- **CI / Docker build (smoke)** — image builds and `/api/healthz` answers within timeout.
- **Android / Lint, test, build APK** — `:app:lintDebug`, `:app:testDebugUnitTest`, `:app:assembleDebug`.
- **Release Docker image** — multi-arch push to `ghcr.io/bradbrownjr/tangible`.
- **Release** — auto-publish GitHub Release on `v*.*.*` tag.

All workflows opt into Node 24 via `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24=true`.

---

## Repo-Specific Gotchas

These are bugs we have hit. Re-introducing any of them is a regression.

### `.gitignore` patterns must be root-anchored when they collide with source

Bare `data/` and `config/` rules silently untracked the entire
`android/.../data/` Kotlin source package. **Always use `/data/`, `/config/`
(leading slash) for repo-root runtime dirs.** Never use bare directory names
that could match a source package anywhere in the tree.

### Alembic migrations must be shipped into the Docker image

The runtime image installs Tangible as a wheel under `/opt/tangible`, so
`alembic/` and `alembic.ini` next to `server/src` are not present at
runtime. The Dockerfile copies them to `/opt/tangible/share/tangible/` and sets
`TANGIBLE_ALEMBIC_DIR`. `bootstrap._find_alembic_dir()` honors this env var,
falls back to the dev repo layout, then to `<sys.prefix>/share/tangible/alembic`.
**If you add new migrations, no Dockerfile change is needed**, but if you
ever move `alembic/` you must update both copies.

### The Docker image installs from `server/uv.lock`

The Dockerfile runs `uv sync --frozen`, so the image has exactly the versions
in `uv.lock`. After changing `server/pyproject.toml`, run `uv lock` and commit
both files. Do not go back to `uv pip install ./server`: it ignores the lock
and takes the newest release of everything, untested.

`readme` in `server/pyproject.toml` must point inside `server/`. Hatchling
1.32 and later refuse `../README.md` and the package does not build.

### `0001_initial` builds tables from the current models

A new database already has every current column and table before later
migrations run. Any migration that adds a column or table must first check
whether it exists (see `0003` and `0004`), or fresh installs crash.

### MCP tools take the user from the token, never as an argument

Tools in `api/mcp_server.py` call `_caller_id(ctx)`. Do not add a `user_id`
parameter: tool arguments come from the AI client, so any caller could name
somebody else. The endpoint only works while `run_mcp()` is active in the app
lifespan.

### No `+page.server.ts` files in the web app

The web app is a static build with no server behind its routes. A
`+page.server.ts` makes the browser ask for `__data.json`, get `index.html`
back, and show an error page. Use `+page.ts`.

### SQLite returns dates without a time zone

Wrap stored dates in `as_utc()` (`models/base.py`) before comparing them with
`datetime.now(UTC)`, or the request fails with a `TypeError`.

### Do not use `nullslast()` in queries

MySQL and MariaDB answer `NULLS LAST` with a syntax error, and the tests only run
on SQLite. Use `order_by(*nulls_last(column))` from `models/base.py`.

### Completing a chore or task is a conditional UPDATE

`complete_chore` and `complete_task` write only if nobody completed it since it was
read. Setting the fields on the loaded object instead lets two requests both count.

### Retro pages need their own access check

The retro HTTP and telnet servers read the database directly, so nothing in
`auth/deps.py` protects them. Any handler that takes an ID from the client must
call `can_view` or `can_edit` from `retro/access.py`. `table_row()` escapes
every cell unless it is `Markup`; build links with `link()`.

### Admin page settings are read through `effective_settings`

Settings in `MANAGED_SETTINGS` (`services/site_settings.py`) can be changed on
the admin page. Read them with `Depends(get_effective_settings)` or
`effective_settings(db, settings)`. `get_settings()` only has the environment
values, so using it makes the admin page do nothing. New number settings need
`limits`, because a bad value now takes effect.

### `settings.secret_key` is None on a default install

It only holds a key the operator set. Anything that signs data must call
`load_or_create_secret_key(settings.secret_key, settings.config_dir)`. Using the
setting directly broke two-factor sign-in on every default install.

### Android sign-in must not use the shared HTTP client as it is

`BaseUrlInterceptor` sends every request to the saved server. `SignInClient`
removes it (and `AuthInterceptor`), because the user may be typing another
address. The app tells a wrong code from an expired ticket by the server's
`"Invalid TOTP code"` text; `test_totp.py` and `SignInClientTest` pin it.

### `require_user` also enforces "Require 2FA"

Use `require_user` (or `require_admin`, which builds on it) on every endpoint.
`require_signed_in` skips that check and is only for `/auth/me` and setting up
two-factor. `test_require_2fa.py` calls every endpoint in the API and fails if a
new one is reachable without it. Tokens get 401, not 403, so the Android app
signs out and keeps its queued changes.

### Queued Android changes must survive anything but a real refusal

`MutationDrainer` deletes a queued change only when the server has it. A 4xx with
a JSON `detail` is Tangible's own refusal: the row gets a `refused_status` and
`RefusedChangesDialog` shows it until the user closes it. Never delete a refused
change silently. The one exception is 409 on a purchase or on completing a task, which
means it was already done. For a chore it can also mean that it is not due, so
that one is shown. Server errors, timeouts, 401 and a reverse proxy's error page
all keep the change waiting.

Add new offline changes through `MutationQueue.sendOrQueue()`, pass on the
`Idempotency-Key` it gives, and make sure the endpoint handles a repeat of that key.
A new shopping entry has its own ID instead (`newId()`, `ShoppingItemCreate.id`), so
later changes in the queue can refer to it before the server has it. Put
a `name` in the payload and add the type to `RefusedChangesDialog.kt`.

`DatabaseModule` uses `fallbackToDestructiveMigration()`, so raising the Room
version without a migration deletes everything still waiting in the queue. See
`MIGRATION_10_11`. Copy the `CREATE TABLE` text from the generated
`TangibleDatabase_Impl.kt`: Room refuses a table that differs at all.

### Android screens show saved data first

Follow "Android: saved data first" in `docs/DESIGN.md`. A new copy of server data
must also be emptied in `TangibleDatabase.clearServerData()`, or the next account
on the phone sees it, and refreshed in `ServerData.refresh()`.

Save server data only inside `SavedCopy.refresh()` and `SavedCopy.change()`. They
drop answers for an account that has signed out and answers read before a change
that was sent since. Without that, a late answer shows one account's data to the
next, or puts a restocked item back on the list to be restocked twice.

Send changes that may wait with `MutationQueue.sendOrQueue()`. `ServerStatus` turns
a reverse proxy's 502 to 504 into an `IOException`, and tells it from Tangible's own
error by the body, which always starts with `{"detail":`.

Completions of one chore must reach the server in order, because it refuses one that
is older than the last. So must changes to one shopping entry, because it has to be
added first. `sendOrQueue` queues a second one behind a waiting first, and
`MutationDrainer` holds back the later ones when one has to be tried again (see
`sentInOrder`). If adding an entry is refused, the later ones are refused with it.

The tabs next to the open one stay loaded and do not refresh when the user opens
them. A change that shows up on another tab has to refresh that saved copy itself.

Forms send only the fields that differ from what they opened with (`putChanged`,
`fieldsBody`). A form can be opened from an old saved copy.

`GET /items` returns 100 items unless asked for more, and never more than 500.
`ItemRepository.refreshIn` reads page by page. A single request silently cuts off
large collections.

Thumbnails are downloaded by `ThumbnailWorker`, never during a sync. Keep its charging
and unmetered constraints: Android gives an app as little as ten minutes of background
time in hours, and sending queued changes has to fit in the same time. Keep them out
of Coil's cache too, which would download all of them again when they do not fit.

An entry whose `list_type` is not the slug of one of the user's lists is never shown.
Take the list from `listFor()` or from the open list, never a fixed name.

In the shopping feed, only `source.kind == "depleted_item"` means an out-of-stock
item. Entries people add can have a `source.item_id` too.

### Loopback hosts must always be in `allowed_hosts`

The container `HEALTHCHECK` curls `http://127.0.0.1:8000/api/healthz`. If
`TrustedHostMiddleware` rejects loopback names, the container never goes
healthy and CI's docker smoke test fails with a stream of HTTP 400s.
`config.Settings.model_post_init` injects `localhost`, `127.0.0.1`, `::1`
into `allowed_hosts` automatically; do not remove that block.

### Dates are UTC everywhere, and midnight UTC means "no time"

SQLite and MySQL store no time zone. Declare every date column as `UtcDateTime`
(`models/base.py`), never `DateTime(timezone=True)`, so the API always sends a
zone and an offset sent by a client is converted instead of dropped.

A date without a time (use-by, chore due date) is stored as midnight UTC and must
not be converted to local time, or it moves to the day before. In clients, read
and write dates only through `web/src/lib/dates.ts` and Android `data/Dates.kt`,
not `new Date(iso)`, `toISOString().slice(...)` or `take(10)`.

### Retro servers are LAN only and skip two-factor on purpose

The retro HTTP, Telnet and Gopher servers accept accounts that use two-factor
sign-in with just a password. Do not block those accounts: two-factor is for the
public HTTPS site and the Android API.

### KSP2 AA worker is broken on our toolchain

KSP `2.0.21-1.0.27` and `1.0.28` both crash in the AA worker with
`unexpected jvm signature V` on Hilt processors at Kotlin 2.0.21.
`android/gradle.properties` sets `ksp.useKSP2=false`; the legacy KSP1
worker doesn't have this codepath. Re-enable only after upstream fixes
the AA worker.

### slowapi limit-providers must be static strings, not callables

In our slowapi version, the dynamic `limit-from-request` callable is
invoked with zero args, which breaks any signature taking `request`. Keep
`DEFAULT_GLOBAL_LIMIT` and `DEFAULT_LOGIN_LIMIT` as module-level string
constants in `tangible/hardening.py`. Also keep `headers_enabled=False` —
`True` requires a `response: Response` parameter on every route or all
routes 500.

### CSRF middleware must allow missing `Origin` header

Modern browsers always send `Origin` on cross-origin requests, but
TestClient and many CLIs do not send one at all. `OriginCsrfMiddleware`
allows requests with no `Origin` so tests and bearer-auth API clients work.

### Ruff `B008` is globally ignored

FastAPI's `Depends(...)`, `Query(...)`, `Body(...)` idiom requires call
expressions in default arguments. `B008` (function-call-in-default) is in
the global ignore list with an explanation comment. Don't re-enable.

### `okhttp3.JavaNetCookieJar` lives in `okhttp-urlconnection`, not core

It is shipped as a separate artifact. Add `okhttp-urlconnection` (same
version ref as `okhttp`) to `gradle/libs.versions.toml` and reference it
from `app/build.gradle.kts`. Importing it from `okhttp` core gives an
unresolved-reference KSP failure.

### CameraX `ImageProxy.image` opt-in needs BOTH annotation and `lint.xml`

`androidx.camera.core.ExperimentalGetImage` is enforced by lint, not the
compiler. Lint's opt-in propagation through deeply nested lambdas
(`AndroidView` factory → `ProcessCameraProvider` listener →
`ImageAnalysis.setAnalyzer`) is unreliable. Use both:
1. `@OptIn(ExperimentalGetImage::class)` on the enclosing composable.
2. Project-wide opt-in in `android/app/lint.xml` wired via
   `lint { lintConfig = file("lint.xml") }` in `app/build.gradle.kts`.

### Backtick test names cannot contain JVM-illegal method chars

JUnit backtick names compile to JVM method names, which forbid
`.;[]/\<>:`. So `` `round-trips dto -> entity -> dto` `` fails with
`Name contains illegal characters: >`. Use `to`/`then`/`-` instead of
arrows, slashes, dots, etc.

### New Kotlin types used in a file must be explicitly imported

Kotlin does not auto-import. Any new DTO or class introduced into a
file (even from the same package's sibling module) requires an explicit
`import` statement. Always verify imports compile after adding a new
type reference — the compiler error is `Unresolved reference 'XyzDto'`
cascading into multiple spurious secondary errors. Caught too late in CI.

Example: adding `availableCategories: List<CategoryDto>` to `ShoppingListUi`
without `import io.github.bradbrownjr.tangible.data.remote.CategoryDto`
caused 8 compile errors across the file.

### Android `strings.xml` — new strings must be added to ALL locale files

Android lint (`MissingTranslation`) is **an error, not a warning** and
will fail the build. When adding any `<string name="...">` to
`values/strings.xml`, immediately add translations for the same key in:
`values-de/`, `values-es/`, `values-fr/`, `values-it/`, `values-ja/`,
`values-zh-rCN/`.

If a good translation is not available, use `tools:ignore="MissingTranslation"`
on the element in the base file rather than shipping untranslated text or
skipping the locales.

### Removing a wrapper composable — delete BOTH its opening AND closing brace

When removing a wrapper composable (e.g. `Box`, `Column`, `Card`) that
wraps other composables, you must delete both the opening call **and** its
matching closing `}`. Deleting only the opening leaves a stray `}` that
unbalances the brace tree. Kotlin's parser then treats everything after the
imbalance point as top-level declarations, producing a cascade of
`Expecting a top level declaration` / `Function declaration must have a name`
errors from KSP, not from `kotlinc` directly.

To catch this before pushing: after any composable-wrapper removal, count
that the nesting depth at the end of the function is zero (i.e. the final
`}` of the outermost composable closes at the correct indentation level).

### Local Android build environment (no toolchain in dev container)

**The Android toolchain IS installed in this dev container** — JDK 17 at
`/usr/lib/jvm/java-17-openjdk-amd64`, SDK at `~/android-sdk`. **Always
run the local Android build before pushing any change to `android/`**, do
not rely on CI to catch syntax errors. v0.17.13 through v0.17.17 all
shipped with a broken `ShoppingListScreen.kt` because each release
trusted CI to run later, and CI failures snowballed into 4 patch
releases. One local build run takes ~5 minutes; four CI failures take
hours.

The minimum local check before any tag:

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
       ANDROID_HOME=$HOME/android-sdk \
       PATH=$HOME/android-sdk/cmdline-tools/latest/bin:$PATH
cd android && ./gradlew :app:lintDebug :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

If the toolchain is ever absent, install it once with:

```bash
apt-get install -y --no-install-recommends openjdk-17-jdk-headless unzip
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64

# Bootstrap gradle-wrapper.jar (gitignored):
curl -fsSL -o /tmp/g.zip https://services.gradle.org/distributions/gradle-8.10.2-bin.zip
unzip -q /tmp/g.zip -d /tmp/g
cd android && /tmp/g/gradle-8.10.2/bin/gradle wrapper --gradle-version 8.10.2 --distribution-type bin

# Android SDK (compileSdk=35):
mkdir -p ~/android-sdk/cmdline-tools && cd ~/android-sdk/cmdline-tools
curl -fsSL -o tools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
unzip -q tools.zip && mv cmdline-tools latest
export ANDROID_HOME=$HOME/android-sdk
export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
yes | sdkmanager --licenses >/dev/null
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"

cd /home/vscode/code/tangible/android
./gradlew :app:lintDebug :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

Lint emits a wall of `WARNING: Missing analysis API method ...
NoWriteActionInAnalyseCallChecker` from AGP 8.7.2's bundled lint vs.
Kotlin 2.0.21 analysis API — known noise, not actionable.

---

## Design Language Tokens

These token names are the shared contract between the web CSS and Android
theme. When adding spacing, typography, or color to either platform, use the
matching token from this table rather than inventing new ones.

### Spacing scale

| Web CSS var | Value | Android dp equivalent |
|---|---|---|
| `--space-1` | 4px | 4 dp |
| `--space-2` | 8px | 8 dp |
| `--space-3` | 12px | 12 dp |
| `--space-4` | 16px | 16 dp |
| `--space-6` | 24px | 24 dp |
| `--space-8` | 32px | 32 dp |
| `--space-12` | 48px | 48 dp |
| `--space-16` | 64px | 64 dp |

### Type scale

| Web CSS var | Value | Android M3 equivalent |
|---|---|---|
| `--text-xs` | 12px | `labelSmall` |
| `--text-sm` | 14px | `bodyMedium` |
| `--text-base` | 16px | `bodyLarge` |
| `--text-lg` | 18px | `titleMedium` |
| `--text-xl` | 20px | `titleLarge` |
| `--text-2xl` | 24px | `headlineMedium` |

### Surface layers (light/dark adaptive)

| Web CSS var | Purpose | Android token |
|---|---|---|
| `--bg` | Page background | `MaterialTheme.colorScheme.background` |
| `--surface` | Card / panel surface | `MaterialTheme.colorScheme.surface` |
| `--surface-2` | Elevated or nested surface | `MaterialTheme.colorScheme.surfaceVariant` |
| `--border` | Dividers and borders | `MaterialTheme.colorScheme.outlineVariant` |

### Accent palette

| Name | Hex | Web CSS var | Android usage |
|---|---|---|---|
| Tangible violet | `#A78BFA` | `--accent` | `MaterialTheme.colorScheme.primary` (default theme) |
| Granite teal | `#22A88E` | n/a (collection-specific) | `MaterialTheme.colorScheme.primary` (granite theme) |

### Rules

- Web: all spacing in component styles must use `var(--space-N)` or existing
  CSS custom properties, not raw pixel or rem values.
- Android: use `MaterialTheme.colorScheme.*` and `MaterialTheme.typography.*`
  tokens; hardcoded hex values are only acceptable in `Color.kt` definitions.
- Border radius: web uses `var(--radius-sm/md/lg/full)`; Android uses
  `RoundedCornerShape(4/8/16/50.dp)` aligned to those same sizes.
- Interactive tap targets: minimum 44px / 44 dp (`var(--tap-min)` on web).

### Iconography

- **Sole icon source (web):** all icons must use `<Icon name="lucide-name" />` from
  `#lib/Icon.svelte`. Never add bare `<svg>` elements to `.svelte` files (except
  inside `Icon.svelte` itself and `branding/` directories).
- **No glyph substitutes:** do not use Unicode characters as icon replacements
  (e.g. `↑ ↓ ▴ ▾ ▲ ▼ ✕ ✓`). Replace with the appropriate `<Icon>` component.
  Prose text, `aria-label` values, and user-authored content are exempt.
- **Enforcement:** `npm run check-icons` (wired into `npm run check`) flags bare
  `<svg>` elements and glyph-icon Unicode in `.svelte` source files.
- **Android:** use Material Icons from the `androidx.compose.material.icons`
  package; do not embed custom vector drawables unless no Material icon matches.

---

## Feature Registry

Compact checklist of shipped user-facing features keyed to their primary
implementation files. **Before any large refactor, verify every row touching
the affected file column is preserved.**

| Feature | Key file(s) | Key identifiers |
|---|---|---|
| Local auth (register, login, password) | `server/src/tangible/api/auth.py`, `auth/service.py`, `auth/passwords.py` | `register`, `login`, `Argon2`, `create_user` |
| API tokens (CLI / mobile) | `server/src/tangible/api/auth.py` | `POST/GET/DELETE /auth/tokens`, `create_token` |
| Sessions / cookie auth | `server/src/tangible/auth/session.py`, `api/auth.py` | `SessionInfoDto`, cookie name from settings |
| TOTP 2FA | `server/src/tangible/api/auth.py`, `models/user.py`, `alembic/versions/0033_totp.py`, `web/src/routes/settings/+page.svelte`, `web/src/routes/login/+page.svelte`, android `data/auth/SignInClient.kt`, `ui/screen/login/LoginScreen.kt` | `totp_enabled`, `totp_secret`, `totp_backup_codes`, `POST /auth/totp/setup`, `POST /auth/totp/verify`, `DELETE /auth/totp`, `POST /auth/totp/confirm-login` |
| Account export + deletion | `server/src/tangible/api/auth.py` | `GET /auth/me/export`, `DELETE /auth/me`, `AccountDeleteRequest` |
| Collections CRUD | `server/src/tangible/api/collections.py`, `models/collection.py` | `GET/POST/PATCH/DELETE /collections` |
| Items CRUD + filtering | `server/src/tangible/api/items.py`, `models/item.py` | `GET/POST/PATCH/DELETE /items`, `?search`, `?type` |
| Location hierarchy (tree, item.location_id) | `server/src/tangible/api/locations.py`, `models/location.py`, `web/src/routes/collections/[id]/locations/+page.svelte`, android `data/local/TangibleDatabase.kt` (`LocationEntity`/`LocationDao`) | `GET/POST/PATCH/DELETE /collections/{id}/locations`, `home\|floor\|room\|zone\|container`, `Item.location_id` |
| Tags / item-tags | `server/src/tangible/api/tags.py`, `models/tag.py` | `tag`, `item_tag` |
| Contacts + loans | `server/src/tangible/api/loans.py`, `models/{contact,loan}.py` | `loan`, `contact` |
| Photos (multipart, sha256 dedupe) | `server/src/tangible/api/photos.py`, `models/photo.py` | `POST /photos`, `_photo_path` |
| Photo thumbnails (lazy 400x400 JPEG) | `server/src/tangible/api/photos.py` | `GET /photos/{id}/thumbnail`, `_ensure_thumbnail`, `_thumbnail_path` |
| Photo drag-to-reorder | `server/src/tangible/api/photos.py`, `web/src/lib/PhotoGallery.svelte` | `PUT /items/{id}/photos/reorder`, `PhotoReorderEntry`, `ondragstart/ondragover/ondragend` |
| Item custom sort order | `server/src/tangible/models/item.py`, `api/items.py`, `schemas/item.py`, `alembic/versions/0032_item_sort_order.py` | `sort_order`, `PUT /items/reorder`, `ItemReorderEntry`, `sort_by=sort_order` |
| Tag filter chips (AND/OR) | `server/src/tangible/api/items.py`, `web/src/routes/collections/[id]/+page.svelte` | `tag_ids`, `tag_mode`, `toggleTagFilter`, `.tag-chip`, `.tag-mode-toggle` |
| Field-suggestions type-ahead | `server/src/tangible/api/collections.py`, `web/src/routes/collections/[id]/+page.svelte` | `GET /{id}/field-suggestions`, `_ALLOWED_SUGGESTION_FIELDS`, `conditionSuggestions`, `creatorSuggestions` |
| Manual / asset bundles | `server/src/tangible/api/manual_bundles.py`, `models/manual_bundle.py`, `web/src/routes/collections/[id]/bundles/+page.svelte`, android `data/repo/Repositories.kt` (`BundleRepository`) | `GET/POST/PATCH/DELETE /collections/{id}/bundles`, `POST /bundles/{id}/assets`, `POST /bundles/{id}/items/{item_id}` |
| Sync (CRDT changes + snapshots) | `server/src/tangible/api/sync.py`, `sync/automerge.py` | `GET/POST /sync/{collection_id}`, `apply_changes` |
| Importers (CLZ, generic CSV, JSON) | `server/src/tangible/importers/{clz,csv_importer,json_backup}.py`, `api/imports.py` | `clz`, `csv`, `json_backup` |
| Backup / restore CLI | `server/src/tangible/cli.py`, `importers/json_backup.py` | `tangible backup`, `tangible restore`, `tangible version` |
| Hardening (CSP, rate limit, CSRF) | `server/src/tangible/hardening.py` | `SecurityHeadersMiddleware`, `OriginCsrfMiddleware`, `limiter` |
| Observability (access log, metrics) | `server/src/tangible/observability.py`, `api/meta.py` | `AccessLogMiddleware`, `/metrics`, `tangible_http_requests_total` |
| Health / readiness | `server/src/tangible/api/meta.py` | `/healthz`, `/readyz` |
| Web auth flow (login, register, gating) | `web/src/routes/{login,register,+layout.svelte}`, `lib/session.ts` | `me`, `refreshMe`, `logout` |
| Web collections list / detail | `web/src/routes/collections/...` | list view + card grid view, `viewMode` localStorage toggle |
| Web item creator + subtitle fields | `web/src/routes/collections/[id]/+page.svelte` | `newCreator`, `newSubtitle`, Enter-key flow, `attrs.creator` in table |
| Web import wizard | `web/src/routes/import/+page.svelte` | CLZ + CSV + JSON restore |
| Web settings + tokens | `web/src/routes/settings/+page.svelte` | `tokens`, `revoke`, theme toggle |
| Web theme (light/dark/system) | `web/src/lib/theme.ts`, `lib/styles.css`, `app.html` | `initTheme`, `data-theme`, `meta[name=theme-color]`, pre-hydration script |
| Android auth (URL + creds → token) | `android/.../ui/screen/login/LoginScreen.kt`, `data/auth/SessionStore.kt`, `data/repo/AuthRepository.kt` | `SessionStore.baseUrl`, `apiFor` |
| Android collections / items list / add / edit / delete | `android/.../ui/screen/collections/CollectionsTabsScreen.kt`, `ui/screen/item/{ItemDetailScreen,ItemForm}.kt` | `CollectionsTabsViewModel`, `ItemDetailViewModel`, `changesSince`, `rebase` |
| Android pull-to-refresh | `android/.../ui/screen/{collections/CollectionsTabsScreen,grocery/ShoppingListScreen}.kt` | `PullToRefreshBox`, `refresh()`, `refreshing` |
| Android barcode scanner | `android/.../ui/screen/scan/ScannerScreen.kt` | CameraX + ML Kit `BarcodeScanning` |
| Android saved data (offline reads, search) | `android/.../data/local/{TangibleDatabase,Mappers,SavedReplies}.kt`, `di/DatabaseModule.kt`, `data/repo/{Repositories,ServerData,SavedCopy,ItemSearch}.kt`, `data/remote/ServerStatus.kt`, `ui/Offline.kt` | `observe()`, `refresh()`, `replaceIn`, `clearServerData`, `ServerStatus.offline`, `OfflineBanner`, `searchSaved`, Coil `respectCacheHeaders(false)`, `ThumbnailWorker`, `ThumbnailStore`, `withMain` |
| Android offline-first mutations | `android/.../data/local/TangibleDatabase.kt` (`PendingMutationEntity`, `PendingMutationDao`), `data/sync/{NetworkMonitor,MutationQueue,MutationDrainer,MutationDrainerWorker}.kt`, `data/repo/Repositories.kt` (`ShoppingRepository`), `ui/screen/grocery/ShoppingListScreen.kt` | `pending_mutations` Room table (v11), `Idempotency-Key` header, `MutationQueue`, `MutationDrainer` (+ `MutationDrainerTest`), `RefusedChangesDialog`, `MutationDrainerWorker` (OneTimeWork REPLACE CONNECTED, 1 min linear backoff), `sendOrQueue`, `waiting` shows sent-later changes as made; server: `item_lots.idempotency_key`, `chores.idempotency_key` (migration 0005), `chore_completions.idempotency_key` (0006), `completed_at` on completing a chore or task, `ShoppingItemCreate.id` + `_find_added` |
| Android chores, tasks, scoreboard, alerts | `android/.../data/repo/TaskRepositories.kt`, `ui/screen/{maintenance/MaintenanceScreen,chores/ChoresScreen,alerts/AlertsScreen}.kt`, chores icon in `ui/screen/collections/CollectionsTabsScreen.kt` | `withCompletions`, `canComplete`, `within`, `choreChanged`, `taskClosed`, `onNavigateToChores` |
| Android sync worker (every 15 min, after signing in, after sending queued changes) | `android/.../data/sync/SyncWorker.kt`, `TangibleApp.kt` | `SyncWorker.schedule`, `runNow`, `UNIQUE_NAME`, `KEEP` policy, `ServerData.refresh` |
| Docker image (multi-arch, non-root) | `Dockerfile`, `docker/entrypoint.sh` | `PUID/PGID/UMASK`, `tini`, `gosu`, `TANGIBLE_ALEMBIC_DIR` |
| Retro interfaces (HTTP, telnet, gopher; off by default) | `server/src/tangible/retro/`, `server/tests/test_retro.py` | `can_view`, `can_edit`, `is_banned`, `record_attempt`, `TelnetSession`, `workflows/` |
| Compose examples | `docker/docker-compose.{standard,postgres,unraid}.yml` | — |
| CI: server lint+tests, web check, audit, docker smoke | `.github/workflows/ci.yml` | jobs `server`, `web`, `audit`, `docker` |
| CI: multi-arch GHCR image | `.github/workflows/release-image.yml` | tag patterns `:X.Y.Z`, `:X.Y`, `:X`, `:edge` |
| CI: Android build + APK artifact | `.github/workflows/android.yml` | `:app:lintDebug`, `:app:testDebugUnitTest`, `:app:assembleDebug` |
| CI: auto-publish Release on tag | `.github/workflows/release.yml` | extracts `## [X.Y.Z]` from `CHANGELOG.md`; `prerelease` for `0.x` |
| MCP server | `server/src/tangible/api/mcp_server.py` | `FastMCP`, `mcp_routes()`, `run_mcp()`, served at `/mcp`, tools: `list_collections`, `search_items`, `get_item`, `list_maintenance`, `list_due_alerts`, `list_low_stock`, `list_shopping_items` |
| Item comment threads | `server/src/tangible/api/comments.py`, `models/item_comment.py`, `alembic/versions/0035_item_comments.py`, `web/src/lib/ItemComments.svelte` | `GET/POST /items/{id}/comments`, `GET /items/{id}/comments/{parent_id}/replies`, `PATCH/DELETE /comments/{id}`, `ItemComment`, `CommentAuthor`, `ItemComments` component |
| Scraper plugin/adapter system | `server/src/tangible/services/metadata.py`, `api/metadata.py` | `register_adapter`, `register_barcode_adapter`, `discover_plugins`, `list_adapters`, `GET /metadata/adapters`, entry-point groups `tangible.scraper_adapter` / `tangible.barcode_adapter` |
| Shared shopping list (ad-hoc + depleted-item feed) | `server/src/tangible/api/shopping.py`, `models/shopping.py`, `schemas/shopping.py`, `web/src/routes/grocery-list/+page.svelte`, `web/src/routes/+layout.svelte`, `web/src/lib/ShoppingStoreManager.svelte` | `ShoppingItem`, `GET/POST/PATCH/DELETE /lists`, `POST /lists/{id}/purchase`, `GET /lists/count`, `ShoppingFeedEntry`, conditional nav badge; `/grocery/*` 307-redirects to `/lists/*` for older clients |

Update this table whenever a new feature lands or an existing feature moves.

---

## Roadmap

Tracked ideas and planned features that are **not yet built**. Update when
work begins or the idea is abandoned.

### Android parity screens (Bundles, Locations, Members, Templates, Tasks)

Five web routes have no Android screen equivalent yet. Each is marked
`(TODO: roadmap)` in the `docs/DESIGN.md` parity table.

- `collections/[id]/bundles` → Android `BundlesScreen.kt` pending
- `collections/[id]/locations` → Android `LocationsScreen.kt` pending
- `collections/[id]/members` → Android `MembersScreen.kt` pending
- `collections/[id]/templates` → Android `TemplatesScreen.kt` pending
- `tasks` → Android `TasksScreen.kt` pending

Implementation order: Members first (most user-visible on shared
collections), then Templates (enables richer item metadata), then
Locations, Bundles, Tasks.

When implementing any of these: create the screen file, add a
`NavDestination`, wire it into the navigation graph, add string resources,
and update the parity table row in `docs/DESIGN.md`.

### Template editing & cloning (server + web shipped; Android pending)
- Shipped: role-based access checks, `POST /item-templates/{id}/clone`
  (`api/item_templates.py:851`), and the web template management page
  (`collections/[id]/templates/+page.svelte`).
- Remaining: Android template picker in the add-item flow (part of the
  Android parity screens above).

### Real-time / live updates (server + web shipped; Android pending)
- Shipped: `GET /collections/{id}/events` SSE stream
  (`api/collections.py:410`); the web collection detail page subscribes
  while open.
- Remaining: Android subscribes in the foreground (OkHttp EventSource)
  and cancels when backgrounded; the 15-min SyncWorker stays as the
  background path.

### Collection themes (plumbing shipped; visuals pending)
- Shipped: `Collection.theme` column, settings picker, and the
  `data-collection-theme` attribute on the web detail layout.
- Remaining: per-theme CSS modules and background imagery (Bookshelf,
  Game room, Movie room; see ROADMAP Phase 17 for imagery prompts), and
  Android background/color token switching. Requires photo thumbnails to
  be exposed in the items list API response.
