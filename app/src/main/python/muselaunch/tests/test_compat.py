"""Host tests for the six-command executor.

The executor must refuse every upstream command by name, dispatch launch
commands (navigate, open, intent) to the Kotlin bridge and map the
LaunchResult JSON to the upstream ok()/error() shapes, and pass places
payloads through unchanged.
"""

import json

import pytest

from muselaunch.compat import LauncherExecutor, android_account, check_upstream_commands


class FakeNative:
    """Stands in for the Kotlin GadgetBridge (JSON string in/out, one
    method per command, like the real bridge)."""

    def __init__(self, replies=None):
        self.replies = replies or {}
        self.calls = []

    def _reply(self, method, params_json):
        self.calls.append((method, json.loads(params_json)))
        return self.replies.get(method, json.dumps({"ok": False, "reason": "no fake reply"}))

    def navigate(self, params_json):
        return self._reply("navigate", params_json)

    def open(self, params_json):
        return self._reply("open", params_json)

    def intent(self, params_json):
        return self._reply("intent", params_json)

    def placesList(self, params_json):
        return self._reply("places_list", params_json)

    def placesSet(self, params_json):
        return self._reply("places_set", params_json)

    def placesDelete(self, params_json):
        return self._reply("places_delete", params_json)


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


# -- navigate -----------------------------------------------------------------

def test_navigate_calls_native_with_destination_only(executor):
    executor._native = FakeNative({
        "navigate": json.dumps({"ok": True, "status": "launched_direct", "locked": False, "target": "1600 Amphitheatre Pkwy, Mountain View, CA 94043"}),
    })
    result = executor.run("navigate", {"destination": "HoMe"})
    assert result["ok"] is True
    assert result["payload"] == {
        "status": "launched_direct",
        "locked": False,
        "target": "1600 Amphitheatre Pkwy, Mountain View, CA 94043",
    }
    # Python resolves nothing: the raw destination reaches Kotlin.
    assert executor._native.calls == [("navigate", {"destination": "HoMe"})]


def test_navigate_maps_fallback_result(executor):
    executor._native = FakeNative({
        "navigate": json.dumps({"ok": True, "status": "fallback_notification", "locked": True, "target": "downtown"}),
    })
    result = executor.run("navigate", {"destination": "downtown"})
    assert result["ok"] is True
    assert result["payload"]["status"] == "fallback_notification"
    assert result["payload"]["locked"] is True


def test_fallback_reason_rides_the_payload(executor):
    # The shade path is a delivery, not a silence: the raw reason the direct
    # start was skipped or refused must reach the caller (the 2026-11-14
    # Clock diagnosis shipped as a bare fallback_notification).
    executor._native = FakeNative({
        "intent": json.dumps({
            "ok": True, "status": "fallback_notification", "locked": False,
            "target": "timer", "reason": "ActivityNotFoundException: no RemoteCommandActivity",
        }),
    })
    result = executor.run("intent", {
        "action": "com.bnyro.clock.remote.COMMAND",
        "component": "com.bnyro.clock/.remote.RemoteCommandActivity",
    })
    assert result["ok"] is True
    assert result["payload"]["status"] == "fallback_notification"
    assert result["payload"]["reason"] == "ActivityNotFoundException: no RemoteCommandActivity"


def test_navigate_maps_failure_reason(executor):
    executor._native = FakeNative({"navigate": json.dumps({"ok": False, "reason": "Maps missing"})})
    result = executor.run("navigate", {"destination": "nowhere"})
    assert result["ok"] is False
    assert result["error"] == "Maps missing"


def test_navigate_requires_a_string(executor):
    executor._native = FakeNative({"navigate": json.dumps({"ok": True})})
    assert executor.run("navigate", {})["ok"] is False
    assert executor.run("navigate", {"destination": "   "})["ok"] is False
    assert executor.run("navigate", {"destination": 7})["ok"] is False


def test_navigate_without_native_errors(executor):
    result = executor.run("navigate", {"destination": "home"})
    assert result["ok"] is False
    assert "Android runtime" in result["error"]


# -- open -----------------------------------------------------------------------

def test_open_dispatches_and_maps_result(executor):
    executor._native = FakeNative({
        "open": json.dumps({"ok": True, "status": "fallback_notification", "locked": False, "target": "https://example.com"}),
    })
    result = executor.run("open", {"uri": "https://example.com"})
    assert result["ok"] is True
    assert result["payload"] == {
        "status": "fallback_notification",
        "locked": False,
        "target": "https://example.com",
    }
    assert executor._native.calls == [("open", {"uri": "https://example.com"})]


def test_open_requires_a_uri(executor):
    executor._native = FakeNative({"open": json.dumps({"ok": True})})
    assert executor.run("open", {})["ok"] is False
    assert executor.run("open", {"uri": "  "})["ok"] is False
    assert "uri is required" in executor.run("open", {})["error"]


def test_open_maps_failed_reason(executor):
    executor._native = FakeNative({
        "open": json.dumps({"ok": False, "status": "failed", "locked": False, "target": "", "reason": "no handler"}),
    })
    result = executor.run("open", {"uri": "weird://x"})
    assert result["ok"] is False
    assert result["error"] == "no handler"


# -- intent -----------------------------------------------------------------------

