"""Mocked hatch-login flow. No network, no real account, no real token.

Run from the repo root:

    PYTHONPATH=vendor/muse-gadget-sdk/linux/src:app/src/main/python \
        python3 -m pytest app/src/main/python/muselaunch/tests/test_hatch_login.py -q
"""

import json
import re
from pathlib import Path

import pytest

from muselaunch import hatch_login
from muselaunch.hatch_login import ApiError, LoginError, Session

NODE = "homelink-abcdef"
MAC = "02:00:00:ab:cd:ef"
CONTACT = "person@example.test"
SDK = "fixture-sdk-token"

SDK_ROOT = Path(__file__).resolve().parents[6] / "vendor" / "muse-gadget-sdk" / "linux" / "src" / "musegadget"


def _record_keys(source: str) -> set[str]:
    match = re.search(r"record = \{([^}]+)\}", source)
    assert match, "SDK pairing record not found"
    return set(re.findall(r'"([A-Za-z0-9_]+)"\s*:', match.group(1)))


class Script:
    def __init__(self, routes):
        self.calls = []
        self.routes = routes

    def __call__(self, base, path, body, token=None):
        self.calls.append({"path": path, "body": body, "token": token, "base": base})
        spec = self.routes[path]
        if isinstance(spec, list):
            spec = spec.pop(0)
        if isinstance(spec, Exception):
            raise spec
        return spec


def _session(script: Script) -> Session:
    return Session(NODE, SDK, post=script)


def test_node_id_is_the_sdk_derivation(tmp_path):
    from musegadget.identity import Identity

    ident = Identity(MAC)
    assert ident.node_id == NODE
    assert ident.device_id == "hatch-link:" + MAC
    files = tmp_path / "files"
    state = files / "musegadget"
    state.mkdir(parents=True)
    (state / "identity.json").write_text(json.dumps({"mac": MAC}), encoding="utf-8")
    assert hatch_login.node_id(str(files)) == NODE


def test_pairing_keys_match_the_sdk_writer():
    cli_keys = _record_keys((SDK_ROOT / "cli.py").read_text(encoding="utf-8"))
    # The Android BLE path writes the same record in muselaunch.pairing.
    overlay = Path(__file__).resolve().parents[1] / "pairing.py"
    overlay_keys = _record_keys(overlay.read_text(encoding="utf-8"))
    assert cli_keys == set(hatch_login.PAIRING_KEYS)
    assert overlay_keys == set(hatch_login.PAIRING_KEYS)
    service = (SDK_ROOT / "service.py").read_text(encoding="utf-8")
    for key in ("access_token", "refresh_token", "api_url_v2", "noise_host", "access_token_saved_at"):
        assert key in service
        assert key in hatch_login.PAIRING_KEYS


def test_happy_path_mints_and_writes_the_sdk_keys(tmp_path):
    script = Script({
        "/auth/start": ({"access_token": "temp-session"}, 200),
        "/auth/send_otp": ({"auth_state": "state-1", "flow": "email"}, 200),
        "/auth/confirm_otp": ({"abra_access_token": "abra-session", "account_email": CONTACT}, 200),
        "/device_token/mint": ({"access_token": "device-access", "refresh_token": "device-refresh"}, 200),
    })
    session = _session(script)
    session.start()
    assert session.send_otp(CONTACT) == "email"
    assert session.confirm_otp("123456") == "ok"
    record = session.mint_pairing()
    assert set(record) == set(hatch_login.PAIRING_KEYS)
    assert record["token_type"] == "device"
    assert record["username"] == ""
    assert record["api_url"] == ""
    assert record["api_url_v2"] == "https://api.muse.ai"
    assert record["noise_host"] == "hatch.metaaivm.com"
    assert record["access_token"] == "device-access"
    assert record["refresh_token"] == "device-refresh"
    files = tmp_path / "files"
    (files / "musegadget").mkdir(parents=True)
    hatch_login._write(str(files), record)
    saved = json.loads((files / "musegadget" / "pairing.json").read_text(encoding="utf-8"))
    assert set(saved) == set(hatch_login.PAIRING_KEYS)
    assert CONTACT not in json.dumps(saved)
    assert "123456" not in json.dumps(saved)
    device_ids = [call["body"]["device_id"] for call in script.calls]
    assert device_ids == [NODE, NODE, NODE, NODE]
    mint = script.calls[-1]
    assert mint["path"] == "/device_token/mint"
    assert mint["body"]["sdk_token"] == SDK
    assert mint["token"] == "abra-session"
    assert "hatch-link:" not in json.dumps(device_ids)


