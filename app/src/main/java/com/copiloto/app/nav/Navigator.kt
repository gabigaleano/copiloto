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

    fun go(context: Context, address: String, nav: Prefs.Navigator = Prefs(context).navigator) {
        try {
            context.startActivity(intentFor(nav, address))
        } catch (e: Exception) {
            val other = if (nav == Prefs.Navigator.WAZE) Prefs.Navigator.MAPS else Prefs.Navigator.WAZE
            if (installed(context, other)) context.startActivity(intentFor(other, address))
            else Toast.makeText(context, "Instalá Google Maps o Waze", Toast.LENGTH_LONG).show()
        }
    }
}
