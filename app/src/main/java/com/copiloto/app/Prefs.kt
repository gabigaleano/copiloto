package com.copiloto.app

import android.content.Context
import com.copiloto.app.places.Place
import org.json.JSONArray
import org.json.JSONObject

/** Small settings + saved places, in plain SharedPreferences. */
class Prefs(context: Context) {
    companion object {
        const val FILE = "copiloto"
        const val KEY_NAV_STEPS = "nav_steps"
    }

    private val sp = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    enum class Navigator { MAPS, WAZE }

    var navigator: Navigator
        get() = runCatching { Navigator.valueOf(sp.getString("navigator", null)!!) }.getOrDefault(Navigator.MAPS)
        set(v) = sp.edit().putString("navigator", v.name).apply()

    /** Open the widget by itself when navigation starts. */
    var autoWidget: Boolean
        get() = sp.getBoolean("auto_widget", true)
        set(v) = sp.edit().putBoolean("auto_widget", v).apply()

    /** Show the navigator's next maneuver on top of the widget while navigating. */
    var navSteps: Boolean
        get() = sp.getBoolean(KEY_NAV_STEPS, true)
        set(v) = sp.edit().putBoolean(KEY_NAV_STEPS, v).apply()

    /** Where the rider left the widget (top-left, px); null until moved once. */
    var widgetPosition: Pair<Int, Int>?
        get() = if (sp.contains("widget_x")) sp.getInt("widget_x", 0) to sp.getInt("widget_y", 0) else null
        set(v) {
            if (v == null) sp.edit().remove("widget_x").remove("widget_y").apply()
            else sp.edit().putInt("widget_x", v.first).putInt("widget_y", v.second).apply()
        }

    /** Widget hidden against a side: -1 left, 1 right, 0 visible. */
    var widgetDock: Int
        get() = sp.getInt("widget_dock", 0)
        set(v) = sp.edit().putInt("widget_dock", v).apply()

    var lastLocation: Pair<Double, Double>?
        get() = if (sp.contains("lat")) sp.getFloat("lat", 0f).toDouble() to sp.getFloat("lng", 0f).toDouble() else null
        set(v) {
            if (v == null) sp.edit().remove("lat").remove("lng").apply()
            else sp.edit().putFloat("lat", v.first.toFloat()).putFloat("lng", v.second.toFloat()).apply()
        }

    var places: List<Place>
        get() = runCatching {
            val a = JSONArray(sp.getString("places", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o ->
                Place(o.getString("id"), o.getString("name"), o.getString("address"), o.optString("icon", "star"))
            } }
        }.getOrDefault(emptyList())
        set(v) {
            val a = JSONArray()
            v.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("address", it.address).put("icon", it.icon)) }
            sp.edit().putString("places", a.toString()).apply()
        }
}
