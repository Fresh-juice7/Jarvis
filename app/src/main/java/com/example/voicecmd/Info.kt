package com.example.voicecmd

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class Place(val lat: Double, val lon: Double, val city: String?, val country: String?)

/**
 * Spoken reports: weather, location, notifications and the combined status.
 * Weather: open-meteo.com. City name: the phone's geocoder (or bigdatacloud.net). If the phone gives no
 * location, an approximate one comes from your internet connection (ipwho.is).
 */
object Info {
    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    // ---------- the commands (they talk once the answer is ready) ----------
    fun status(c: Context) = Speaker.async {
        val sb = StringBuilder("It's ${LocalTime.now().format(timeFmt)}. ")
        val p = place(c)
        if (p != null && p.city != null) sb.append("You're in ${p.city}. ")
        sb.append(if (p != null) weatherText(p) else "I couldn't work out your location, sir.").append(' ')
        sb.append(notificationText(c, false))
        Speaker.say(c, sb.toString())
    }

    fun weather(c: Context) = Speaker.async {
        val p = place(c)
        Speaker.say(c, if (p == null) "I couldn't work out your location, sir." else weatherText(p))
    }

    fun where(c: Context) = Speaker.async {
        val p = place(c)
        val city = p?.city
        val country = p?.country
        val text = if (p == null) "I couldn't work out your location, sir."
        else if (city != null && country != null) "You're in $city, $country."
        else if (city != null) "You're in $city."
        else "I have your position, but I can't tell the town name, sir."
        Speaker.say(c, text)
    }

    fun notifications(c: Context) = Speaker.async { Speaker.say(c, notificationText(c, true)) }

