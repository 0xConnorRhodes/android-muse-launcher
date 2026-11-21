"""The command catalog: navigate, open, intent, places_list, places_set,
places_delete.

Upstream's COMMAND_SPECS register shell, file and health commands to Muse.
This gadget replaces the catalog wholesale in muselaunch.service.main, so
the register envelope Muse sees contains these six only, and the executor
(muselaunch.compat) refuses everything else. There is no namespacing
problem with the plain names: upstream command names are plain strings.

These descriptions are what Muse reads when it decides how to call the
gadget, they double as the caller-side protocol documentation (notably
the Reminders-first place resolution for navigate, which lives with the
caller since the old Launcher backend is gone).
"""

from __future__ import annotations

import json

NAVIGATE_SPEC = {
    "description": (
        "Open Google Maps turn-by-turn navigation on the phone for one "
        "destination. Place-name resolution (caller-side): for a generic "
        "place name (home, work, gym, ...), look it up FIRST in the "
        "your own places store ("
        "if you keep one) and, when found there, send its stored "
        "address (or 'lat,lng') as the destination. If the name is not in "
        "that store, send the bare name: this launcher's own places map "
        "(seeded with home/work/church, editable via places_set) resolves "
        "it second. Street addresses, business names and descriptive text "
        "('1600 Amphitheatre Parkway', 'a neighborhood grocery store') pass straight "
        "through as the Maps query. A navigation LINK also rides here "
        "unmodified: a google.navigation:q=... URI or a Google Maps "
        "directions URL (https) passes through as the intent data URI with "
        "Maps pinned, exactly like the intent command payload documented "
        "in the payload doc. Result: status launched_direct "
        "| fallback_notification (a tap-to-navigate notification) | failed "
        "(with reason), plus locked and the resolved query."
    ),
    "required": {
        "destination": {
            "type": "string",
            "description": (
                "An address or 'lat,lng' resolved from the your own places "
                "store, a saved place's bare name (launcher's own map), free "
                "text to search Maps for, or a ready navigation link "
                "(google.navigation:q=... URI or a Maps directions URL) that "
                "passes through unbuilt."
            ),
        },
    },
    "optional": {},
    "timeout_ms": 30000,
}

OPEN_SPEC = {
    "description": (
        "Open a URI on the phone with a plain ACTION_VIEW, https URLs, "
        "mailto:, geo:, tel:, market://, any scheme with a handler. No app "
        "is pinned; Android's resolver picks the handler. Launches like "
        "navigate: direct start under the draw-over-other-apps grant, else "
        "a tap-to-open full-screen-intent notification. Result: status "
        "launched_direct | fallback_notification | failed (with reason), "
        "plus locked and target."
    ),
    "required": {
        "uri": {
            "type": "string",
            "description": "The URI to open, e.g. 'https://example.com/article'.",
        },
    },
    "optional": {},
    "timeout_ms": 30000,
}

INTENT_SPEC_SPEC = {
    "description": (
        "Fire an arbitrary Android intent on the phone. Fully arbitrary "
        "scope (no allowlist, by design): action "
        "(required), data URI, package, component ('package/class'), type "
        "(MIME type; when both data and type are present they are set "
        "together, setType alone clears the data URI), categories (array "
        "of strings), flags (array of flag names like FLAG_ACTIVITY_NEW_TASK "
        "or raw ints; FLAG_ACTIVITY_NEW_TASK is always added), extras "
        "(object; each value a plain string/int/float/bool, an all-string "
        "or all-int array, or an explicit {'t','v'} object with t in "
        "s|i|f|b|sa|ia). Launches like navigate: direct start under the "
        "draw-over-other-apps grant, else a tap-to-open full-screen-intent "
        "notification. Result: status launched_direct | "
        "fallback_notification | failed (with reason), plus locked and "
        "target."
    ),
    "required": {
        "action": {
            "type": "string",
            "description": "The intent action, e.g. 'android.intent.action.VIEW'.",
        },
    },
    "optional": {
        "data": {"type": "string", "description": "The data URI."},
        "package": {"type": "string", "description": "Restrict the intent to this app package."},
        "component": {"type": "string", "description": "Explicit target as 'package/class'."},
        "type": {"type": "string", "description": "MIME type; set together with data when both are given."},
        "categories": {"type": "array", "description": "Intent categories to add."},
        "flags": {"type": "array", "description": "Flag names (IntentSpec FLAG_NAMES set) or raw integers."},
        "extras": {"type": "object", "description": "Typed extras; plain values infer their type, or explicit {'t','v'} objects."},
    },
    "timeout_ms": 30000,
}

