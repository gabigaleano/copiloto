package com.copiloto.app.widget

import android.app.Notification
import android.content.Context
import android.graphics.drawable.Drawable
import android.service.notification.StatusBarNotification

/** The navigator's next maneuver, read from its navigation notification. */
data class NavStep(val distance: String?, val instruction: String, val eta: String?, val icon: Drawable?)

/**
 * Hand-off between NavListener (reads the notification) and WidgetService (draws it).
 * Google Maps' navigation notification carries: title "220 m · Turn left onto Av. X",
 * sub text "Arrive 00:50" and the maneuver arrow as the large icon (drawn black).
 */
object NavSteps {
    @Volatile var current: NavStep? = null
        private set
    var listener: ((NavStep?) -> Unit)? = null

    fun publish(step: NavStep?) {
        if (step == current) return
        current = step
        listener?.invoke(step)
    }

    fun parse(context: Context, sbn: StatusBarNotification): NavStep? {
        val n = sbn.notification
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isEmpty()) return null
        val parts = title.split(" · ", limit = 2)
        val (distance, instruction) =
            if (parts.size == 2 && parts[0].any { it.isDigit() }) parts[0] to parts[1] else null to title
        val eta = n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            ?: n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val icon = runCatching { n.getLargeIcon()?.loadDrawable(context) }.getOrNull()
        return NavStep(distance, instruction, eta, icon)
    }
}
