package com.copiloto.app.nav

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.copiloto.app.Prefs
import com.copiloto.app.widget.NavListener

/** Starts turn-by-turn navigation in the chosen app, straight away (no preview screen). */
object Navigator {
    fun installed(context: Context, nav: Prefs.Navigator): Boolean = runCatching {
        context.packageManager.getPackageInfo(pkg(nav), 0); true
    }.getOrDefault(false)

    private fun pkg(nav: Prefs.Navigator) = if (nav == Prefs.Navigator.WAZE) NavListener.WAZE else NavListener.MAPS

    fun intentFor(nav: Prefs.Navigator, address: String): Intent {
        val q = Uri.encode(address)
        val uri = if (nav == Prefs.Navigator.WAZE) "https://waze.com/ul?q=$q&navigate=yes"
                  else "google.navigation:q=$q&mode=d"
        return Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg(nav)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Navigate to exact coordinates (a picked suggestion). */
    fun goTo(context: Context, lat: Double, lng: Double, nav: Prefs.Navigator = Prefs(context).navigator) {
        val ll = "%.6f,%.6f".format(java.util.Locale.ROOT, lat, lng)
        val uri = if (nav == Prefs.Navigator.WAZE) "https://waze.com/ul?ll=$ll&navigate=yes" else "google.navigation:q=$ll&mode=d"
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg(nav)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(context, context.getString(com.copiloto.app.R.string.cant_open_navigator), Toast.LENGTH_LONG).show()
        }
    }

    /** Open the navigator's own search with [text] typed in, to pick from its results. */
    fun searchIn(context: Context, text: String, nav: Prefs.Navigator = Prefs(context).navigator) {
        val q = Uri.encode(text)
        val uri = if (nav == Prefs.Navigator.WAZE) "https://waze.com/ul?q=$q" else "geo:0,0?q=$q"
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg(nav)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            go(context, text, nav)
        }
    }

    fun go(context: Context, address: String, nav: Prefs.Navigator = Prefs(context).navigator) {
        try {
            context.startActivity(intentFor(nav, address))
        } catch (e: Exception) {
            val other = if (nav == Prefs.Navigator.WAZE) Prefs.Navigator.MAPS else Prefs.Navigator.WAZE
            if (installed(context, other)) context.startActivity(intentFor(other, address))
            else Toast.makeText(context, context.getString(com.copiloto.app.R.string.install_navigator), Toast.LENGTH_LONG).show()
        }
    }
}
