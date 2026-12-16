package app.valenced.xposed.tweaks.updater

import android.app.Activity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.XModuleResources
import android.os.Build
import android.system.Os
import android.util.Log
import app.reseam.sdk.InstallMethod
import app.reseam.sdk.OptionValue
import app.reseam.sdk.PatchOutput
import app.reseam.sdk.PatchPreset
import app.reseam.sdk.PatchRequest
import app.reseam.sdk.PatchSelection
import app.reseam.sdk.PatchStatus
import app.reseam.sdk.ReseamAndroidHost
import app.reseam.sdk.RunEvent
import app.reseam.sdk.SigningIdentity
import app.reseam.sdk.Trust
import app.reseam.sdk.patch
import app.reseam.sdk.writeApks
import app.valenced.xposed.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Updates Discord from inside Discord: downloads the new version, adds Valenced to it with the
 * patch bundle this module carries, signs it with the key this Discord is signed with, and installs it.
 */
object DiscordUpdater {

    /** Where Discord's release builds are mirrored, tried in order. */
    private val MIRRORS = listOf("https://proxy.vd.ushie.dev")

    /** Tries per download. A dropped download carries on where it stopped. */
    private const val DOWNLOAD_ATTEMPTS = 5

    /** Next to the finished APKs: the version code they are. */
    private const val READY_MARKER = "ready.txt"

    private const val BUNDLE_ASSET = "valenced.reseam"
    private const val INSTALL_ACTION = "app.valenced.updater.INSTALL_STATUS"
    private const val EXTRA_INSTALL_VERSION = "app.valenced.updater.INSTALL_VERSION"

    /** The step shown while Android installs, which ends with Discord closing. */
    const val STEP_INSTALLING = "Installing"

    // Patches in the Valenced bundle
    private const val PATCH_VALENCED = "app.valenced.patches.discord.valenced"
    private const val PATCH_PACKAGE_NAME = "app.valenced.patches.discord.changePackageName"
    private const val PATCH_APP_NAME = "app.valenced.patches.discord.changeAppName"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun logFile(context: Context) = context.filesDir.resolve("valenced-updater/updater.log")

    /** Notes what the updater did, for "Updater log" in Valenced's settings. */
    fun log(context: Context, message: String) {
        Log.i("ValencedUpdater", message)
        runCatching {
            val file = logFile(context).apply { parentFile?.mkdirs() }
            if (file.length() > 64 * 1024) file.writeText(file.readText().takeLast(32 * 1024))
            val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            file.appendText("$time $message\n")
        }
    }

    /**
     * The class loader the patch bundle's code runs on. Inside Discord, LSPatch's loader carries
     * trimmed copies of libraries the bundle ships whole (its manifest editor, for one), and class
     * loaders ask their parent first: the bundle would get LSPatch's copies, which write broken
     * manifests. This one hides every package the bundle ships, so the bundle uses its own.
     */
    private fun patcherClassLoader(context: Context, bundle: File): ClassLoader {
        val base = DiscordUpdater::class.java.classLoader!!
        val hidden = runCatching { bundlePackages(bundle) }
            .onFailure { log(context, "Can't list the bundle's packages: ${it.message}") }
            .getOrDefault(emptySet())
        log(context, "Patcher uses its own copy of ${hidden.size} packages")
        return BundleFirstClassLoader(base, hidden)
    }

    /** Packages the platform, Kotlin and the patch API provide, which the bundle must share. */
    private val SHARED_PACKAGES = listOf(
        "java", "javax.crypto", "javax.net", "javax.security", "javax.xml", "android", "androidx", "dalvik",
        "libcore", "sun", "kotlin", "kotlinx", "app.reseam", "org.json", "org.w3c", "org.xml", "org.xmlpull",
    )

    private fun bundlePackages(bundle: File): Set<String> = ZipFile(bundle).use { outer ->
        val packages = HashSet<String>()
        for (entry in outer.entries()) {
            if (!entry.name.endsWith(".jar")) continue
            ZipInputStream(outer.getInputStream(entry)).use { jar ->
                while (true) {
                    val name = jar.nextEntry?.name ?: break
                    if (name.endsWith(".class") && '/' in name) packages += name.substringBeforeLast('/').replace('/', '.')
                }
            }
        }
        packages.filterNot { p -> SHARED_PACKAGES.any { p == it || p.startsWith("$it.") } }.toSet()
    }

