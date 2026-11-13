"""Host tests for the navigate-only executor.

The executor must refuse every upstream command by name and map the Kotlin
bridge's result JSON to the upstream ok()/error() shapes.
"""

import json

import pytest

from muselaunch.compat import LauncherExecutor, android_account, check_upstream_commands


class FakeNative:
    """Stands in for the Kotlin NavBridge (JSON string in/out)."""

    def __init__(self, reply):
        self.reply = reply
        self.calls = []

    def navigate(self, params_json):
        self.calls.append(json.loads(params_json))
        return self.reply


@pytest.fixture
def executor():
    return LauncherExecutor(android_account("/tmp/muse-test-home"))


def test_upstream_still_has_the_commands_we_refuse():
    # The guard fails loudly if upstream renames a built-in; this asserts
    # the guard itself is wired against the real vendored SDK.
    check_upstream_commands()


def test_refuses_every_upstream_command(executor):
    for command, params in (
        ("system.run", {"command": "id"}),
        ("file.read", {"path": "/etc/passwd"}),
        ("file.write", {"path": "/tmp/x", "data_b64": "eA=="}),
        ("device.health", {}),
    ):
        result = executor.run(command, params)
        assert result["ok"] is False
        assert "unsupported command" in result["error"]
        assert "navigate" in result["error"]


def test_refuses_arbitrary_names(executor):
    result = executor.run("shell", {"cmd": "id"})
    assert result["ok"] is False
    assert "unsupported command" in result["error"]


def test_navigate_calls_native_with_destination_only(executor):
    executor._native = FakeNative(
        json.dumps({"ok": True, "status": "launched_direct", "locked": False, "query": "1600 Amphitheatre Pkwy, Mountain View, CA 94043"})
    )
    result = executor.run("navigate", {"destination": "HoMe"})
    assert result["ok"] is True
    assert result["payload"] == {
        "status": "launched_direct",
        "locked": False,
        "query": "1600 Amphitheatre Pkwy, Mountain View, CA 94043",
    }
    # Python resolves nothing: the raw destination reaches Kotlin.
    assert executor._native.calls == [{"destination": "HoMe"}]


def test_navigate_maps_fallback_result(executor):
    executor._native = FakeNative(
        json.dumps({"ok": True, "status": "fallback_notification", "locked": True, "query": "downtown"})
    )
    result = executor.run("navigate", {"destination": "downtown"})
    assert result["ok"] is True
    assert result["payload"]["status"] == "fallback_notification"
    assert result["payload"]["locked"] is True


def test_navigate_maps_failure_reason(executor):
    executor._native = FakeNative(json.dumps({"ok": False, "reason": "Maps missing"}))
    result = executor.run("navigate", {"destination": "nowhere"})
    assert result["ok"] is False
    assert result["error"] == "Maps missing"


def test_navigate_requires_a_string(executor):
    executor._native = FakeNative(json.dumps({"ok": True}))
    assert executor.run("navigate", {})["ok"] is False
    assert executor.run("navigate", {"destination": "   "})["ok"] is False
    assert executor.run("navigate", {"destination": 7})["ok"] is False


def test_navigate_without_native_errors(executor):
    result = executor.run("navigate", {"destination": "home"})
    assert result["ok"] is False
    assert "Android runtime" in result["error"]
