package app.valenced.xposed.tweaks.appicon

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import app.valenced.bridge.asDelegate
import app.valenced.xposed.api.registerNativeAsyncMethod
import app.valenced.xposed.tweak

/** The launcher entry the Valenced icon patch adds: Discord's icon on Valenced's cyan, off by default. */
private const val VALENCED_ALIAS = "com.discord.main.MainValenced"

/** Discord's own launcher entry, used when no other Discord icon was chosen. */
private const val DEFAULT_ALIAS = "com.discord.main.MainDefault"

/**
 * `valenced.appIcon.*`: switches Discord's launcher icon between Discord's and Valenced's, the way
 * Discord switches its own app icons: each is a launcher entry, and one is on at a time.
 */
val appIcon by tweak {
    withAppContext { ctx ->
        val icons = AppIcons(ctx)
        // Picking an icon in Discord's own settings turns on another entry: that choice wins
        runCatching { icons.settle() }.onFailure { log.w("Couldn't check the app icon", it) }

        registerNativeAsyncMethod("valenced.appIcon.get") {
            icons.state()
        }

        registerNativeAsyncMethod("valenced.appIcon.set") { args ->
            val argv = args.asDelegate()
            val icon by argv.string()
            icons.use(valenced = icon == "valenced")
            icons.state()
        }
    }
}

private class AppIcons(private val context: Context) {
    private val pm = context.packageManager
    private val prefs = context.getSharedPreferences("valenced_app_icon", Context.MODE_PRIVATE)

    private fun component(name: String) = ComponentName(context.packageName, name)

    /** Discord's launcher entries: the activity aliases, and whether the manifest has them on. */
    private fun aliases(): Map<String, Boolean> {
        @Suppress("DEPRECATION")
        val activities = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS,
        ).activities.orEmpty()
        return activities.filter { it.targetActivity != null }.associate { it.name to it.enabled }
    }

    private fun isOn(name: String, byDefault: Boolean) = when (pm.getComponentEnabledSetting(component(name))) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> byDefault
        else -> false
    }

    private fun turn(name: String, on: Boolean) = pm.setComponentEnabledSetting(
        component(name),
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP,
    )

    /** `valenced`, `discord`, or `unavailable` when this Discord wasn't patched with the Valenced icon. */
    fun state(): String {
        val aliases = aliases()
        val byDefault = aliases[VALENCED_ALIAS] ?: return "unavailable"
        return if (isOn(VALENCED_ALIAS, byDefault)) "valenced" else "discord"
    }

    fun use(valenced: Boolean) {
        val aliases = aliases()
        if (VALENCED_ALIAS !in aliases) return
        val discordOn = aliases.filter { (name, byDefault) -> name != VALENCED_ALIAS && isOn(name, byDefault) }.keys
        if (valenced) {
            // Remember which Discord icon was on, to go back to it. On first, then off: never no icon.
            discordOn.firstOrNull()?.let { prefs.edit().putString("discord_alias", it).apply() }
            turn(VALENCED_ALIAS, true)
            discordOn.forEach { turn(it, false) }
        } else {
            val back = prefs.getString("discord_alias", null)?.takeIf { it in aliases } ?: DEFAULT_ALIAS
            turn(back, true)
            turn(VALENCED_ALIAS, false)
        }
    }

    /** With the Valenced icon on and Discord's settings having turned on one of theirs, step aside. */
    fun settle() {
        val aliases = aliases()
        val byDefault = aliases[VALENCED_ALIAS] ?: return
        if (!isOn(VALENCED_ALIAS, byDefault)) return
        val discordOn = aliases.any { (name, on) -> name != VALENCED_ALIAS && isOn(name, on) }
        if (discordOn) turn(VALENCED_ALIAS, false)
    }
}
