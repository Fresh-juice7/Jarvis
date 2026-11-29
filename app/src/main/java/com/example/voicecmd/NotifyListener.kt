package com.example.voicecmd

import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

/** Lets Jarvis see which notifications are currently showing (only after you allow notification access). */
class NotifyListener : NotificationListenerService() {
    companion object {
        @Volatile var instance: NotifyListener? = null

        fun enabled(ctx: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

        fun active(): Array<StatusBarNotification> =
            try { instance?.activeNotifications ?: emptyArray() } catch (e: Exception) { emptyArray() }
    }

    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { instance = null }
}
