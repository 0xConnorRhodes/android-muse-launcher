"""In-app Muse sign-in that mints a gadget pairing without Bluetooth.

Adapted from hatch-login (https://github.com/jmccardle/hatch-login),
Apache License 2.0. This is not a verbatim copy. The gadget id sent to
the API is this install's node id, from musegadget.identity, the same
derivation the SDK uses (homelink- plus the last six hex digits of the
stored MAC). The SDK token is the one already saved for this install.
The email or phone and the one-time codes stay in the caller's memory:
they are not logged and not written. Only the minted device tokens are
stored, in pairing.json.

The endpoint sequence matches hatch_login.py:
  POST /auth/start
  POST /auth/send_otp
  POST /auth/confirm_otp
  POST /auth/two_factor/send_code and POST /auth/two_factor when required
  POST /device_token/mint  (abra_access_token, then frl_access_token)
"""

from __future__ import annotations

import json
import time
import urllib.error
import urllib.request
import uuid

API_VERSION = "1.0.0"
DEFAULT_API = "https://api.muse.ai"
NOISE_HOST = "hatch.metaaivm.com"

# Keys written by musegadget.cli._verify_and_save and read by
# musegadget.service.Service. Verified against those sources in tests.
PAIRING_KEYS = (
    "access_token",
    "refresh_token",
    "token_type",
    "username",
    "api_url",
    "api_url_v2",
    "noise_host",
    "access_token_saved_at",
)


class ApiError(Exception):
    def __init__(self, code, body: str):
        self.code = code
        self.body = body
        super().__init__(f"HTTP {code}: {body}")


class LoginError(Exception):
    """A finished response that cannot continue. The message is the raw body."""


