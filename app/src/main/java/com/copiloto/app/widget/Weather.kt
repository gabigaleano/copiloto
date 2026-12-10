package com.copiloto.app.widget

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Open-Meteo (free, no key). Coordinates rounded to ~1 km before they leave the phone. */
object Weather {
    data class Hour(val time: String, val temp: Int, val rain: Int, val code: Int)
    data class Now(
        val temp: Int, val feels: Int, val code: Int, val wind: Int,
        val min: Int, val max: Int, val rainToday: Int, val hours: List<Hour>,
    )

    /**
     * Last coarse position (~1 km). Android denies location to a service started from the
     * background (the widget opens when navigation starts), so whenever the app or the widget
     * can read it, it is saved and reused for the weather.
     */
    @SuppressLint("MissingPermission")
    fun rememberLocation(context: Context): Pair<Double, Double>? {
        val lm = context.getSystemService(LocationManager::class.java)
        val loc = try {
            listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        } catch (e: SecurityException) { null }
        val prefs = com.copiloto.app.Prefs(context)
        if (loc != null) prefs.lastLocation = loc.latitude to loc.longitude
        return prefs.lastLocation
    }

    fun load(context: Context, onResult: (Now?) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val loc = rememberLocation(context)
        if (loc == null) { onResult(null); return }
        val lat = "%.2f".format(java.util.Locale.ROOT, loc.first)
        val lng = "%.2f".format(java.util.Locale.ROOT, loc.second)
        thread {
            val r = runCatching {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lng" +
                    "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m" +
                    "&hourly=temperature_2m,precipitation_probability,weather_code&forecast_hours=8" +
                    "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=1&timezone=auto")
                val conn = (url.openConnection() as HttpURLConnection).apply { connectTimeout = 6000; readTimeout = 6000 }
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val cur = json.getJSONObject("current")
                val h = json.getJSONObject("hourly")
                val t = h.getJSONArray("time"); val tp = h.getJSONArray("temperature_2m")
                val rp = h.getJSONArray("precipitation_probability"); val wc = h.getJSONArray("weather_code")
                val day = json.getJSONObject("daily")
                fun r(v: Double) = Math.round(v).toInt()
                Now(
                    temp = r(cur.getDouble("temperature_2m")),
                    feels = r(cur.getDouble("apparent_temperature")),
                    code = cur.getInt("weather_code"),
                    wind = r(cur.getDouble("wind_speed_10m")),
                    min = r(day.getJSONArray("temperature_2m_min").getDouble(0)),
                    max = r(day.getJSONArray("temperature_2m_max").getDouble(0)),
                    rainToday = day.getJSONArray("precipitation_probability_max").optInt(0),
                    // Skip hours less than ~45 min away: at 23:30 the 00:00 slot is just "now" again.
                    hours = run {
                        val now = java.time.LocalDateTime.parse(cur.getString("time"))
                        (0 until t.length()).filter {
                            java.time.Duration.between(now, java.time.LocalDateTime.parse(t.getString(it))).toMinutes() >= 45
                        }.take(5).map {
                            Hour(t.getString(it).takeLast(5), Math.round(tp.getDouble(it)).toInt(), rp.optInt(it), wc.optInt(it))
                        }
                    },
                )
            }.getOrNull()
            main.post { onResult(r) }
        }
    }

    /** Flat multicolor glyph for a WMO weather code. */
    fun iconRes(code: Int) = when (code) {
        0 -> com.copiloto.app.R.drawable.wx_sun
        1, 2 -> com.copiloto.app.R.drawable.wx_partly
        3 -> com.copiloto.app.R.drawable.wx_cloud
        45, 48 -> com.copiloto.app.R.drawable.wx_fog
        in 51..57 -> com.copiloto.app.R.drawable.wx_drizzle
        in 61..67, in 80..82 -> com.copiloto.app.R.drawable.wx_rain
        in 71..77, 85, 86 -> com.copiloto.app.R.drawable.wx_snow
        in 95..99 -> com.copiloto.app.R.drawable.wx_storm
        else -> com.copiloto.app.R.drawable.wx_cloud
    }

    fun icon(code: Int) = when (code) {
        0 -> "☀️"; 1, 2 -> "⛅"; 3 -> "☁️"; 45, 48 -> "🌫️"
        in 51..57 -> "🌦️"; in 61..67, in 80..82 -> "🌧️"; in 71..77, 85, 86 -> "❄️"
        in 95..99 -> "⛈️"; else -> "🌡️"
    }

    fun describe(context: android.content.Context, code: Int): String = when (code) {
        0 -> com.copiloto.app.R.string.wx_clear; 1, 2 -> com.copiloto.app.R.string.wx_partly
        3 -> com.copiloto.app.R.string.wx_cloudy; 45, 48 -> com.copiloto.app.R.string.wx_fog
        in 51..57 -> com.copiloto.app.R.string.wx_drizzle; in 61..67, in 80..82 -> com.copiloto.app.R.string.wx_rain
        in 71..77, 85, 86 -> com.copiloto.app.R.string.wx_snow; in 95..99 -> com.copiloto.app.R.string.wx_storm
        else -> null
    }?.let { context.getString(it) }.orEmpty()
}