    // ---------- notifications ----------
    private fun appName(c: Context, pkg: String): String = try {
        c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    private fun notificationText(c: Context, detail: Boolean): String {
        if (!NotifyListener.enabled(c)) return "I need notification access to read your notifications, sir. You can allow it in my settings."
        if (NotifyListener.instance == null) return "The notification service isn't connected yet, sir."
        val list = NotifyListener.active().filter {
            !it.isOngoing && it.packageName != c.packageName &&
                (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
        }
        if (list.isEmpty()) return "You have no new notifications."
        val byApp = list.groupBy { appName(c, it.packageName) }.toList().sortedByDescending { it.second.size }
        val parts = byApp.take(3).map { (app, items) ->
            if (!detail) "${items.size} from $app"
            else {
                val who = items.mapNotNull { it.notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() }
                    .filter { it.isNotBlank() }.distinct().take(2)
                if (who.isEmpty()) "${items.size} from $app" else "${items.size} from $app, ${who.joinToString(" and ")}"
            }
        }
        val total = list.size
        val more = if (byApp.size > 3) ", and others" else ""
        return "You have $total notification${if (total == 1) "" else "s"}: ${parts.joinToString("; ")}$more."
    }

    // ---------- weather ----------
    private fun fmt(d: Double) = String.format(Locale.US, "%.4f", d)

    private fun deg(x: Double): String {
        val r = x.roundToInt()
        return if (r < 0) "minus ${-r}" else "$r"
    }

    private fun describe(code: Int): String = when (code) {
        0 -> "clear"
        1 -> "mostly clear"
        2 -> "partly cloudy"
        3 -> "overcast"
        45, 48 -> "foggy"
        51, 53, 55, 56, 57 -> "drizzling"
        61, 63, 65, 66, 67 -> "raining"
        71, 73, 75, 77 -> "snowing"
        80, 81, 82 -> "showery"
        85, 86 -> "snow showers"
        95, 96, 99 -> "thunderstorms"
        else -> "unsettled"
    }

    private fun weatherText(p: Place): String {
        val j = getJson(
            "https://api.open-meteo.com/v1/forecast?latitude=${fmt(p.lat)}&longitude=${fmt(p.lon)}" +
                "&current=temperature_2m,weather_code,wind_speed_10m" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&timezone=auto&forecast_days=1"
        ) ?: return "I couldn't reach the weather service, sir."
        return try {
            val cur = j.getJSONObject("current")
            val day = j.getJSONObject("daily")
            val now = cur.getDouble("temperature_2m")
            val code = cur.getInt("weather_code")
            val wind = cur.getDouble("wind_speed_10m")
            val hi = day.getJSONArray("temperature_2m_max").getDouble(0)
            val lo = day.getJSONArray("temperature_2m_min").getDouble(0)
            val rain = day.getJSONArray("precipitation_probability_max").optInt(0, -1)
            val sb = StringBuilder("Right now it's ${describe(code)} and ${deg(now)} degrees. ")
            sb.append("Today's high is ${deg(hi)}, the low is ${deg(lo)}.")
            if (rain >= 0) sb.append(" There's a $rain percent chance of precipitation.")
            if (wind >= 20) sb.append(" It's windy, ${wind.roundToInt()} kilometers per hour.")
            sb.toString()
        } catch (e: Exception) { "I couldn't read the weather data, sir." }
    }

    // ---------- location ----------
    private fun hasLocationPermission(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun bestLocation(c: Context): Location? {
        if (!hasLocationPermission(c)) return null
        try {
            val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            var best: Location? = null
            for (p in lm.getProviders(true)) {
                val l = lm.getLastKnownLocation(p) ?: continue
                val b = best
                if (b == null || l.time > b.time) best = l
            }
            val b = best
            if (b != null && System.currentTimeMillis() - b.time < 3 * 3600_000L) return b
            if (Build.VERSION.SDK_INT >= 30) {
                val provs = lm.getProviders(true)
                val prov = provs.firstOrNull { it == LocationManager.NETWORK_PROVIDER }
                    ?: provs.firstOrNull { it != LocationManager.PASSIVE_PROVIDER }
                if (prov != null) {
                    val latch = CountDownLatch(1)
                    var got: Location? = null
                    lm.getCurrentLocation(prov, null, c.mainExecutor) { l -> got = l; latch.countDown() }
                    latch.await(7, TimeUnit.SECONDS)
                    val g = got
                    if (g != null) return g
                }
            }
            return b
        } catch (e: Exception) {
            Bus.log("Location: ${e.message}")
            return null
        }
    }

    private fun cityName(c: Context, lat: Double, lon: Double): Pair<String?, String?> {
        try {
            if (Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val a = Geocoder(c, Locale.ENGLISH).getFromLocation(lat, lon, 1)
                if (!a.isNullOrEmpty()) {
                    val x = a[0]
                    val city = x.locality ?: x.subAdminArea ?: x.adminArea
                    if (city != null) return Pair(city, x.countryName)
                }
            }
        } catch (e: Exception) { }
        val j = getJson("https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=${fmt(lat)}&longitude=${fmt(lon)}&localityLanguage=en")
        if (j != null) {
            val city = j.optString("city").ifEmpty { j.optString("locality") }.ifEmpty { null }
            return Pair(city, j.optString("countryName").ifEmpty { null })
        }
        return Pair(null, null)
    }

    fun place(c: Context): Place? {
        val loc = bestLocation(c)
        if (loc != null) {
            val (city, country) = cityName(c, loc.latitude, loc.longitude)
            return Place(loc.latitude, loc.longitude, city, country)
        }
        // no phone location: approximate position from the internet connection
        val j = getJson("https://ipwho.is/") ?: return null
        return try {
            Place(j.getDouble("latitude"), j.getDouble("longitude"),
                j.optString("city").ifEmpty { null }, j.optString("country").ifEmpty { null })
        } catch (e: Exception) { null }
    }

    // ---------- tiny web helper ----------
    private fun getJson(url: String): JSONObject? {
        return try {
            val con = URL(url).openConnection() as HttpURLConnection
            con.connectTimeout = 6000
            con.readTimeout = 8000
            con.setRequestProperty("User-Agent", "JarvisApp/1.0")
            val text = con.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text)
        } catch (e: Exception) {
            Bus.log("Network: ${e.message}")
            null
        }
    }
}