def api_post(base: str, path: str, body: dict, token: str | None = None):
    url = base.rstrip("/") + path
    headers = {
        "Content-Type": "application/json",
        "X-API-Version": API_VERSION,
        "User-Agent": "muse-launcher-hatch-login/1.0",
    }
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(
        url, data=json.dumps(body).encode(), headers=headers, method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return json.load(resp), resp.getcode()
    except urllib.error.HTTPError as exc:
        raise ApiError(exc.code, exc.read().decode(errors="replace")) from None


class Session:
    """One login. ``post`` is injectable so tests never touch the network."""

    def __init__(self, node_id: str, sdk_token: str, api: str = DEFAULT_API, post=None):
        if not node_id:
            raise LoginError("this install has no gadget node id")
        if not sdk_token:
            raise LoginError("SDK token is not saved")
        self.node_id = node_id
        self.sdk_token = sdk_token
        self.api = api
        self.waterfall_id = str(uuid.uuid4())
        self._post = post or api_post
        self.temp_token: str | None = None
        self.auth_state = None
        self.two_factor_state = None
        self.methods: list = []
        self._method_id = None
        self._credentials: dict | None = None

    def _call(self, path: str, body: dict, token: str | None = None):
        # Every auth and mint call names this gadget, not a random install id.
        if "device_id" in body and body["device_id"] != self.node_id:
            raise LoginError("device_id drifted from this install's node id")
        return self._post(self.api, path, body, token)

    def start(self) -> None:
        data, _ = self._call("/auth/start", {
            "device_id": self.node_id,
            "waterfall_id": self.waterfall_id,
        })
        token = data.get("access_token") if isinstance(data, dict) else None
        if not isinstance(token, str) or not token:
            raise LoginError(json.dumps(data))
        self.temp_token = token

    def send_otp(self, contact: str) -> str:
        contact = contact.strip()
        if not contact:
            raise LoginError("email or phone is empty")
        data, _ = self._call("/auth/send_otp", {
            "contact_point": contact,
            "device_id": self.node_id,
            "waterfall_id": self.waterfall_id,
        }, token=self.temp_token)
        state = data.get("auth_state") if isinstance(data, dict) else None
        if not isinstance(state, str) or not state:
            raise LoginError(json.dumps(data))
        self.auth_state = state
        flow = data.get("flow", "")
        return flow if isinstance(flow, str) else ""

    def confirm_otp(self, code: str) -> str:
        """Return ``ok`` or ``two_factor``. Raw body on failure."""
        data, _ = self._call("/auth/confirm_otp", {
            "auth_state": self.auth_state,
            "otp_code": code.strip(),
            "device_id": self.node_id,
            "waterfall_id": self.waterfall_id,
        }, token=self.temp_token)
        if isinstance(data, dict) and data.get("two_factor_required"):
            methods = data.get("two_factor_methods") or []
            state = data.get("two_factor_state")
            if not isinstance(methods, list) or not methods or not isinstance(state, str):
                raise LoginError(json.dumps(data))
            self.methods = methods
            self.two_factor_state = state
            return "two_factor"
        self._capture(data)
        return "ok"

    def method_labels(self) -> list[str]:
        labels = []
        for method in self.methods:
            if not isinstance(method, dict):
                labels.append("?")
                continue
            name = method.get("name") or method.get("method_id") or "?"
            labels.append(str(name))
        return labels

    def send_two_factor(self, index: int) -> None:
        method = self.methods[index]
        method_id = method.get("method_id")
        if not isinstance(method_id, str) or not method_id:
            raise LoginError(json.dumps(method))
        self._method_id = method_id
        self._call("/auth/two_factor/send_code", {
            "device_id": self.node_id,
            "method_id": method_id,
            "two_factor_state": self.two_factor_state,
            "waterfall_id": self.waterfall_id,
        }, token=self.temp_token)

    def confirm_two_factor(self, code: str) -> None:
        data, _ = self._call("/auth/two_factor", {
            "code": code.strip(),
            "device_id": self.node_id,
            "method_id": self._method_id,
            "two_factor_state": self.two_factor_state,
            "waterfall_id": self.waterfall_id,
        }, token=self.temp_token)
        self._capture(data)

    def _capture(self, data) -> None:
        if not isinstance(data, dict):
            raise LoginError(json.dumps(data))
        if not data.get("abra_access_token") and not data.get("frl_access_token"):
            raise LoginError(json.dumps(data))
        self._credentials = data

    def mint_pairing(self) -> dict:
        data = self._credentials or {}
        candidates = [
            ("abra_access_token", data.get("abra_access_token")),
            ("frl_access_token", data.get("frl_access_token")),
        ]
        candidates = [(name, token) for name, token in candidates if token]
        mint_body = {"device_id": self.node_id, "sdk_token": self.sdk_token}
        last_error: ApiError | None = None
        access_token = refresh_token = None
        for _name, session_token in candidates:
            try:
                minted, _ = self._call(
                    "/device_token/mint", mint_body, token=session_token,
                )
            except ApiError as exc:
                last_error = exc
                if exc.code == 401:
                    continue
                raise
            if isinstance(minted, dict) and isinstance(minted.get("payload"), dict):
                minted = minted["payload"]
            if not isinstance(minted, dict):
                raise LoginError(json.dumps(minted))
            access_token = minted.get("access_token")
            refresh_token = minted.get("refresh_token")
            if access_token and refresh_token:
                break
            raise LoginError(json.dumps(minted))
        if not access_token or not refresh_token:
            if last_error is not None:
                raise last_error
            raise LoginError("mint failed with all available tokens")
        record = {
            "access_token": access_token,
            "refresh_token": refresh_token,
            "token_type": "device",
            # Never the email or phone. hatch-login's --username is a
            # separate label and defaults to empty.
            "username": "",
            "api_url": "",
            "api_url_v2": self.api,
            "noise_host": NOISE_HOST,
            "access_token_saved_at": int(time.time()),
        }
        if set(record) != set(PAIRING_KEYS) or record["token_type"] != "device":
            raise LoginError("pairing record keys do not match the musegadget service")
        self._credentials = None
        self.temp_token = None
        return record


_session: Session | None = None


def node_id(files_dir: str) -> str:
    """This install's node id, via the SDK's own identity derivation."""
    from muselaunch.env import configure

    configure(files_dir)
    from musegadget import identity

    return identity.load_or_create().node_id


def _new_session(files_dir: str, post=None) -> Session:
    from muselaunch.env import configure

    configure(files_dir)
    from musegadget import config, identity

    return Session(
        identity.load_or_create().node_id,
        config.sdk_token() or "",
        post=post,
    )


def pending() -> str:
    """JSON identity of the in-memory OTP session, or inactive.

    The waterfall id is the session's correlation id. The temporary token,
    auth_state, email, phone, and codes are not included.
    """
    session = _session
    if session is None or not isinstance(session.auth_state, str) or not session.auth_state:
        return json.dumps({"active": False, "waterfall_id": ""})
    return json.dumps({"active": True, "waterfall_id": session.waterfall_id})


def plant_pending_session(files_dir: str) -> str:
    """Install an in-memory code-step session without calling the network.

    Used by the resize regression test. Nothing is written to disk.
    """
    global _session
    session = _new_session(files_dir)
    session.temp_token = "planted"
    session.auth_state = "planted"
    _session = session
    return session.waterfall_id


def begin_sign_in(files_dir: str, contact: str) -> str:
    """Start a session and send the one-time code. Returns the flow name."""
    global _session
    session = _new_session(files_dir)
    session.start()
    flow = session.send_otp(contact)
    _session = session
    return flow


def submit_code(files_dir: str, code: str) -> str:
    """Confirm the code. Returns ``paired`` or ``two_factor`` plus labels.

    The return value is JSON: {"step": "paired"} or
    {"step": "two_factor", "methods": ["..."]}.
    """
    global _session
    session = _session
    if session is None:
        raise LoginError("send a code first")
    step = session.confirm_otp(code)
    if step == "two_factor":
        return json.dumps({"step": "two_factor", "methods": session.method_labels()})
    _write(files_dir, session.mint_pairing())
    _session = None
    return json.dumps({"step": "paired"})


def send_two_factor(index: int) -> None:
    session = _session
    if session is None:
        raise LoginError("send a code first")
    session.send_two_factor(int(index))


def finish_two_factor(files_dir: str, code: str) -> str:
    global _session
    session = _session
    if session is None:
        raise LoginError("send a code first")
    session.confirm_two_factor(code)
    _write(files_dir, session.mint_pairing())
    _session = None
    return json.dumps({"step": "paired"})


def _write(files_dir: str, record: dict) -> None:
    if set(record) != set(PAIRING_KEYS):
        raise LoginError("refusing to write a pairing record with unexpected keys")
    from muselaunch.env import configure

    configure(files_dir)
    from musegadget import config

    config.save_json(config.PAIRING_FILE, record)