PLACES_LIST_SPEC = {
    "description": (
        "List this launcher's own saved places (name -> Maps query; "
        "seeded with home, work, church; case-insensitive). Returns "
        "{places: [{name, query}, ...]}. Note navigate resolves against "
        "your own places store FIRST (caller-side); this map is the "
        "second resolver and the one that works offline."
    ),
    "required": {},
    "optional": {},
    "timeout_ms": 10000,
}

PLACES_SET_SPEC = {
    "description": (
        "Save a place in this launcher's own map: name (a short label, "
        "e.g. 'gym') and query (what navigate sends to Maps: an address "
        "or 'lat,lng'). Case-insensitive; overwrites an existing place "
        "with the same name. Returns {name, query}."
    ),
    "required": {
        "name": {"type": "string", "description": "The place label, e.g. 'gym'."},
        "query": {"type": "string", "description": "The Maps query, e.g. an address or 'lat,lng'."},
    },
    "optional": {},
    "timeout_ms": 10000,
}

PLACES_DELETE_SPEC = {
    "description": (
        "Delete a place from this launcher's own map by name "
        "(case-insensitive). Returns {name, deleted}, deleted is false "
        "when no place had that name."
    ),
    "required": {
        "name": {"type": "string", "description": "The place label to delete."},
    },
    "optional": {},
    "timeout_ms": 10000,
}


def catalog() -> dict:
    """The whole gadget catalog: the six commands, nothing else."""
    return {
        "navigate": dict(NAVIGATE_SPEC),
        "open": dict(OPEN_SPEC),
        "intent": dict(INTENT_SPEC_SPEC),
        "places_list": dict(PLACES_LIST_SPEC),
        "places_set": dict(PLACES_SET_SPEC),
        "places_delete": dict(PLACES_DELETE_SPEC),
    }


def validate(command: str, params: dict, specs: dict) -> None:
    """Raise ValueError for anything that isn't a well-formed call to one
    of this gadget's commands.

    Same rules as muse-gadget-everywhere's validate: strict params, bounded
    size, exact types, plus a structural check on the intent command's
    flags and extras so malformed payloads stop at validation instead of
    waking the Android side.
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
    if command == "intent":
        _check_intent(params)


def _check_intent(params: dict) -> None:
    """Structural checks beyond the spec-level types: flags must be flag
    names or integers, extras must be plain scalars, homogeneous arrays,
    or explicit {'t','v'} objects with a known tag."""
    for flag in params.get("flags") or []:
        ok = isinstance(flag, str) or (isinstance(flag, int) and not isinstance(flag, bool))
        if not ok:
            raise ValueError("flags must be flag names or integers")
    for key, value in (params.get("extras") or {}).items():
        _check_extra(key, value)


_EXTRA_TAGS = {"s": str, "i": int, "f": (int, float), "b": bool}


def _check_extra(key: str, value) -> None:
    if isinstance(value, dict) and set(value.keys()) == {"t", "v"}:
        tag, v = value["t"], value["v"]
        if tag in _EXTRA_TAGS:
            if isinstance(v, _EXTRA_TAGS[tag]) and not (tag in ("i", "f") and isinstance(v, bool)):
                return
            raise ValueError(f"extra {key!r} does not match its type tag {tag!r}")
        if tag in ("sa", "ia"):
            want = str if tag == "sa" else int
            if isinstance(v, list) and all(
                isinstance(x, want) and not (want is int and isinstance(x, bool)) for x in v
            ):
                return
            raise ValueError(f"extra {key!r} must be an all-{want.__name__} array")
        raise ValueError(f"unknown extra type: {tag}")
    if isinstance(value, bool) or isinstance(value, str):
        return
    if isinstance(value, int) or isinstance(value, float):
        return
    if isinstance(value, list):
        if all(isinstance(x, str) for x in value) or all(
            isinstance(x, int) and not isinstance(x, bool) for x in value
        ):
            return
        raise ValueError(f"extra {key!r} arrays must be all strings or all integers")
    raise ValueError(f"unsupported extra value for {key!r}")
