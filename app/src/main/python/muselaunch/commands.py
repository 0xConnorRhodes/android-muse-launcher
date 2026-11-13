"""The command catalog: exactly ONE command, navigate.

Upstream's COMMAND_SPECS register shell, file and health commands to Muse.
This gadget replaces the catalog wholesale in muselaunch.service.main, so
the register envelope Muse sees contains navigate only, and the executor
(muselaunch.compat) refuses everything else. There is no namespacing
problem with the plain name: upstream command names are plain strings.
"""

from __future__ import annotations

import json

NAVIGATE_SPEC = {
    "description": (
        "Open Google Maps turn-by-turn navigation on the phone for one "
        "destination. 'home', 'work' and 'church' resolve to the saved "
        "addresses; any other text is used as the Maps query as-is."
    ),
    "required": {
        "destination": {
            "type": "string",
            "description": "A saved place name (home/work/church) or free text to search Maps for.",
        },
    },
    "optional": {},
    "timeout_ms": 30000,
}


def catalog() -> dict:
    """The whole gadget catalog: navigate, nothing else."""
    return {"navigate": dict(NAVIGATE_SPEC)}


def validate(command: str, params: dict, specs: dict) -> None:
    """Raise ValueError for anything that isn't a well-formed navigate call.

    Same rules as muse-gadget-everywhere's validate: strict params, bounded
    size, exact types.
    """
    import math

    if not isinstance(params, dict):
        raise ValueError("params must be an object")
    if len(json.dumps(params, allow_nan=False).encode()) > 128 * 1024:
        raise ValueError("request exceeds 128 KiB")
    entry = specs.get(command)
    if entry is None:
        raise ValueError("unsupported command")
    required, optional = entry["required"], entry["optional"]
    if set(required) - params.keys():
        raise ValueError("missing: " + ", ".join(sorted(set(required) - params.keys())))
    if params.keys() - (required.keys() | optional.keys()):
        raise ValueError("unknown parameters")
    types = {"string": str, "integer": int, "number": (int, float), "boolean": bool,
             "object": dict, "array": list}
    for key, value in params.items():
        kind = (required.get(key) or optional[key])["type"]
        if not isinstance(value, types[kind]) or (kind in ("integer", "number") and isinstance(value, bool)):
            raise ValueError(f"{key} must be {kind}")
        if isinstance(value, float) and not math.isfinite(value):
            raise ValueError(f"{key} must be finite")
