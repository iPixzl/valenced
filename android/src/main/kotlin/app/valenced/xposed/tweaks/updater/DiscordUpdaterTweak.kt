package app.valenced.xposed.tweaks.updater

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.valenced.bridge.asDelegate
import app.valenced.xposed.api.registerNativeAsyncMethod
import app.valenced.xposed.hook
import app.valenced.xposed.loadClassOrNull
import app.valenced.xposed.method
import app.valenced.xposed.tweak
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/** A job id no other code in Discord uses. */
private const val CHECK_JOB_ID = 0x5641_4C55

/**
 * Discord declares this job service but leaves it idle. The background update check runs as a job
 * of it, which Valenced answers by hooking it, as Valenced can't add a component of its own.
 * WorkManager's job service isn't used: WorkManager cancels jobs it didn't schedule.
 */
private const val CHECK_JOB_SERVICE = "com.google.android.gms.analytics.AnalyticsJobService"

/**
 * `valenced.updater.*`: Valenced updates Discord by itself, from inside Discord. Valenced's
 * settings show and change everything; checks run in the background, also while Discord is closed.
 */
val discordUpdater by tweak {
    // Answer the background check before the job service sees it
    classLoader.loadClassOrNull(CHECK_JOB_SERVICE)?.let { service ->
        runCatching {
            service.method("onStartJob", JobParameters::class.java).hook {
                before {
                    val params = args[0] as JobParameters
                    if (params.jobId != CHECK_JOB_ID) return@before
                    val job = thisObject as JobService
                    thread(name = "ValencedUpdateCheck") {
                        runCatching { backgroundCheck(job.applicationContext) }
                            .onFailure { log.w("Background update check failed", it) }
                        job.jobFinished(params, false)
                    }
                    result = true
                }
            }
            service.method("onStopJob", JobParameters::class.java).hook {
                before {
                    if ((args[0] as JobParameters).jobId == CHECK_JOB_ID) result = false
                }
            }
        }.onFailure { log.w("Can't check for Discord updates in the background", it) }
    } ?: log.w("$CHECK_JOB_SERVICE is gone, no background update checks")

    withAppContext { ctx ->
        val settings = UpdaterSettings(ctx)

        // Back from an update: say it worked, and free the space it took
        settings.installing.takeIf { it.isNotEmpty() }?.let { code ->
            val installed = DiscordUpdater.installedVersion(ctx)
            if (installed?.code?.toString() == code) {
                DiscordUpdater.log(ctx, "Updated to $installed")
                UpdaterNotifications.updated(ctx, installed)
                thread(name = "ValencedUpdateCleanUp") { DiscordUpdater.cleanUp(ctx) }
            }
            settings.installing = ""
        }

        schedule(ctx, settings.checkEvery)

        registerNativeAsyncMethod("valenced.updater.state") {
            state(ctx, modulePath).toString()
        }

        registerNativeAsyncMethod("valenced.updater.check") {
            check(ctx).toString()
        }

        registerNativeAsyncMethod("valenced.updater.set") { args ->
            val argv = args.asDelegate()
            val json by argv.string()
            val changes = JSONObject(json)
            if (changes.has("channel"))
                UpdateChannel.entries.firstOrNull { it.name == changes.getString("channel") }?.let { settings.channel = it }
            if (changes.has("checkEvery"))
                CheckEvery.entries.firstOrNull { it.name == changes.getString("checkEvery") }?.let {
                    settings.checkEvery = it
                    schedule(ctx, it)
                }
            if (changes.has("popup")) settings.popup = changes.getBoolean("popup")
            if (changes.has("skipped")) settings.skipped = changes.getString("skipped")
            state(ctx, modulePath).toString()
        }

        registerNativeAsyncMethod("valenced.updater.start") { args ->
            val argv = args.asDelegate()
            val code by argv.string()
            val version = DiscordVersion.fromCode(code) ?: return@registerNativeAsyncMethod "Unknown Discord version $code"
            DiscordUpdater.readiness(ctx, modulePath)?.let { return@registerNativeAsyncMethod it }
            if (DiscordUpdater.readyVersion(ctx) == version) return@registerNativeAsyncMethod ""
            if (!DiscordUpdater.start(ctx, modulePath, version)) "An update is already running" else ""
        }

        registerNativeAsyncMethod("valenced.updater.log") {
            DiscordUpdater.readLog(ctx)
        }

        // Installs the ready update; Android closes Discord and opens it again
        registerNativeAsyncMethod("valenced.updater.install") {
            DiscordUpdater.installReady(ctx) ?: ""
        }

        // Android's page to let Discord install apps, which updating needs once
        registerNativeAsyncMethod("valenced.updater.allowInstalls") {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { ctx.startActivity(intent) }.isSuccess
        }
    }

    // Notification buttons and Android's install answers open Discord with an intent for the updater,
    // at start or, as Discord's activity is single-task, later through onNewIntent
    withAppActivity { activity ->
        handleIntent(activity, activity.intent, modulePath)
        generateSequence<Class<*>>(activity.javaClass) { it.superclass }
            .firstNotNullOfOrNull { cls ->
                runCatching { cls.method("onNewIntent", Intent::class.java) }.getOrNull()
            }
            ?.hook { after { handleIntent(thisObject as Activity, args[0] as Intent?, modulePath) } }
            ?: log.w("No onNewIntent to hook, update buttons work only when Discord starts")
    }

    registerNativeAsyncMethod("valenced.updater.launchRequest") {
        pendingLaunchUpdate.also { pendingLaunchUpdate = null } ?: ""
    }
}

