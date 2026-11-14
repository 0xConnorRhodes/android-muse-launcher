package com.connor.muse_launcher

import android.content.ComponentName
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/**
 * An Android intent spec: the JSON form the retired Launcher backend
 * (a retired personal backend, archived 2026-11-13)
 * used to sign and push. Muse sends the same shape directly as the
 * `intent` gadget command, so the old system's full arbitrary-intent
 * capability ports over unchanged: action (required), data, package,
 * component ("package/class"), type, categories (array of strings),
 * flags (array of flag names or raw ints), extras (object; each value a
 * plain string/int/float/bool/string-array/int-array or an explicit
 * {"t","v"} object with t in s/i/f/b/sa/ia).
 *
 * Per the standing decision the scope is fully arbitrary: no
 * allowlist of actions, packages or schemes here. Validation is
 * structural only (the command must parse into an Intent).
 */
data class IntentSpec(
    val action: String,
    val data: String? = null,
    val pkg: String? = null,
    val component: String? = null,
    val type: String? = null,
    val categories: List<String> = emptyList(),
    val flags: List<Int> = emptyList(),
    val extras: Map<String, Pair<String, Any>> = emptyMap(),
) {
    /** A short human summary for the Last command card and the fallback
     *  notification. */
    fun summary(): String {
        val target = data ?: component ?: pkg ?: ""
        return listOf(action.substringAfterLast('.'), target)
            .filter { it.isNotBlank() }.joinToString(" ")
    }

    /** Build the real Intent. Always gains FLAG_ACTIVITY_NEW_TASK: the
     *  command reaches us in the gadget service's background, and an
     *  activity start without a task flag would throw. */
    fun buildIntent(): Intent {
        val intent = Intent(action)
        // setData clears the type and setType clears the data (the old
        // launcher's recorded gotcha); when a spec carries both, they
        // must be set together.
        if (data != null && type != null) {
            intent.setDataAndType(android.net.Uri.parse(data), type)
        } else {
            data?.let { intent.data = android.net.Uri.parse(it) }
            type?.let { intent.type = it }
        }
        pkg?.let { intent.`package` = it }
        component?.let { comp ->
            val parts = comp.split("/", limit = 2)
            require(parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                "component must be 'package/class'"
            }
            val cls = if (parts[1].startsWith(".")) parts[0] + parts[1] else parts[1]
            intent.component = ComponentName(parts[0], cls)
        }
        for (c in categories) intent.addCategory(c)
        var allFlags = Intent.FLAG_ACTIVITY_NEW_TASK
        for (f in flags) allFlags = allFlags or f
        intent.flags = allFlags
        for ((key, tv) in extras) {
            val (t, v) = tv
            when (t) {
                "s" -> intent.putExtra(key, v as String)
                "i" -> intent.putExtra(key, (v as Number).toInt())
                "f" -> intent.putExtra(key, (v as Number).toDouble())
                "b" -> intent.putExtra(key, v as Boolean)
                "sa" -> intent.putExtra(key, (v as List<*>).map { it as String }.toTypedArray())
                "ia" -> intent.putExtra(key, (v as List<*>).map { (it as Number).toInt() }.toIntArray())
                else -> throw IllegalArgumentException("unknown extra type: $t")
            }
        }
        return intent
    }

    companion object {
        /** Android Intent flag constants the spec may name (the retired
         *  backend's set). A spec may also pass raw ints. */
        val FLAG_NAMES: Map<String, Int> = mapOf(
            "FLAG_ACTIVITY_NEW_TASK" to 0x10000000,
            "FLAG_ACTIVITY_CLEAR_TOP" to 0x04000000,
            "FLAG_ACTIVITY_SINGLE_TOP" to 0x20000000,
            "FLAG_ACTIVITY_NO_HISTORY" to 0x40000000,
            "FLAG_ACTIVITY_CLEAR_TASK" to 0x00008000,
            "FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS" to 0x00800000,
            "FLAG_ACTIVITY_MULTIPLE_TASK" to 0x08000000,
            "FLAG_GRANT_READ_URI_PERMISSION" to 0x00000001,
            "FLAG_GRANT_WRITE_URI_PERMISSION" to 0x00000002,
        )

        /** Parse a spec object. Throws IllegalArgumentException with a
         *  human message (which becomes the failed result's reason and
         *  shows raw in the UI). */
        fun parse(o: JSONObject): IntentSpec {
            val action = o.optString("action", "")
            require(action.isNotBlank()) { "intent spec needs an action" }
            fun optStr(key: String): String? =
                if (o.has(key) && !o.isNull(key)) o.getString(key) else null
            val categories = mutableListOf<String>()
            o.optJSONArray("categories")?.let { arr ->
                for (i in 0 until arr.length()) categories += arr.getString(i)
            }
            val flags = mutableListOf<Int>()
            o.optJSONArray("flags")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val f = arr.get(i)
                    when (f) {
                        is Int -> flags += f
                        is String -> flags += FLAG_NAMES[f]
                            ?: throw IllegalArgumentException("unknown flag name: $f")
                        else -> throw IllegalArgumentException("flags must be flag names or integers")
                    }
                }
            }
            val extras = linkedMapOf<String, Pair<String, Any>>()
            o.optJSONObject("extras")?.let { e ->
                val keys = e.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    extras[key] = readExtra(e, key)
                }
            }
            return IntentSpec(
                action = action.trim(),
                data = optStr("data"),
                pkg = optStr("package"),
                component = optStr("component"),
                type = optStr("type"),
                categories = categories,
                flags = flags,
                extras = extras,
            )
        }

        /** One extra: either an explicit {"t","v"} typed object or a
         *  plain JSON value with the type inferred (bool, string, int,
         *  float, all-string array, all-int array), the same inference
         *  the retired backend did before signing. Type mismatches throw
         *  IllegalArgumentException (the reason the failed result shows). */
        private fun readExtra(e: JSONObject, key: String): Pair<String, Any> {
            val value = e.get(key)
            if (value is JSONObject && value.has("t") && value.has("v")) {
                val tag = value.getString("t")
                val v: Any = try {
                    when (tag) {
                        "s" -> value.getString("v")
                        "i" -> value.getInt("v")
                        "f" -> value.getDouble("v")
                        "b" -> value.getBoolean("v")
                        "sa" -> {
                            val arr = value.getJSONArray("v")
                            (0 until arr.length()).map { arr.getString(it) }
                        }
                        "ia" -> {
                            val arr = value.getJSONArray("v")
                            (0 until arr.length()).map { arr.getInt(it) }
                        }
                        else -> throw IllegalArgumentException("unknown extra type: $tag")
                    }
                } catch (json: org.json.JSONException) {
                    throw IllegalArgumentException("extra '$key' does not match its type tag '$tag'")
                }
                return tag to v
            }
            return when (value) {
                is Boolean -> "b" to value
                is String -> "s" to value
                is Int -> "i" to value
                is Long -> "i" to value.toInt()
                is Double -> "f" to value
                is JSONArray -> {
                    val list = (0 until value.length()).map { value.get(it) }
                    when {
                        list.all { it is String } -> "sa" to list
                        list.all { it is Int } -> "ia" to list
                        else -> throw IllegalArgumentException(
                            "extras arrays must be all strings or all integers: $key",
                        )
                    }
                }
                else -> throw IllegalArgumentException("unsupported extra value: $key")
            }
        }
    }
}
