# Deferred cleanup

## npm overrides for cookie and esbuild
- **What:** the `overrides` block in `web/package.json`.
- **Why it still exists:** SvelteKit 2.x asks for `cookie ^0.6.0` and svelte-i18n 4.0.1 asks for `esbuild ^0.19.2`. Both ranges have known security flaws (CVE-2024-47764, GHSA-67mh-4wv8-2f99).
- **Remove when:** the web app is on SvelteKit 3 (cookie), and svelte-i18n ships without esbuild (kaisermann/svelte-i18n#270) or is replaced (esbuild).
- **Added:** 2026-12-29, web security updates.

## Version caps on mcp and authlib
- **What:** `mcp>=1.30.0,<2` and `authlib>=1.9.12,<1.10` in `server/pyproject.toml`.
- **Why it still exists:** mcp 2.x renames `FastMCP`, so `api/mcp_server.py` cannot import it. Authlib 1.10 rejects an OIDC provider whose discovery `issuer` does not match, which has not been tested with `auth/oidc.py`.
- **Remove when:** `api/mcp_server.py` is ported to mcp 2.x, and OIDC sign-in is tested on Authlib 1.10.
- **Added:** 2026-12-29, server security updates.
