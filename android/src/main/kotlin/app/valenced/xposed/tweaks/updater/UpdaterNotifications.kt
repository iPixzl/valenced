package app.valenced.xposed.tweaks.updater

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlin.math.roundToInt

/** Discord's notifications about its own updates, in a channel of their own. */
object UpdaterNotifications {
    private const val CHANNEL = "valenced_discord_updates"
    private const val ID = 0x5641_4C44

    /** Extra on the launch intent: start updating to this version code when Discord opens. */
    const val EXTRA_UPDATE_TO = "app.valenced.updater.UPDATE_TO"

    /** Extra on the launch intent: install the ready update, which restarts Discord. */
    const val EXTRA_RESTART = "app.valenced.updater.RESTART"

    private fun manager(context: Context): NotificationManager {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Discord updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Discord updates found and installed by Valenced"
                }
            )
        }
        return nm
    }

    @Suppress("DEPRECATION")
    private fun builder(context: Context) =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL) else Notification.Builder(context)

    private fun icon(context: Context) = context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.stat_sys_download

    private fun openDiscord(
        context: Context,
        requestCode: Int,
        updateTo: DiscordVersion? = null,
        restart: Boolean = false,
    ): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        updateTo?.let { launch.putExtra(EXTRA_UPDATE_TO, it.code.toString()) }
        if (restart) launch.putExtra(EXTRA_RESTART, true)
        return PendingIntent.getActivity(
            context, requestCode, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun available(context: Context, version: DiscordVersion, installed: DiscordVersion?) {
        val text = "Discord $version is out${installed?.let { " (you have $it)" } ?: ""}. Valenced can install it for you"
        manager(context).notify(
            ID,
            builder(context)
                .setSmallIcon(icon(context))
                .setContentTitle("Discord update available")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(openDiscord(context, 1))
                .addAction(Notification.Action.Builder(null, "Update", openDiscord(context, 2, version)).build())
                .setAutoCancel(true)
                .build()
        )
    }

    fun progress(context: Context, version: DiscordVersion, step: String, fraction: Float?) {
        manager(context).notify(
            ID,
            builder(context)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Updating Discord to $version")
                .setContentText(step)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, fraction?.let { (it * 100).roundToInt() } ?: 0, fraction == null)
                .build()
        )
    }

    fun ready(context: Context, version: DiscordVersion) {
        val text = "Discord $version is ready. Restart Discord to finish updating"
        manager(context).notify(
            ID,
            builder(context)
                .setSmallIcon(icon(context))
                .setContentTitle("Discord update ready")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(openDiscord(context, 6))
                .addAction(Notification.Action.Builder(null, "Restart now", openDiscord(context, 7, restart = true)).build())
                .setAutoCancel(true)
                .build()
        )
    }

    fun installing(context: Context, version: DiscordVersion) {
        manager(context).notify(
            ID,
            builder(context)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Installing Discord $version")
                .setContentText("Discord closes for a moment and comes back updated")
                .setOngoing(true)
                .setProgress(100, 0, true)
                .build()
        )
    }

    fun confirm(context: Context, version: DiscordVersion, confirm: Intent) {
        manager(context).notify(
            ID,
            builder(context)
                .setSmallIcon(icon(context))
                .setContentTitle("Finish updating Discord")
                .setContentText("Tap to install Discord $version")
                .setContentIntent(
                    PendingIntent.getActivity(
                        context, 3, confirm,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                )
                .setAutoCancel(true)
                .build()
        )
    }

    fun failed(context: Context, version: DiscordVersion, reason: String) {
        manager(context).notify(
            ID,
            builder(context)
                .setSmallIcon(icon(context))
                .setContentTitle("Couldn’t update Discord to $version")
                .setContentText(reason)
                .setStyle(Notification.BigTextStyle().bigText(reason))
                .setContentIntent(openDiscord(context, 4))
                .setAutoCancel(true)
                .build()
        )
    }

    fun updated(context: Context, version: DiscordVersion) {
        manager(context).notify(
            ID,
            builder(context)
                .setSmallIcon(icon(context))
                .setContentTitle("Discord updated")
                .setContentText("You’re on Discord $version with Valenced")
                .setContentIntent(openDiscord(context, 5))
                .setAutoCancel(true)
                .build()
        )
    }
}
