"""Host tests for the navigate-only catalog and validation.

Run from the repo root with the vendored SDK importable:

    PYTHONPATH=vendor/muse-gadget-sdk/linux/src:app/src/main/python \
        python3 -m pytest app/src/main/python/muselaunch/tests -q
"""

import pytest

from muselaunch.commands import NAVIGATE_SPEC, catalog, validate


def test_catalog_has_exactly_navigate():
    specs = catalog()
    assert set(specs) == {"navigate"}


def test_navigate_spec_takes_a_single_string():
    assert set(NAVIGATE_SPEC["required"]) == {"destination"}
    assert NAVIGATE_SPEC["required"]["destination"]["type"] == "string"
    assert NAVIGATE_SPEC["optional"] == {}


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
