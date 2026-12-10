package com.copiloto.app.search

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Address / place autocomplete from Photon (komoot's OpenStreetMap geocoder, free, no key),
 * limited to Argentina and biased toward the rider's last coarse position.
 */
object Photon {
    data class Suggestion(val title: String, val subtitle: String, val lat: Double, val lng: Double)

    private const val ARGENTINA_BBOX = "-73.6,-55.1,-53.6,-21.8"
    private val NOISE = setOf("bus_stop", "platform", "stop_position", "station", "tram_stop")

    /** Blocking: call off the main thread. */
    fun search(query: String, near: Pair<Double, Double>?): List<Suggestion> {
        val q = URLEncoder.encode(query, "UTF-8")
        val bias = near?.let { "&lat=%.2f&lon=%.2f".format(java.util.Locale.ROOT, it.first, it.second) } ?: ""
        val url = URL("https://photon.komoot.io/api/?q=$q&limit=10&bbox=$ARGENTINA_BBOX$bias")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000; readTimeout = 5000
            setRequestProperty("User-Agent", "Copiloto/0.1 (Android)")
        }
        val features = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("features")
        val out = LinkedHashMap<String, Suggestion>()
        for (i in 0 until features.length()) {
            val f = features.getJSONObject(i)
            val p = f.getJSONObject("properties")
            if (p.optString("osm_value") in NOISE) continue
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            val s = toSuggestion(p, c.getDouble(1), c.getDouble(0)) ?: continue
            out.putIfAbsent(s.title + "|" + s.subtitle, s)   // Photon often repeats the same place
        }
        return out.values.take(6)
    }

    private fun JSONObject.str(k: String) = optString(k).takeIf { it.isNotBlank() && it != "null" }

    private fun toSuggestion(p: JSONObject, lat: Double, lng: Double): Suggestion? {
        val street = listOfNotNull(p.str("street"), p.str("housenumber")).joinToString(" ").ifBlank { null }
        val name = p.str("name")
        val title = name ?: street ?: return null
        val area = area(p)
        val subtitle = listOfNotNull(street.takeIf { name != null && it != name }, area).joinToString(" · ")
        return Suggestion(title, subtitle, lat, lng)
    }

    /** "Lanús", "CABA", "Rosario, Santa Fe": the partido/localidad people know, not the barrio. */
    internal fun area(p: JSONObject): String? {
        val state = p.str("state")
        if (state?.contains("Ciudad Autónoma") == true) return listOfNotNull(p.str("district"), "CABA").joinToString(", ")
        val county = p.str("county")?.removePrefix("Partido de ")?.removePrefix("Departamento ")
        val city = p.str("city")
        val local = when {
            city != null && county != null && city != county -> "$city, $county"
            else -> city ?: county
        }
        return listOfNotNull(local, state?.takeIf { it != "Buenos Aires" }).joinToString(", ").ifBlank { null }
    }
}