    private class BundleFirstClassLoader(parent: ClassLoader, private val hidden: Set<String>) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name.substringBeforeLast('.', "") in hidden) throw ClassNotFoundException(name)
            return super.loadClass(name, resolve)
        }
    }

    /** Why Android's own (hidden) parser rejects [apk], where it can say. */
    private fun parserError(apk: File): String = try {
        val parser = Class.forName("android.content.pm.PackageParser")
        val instance = parser.getDeclaredConstructor().newInstance()
        parser.getMethod("parsePackage", File::class.java, Int::class.javaPrimitiveType).invoke(instance, apk, 0)
        "nothing, it parses"
    } catch (e: java.lang.reflect.InvocationTargetException) {
        "${e.targetException.javaClass.simpleName}: ${e.targetException.message}"
    } catch (e: Throwable) {
        "can't ask (${e.javaClass.simpleName}: ${e.message})"
    }

    fun readLog(context: Context) = runCatching { logFile(context).readText() }.getOrDefault("")

    /**
     * Whether Android can read the patched APKs. Android parses an update before it lets one
     * install without asking, and refuses one it can't read. Null, or what's wrong.
     */
    private fun validate(context: Context, version: DiscordVersion, apks: List<File>): String? {
        log(context, "Checking ${apks.joinToString { "${it.name} ${it.length()}" }}")
        for (apk in apks) {
            runCatching { ZipFile(apk).use { it.size() } }
                .onFailure { return "${apk.name} is damaged (${it.message})" }
        }
        val base = apks.firstOrNull { it.name == "base.apk" } ?: return "The patched Discord has no base.apk (${apks.joinToString { it.name }})"
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageArchiveInfo(base.absolutePath, 0)
        if (info == null) {
            log(context, "Android's parser says: ${parserError(base)}")
            return "Android can’t read the patched base.apk"
        }
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        log(context, "base.apk: ${info.packageName} $code, target SDK ${info.applicationInfo?.targetSdkVersion}")
        if (info.packageName != context.packageName) return "The patched Discord is ${info.packageName}, not ${context.packageName}"
        if (code != version.code.toLong()) return "The patched Discord is version $code, not ${version.code}"
        return null
    }

    /** What the updater is doing now. Read by Valenced's settings and the progress notification. */
    @Volatile
    var progress: Progress = Progress.Idle
        private set

    sealed interface Progress {
        data object Idle : Progress
        data class Working(val version: DiscordVersion, val step: String, val fraction: Float?) : Progress
        data class Failed(val version: DiscordVersion, val reason: String) : Progress

        /** Downloaded and patched; installs when the user restarts Discord. */
        data class Ready(val version: DiscordVersion) : Progress
    }

    val isWorking get() = progress is Progress.Working

    /** Whether Android is installing the update now, which ends with Discord closing. */
    val isInstalling get() = (progress as? Progress.Working)?.step == STEP_INSTALLING

    data class Check(
        val installed: DiscordVersion?,
        val latest: DiscordVersion?,
        val error: String?,
    ) {
        val available get() = installed != null && latest != null && latest > installed
    }

    fun installedVersion(context: Context): DiscordVersion? {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return DiscordVersion.fromCode(code)
    }

    /** The version the patches were made for. */
    val supportedVersion get() = DiscordVersion.fromName(BuildConfig.SUPPORTED_DISCORD_VERSION)

    /** Finds the version [channel] would update to. Uses the network for every channel but Recommended. */
    fun check(context: Context, channel: UpdateChannel): Check {
        val installed = installedVersion(context)
        val key = channel.trackerKey ?: return Check(installed, supportedVersion, null)
        var lastError: Exception? = null
        for (mirror in MIRRORS) {
            try {
                val latest = JSONObject(httpGet("$mirror/tracker/index")).getJSONObject("latest").getLong(key)
                return Check(installed, DiscordVersion.fromCode(latest), null)
            } catch (e: Exception) {
                lastError = e
            }
        }
        return Check(installed, null, "Couldn’t reach Discord’s release mirrors (${lastError?.message})")
    }

    /** Whether this Discord can update itself: it has the key it's signed with, and a patch bundle. */
    fun readiness(context: Context, modulePath: String): String? {
        if (!signingKey(context, modulePath).ready) return "This Valenced build has no signing key to update Discord with"
        if (BuildConfig.UPDATER_BUNDLE_PUBLIC_KEY.isEmpty() || !hasBundle(modulePath))
            return "This Valenced build can’t update Discord by itself"
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls())
            return "needs-install-permission"
        return null
    }

    /** Starts updating to [version] in the background. False if an update is already running. */
    fun start(context: Context, modulePath: String, version: DiscordVersion): Boolean {
        if (isWorking) return false
        log(context, "Updating to $version (${version.code}), ABIs ${Build.SUPPORTED_ABIS.joinToString()}, Android ${Build.VERSION.SDK_INT}")
        progress = Progress.Working(version, "Getting ready", null)
        UpdaterNotifications.progress(context, version, "Getting ready", null)
        scope.launch {
            try {
                update(context.applicationContext, modulePath, version)
            } catch (e: Throwable) {
                val reason = e.message ?: e.toString()
                log(context, "Failed: ${Log.getStackTraceString(e).take(2000)}")
                progress = Progress.Failed(version, reason)
                UpdaterNotifications.failed(context, version, reason)
            }
        }
        return true
    }

    private fun step(context: Context, version: DiscordVersion, step: String, fraction: Float? = null) {
        progress = Progress.Working(version, step, fraction)
        UpdaterNotifications.progress(context, version, step, fraction)
    }

    private fun update(context: Context, modulePath: String, version: DiscordVersion) {
        readiness(context, modulePath)?.let { error(if (it == "needs-install-permission") "Allow Discord to install apps first" else it) }

        val root = context.filesDir.resolve("valenced-updater")
        val downloads = root.resolve("downloads/${version.code}").apply { mkdirs() }
        val output = root.resolve("output").apply { deleteRecursively(); mkdirs() }
        // Older downloads are of no use
        root.resolve("downloads").listFiles()?.filter { it != downloads }?.forEach { it.deleteRecursively() }

        // Discord's splits: the app, this phone's native libraries, English strings, and xxhdpi images
        val abi = Build.SUPPORTED_ABIS.first().replace("-v", "_v")
        val splits = listOf("base", "config.$abi", "config.en", "config.xxhdpi")
        val files = splits.mapIndexed { i, split ->
            val file = downloads.resolve("$split.apk")
            if (!file.exists()) {
                download(split, version, file) { done ->
                    step(context, version, "Downloading Discord ${version} (${i + 1} of ${splits.size})", done)
                }
            }
            file
        }

        step(context, version, "Adding Valenced")
        val work = root.resolve("work").apply { deleteRecursively(); mkdirs() }
        val module = File(modulePath).copyTo(work.resolve("valenced.apk"), overwrite = true)
        val bundle = work.resolve(BUNDLE_ASSET)
        XModuleResources.createInstance(modulePath, null).assets.open(BUNDLE_ASSET).use { input ->
            bundle.outputStream().use { input.copyTo(it) }
        }

        // Android sets TMPDIR for apps only from 13 on, and the patcher needs a writable one
        Os.setenv("TMPDIR", context.cacheDir.absolutePath, false)
        ReseamAndroidHost.setClassLoader(patcherClassLoader(context, bundle))

        val key = signingKey(context, modulePath)
        val supported = supportedVersion
        val request = PatchRequest(
            apkPath = files[0].absolutePath,
            splitPaths = files.drop(1).map { it.absolutePath },
            bundlePaths = listOf(bundle.absolutePath),
            trust = Trust(keys = listOf(BuildConfig.UPDATER_BUNDLE_PUBLIC_KEY)),
            selection = PatchSelection(
                preset = PatchPreset.RECOMMENDED,
                enable = emptyList(),
                disable = emptyList(),
                options = mapOf(
                    PATCH_VALENCED to mapOf("module" to OptionValue.Path(module.absolutePath)),
                    // Stay this app: same package, same name
                    PATCH_PACKAGE_NAME to mapOf("packageName" to OptionValue.Text(context.packageName)),
                    PATCH_APP_NAME to mapOf(
                        "appName" to OptionValue.Text(context.applicationInfo.loadLabel(context.packageManager).toString())
                    ),
                ),
                ignoreVersions = version != supported,
            ),
            output = PatchOutput.SplitDir(output.absolutePath),
            deviceAbis = deviceAbis,
            signing = SigningIdentity.Files(key.key.absolutePath, key.cert.absolutePath),
            dryRun = false,
            installMethod = InstallMethod.INSTALL,
            leaveOutFailed = false,
            trace = false,
        )

        val failures = mutableListOf<String>()
        patch(request) { event ->
            when (event) {
                is RunEvent.Info -> log(context, "Patcher: ${event.message}")
                is RunEvent.PatchStarted -> step(context, version, "Adding Valenced: ${event.patch}")
                is RunEvent.PhaseStarted -> step(context, version, "Adding Valenced: ${event.phase.name.lowercase().replace('_', ' ')}")
                is RunEvent.PatchFinished -> (event.status as? PatchStatus.Failed)?.let { failures += "${event.patch}: ${it.reason}" }
                else -> {}
            }
        }
        check(failures.isEmpty()) { failures.joinToString("; ") }
        work.deleteRecursively()

        val apks = output.listFiles()?.filter { it.extension == "apk" }.orEmpty()
        check(apks.isNotEmpty()) { "The patcher wrote nothing" }
        validate(context, version, apks)?.let { error(it) }
        log(context, "Patched, ready to install")
        // The patched copy is all that's needed now
        root.resolve("downloads").deleteRecursively()

        output.resolve(READY_MARKER).writeText(version.code.toString())
        progress = Progress.Ready(version)
        UpdaterNotifications.ready(context, version)
    }

    private fun outputDir(context: Context) = context.filesDir.resolve("valenced-updater/output")

    /** Deletes what an update left behind: downloads, the patched copy and the work files. Hundreds of MB. */
    fun cleanUp(context: Context) {
        val root = context.filesDir.resolve("valenced-updater")
        for (dir in listOf("downloads", "output", "work")) root.resolve(dir).deleteRecursively()
    }

    /** The update that's downloaded and patched, waiting for a restart, if any. Survives Discord closing. */
    fun readyVersion(context: Context): DiscordVersion? {
        (progress as? Progress.Ready)?.let { return it.version }
        if (isWorking) return null
        val output = outputDir(context)
        val code = runCatching { output.resolve(READY_MARKER).readText().trim().toLong() }.getOrNull() ?: return null
        val version = DiscordVersion.fromCode(code) ?: return null
        val installed = installedVersion(context)
        if (installed != null && version <= installed || readyApks(context).isEmpty()) {
            output.deleteRecursively()
            return null
        }
        return version
    }

    private fun readyApks(context: Context) =
        outputDir(context).listFiles()?.filter { it.extension == "apk" }.orEmpty()

    /** Installs the ready update. Android closes Discord to do it and opens it again after. Null, or why not. */
    fun installReady(context: Context): String? {
        val version = readyVersion(context) ?: return "No update is ready"
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls())
            return "needs-install-permission"
        log(context, "Installing $version")
        validate(context, version, readyApks(context))?.let {
            log(context, "Not installing: $it")
            outputDir(context).deleteRecursively()
            return "$it. Update again to make it anew"
        }
        progress = Progress.Working(version, STEP_INSTALLING, null)
        UpdaterSettings(context).installing = version.code.toString()
        return try {
            install(context, version, readyApks(context))
            null
        } catch (e: Exception) {
            log(context, "Install failed: ${Log.getStackTraceString(e).take(2000)}")
            UpdaterSettings(context).installing = ""
            progress = Progress.Ready(version)
            e.message ?: e.toString()
        }
    }

    private fun download(split: String, version: DiscordVersion, file: File, onProgress: (Float?) -> Unit) {
        val partial = file.resolveSibling("${file.name}.part")
        var lastError: Exception? = null
        for (mirror in MIRRORS) repeat(DOWNLOAD_ATTEMPTS) { attempt ->
            if (attempt > 0) Thread.sleep(2_000L * attempt)
            try {
                val have = if (partial.isFile) partial.length() else 0L
                val connection = URL("$mirror/tracker/download/${version.code}/$split").openConnection() as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
                val code = connection.responseCode
                if (code == 416) {
                    // What was kept doesn't fit the file any more: start over
                    partial.delete()
                    error("HTTP 416")
                }
                val resumed = code == 206
                check(code == 200 || resumed) { "HTTP $code" }
                val start = if (resumed) have else 0L
                val total = connection.contentLengthLong.takeIf { it > 0 }?.plus(start)
                connection.inputStream.use { input ->
                    FileOutputStream(partial, resumed).use { out ->
                        val buffer = ByteArray(256 * 1024)
                        var done = start
                        var lastReport = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 400) {
                                lastReport = now
                                onProgress(total?.let { done.toFloat() / it })
                            }
                        }
                    }
                }
                if (total != null) check(partial.length() == total) { "the download stopped early" }
                check(partial.renameTo(file)) { "Couldn’t save $split" }
                return
            } catch (e: Exception) {
                lastError = e
            }
        }
        partial.delete()
        throw IllegalStateException("Couldn’t download Discord’s $split: ${lastError?.message}", lastError)
    }

    private fun install(context: Context, version: DiscordVersion, apks: List<File>) {
        check(apks.isNotEmpty()) { "The update’s files are gone" }
        val installer = context.packageManager.packageInstaller
        // Leftovers of an earlier try would only confuse Android's installer
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) {
                setInstallScenario(PackageManager.INSTALL_SCENARIO_FAST)
                // An app updating itself may install without asking
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.writeApks(apks)

            // Android answers by opening Discord: after the update that's the restart, before it
            // it's a question for the user or a failure. See handleInstallStatus.
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: error("Discord has no launcher activity")
            launch.action = INSTALL_ACTION
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            launch.putExtra(EXTRA_INSTALL_VERSION, version.code.toString())
            // Discord may open itself again from the background for this
            val options = if (Build.VERSION.SDK_INT >= 34) {
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(mode).toBundle()
            } else null
            val callback = PendingIntent.getActivity(
                context,
                id,
                launch,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                options,
            )
            UpdaterNotifications.installing(context, version)
            log(context, "Committing session $id: ${apks.joinToString { "${it.name} ${it.length()}" }}")
            session.commit(callback.intentSender)
        }
    }

    /** Discord opened with Android's answer to [installReady]. True if [intent] was that. */
    fun handleInstallStatus(activity: Activity, intent: Intent?): Boolean {
        if (intent?.action != INSTALL_ACTION) return false
        val version = intent.getStringExtra(EXTRA_INSTALL_VERSION)?.toLongOrNull()?.let(DiscordVersion::fromCode)
        intent.action = Intent.ACTION_MAIN
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        log(
            activity,
            "Android answered: status $status, legacy ${intent.getIntExtra("android.content.pm.extra.LEGACY_STATUS", 0)}, " +
                "${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}, extras ${intent.extras?.keySet()}",
        )
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return true
                version?.let { progress = Progress.Working(it, "Waiting for you to confirm the update", null) }
                runCatching { activity.startActivity(confirm) }
                    .onFailure { version?.let { v -> UpdaterNotifications.confirm(activity, v, confirm) } }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                // Normally this is already the updated Discord, which says so when it starts
                progress = Progress.Idle
            }
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android didn’t install it"
                UpdaterSettings(activity).installing = ""
                if (version != null) {
                    progress = Progress.Failed(version, message)
                    UpdaterNotifications.failed(activity, version, message)
                }
            }
        }
        return true
    }

    private val bundleChecked = HashMap<String, Boolean>()

    /** Whether this module carries a patch bundle. Asked on every settings refresh, so remembered. */
    private fun hasBundle(modulePath: String) = synchronized(bundleChecked) {
        bundleChecked.getOrPut(modulePath) {
            runCatching { XModuleResources.createInstance(modulePath, null).assets.open(BUNDLE_ASSET).close() }.isSuccess
        }
    }

    class SigningKey(val key: File, val cert: File) {
        val ready get() = key.isFile && cert.isFile
    }

    /**
     * The key this Discord is signed with, which Android requires of its updates. It's built into
     * this Valenced, so Discord needs nothing else to update itself.
     */
    fun signingKey(context: Context, modulePath: String): SigningKey {
        val dir = context.filesDir.resolve("valenced-updater").apply { mkdirs() }
        val key = SigningKey(dir.resolve("signing.pk8"), dir.resolve("signing.der"))
        if (!key.ready) runCatching {
            val assets = XModuleResources.createInstance(modulePath, null).assets
            assets.open("updater-signing.pk8").use { input -> key.key.outputStream().use { input.copyTo(it) } }
            assets.open("updater-signing.der").use { input -> key.cert.outputStream().use { input.copyTo(it) } }
        }
        return key
    }

    private fun httpGet(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
        return connection.inputStream.use { it.readBytes().decodeToString() }
    }
}
