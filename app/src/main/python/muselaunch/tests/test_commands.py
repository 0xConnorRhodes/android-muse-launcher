"""Host tests for the six-command catalog and validation.

Run from the repo root with the vendored SDK importable:

    PYTHONPATH=vendor/muse-gadget-sdk/linux/src:app/src/main/python \
        python3 -m pytest app/src/main/python/muselaunch/tests -q
"""

import pytest

from muselaunch.commands import (
    INTENT_SPEC_SPEC,
    NAVIGATE_SPEC,
    OPEN_SPEC,
    PLACES_DELETE_SPEC,
    PLACES_LIST_SPEC,
    PLACES_SET_SPEC,
    catalog,
    validate,
)


def test_catalog_has_exactly_the_six_commands():
    specs = catalog()
    assert set(specs) == {"navigate", "open", "intent", "places_list", "places_set", "places_delete"}


def test_navigate_spec_takes_a_single_string():
    assert set(NAVIGATE_SPEC["required"]) == {"destination"}
    assert NAVIGATE_SPEC["required"]["destination"]["type"] == "string"
    assert NAVIGATE_SPEC["optional"] == {}


def test_open_spec_takes_a_uri():
    assert set(OPEN_SPEC["required"]) == {"uri"}
    assert OPEN_SPEC["required"]["uri"]["type"] == "string"
    assert OPEN_SPEC["optional"] == {}


def test_intent_spec_takes_action_and_arbitrary_scope():
    assert set(INTENT_SPEC_SPEC["required"]) == {"action"}
    assert set(INTENT_SPEC_SPEC["optional"]) == {
        "data", "package", "component", "type", "categories", "flags", "extras",
    }
    assert INTENT_SPEC_SPEC["optional"]["categories"]["type"] == "array"
    assert INTENT_SPEC_SPEC["optional"]["flags"]["type"] == "array"
    assert INTENT_SPEC_SPEC["optional"]["extras"]["type"] == "object"


def test_places_specs():
    assert PLACES_LIST_SPEC["required"] == {} and PLACES_LIST_SPEC["optional"] == {}
    assert set(PLACES_SET_SPEC["required"]) == {"name", "query"}
    assert set(PLACES_DELETE_SPEC["required"]) == {"name"}
    assert PLACES_DELETE_SPEC["optional"] == {}


# -- navigate -----------------------------------------------------------------

def test_validate_accepts_well_formed_navigate():
    validate("navigate", {"destination": "home"}, catalog())


def test_validate_rejects_unknown_command():
    for command in ("system.run", "file.read", "file.write", "device.health", "shell", "navigate.extra"):
        with pytest.raises(ValueError, match="unsupported command"):
            validate(command, {"destination": "home"}, catalog())


def test_validate_rejects_missing_destination():
    with pytest.raises(ValueError, match="missing"):
        validate("navigate", {}, catalog())


def test_validate_rejects_wrong_type():
    with pytest.raises(ValueError, match="must be string"):
        validate("navigate", {"destination": 7}, catalog())


def test_validate_rejects_unknown_parameters():
    with pytest.raises(ValueError, match="unknown parameters"):
        validate("navigate", {"destination": "home", "cmd": "rm -rf /"}, catalog())


def test_validate_rejects_non_object_params():
    with pytest.raises(ValueError, match="must be an object"):
        validate("navigate", ["home"], catalog())


# -- open ----------------------------------------------------------------------

def test_validate_accepts_open():
    validate("open", {"uri": "https://example.com"}, catalog())


def test_validate_open_rejects_missing_and_wrong_type():
    with pytest.raises(ValueError, match="missing"):
        validate("open", {}, catalog())
    with pytest.raises(ValueError, match="must be string"):
        validate("open", {"uri": 5}, catalog())


# -- intent ----------------------------------------------------------------------

def test_validate_accepts_minimal_intent():
    validate("intent", {"action": "android.settings.SETTINGS"}, catalog())


def test_validate_accepts_full_intent_with_typed_extras():
    validate("intent", {
        "action": "android.intent.action.VIEW",
        "data": "muse-e2e://x",
        "type": "text/plain",
        "package": "com.connor.muse_launcher",
        "component": "com.connor.muse_launcher/.MainActivity",
        "categories": ["android.intent.category.DEFAULT"],
        "flags": ["FLAG_ACTIVITY_NEW_TASK", 0x04000000],
        "extras": {
            "s": {"t": "s", "v": "text"},
            "i": {"t": "i", "v": 3},
            "f": {"t": "f", "v": 1.5},
            "b": {"t": "b", "v": True},
            "sa": {"t": "sa", "v": ["a"]},
            "ia": {"t": "ia", "v": [1, 2]},
            "plain": "inferred",
            "parr": ["x", "y"],
            "iarr": [7],
        },
    }, catalog())


def test_validate_intent_rejects_bad_flag():
    with pytest.raises(ValueError, match="flags must be flag names or integers"):
        validate("intent", {"action": "a", "flags": [1.5]}, catalog())
    with pytest.raises(ValueError, match="flags must be flag names or integers"):
        validate("intent", {"action": "a", "flags": [True]}, catalog())


def test_validate_intent_rejects_unknown_extra_tag():
    with pytest.raises(ValueError, match="unknown extra type"):
        validate("intent", {"action": "a", "extras": {"x": {"t": "z", "v": 1}}}, catalog())


def test_validate_intent_rejects_tag_value_mismatch():
    with pytest.raises(ValueError, match="does not match its type tag"):
        validate("intent", {"action": "a", "extras": {"x": {"t": "i", "v": "nope"}}}, catalog())


def test_validate_intent_rejects_heterogeneous_plain_array():
    with pytest.raises(ValueError, match="all strings or all integers"):
        validate("intent", {"action": "a", "extras": {"x": ["a", 1]}}, catalog())


def test_validate_intent_rejects_unsupported_extra():
    with pytest.raises(ValueError, match="unsupported extra value"):
        validate("intent", {"action": "a", "extras": {"x": {"nested": 1}}}, catalog())


def test_validate_intent_rejects_missing_action():
    with pytest.raises(ValueError, match="missing"):
        validate("intent", {}, catalog())


# -- places ----------------------------------------------------------------------

def test_validate_accepts_places_calls():
    validate("places_list", {}, catalog())
    validate("places_set", {"name": "gym", "query": "1 Market St"}, catalog())
    validate("places_delete", {"name": "gym"}, catalog())


def test_validate_places_rejects_missing_and_wrong_types():
    with pytest.raises(ValueError, match="missing"):
        validate("places_set", {}, catalog())
    with pytest.raises(ValueError, match="missing"):
        validate("places_delete", {}, catalog())
    with pytest.raises(ValueError, match="must be string"):
        validate("places_set", {"name": 1, "query": "q"}, catalog())
    with pytest.raises(ValueError, match="unknown parameters"):
        validate("places_delete", {"name": "gym", "query": "extra"}, catalog())
