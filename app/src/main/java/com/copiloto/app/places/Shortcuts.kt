package com.copiloto.app.places

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.copiloto.app.R
import com.copiloto.app.nav.NavigateActivity

/** Long-press the app icon → "Ir a Casa"; can also be dragged to the home screen. */
object Shortcuts {
    private fun info(context: Context, p: Place) = ShortcutInfo.Builder(context, p.id)
        .setShortLabel(context.getString(R.string.shortcut_short, p.name).take(25))
        .setLongLabel(context.getString(R.string.shortcut_long, p.name))
        .setIcon(Icon.createWithResource(context, iconRes(p.icon)))
        .setIntent(Intent(context, NavigateActivity::class.java).setAction(Intent.ACTION_VIEW)
            .putExtra(NavigateActivity.EXTRA_ADDRESS, p.address))
        .build()

    fun sync(context: Context, places: List<Place>) {
        val sm = context.getSystemService(ShortcutManager::class.java) ?: return
        runCatching {
            sm.dynamicShortcuts = places.take(sm.maxShortcutCountPerActivity.coerceAtMost(4)).map { info(context, it) }
            // Keep pinned home-screen icons pointing at the current address.
            sm.updateShortcuts(places.map { info(context, it) }.filter { s -> sm.pinnedShortcuts.any { it.id == s.id } })
            sm.disableShortcuts(sm.pinnedShortcuts.map { it.id }.filter { id -> places.none { it.id == id } }, context.getString(R.string.place_deleted))
        }
    }

    fun pin(context: Context, p: Place): Boolean {
        val sm = context.getSystemService(ShortcutManager::class.java) ?: return false
        return sm.isRequestPinShortcutSupported && runCatching { sm.requestPinShortcut(info(context, p), null) }.getOrDefault(false)
    }

    fun iconRes(key: String) = when (key) {
        "home" -> R.drawable.sc_home
        "work" -> R.drawable.sc_work
        else -> R.drawable.sc_star
    }
}
