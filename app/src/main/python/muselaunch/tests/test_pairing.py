"""pairing.save_sdk_token / get_sdk_token round-trip against the real
vendored config module. The token shape and the token file name come
from upstream (musegadget.config), so this fails loudly if the overlay
and the vendored SDK ever drift apart — the 2026-12-14 regression where
the overlay referenced renamed config attributes was invisible until a
real paste ran on a device."""

import pytest

from muselaunch import pairing

# The vendored shape: mgst_ + 42 chars + one checksum char from a small
# alphabet; "A" repeated plus "w" satisfies it.
VALID = "mgst_" + "A" * 42 + "w"


def test_save_and_get_round_trip(tmp_path):
    files = str(tmp_path)
    pairing.save_sdk_token(files, VALID)
    assert pairing.get_sdk_token(files) == VALID


def test_saved_token_lands_in_the_sdk_state_dir(tmp_path):
    files = str(tmp_path)
    pairing.save_sdk_token(files, VALID)
    from musegadget import config

    assert (config.state_dir() / config.SDK_TOKEN_FILE).is_file()


def test_get_is_none_when_nothing_is_saved(tmp_path):
    assert pairing.get_sdk_token(str(tmp_path)) is None


def test_invalid_shape_is_refused(tmp_path):
    with pytest.raises(ValueError):
        pairing.save_sdk_token(str(tmp_path), "mgst_" + "A" * 20)
    with pytest.raises(ValueError):
        pairing.save_sdk_token(str(tmp_path), "not-a-token")
    assert pairing.get_sdk_token(str(tmp_path)) is None
