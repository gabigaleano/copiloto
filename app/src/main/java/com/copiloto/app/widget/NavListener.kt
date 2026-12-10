package com.copiloto.app.widget

import android.app.Notification
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.copiloto.app.Prefs

/**
 * Notification access does two things: read the playing song (media sessions) and notice
 * navigation, to open the widget by itself.
 *  - Google Maps posts an ongoing foreground notification (channel "1_foreground_*", named
 *    "Navigation") only while navigating; it disappears when navigation ends.
 *  - Waze only has its "running" notification, the same with or without a route, so for Waze
 *    the widget follows Waze being open.
 */
class NavListener : NotificationListenerService() {
    companion object {
        private const val TAG = "Copiloto"
        const val MAPS = "com.google.android.apps.maps"
        const val WAZE = "com.waze"
        /** A route is running right now (Waze: Waze is open). */
        @Volatile var navigating = false
            private set
        /** The rider closed the widget during this trip: don't reopen it until the trip ends. */
        @Volatile var dismissedThisTrip = false
    }

    private fun isNav(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        val ongoing = n.flags and Notification.FLAG_ONGOING_EVENT != 0
        val fgs = n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0
        return when (sbn.packageName) {
            MAPS -> ongoing && fgs && n.channelId?.startsWith("1_foreground") == true
            WAZE -> ongoing
            else -> false
        }
    }

    private fun navigating() = runCatching { activeNotifications.orEmpty().any { isNav(it) } }.getOrDefault(false)

    override fun onListenerConnected() {
        navigating = navigating()
        if (navigating) start("already navigating")
        runCatching { activeNotifications.orEmpty().firstOrNull { it.packageName == MAPS && isNav(it) } }
            .getOrNull()?.let { NavSteps.publish(NavSteps.parse(this, it)) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isNav(sbn)) return
        navigating = true
        start("${sbn.packageName} ${sbn.notification.channelId}")
        // Only Maps puts the next maneuver in its notification; Waze's says it's running.
        if (sbn.packageName == MAPS) NavSteps.publish(NavSteps.parse(this, sbn))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS && sbn.packageName != WAZE) return
        if (sbn.packageName == MAPS && isNav(sbn)) NavSteps.publish(null)
        navigating = navigating()
        if (navigating) return
        dismissedThisTrip = false   // trip over: the next one opens the widget again
        if (WidgetService.startedByNavigation) {
            Log.i(TAG, "navigation ended -> widget off")
            stopService(Intent(this, WidgetService::class.java))
        }
    }

    private fun start(why: String) {
        if (!Prefs(this).autoWidget || WidgetService.running || dismissedThisTrip) {
            Log.d(TAG, "not opening ($why): auto=${Prefs(this).autoWidget} running=${WidgetService.running} dismissed=$dismissedThisTrip")
            return
        }
        if (!android.provider.Settings.canDrawOverlays(this)) return
        Log.i(TAG, "navigation detected ($why) -> widget on")
        try {
            startForegroundService(Intent(this, WidgetService::class.java).putExtra(WidgetService.EXTRA_AUTO, true))
        } catch (e: Exception) {
            Log.w(TAG, "could not start widget: $e")
        }
    }
}
