package org.novrin.home.alerts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.novrin.home.MainActivity
import org.novrin.home.R
import org.novrin.home.core.AlertNotice
import org.novrin.home.model.Teller

class Notifications(private val context: Context) : Teller {
    companion object {
        const val CHANNEL = "alerts"
        /** The id of the server to show, in the intent of a tapped notification. */
        const val SERVER = "org.novrin.home.SERVER"
    }

    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.alerts_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = context.getString(R.string.alerts_channel_about)
        })
    }

    override val allowed get() = manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    override fun tell(notice: AlertNotice) {
        // The identifier keeps the intents of two servers apart: extras alone do not
        val open = Intent(context, MainActivity::class.java).setIdentifier(notice.server).putExtra(SERVER, notice.server)
        manager.notify(notice.id, 1, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.novrin_notification))
            .setContentTitle(notice.title)
            .setContentText(notice.body)
            .setStyle(Notification.BigTextStyle().bigText(notice.body))
            .setSubText(notice.serverName)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build())
    }

    override fun takeBack(notice: String) = manager.cancel(notice, 1)

    override fun clear(server: String) {
        manager.activeNotifications.filter { it.tag?.startsWith("$server-") == true }.forEach { manager.cancel(it.tag, it.id) }
    }
}
