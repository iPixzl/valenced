package app.valenced.xposed.tweaks.updater

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import app.reseam.sdk.Abi

/**
 * A Discord version: its version code is `major * 1000 + type * 100 + minor`,
 * with type 0 for Stable, 1 for Beta and 2 for Alpha. 358.15 Stable is 358015.
 */
data class DiscordVersion(val major: Int, val minor: Int, val type: Type) : Comparable<DiscordVersion> {
    enum class Type(val label: String) { STABLE("Stable"), BETA("Beta"), ALPHA("Alpha") }

    val code get() = major * 1000 + type.ordinal * 100 + minor

    override fun toString() = "$major.$minor - ${type.label}"

    override fun compareTo(other: DiscordVersion) = compareValuesBy(this, other, { it.major }, { it.minor })

    companion object {
        fun fromCode(code: Long): DiscordVersion? {
            if (code < 100_000) return null
            val type = Type.entries.getOrNull(((code / 100) % 10).toInt()) ?: return null
            return DiscordVersion((code / 1000).toInt(), (code % 100).toInt(), type)
        }

        fun fromCode(code: String) = code.toLongOrNull()?.let(::fromCode)

        /** Parses `357.17 - Stable`. */
        fun fromName(name: String): DiscordVersion? {
            val (number, label) = name.split(" - ", limit = 2).takeIf { it.size == 2 } ?: return null
            val (major, minor) = number.split(".").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return null
            val type = Type.entries.firstOrNull { it.label == label } ?: return null
            return DiscordVersion(major, minor, type)
        }
    }
}

/** Which Discord releases to update to. */
enum class UpdateChannel(val label: String, val trackerKey: String?) {
    RECOMMENDED("Recommended", null),
    STABLE("Stable", "stable"),
    BETA("Beta", "beta"),
    ALPHA("Alpha", "alpha"),
}

/** How often to check for an update while Discord is closed. */
enum class CheckEvery(val label: String, val minutes: Long) {
    OFF("Never", 0),
    HOURLY("Every hour", 60),
    TWICE_DAILY("Every 12 hours", 12 * 60),
    DAILY("Every day", 24 * 60),
    WEEKLY("Every week", 7 * 24 * 60),
}

/** The updater's settings, kept in Discord's own storage. */
class UpdaterSettings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("valenced_updater", Context.MODE_PRIVATE)

    var channel: UpdateChannel
        get() = prefs.getString("channel", null)?.let { name -> UpdateChannel.entries.firstOrNull { it.name == name } }
            ?: UpdateChannel.RECOMMENDED
        set(value) = prefs.edit().putString("channel", value.name).apply()

    var checkEvery: CheckEvery
        get() = prefs.getString("check_every", null)?.let { name -> CheckEvery.entries.firstOrNull { it.name == name } }
            ?: CheckEvery.TWICE_DAILY
        set(value) = prefs.edit().putString("check_every", value.name).apply()

    var popup: Boolean
        get() = prefs.getBoolean("popup", true)
        set(value) = prefs.edit().putBoolean("popup", value).apply()

    /** A version code the user chose to skip. */
    var skipped: String
        get() = prefs.getString("skipped", "")!!
        set(value) = prefs.edit().putString("skipped", value).apply()

    /** The version code the last notification was for, so each update is announced once. */
    var notified: String
        get() = prefs.getString("notified", "")!!
        set(value) = prefs.edit().putString("notified", value).apply()

    /** The version code an install was started for, to say whether it worked once Discord restarts. */
    var installing: String
        get() = prefs.getString("installing", "")!!
        set(value) = prefs.edit().putString("installing", value).apply()
}

/** This phone's ABIs in Reseam's terms, most preferred first. */
val deviceAbis: List<Abi> by lazy {
    Build.SUPPORTED_ABIS.mapNotNull { name ->
        Abi.entries.firstOrNull { it.name.equals(name.replace('-', '_'), ignoreCase = true) }
    }
}
