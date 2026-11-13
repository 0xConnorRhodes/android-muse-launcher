"""Executor that exposes navigate and nothing else.

Upstream musegadget assumes Debian: /bin/bash, POSIX user accounts, a second
Python to spawn for file ops. None of that exists in an app sandbox, and
this gadget must not expose shell, file or generic commands at all. The
override below refuses every command except navigate; upstream stays an
untouched submodule.
"""

from __future__ import annotations

import json
import os

from musegadget.executor import Executor as UpstreamExecutor
from musegadget.executor import error, ok

# Upstream commands this overlay deliberately does NOT expose. Guarded
# below: if upstream renames one or adds a new built-in, fail loudly at
# import so the overlay adapts the same day instead of drifting.
_REFUSED_UPSTREAM_COMMANDS = frozenset({"system.run", "file.read", "file.write", "device.health"})


def check_upstream_commands(specs=None) -> None:
    from musegadget.executor import COMMAND_SPECS

    specs = COMMAND_SPECS if specs is None else specs
    missing = _REFUSED_UPSTREAM_COMMANDS - set(specs)
    if missing:
        raise RuntimeError(
            f"upstream dropped commands we refuse by name: {sorted(missing)}; "
            "review muselaunch.compat before updating the vendored SDK"
        )


check_upstream_commands()

# Upper bound on destination length; the Kotlin side enforces the same bound.
MAX_DESTINATION_LEN = 300


def android_account(home: str):
    """The app's own identity. No pwd lookup, no demotion: everything already
    runs as the app UID, which is exactly the sandbox we want."""
    from musegadget.executor import Account

    return Account(name="app", uid=os.getuid(), gid=os.getgid(), home=home)


class LauncherExecutor(UpstreamExecutor):
    """navigate only. system.run, file.* and any other command return an
    error without touching upstream's implementations."""

    def __init__(self, account, native=None) -> None:
        super().__init__(account)
        self._native = native

    def run(self, command: str, params: dict, timeout_ms: int | None = None) -> dict:
        if command == "navigate":
            return self.navigate(params or {})
        return error(f"unsupported command: {command} (this gadget exposes navigate only)")

    def navigate(self, params: dict) -> dict:
        destination = params.get("destination")
        if not isinstance(destination, str) or not destination.strip():
            return error("destination is required")
        if len(destination) > MAX_DESTINATION_LEN:
            return error(f"destination must be at most {MAX_DESTINATION_LEN} characters")
        if self._native is None:
            return error("this command requires the Android runtime")
        result = json.loads(
            str(self._native.navigate(json.dumps({"destination": destination}, allow_nan=False)))
        )
        if not isinstance(result, dict):
            return error("navigation failed: native bridge returned a non-object")
        if result.get("ok"):
            payload = {k: result[k] for k in ("status", "locked", "query") if k in result}
            return ok(payload)
        return error(str(result.get("reason") or "navigation failed"))