def test_mint_falls_back_to_frl_when_abra_is_rejected():
    script = Script({
        "/auth/start": ({"access_token": "temp-session"}, 200),
        "/auth/send_otp": ({"auth_state": "state-1", "flow": "email"}, 200),
        "/auth/confirm_otp": ({
            "abra_access_token": "abra-session",
            "frl_access_token": "frl-session",
        }, 200),
        "/device_token/mint": [
            ApiError(401, '{"error":"unauthorized"}'),
            ({"payload": {"access_token": "device-access", "refresh_token": "device-refresh"}}, 200),
        ],
    })
    session = _session(script)
    session.start()
    session.send_otp(CONTACT)
    session.confirm_otp("123456")
    record = session.mint_pairing()
    assert record["access_token"] == "device-access"
    assert [call["token"] for call in script.calls if call["path"] == "/device_token/mint"] == [
        "abra-session", "frl-session",
    ]


def test_wrong_code_is_the_raw_body():
    raw = '{"error":"invalid_otp","message":"wrong code"}'
    script = Script({
        "/auth/start": ({"access_token": "temp-session"}, 200),
        "/auth/send_otp": ({"auth_state": "state-1", "flow": "email"}, 200),
        "/auth/confirm_otp": ApiError(400, raw),
    })
    session = _session(script)
    session.start()
    session.send_otp(CONTACT)
    with pytest.raises(ApiError) as caught:
        session.confirm_otp("000000")
    assert caught.value.code == 400
    assert caught.value.body == raw
    assert raw in str(caught.value)


def test_two_factor_branch_then_mint(tmp_path):
    script = Script({
        "/auth/start": ({"access_token": "temp-session"}, 200),
        "/auth/send_otp": ({"auth_state": "state-1", "flow": "email"}, 200),
        "/auth/confirm_otp": ({
            "two_factor_required": True,
            "two_factor_state": "tf-state",
            "two_factor_methods": [{"method_id": "sms", "name": "Text message"}],
        }, 200),
        "/auth/two_factor/send_code": ({"ok": True}, 200),
        "/auth/two_factor": ({"abra_access_token": "abra-session"}, 200),
        "/device_token/mint": ({"access_token": "device-access", "refresh_token": "device-refresh"}, 200),
    })
    session = _session(script)
    session.start()
    session.send_otp(CONTACT)
    assert session.confirm_otp("123456") == "two_factor"
    assert session.method_labels() == ["Text message"]
    session.send_two_factor(0)
    session.confirm_two_factor("654321")
    record = session.mint_pairing()
    files = tmp_path / "files"
    (files / "musegadget").mkdir(parents=True)
    hatch_login._write(str(files), record)
    saved = json.loads((files / "musegadget" / "pairing.json").read_text(encoding="utf-8"))
    assert set(saved) == set(hatch_login.PAIRING_KEYS)
    paths = [call["path"] for call in script.calls]
    assert "/auth/two_factor/send_code" in paths
    assert "/auth/two_factor" in paths
    sent = next(call for call in script.calls if call["path"] == "/auth/two_factor/send_code")
    assert sent["body"]["method_id"] == "sms"
    assert sent["body"]["device_id"] == NODE


def test_checkpoint_required_is_the_raw_body_and_writes_nothing(tmp_path):
    raw = {
        "checkpoint_required": True,
        "checkpoint_url": "https://example.invalid/checkpoint",
    }
    script = Script({
        "/auth/start": ({"access_token": "temp-session"}, 200),
        "/auth/send_otp": ({"auth_state": "state-1", "flow": "email"}, 200),
        "/auth/confirm_otp": (raw, 200),
    })
    session = _session(script)
    session.start()
    session.send_otp(CONTACT)
    with pytest.raises(LoginError) as caught:
        session.confirm_otp("123456")
    text = str(caught.value)
    assert "checkpoint_required" in text
    assert "https://example.invalid/checkpoint" in text
    files = tmp_path / "files"
    (files / "musegadget").mkdir(parents=True)
    assert not (files / "musegadget" / "pairing.json").exists()