def test_intent_passes_the_whole_spec_through(executor):
    spec = {
        "action": "android.intent.action.VIEW",
        "data": "muse-e2e://x",
        "type": "text/plain",
        "flags": ["FLAG_ACTIVITY_NEW_TASK"],
        "extras": {"n": {"t": "i", "v": 7}},
    }
    executor._native = FakeNative({
        "intent": json.dumps({"ok": True, "status": "launched_direct", "locked": False, "target": "VIEW muse-e2e://x"}),
    })
    result = executor.run("intent", spec)
    assert result["ok"] is True
    assert result["payload"]["status"] == "launched_direct"
    # The spec reaches Kotlin verbatim; Python adds nothing, strips nothing.
    assert executor._native.calls == [("intent", spec)]


def test_intent_requires_an_action(executor):
    executor._native = FakeNative({"intent": json.dumps({"ok": True})})
    result = executor.run("intent", {})
    assert result["ok"] is False
    assert "action" in result["error"]


def test_intent_timing_and_command_id_survive_the_executor_payload(executor):
    # The v16 delivery-leg work: the Kotlin bridge emits receivedAtMs,
    # startActivityAtMs, launchMs and commandId in the LaunchResult JSON;
    # the executor whitelist (_RESULT_KEYS) must carry them into the ok()
    # payload. Live incident 2026-11-20: the fields existed on the native
    # side but the executor filtered them out, so the agent's device.invoke
    # result contained only {locked, ok, status, target}.
    executor._native = FakeNative({
        "intent": json.dumps({
            "ok": True, "status": "launched_direct", "locked": False,
            "target": "pause",
            "receivedAtMs": 1795199085719,
            "startActivityAtMs": 1795199085769,
            "launchMs": 50,
            "commandId": "e2e-id-42",
        }),
    })
    result = executor.run("intent", {
        "action": "com.connor.music_player.remote.COMMAND",
        "component": "com.connor.music_player/.remote.RemoteCommandActivity",
        "extras": {"command_id": {"t": "s", "v": "e2e-id-42"}},
    })
    assert result["ok"] is True
    for key, value in (
        ("receivedAtMs", 1795199085719),
        ("startActivityAtMs", 1795199085769),
        ("launchMs", 50),
        ("commandId", "e2e-id-42"),
    ):
        assert result["payload"][key] == value


def test_launch_result_without_timing_still_maps(executor):
    # Older bridge shapes (and non-timing deliveries like navigate) must
    # keep working: no timing keys in the reply, none invented in the
    # payload.
    executor._native = FakeNative({
        "navigate": json.dumps({"ok": True, "status": "launched_direct", "locked": False, "target": "home"}),
    })
    result = executor.run("navigate", {"destination": "home"})
    assert result["ok"] is True
    assert result["payload"] == {"status": "launched_direct", "locked": False, "target": "home"}
    assert not any(k in result["payload"] for k in ("receivedAtMs", "startActivityAtMs", "launchMs", "commandId"))


def test_intent_maps_parse_failure_reason(executor):
    executor._native = FakeNative({
        "intent": json.dumps({"ok": False, "status": "failed", "locked": False, "target": "", "reason": "invalid intent spec: unknown flag name: NOPE"}),
    })
    result = executor.run("intent", {"action": "a", "flags": ["NOPE"]})
    assert result["ok"] is False
    assert result["error"] == "invalid intent spec: unknown flag name: NOPE"


# -- places ------------------------------------------------------------------------

def test_places_list_passes_payload_through(executor):
    executor._native = FakeNative({
        "places_list": json.dumps({
            "ok": True,
            "payload": {"places": [{"name": "home", "query": "1600 Amphitheatre Pkwy"}, {"name": "work", "query": "1 Infinite Loop"}]},
        }),
    })
    result = executor.run("places_list", {})
    assert result["ok"] is True
    assert result["payload"] == {"places": [
        {"name": "home", "query": "1600 Amphitheatre Pkwy"},
        {"name": "work", "query": "1 Infinite Loop"},
    ]}
    assert executor._native.calls == [("places_list", {})]


def test_places_set_and_delete_round_trip(executor):
    executor._native = FakeNative({
        "places_set": json.dumps({"ok": True, "payload": {"name": "gym", "query": "1 Market St"}}),
        "places_delete": json.dumps({"ok": True, "payload": {"name": "gym", "deleted": True}}),
    })
    assert executor.run("places_set", {"name": "gym", "query": "1 Market St"})["payload"] == {
        "name": "gym", "query": "1 Market St",
    }
    assert executor.run("places_delete", {"name": "gym"})["payload"] == {"name": "gym", "deleted": True}


def test_places_set_validates_inputs(executor):
    assert executor.run("places_set", {"name": "", "query": "q"})["ok"] is False
    assert executor.run("places_set", {"name": "gym", "query": " "})["ok"] is False
    assert executor.run("places_set", {"name": "x" * 65, "query": "q"})["ok"] is False
    assert executor.run("places_set", {"name": "gym", "query": "x" * 501})["ok"] is False
    assert executor._native is None or executor._native.calls == []


def test_places_delete_requires_a_name(executor):
    result = executor.run("places_delete", {})
    assert result["ok"] is False
    assert "name is required" in result["error"]


def test_places_maps_failure_reason(executor):
    executor._native = FakeNative({
        "places_set": json.dumps({"ok": False, "reason": "query is required"}),
    })
    result = executor.run("places_set", {"name": "gym", "query": "x"})
    assert result["ok"] is False
    assert result["error"] == "query is required"


def test_places_without_native_errors(executor):
    result = executor.run("places_list", {})
    assert result["ok"] is False
    assert "Android runtime" in result["error"]
