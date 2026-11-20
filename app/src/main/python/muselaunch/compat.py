"""Executor that exposes the six gadget commands and nothing else.

Upstream musegadget assumes Debian: /bin/bash, POSIX user accounts, a second
Python to spawn for file ops. None of that exists in an app sandbox, and
this gadget must not expose shell, file or generic commands at all. The
override below refuses every command except the gadget's own catalog;
upstream stays an untouched submodule.

Launch commands (navigate, open, intent) map the Kotlin bridge's
LaunchResult JSON to the result contract: ok({status, locked, query or
target}) with raw failure reasons as error(reason). Places commands
return the Kotlin payload as-is: ok({places|name|query|deleted}).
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

# gadget command -> Kotlin GadgetBridge method name. The launch result's
# human-readable key: query for navigate, target for open/intent.
_LAUNCH_COMMANDS = {"navigate": "navigate", "open": "open", "intent": "intent"}
_PLACES_COMMANDS = {"places_list": "placesList", "places_set": "placesSet", "places_delete": "placesDelete"}
# reason rides on fallback_notification results too (why the direct start
# was skipped or refused, the 2026-11-14 Clock diagnosis would have been
# one gadget result instead of an adb bugreport). The timing keys (v16
# delivery-leg work) ride on intent results so the agent can correlate the
# delivery leg with the target app's ack/result docs and see the
# launcher's share of command latency.
_RESULT_KEYS = (
    "status", "locked", "query", "target", "reason",
    "receivedAtMs", "startActivityAtMs", "launchMs", "commandId",
)

# Bounds mirrored by the Kotlin side; checked here so malformed calls
# stop at validation with a plain error.
MAX_DESTINATION_LEN = 300
MAX_URI_LEN = 2048
MAX_PLACE_NAME_LEN = 64
MAX_PLACE_QUERY_LEN = 500


def android_account(home: str):
    """The app's own identity. No pwd lookup, no demotion: everything already
    runs as the app UID, which is exactly the sandbox we want."""
    from musegadget.executor import Account

    return Account(name="app", uid=os.getuid(), gid=os.getgid(), home=home)


class LauncherExecutor(UpstreamExecutor):
    """The six catalog commands only. system.run, file.* and any other
    command return an error without touching upstream's implementations."""

    def __init__(self, account, native=None) -> None:
        super().__init__(account)
        self._native = native

    def run(self, command: str, params: dict, timeout_ms: int | None = None) -> dict:
        params = params or {}
        method = _LAUNCH_COMMANDS.get(command)
        if method is not None:
            return self._launch(command, method, params)
        method = _PLACES_COMMANDS.get(command)
        if method is not None:
            return self._places(command, method, params)
        exposed = ", ".join(sorted(_LAUNCH_COMMANDS | _PLACES_COMMANDS))
        return error(f"unsupported command: {command} (this gadget exposes {exposed})")

    # -- launch commands -------------------------------------------------------

    def _launch(self, command: str, method: str, params: dict) -> dict:
        bad = self._check_launch_params(command, params)
        if bad is not None:
            return error(bad)
        result = self._call_native(method, params)
        if not result.get("ok"):
            return error(
                str(result.get("reason") or result.get("error") or f"{command} failed")
            )
        payload = {k: result[k] for k in _RESULT_KEYS if k in result}
        return ok(payload)

    def _check_launch_params(self, command: str, params: dict) -> str | None:
        if command == "navigate":
            destination = params.get("destination")
            if not isinstance(destination, str) or not destination.strip():
                return "destination is required"
            if len(destination) > MAX_DESTINATION_LEN:
                return f"destination must be at most {MAX_DESTINATION_LEN} characters"
        elif command == "open":
            uri = params.get("uri")
            if not isinstance(uri, str) or not uri.strip():
                return "uri is required"
            if len(uri) > MAX_URI_LEN:
                return f"uri must be at most {MAX_URI_LEN} characters"
        else:  # intent: action validated for shape; the rest is structural
            action = params.get("action")
            if not isinstance(action, str) or not action.strip():
                return "intent spec needs an action"
        return None

    # -- places commands -------------------------------------------------------

    def _places(self, command: str, method: str, params: dict) -> dict:
        bad = self._check_places_params(command, params)
        if bad is not None:
            return error(bad)
        result = self._call_native(method, params)
        if not result.get("ok"):
            return error(
                str(result.get("reason") or result.get("error") or f"{command} failed")
            )
        payload = result.get("payload")
        if not isinstance(payload, dict):
            return error(f"{command} returned no payload")
        return ok(payload)

    def _check_places_params(self, command: str, params: dict) -> str | None:
        if command == "places_set":
            name, query = params.get("name"), params.get("query")
            if not isinstance(name, str) or not name.strip():
                return "name is required"
            if not isinstance(query, str) or not query.strip():
                return "query is required"
            if len(name) > MAX_PLACE_NAME_LEN:
                return f"name must be at most {MAX_PLACE_NAME_LEN} characters"
            if len(query) > MAX_PLACE_QUERY_LEN:
                return f"query must be at most {MAX_PLACE_QUERY_LEN} characters"
        elif command == "places_delete":
            name = params.get("name")
            if not isinstance(name, str) or not name.strip():
                return "name is required"
        return None

    # -- bridge ----------------------------------------------------------------

    def _call_native(self, method: str, params: dict) -> dict:
        if self._native is None:
            return error("this command requires the Android runtime")
        try:
            raw = str(getattr(self._native, method)(json.dumps(params, allow_nan=False)))
        except Exception as exc:
            return error(f"{type(exc).__name__}: {exc}")
        try:
            result = json.loads(raw)
        except ValueError:
            return error("native bridge returned unparsable JSON")
        if not isinstance(result, dict):
            return error("native bridge returned a non-object")
        return result