/** What a notification button asked for: a version code to update to, or `restart`. */
@Volatile
private var pendingLaunchUpdate: String? = null

/**
 * Does what the button asked right away. What needs the user (Android's permission first, say) is
 * left for Valenced's settings to ask about, through `valenced.updater.launchRequest`.
 */
private fun handleIntent(activity: Activity, intent: Intent?, modulePath: String) {
    intent ?: return
    if (DiscordUpdater.handleInstallStatus(activity, intent)) return
    val ctx = activity.applicationContext
    if (intent.getBooleanExtra(UpdaterNotifications.EXTRA_RESTART, false)) {
        intent.removeExtra(UpdaterNotifications.EXTRA_RESTART)
        // Writing the update to Android takes a while: not on the main thread
        thread(name = "ValencedUpdateInstall") {
            if (DiscordUpdater.installReady(ctx) != null) pendingLaunchUpdate = "restart"
        }
        return
    }
    val code = intent.getStringExtra(UpdaterNotifications.EXTRA_UPDATE_TO) ?: return
    intent.removeExtra(UpdaterNotifications.EXTRA_UPDATE_TO)
    val version = DiscordVersion.fromCode(code)
    if (version == null || DiscordUpdater.readiness(ctx, modulePath) != null || !DiscordUpdater.start(ctx, modulePath, version))
        pendingLaunchUpdate = code
}

private fun schedule(context: Context, every: CheckEvery) {
    val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
    if (every == CheckEvery.OFF) {
        scheduler.cancel(CHECK_JOB_ID)
        return
    }
    val interval = every.minutes * 60_000
    val existing = scheduler.getPendingJob(CHECK_JOB_ID)
    if (existing != null && existing.intervalMillis == interval) return
    val job = JobInfo.Builder(CHECK_JOB_ID, ComponentName(context, CHECK_JOB_SERVICE))
        .setPeriodic(interval)
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPersisted(true)
        .build()
    runCatching { scheduler.schedule(job) }
}

/** Runs while Discord may be closed: notifies once per new version, unless skipped. */
private fun backgroundCheck(context: Context) {
    if (DiscordUpdater.isWorking) return
    // A downloaded update outranks a found one
    DiscordUpdater.readyVersion(context)?.let { return }
    val settings = UpdaterSettings(context)
    val check = DiscordUpdater.check(context, settings.channel)
    val latest = check.latest ?: return
    if (!check.available) return
    val code = latest.code.toString()
    if (code == settings.skipped || code == settings.notified) return
    settings.notified = code
    UpdaterNotifications.available(context, latest, check.installed)
}

private fun check(context: Context): JSONObject {
    val settings = UpdaterSettings(context)
    val check = DiscordUpdater.check(context, settings.channel)
    return JSONObject().apply {
        check.installed?.let { put("installed", it.code.toString()); put("installedName", it.toString()) }
        check.latest?.let { put("latest", it.code.toString()); put("latestName", it.toString()) }
        put("available", check.available)
        put("skipped", check.latest?.code?.toString() == settings.skipped)
        check.error?.let { put("error", it) }
    }
}

private fun state(context: Context, modulePath: String): JSONObject {
    val settings = UpdaterSettings(context)
    return JSONObject().apply {
        DiscordUpdater.installedVersion(context)?.let { put("installed", it.code.toString()); put("installedName", it.toString()) }
        DiscordUpdater.supportedVersion?.let { put("supportedName", it.toString()) }
        put("channel", settings.channel.name)
        put("channels", JSONArray(UpdateChannel.entries.map { it.name }))
        put("channelLabels", JSONArray(UpdateChannel.entries.map { it.label }))
        put("checkEvery", settings.checkEvery.name)
        put("checkEveryValues", JSONArray(CheckEvery.entries.map { it.name }))
        put("checkEveryLabels", JSONArray(CheckEvery.entries.map { it.label }))
        put("popup", settings.popup)
        put("skipped", settings.skipped)
        DiscordUpdater.readiness(context, modulePath)?.let { put("notReady", it) }
        when (val progress = DiscordUpdater.progress) {
            is DiscordUpdater.Progress.Working -> {
                put("updating", true)
                put("installing", DiscordUpdater.isInstalling)
                put("updatingTo", progress.version.toString())
                put("step", progress.step)
                progress.fraction?.let { put("fraction", it.toDouble()) }
            }
            is DiscordUpdater.Progress.Failed -> {
                put("failedTo", progress.version.toString())
                put("failure", progress.reason)
            }
            is DiscordUpdater.Progress.Ready, DiscordUpdater.Progress.Idle -> {}
        }
        DiscordUpdater.readyVersion(context)?.let {
            put("ready", it.code.toString())
            put("readyName", it.toString())
        }
    }
}
