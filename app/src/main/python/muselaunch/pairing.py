"""Identity, SDK token, and unpair. Called from PairController.

Sign-in (muselaunch.hatch_login) is the only pairing path. This module
does not advertise or open a GATT server. The gadget name is the SDK's
identity.ble_name, a label derived from the stored MAC, not a Bluetooth
operation. Unpair deletes pairing.json only, so identity and the SDK
token survive and an upgrade does not touch an existing pairing.
"""

from __future__ import annotations

from muselaunch.env import configure


def get_ble_name(files_dir: str) -> str:
    configure(files_dir)
    from musegadget import identity

    return identity.load_or_create().ble_name


def is_paired(files_dir: str) -> bool:
    configure(files_dir)
    from musegadget import config

    return config.load_json(config.PAIRING_FILE) is not None


def reset_pairing(files_dir: str) -> None:
    """fleett the Muse account binding, keep everything else.

    Mirrors upstream ``cmd_unpair`` exactly (``config.delete_json`` on the
    pairing file only): identity and SDK token survive, so the gadget name
    stays stable across re-pairs and no token re-import is needed.
    """
    configure(files_dir)
    from musegadget import config

    config.delete_json(config.PAIRING_FILE)


def save_sdk_token(files_dir: str, token: str) -> None:
    configure(files_dir)
    from musegadget import config

    token = token.strip()
    if not token:
        raise ValueError("empty SDK token")
    # Validate against upstream's own shape (not a local copy): if the
    # shape ever changes we follow it, or fail loudly here.
    if not config._BAKED_TOKEN.fullmatch(token):
        raise ValueError(
            f"SDK token has wrong shape ({len(token)} chars); "
            "copy it again from gadgets.muse.ai"
        )
    path = config.state_dir() / config.BAKED_TOKEN_FILE
    config.state_dir().mkdir(mode=0o700, parents=True, exist_ok=True)
    import os
    import tempfile
    fd, temporary = tempfile.mkstemp(prefix=".sdk-token-", dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as output:
            output.write(token)
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def get_sdk_token(files_dir: str) -> str | None:
    configure(files_dir)
    from musegadget import config
    return config.sdk_token()
