"""Android lifecycle adapter for the unmodified upstream cloud service.

Adapted from muse-gadget-everywhere's androidtv.service (Apache-2.0),
trimmed to this gadget's one-command scope: no events, scenes, automations,
MQTT or Home Assistant, the runtime's only job is to keep the session up
and route navigate to the Kotlin bridge.

main() replaces upstream's COMMAND_SPECS with this gadget's catalog
(muselaunch.commands.catalog: navigate only) BEFORE the Service registers,
so the register envelope Muse receives can never contain system.run,
file.read, file.write or device.health.
"""

from __future__ import annotations

import asyncio
import json
import threading
import time

import musegadget.executor as upstream_executor
from muselaunch.commands import catalog, validate
from muselaunch.compat import LauncherExecutor, android_account

_guard = threading.Lock()
_loop = None
_service = None
_runtime = None
_stop_requested = False


def prepare_start():
    global _stop_requested
    with _guard:
        _stop_requested = False


def stop():
    global _stop_requested
    with _guard:
        _stop_requested = True
        if _loop is not None and _service is not None:
            _loop.call_soon_threadsafe(_service.stop)


def invoke(command: str, params_json: str) -> str:
    """Local entry point over the app-socket (kept for symmetry with
    upstream's local control path; nothing on Android calls it in v1)."""
    with _guard:
        runtime = _runtime
    if runtime is None:
        return json.dumps({"ok": False, "error": "Start the gadget service first"})
    return json.dumps(runtime.run(command, json.loads(params_json)), allow_nan=False)


class Runtime:
    """Thin wrapper: executor + the navigate-only catalog + state pushes."""

    def __init__(self, executor, native=None):
        self.executor = executor
        self.native = native
        self.account = executor.account
        self.state = {"state": "starting"}

    def specs(self, **_):
        # Upstream Service.describe() passes registration metadata kwargs;
        # this gadget's catalog is static, so they are ignored.
        return catalog()

    def run(self, command, params, timeout_ms=None):
        try:
            validate(command, params, self.specs())
        except ValueError as exc:
            from musegadget.executor import error
            return error(str(exc))
        return self.executor.run(command, params, timeout_ms)

    def close(self):
        pass


def main(files_dir: str, cache_dir: str, display_name: str, native=None) -> None:
    from muselaunch.env import configure
    configure(files_dir, cache_dir)
    from musegadget import config, identity
    from musegadget.service import Service

    runtime = Runtime(LauncherExecutor(android_account(files_dir), native), native)
    # Replace upstream's command catalog with this gadget's. The dict
    # reference is preserved because upstream's Service reads COMMAND_SPECS
    # at describe() time; nothing else in upstream re-imports the removed
    # entries. With navigate only, no Muse-invocable path reaches a shell.
    upstream_executor.COMMAND_SPECS.clear()
    upstream_executor.COMMAND_SPECS.update(runtime.specs())
    try:
        sdk_token = config.sdk_token()
    except ValueError:
        sdk_token = None
    service = Service(
        identity=identity.load_or_create(),
        executor=runtime,
        sdk_token=sdk_token,
        display_name=display_name,
        guide=None,  # no device.guide payload; the catalog says it all
    )
    try:
        asyncio.run(_serve(service, runtime))
    finally:
        runtime.close()


async def _serve(service, runtime):
    global _loop, _service, _runtime
    from musegadget import config
    with _guard:
        _loop, _service, _runtime = asyncio.get_running_loop(), service, runtime
        if _stop_requested:
            service.stop()
    server = None
    tasks = []
    try:
        tasks = [asyncio.create_task(_observe(service, runtime))]
        try:
            server = await service.serve_local(config.socket_path())
        except Exception as exc:
            # The local socket is a convenience, never a reason to lose the
            # cloud session (e.g. a cache dir wiped under us).
            import logging
            logging.getLogger("muselaunch.service").warning("local socket unavailable: %s", type(exc).__name__)
        await service.run()
    finally:
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        if server:
            server.close()
            await server.wait_closed()
        _update(runtime, "stopped")
        with _guard:
            _runtime, _service, _loop = None, None, None


def _update(runtime, state):
    runtime.state = {"state": state, "updated_at": int(time.time())}
    if runtime.native is not None:
        runtime.native.updateState(json.dumps(runtime.state))


async def _observe(service, runtime):
    """Map the session's real state to unpaired/connecting/connected/
    reconnecting and push it to Kotlin once a second."""
    from musegadget import config
    import logging
    log = logging.getLogger("muselaunch.service")
    last = None
    while not service._stop.is_set():
        try:
            session = service._current
            if not config.load_json(config.PAIRING_FILE):
                state = "unpaired"
            elif session is not None and session.registered_at is not None:
                state = "connected"
            elif session is not None:
                state = "connecting"
            else:
                state = "reconnecting"
            if state != last:
                last = state
                log.info("session state: %s", state)
            _update(runtime, state)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            log.warning("observer recovered from %s", type(exc).__name__)
        try:
            await asyncio.wait_for(service._stop.wait(), 1)
        except asyncio.TimeoutError:
            pass
