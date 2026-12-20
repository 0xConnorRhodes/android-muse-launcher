package com.connor.muse_launcher.data

import org.json.JSONObject

/**
 * Settings import: a settings bundle is a small JSON file with this
 * app's server-connection values, so first setup is one file open and
 * one approval tap instead of pasting the token by hand. The file
 * carries only the values the sign-in card stores; nothing else about
 * the app.
 *
 * Format (generic across apps, version 1):
 *
 *     {
 *       "appId": "com.connor.muse_launcher",
 *       "formatVersion": 1,
 *       "fields": { "Gadget SDK token": "…", … }
 *     }
 *
 * A bundle for another app is rejected outright: importing the wrong
 * app's file would silently write nonsense into the pairing.
 */
data class ImportBundle(
    val appId: String,
    val formatVersion: Int,
    val fields: Map<String, String>,
)

/** The file exists but is not a readable settings bundle. */
class InvalidBundleException(message: String) : Exception(message)

/** The bundle parses but belongs to a different app. */
class WrongAppException(val bundleAppId: String) : Exception(
    "This settings file is for $bundleAppId, not for this app."
)

object SettingsImport {

    const val FORMAT_VERSION = 1
    const val APP_ID = "com.connor.muse_launcher"

    /** The fields this app consumes, grouped by section. */
    val FIELD_SECTIONS: Map<String, String> = mapOf(
        "Gadget SDK token" to "Gadget pairing",
    )

    /** Parses and validates bundle text. Throws [WrongAppException]
     *  for another app's bundle, [InvalidBundleException] for
     *  anything that is not a version-1 bundle at all. */
    fun parse(text: String): ImportBundle {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw InvalidBundleException("Not a settings file: $e")
        }
        val appId = root.optString("appId", "")
        if (appId.isEmpty()) {
            throw InvalidBundleException("The settings file has no appId.")
        }
        if (appId != APP_ID) throw WrongAppException(appId)
        val version = root.optInt("formatVersion", -1)
        if (version != FORMAT_VERSION) {
            throw InvalidBundleException(
                "Unsupported settings format version: $version"
            )
        }
        val fieldsJson = root.optJSONObject("fields")
            ?: throw InvalidBundleException("The settings file has no fields object.")
        val fields = LinkedHashMap<String, String>()
        for (key in fieldsJson.keys()) {
            when (val value = fieldsJson.get(key)) {
                is String -> fields[key] = value
                is Boolean -> fields[key] = value.toString()
                is Int -> fields[key] = value.toString()
                is Long -> fields[key] = value.toString()
                is Double -> fields[key] = value.toString()
                else -> throw InvalidBundleException(
                    "Field \"$key\" is not a simple value."
                )
            }
        }
        return ImportBundle(appId, version, fields)
    }

    /** Writes every field the app knows through the same validated
     *  write path the sign-in card uses ([saveToken], which runs the
     *  overlay's shape validation), and returns the applied field
     *  names. Unknown fields are skipped. The token never passes
     *  through any visible state. */
    fun apply(
        bundle: ImportBundle,
        saveToken: (String) -> Unit,
    ): List<String> {
        val applied = mutableListOf<String>()
        for ((name, value) in bundle.fields) {
            when (name) {
                "Gadget SDK token" -> {
                    saveToken(value)
                    applied.add(name)
                }
                else -> continue
            }
        }
        return applied
    }
}

/** One post-import probe outcome, shown verbatim. */
data class ImportSectionResult(
    val section: String,
    val ok: Boolean,
    val detail: String,
)
