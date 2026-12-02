package expo.modules.systemeew

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Deprem dışı afetler ve resmi uyarılar (sunucusuz):
 *  - GDACS (BM/AB küresel afet uyarı sistemi): tropik fırtına/kasırga, sel, volkan, orman yangını — turuncu/kırmızı.
 *  - Ulusal uyarılar: seçili ülkenin meteoroloji kurumu (MeteoAlarm üzerinden) ve ABD NWS (yalnız "Extreme").
 * Kapsam "seçili ülke" ise GDACS olayları yalnız o ülkeyi etkiliyorsa bildirilir; "tüm dünya" ise hepsi.
 * Ulusal uyarılar her iki kapsamda da seçili ülke için izlenir. Etkin uyarılar Uyarılar sayfasında gösterilmek üzere saklanır.
 */
object HazardWatch {
  const val CHANNEL = "resmi-uyari"
  private const val GDACS_EVERY_MS = 10 * 60_000L
  private const val NATIONAL_EVERY_MS = 15 * 60_000L
  private const val MAX_NOTIFY_PER_RUN = 4

  /** MeteoAlarm akış adları (uygulamadaki ülke listesinde olan üyeler). */
  private val METEOALARM = mapOf(
    "GR" to "greece", "IT" to "italy", "ES" to "spain", "PT" to "portugal", "FR" to "france",
    "DE" to "germany", "GB" to "united-kingdom", "IS" to "iceland", "CY" to "cyprus",
  )

  private val COUNTRY_TR = mapOf(
    "TR" to "Türkiye", "GR" to "Yunanistan", "IT" to "İtalya", "JP" to "Japonya", "US" to "ABD", "NZ" to "Yeni Zelanda",
    "ID" to "Endonezya", "CL" to "Şili", "MX" to "Meksika", "PH" to "Filipinler", "IR" to "İran", "ES" to "İspanya",
    "PT" to "Portekiz", "FR" to "Fransa", "DE" to "Almanya", "GB" to "Birleşik Krallık", "CA" to "Kanada", "AU" to "Avustralya",
    "PE" to "Peru", "TW" to "Tayvan", "IN" to "Hindistan", "CN" to "Çin", "IS" to "İzlanda", "CY" to "Kıbrıs", "AZ" to "Azerbaycan",
  )

  fun hasNationalFeed(country: String) = country in METEOALARM || country == "US"

  private data class Alert(
    val id: String, val kind: String, val provider: String, val hazard: String, val level: String,
    val title: String, val area: String, val country: String?, val issuedAt: Long, val expiresAt: Long?,
    val url: String?, val lat: Double?, val lon: Double?,
  ) {
    fun json(): JSONObject = JSONObject()
      .put("id", id).put("kind", kind).put("provider", provider).put("hazard", hazard).put("level", level)
      .put("title", title).put("area", area).put("country", country ?: JSONObject.NULL).put("issuedAt", issuedAt)
      .put("expiresAt", expiresAt ?: JSONObject.NULL).put("url", url ?: JSONObject.NULL)
      .put("lat", lat ?: JSONObject.NULL).put("lon", lon ?: JSONObject.NULL)
  }

  private fun get(url: String, accept: String = "application/json"): String? {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 10_000
    c.readTimeout = 25_000
    c.setRequestProperty("Accept", accept)
    c.setRequestProperty("User-Agent", "afet-takip-android/0.2")
    return try {
      if (c.responseCode != 200) null else c.inputStream.bufferedReader().use { it.readText() }
    } finally { c.disconnect() }
  }

  private fun parseTime(s: String?): Long? {
    if (s.isNullOrBlank() || s == "null") return null
    val fmts = listOf("yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss")
    for (f in fmts) {
      try {
        val df = SimpleDateFormat(f, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val src = if (f.endsWith("XXX")) s.take(25) else s.take(19)
        df.parse(src)?.let { return it.time }
      } catch (_: Exception) { }
    }
    return null
  }

  // ---------------- GDACS ----------------
  private fun gdacs(now: Long, minLevel: String): List<Alert> {
    val from = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(now - 21 * 86_400_000L))
    val levels = if (minLevel == "red") "Red" else "Orange;Red"
    val body = get("https://www.gdacs.org/gdacsapi/api/events/geteventlist/SEARCH?eventlist=TC;FL;VO;WF&alertlevel=$levels&fromdate=$from") ?: return emptyList()
    val f = JSONObject(body).optJSONArray("features") ?: return emptyList()
    val out = mutableListOf<Alert>()
    for (i in 0 until f.length()) {
      val o = f.getJSONObject(i)
      val p = o.optJSONObject("properties") ?: continue
      val level = p.optString("alertlevel").lowercase(Locale.ENGLISH)
      if (level != "orange" && level != "red") continue
      val to = parseTime(p.optString("todate"))
      val current = p.optString("iscurrent") == "true" || (to != null && now - to <= 36 * 3600_000L)
      if (!current) continue
      val type = p.optString("eventtype")
      val hazard = when (type) { "TC" -> "storm"; "FL" -> "flood"; "VO" -> "volcano"; "WF" -> "wildfire"; else -> continue }
      val iso2 = mutableListOf<String>()
      p.optJSONArray("affectedcountries")?.let { a -> for (k in 0 until a.length()) a.optJSONObject(k)?.optString("iso2")?.takeIf { it.isNotBlank() }?.let(iso2::add) }
      val coords = o.optJSONObject("geometry")?.optJSONArray("coordinates")
      val urls = p.optJSONObject("url")
      out += Alert(
        id = "gdacs:$type:${p.optLong("eventid")}:$level",
        kind = "international", provider = "GDACS", hazard = hazard, level = level,
        title = p.optString("name").ifBlank { p.optString("eventname") }.trim().replace(Regex("\\s+"), " "),
        area = p.optString("country").split(",").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", "),
        country = iso2.joinToString(",").ifBlank { null },
        issuedAt = parseTime(p.optString("datemodified")) ?: parseTime(p.optString("fromdate")) ?: now,
        expiresAt = null,
        url = urls?.optString("report")?.ifBlank { null } ?: "https://www.gdacs.org/",
        lat = coords?.optDouble(1)?.takeIf { !it.isNaN() }, lon = coords?.optDouble(0)?.takeIf { !it.isNaN() },
      )
    }
    return out
  }

  // ---------------- Ulusal: MeteoAlarm ----------------
  private fun meteoAlarm(country: String, now: Long, minLevel: String): List<Alert> {
    val slug = METEOALARM[country] ?: return emptyList()
    val body = get("https://feeds.meteoalarm.org/api/v1/warnings/feeds-$slug") ?: return emptyList()
    val arr = JSONObject(body).optJSONArray("warnings") ?: return emptyList()
    val minN = if (minLevel == "red") 4 else 3
    val out = mutableListOf<Alert>()
    for (i in 0 until arr.length()) {
      val a = arr.getJSONObject(i).optJSONObject("alert") ?: continue
      if (a.optString("msgType").equals("Cancel", true) || !a.optString("status").equals("Actual", true)) continue
      val infos = a.optJSONArray("info") ?: continue
      var picked: JSONObject? = null
      for (k in 0 until infos.length()) { val x = infos.getJSONObject(k); if (x.optString("language").startsWith("en")) { picked = x; break } }
      val info: JSONObject = picked ?: infos.optJSONObject(0) ?: continue
      var levelN = 0; var typeName = ""
      info.optJSONArray("parameter")?.let { ps ->
        for (k in 0 until ps.length()) {
          val p = ps.getJSONObject(k)
          when (p.optString("valueName")) {
            "awareness_level" -> levelN = p.optString("value").substringBefore(";").trim().toIntOrNull() ?: 0
            "awareness_type" -> typeName = p.optString("value").substringAfter(";").trim()
          }
        }
      }
      if (levelN < minN) continue
      val expires = parseTime(info.optString("expires"))
      if (expires != null && expires < now) continue
      val areas = mutableListOf<String>()
      info.optJSONArray("area")?.let { ar -> for (k in 0 until ar.length()) ar.optJSONObject(k)?.optString("areaDesc")?.takeIf { it.isNotBlank() }?.let(areas::add) }
      val onset = info.optString("onset")
      val level = if (levelN >= 4) "red" else "orange"
      out += Alert(
        id = "ma:$country:${areas.joinToString("|")}:$typeName:$level:$onset",
        kind = "national", provider = info.optString("senderName").ifBlank { "MeteoAlarm" }, hazard = hazardOfType(typeName), level = level,
        title = info.optString("headline").ifBlank { info.optString("event") },
        area = areas.joinToString(", "), country = country,
        issuedAt = parseTime(a.optString("sent")) ?: now, expiresAt = expires,
        url = info.optString("web").ifBlank { null } ?: "https://meteoalarm.org/", lat = null, lon = null,
      )
    }
    return out
  }

  private fun hazardOfType(t: String): String {
    val s = t.lowercase(Locale.ENGLISH)
    return when {
      "wind" in s -> "wind"
      "thunder" in s -> "thunderstorm"
      "flood" in s || "rain" in s -> "flood"
      "snow" in s || "ice" in s -> "snow"
      "fire" in s -> "wildfire"
      "coastal" in s -> "coastal"
      "temperature" in s || "heat" in s -> "heat"
      "cold" in s || "frost" in s -> "cold"
      "fog" in s -> "fog"
      "avalanche" in s -> "avalanche"
      else -> "weather"
    }
  }

  // ---------------- Ulusal: ABD NWS ----------------
  private fun nws(now: Long): List<Alert> {
    val body = get("https://api.weather.gov/alerts/active?status=actual&severity=Extreme", "application/geo+json") ?: return emptyList()
    val f = JSONObject(body).optJSONArray("features") ?: return emptyList()
    val out = mutableListOf<Alert>()
    for (i in 0 until f.length()) {
      val p = f.getJSONObject(i).optJSONObject("properties") ?: continue
      if (p.optString("messageType").equals("Cancel", true)) continue
      val expires = parseTime(p.optString("ends").ifBlank { p.optString("expires") })
      if (expires != null && expires < now) continue
      val ev = p.optString("event")
      out += Alert(
        id = "nws:${p.optString("event")}:${p.optString("areaDesc").take(80)}:${p.optString("onset")}",
        kind = "national", provider = p.optString("senderName").ifBlank { "NWS" },
        hazard = when { "Hurricane" in ev || "Tropical" in ev || "Typhoon" in ev -> "storm"; "Tornado" in ev -> "tornado"; "Flood" in ev -> "flood"; "Fire" in ev -> "wildfire"; "Tsunami" in ev -> "tsunami"; else -> hazardOfType(ev) },
        level = "red", title = p.optString("headline").ifBlank { ev }, area = p.optString("areaDesc"), country = "US",
        issuedAt = parseTime(p.optString("sent")) ?: now, expiresAt = expires,
        url = "https://alerts.weather.gov/", lat = null, lon = null,
      )
    }
    return out
  }

  // ---------------- Tarama ----------------
  /** Gerekirse (süre dolduysa) tarar. force=true her zaman tarar. Bildirim sayısını döner. */
  @Synchronized
  fun check(ctx: Context, force: Boolean = false): Int {
    val store = Store.prefs(ctx)
    val cfgRaw = store.getString(Store.KEY_WATCH_CFG, null) ?: return 0
    val cfg = JSONObject(cfgRaw)
    val prefs = cfg.optJSONObject("prefs") ?: return 0
    val en = cfg.optString("lang") == "en"
    val hz = prefs.optJSONObject("hazards") ?: JSONObject().put("enabled", true).put("national", true).put("minLevel", "orange")
    val scope = prefs.optJSONObject("scope") ?: JSONObject().put("mode", "world").put("country", "TR")
    val country = scope.optString("country", "TR").ifBlank { "TR" }
    val countryMode = scope.optString("mode") == "country"
    val minLevel = if (hz.optString("minLevel") == "red") "red" else "orange"
    val now = System.currentTimeMillis()

    val wantIntl = hz.optBoolean("enabled", true)
    val wantNat = hz.optBoolean("national", true) && hasNationalFeed(country)
    val cache = runCatching { JSONObject(store.getString(Store.KEY_HAZ_CACHE, "{}")!!) }.getOrDefault(JSONObject())
    val cacheKey = "$country|$minLevel"
    if (cache.optString("key") != cacheKey) { listOf("intl", "intlAt", "nat", "natAt").forEach { cache.remove(it) } }
    var changed = false

    if (wantIntl && (force || now - cache.optLong("intlAt") >= GDACS_EVERY_MS)) {
      try { cache.put("intl", JSONArray(gdacs(now, minLevel).map { it.json() })); cache.put("intlAt", now); changed = true } catch (_: Throwable) { }
    }
    if (wantNat && (force || now - cache.optLong("natAt") >= NATIONAL_EVERY_MS)) {
      try {
        val list = if (country == "US") nws(now) else meteoAlarm(country, now, minLevel)
        cache.put("nat", JSONArray(list.map { it.json() })); cache.put("natAt", now); changed = true
      } catch (_: Throwable) { }
    }
    cache.put("key", cacheKey)
    if (!changed && !force && store.contains(Store.KEY_OFFICIAL) && cache.optString("scope") == "$countryMode|$wantIntl|$wantNat") return 0
    cache.put("scope", "$countryMode|$wantIntl|$wantNat")

    // Kapsama göre etkin uyarılar.
    val active = mutableListOf<JSONObject>()
    if (wantIntl) cache.optJSONArray("intl")?.let { a ->
      for (i in 0 until a.length()) {
        val x = a.getJSONObject(i)
        if (minLevel == "red" && x.optString("level") != "red") continue
        if (countryMode && !x.optString("country").split(",").contains(country)) continue
        active += x
      }
    }
    if (wantNat) cache.optJSONArray("nat")?.let { a ->
      for (i in 0 until a.length()) {
        val x = a.getJSONObject(i)
        val exp = if (x.isNull("expiresAt")) null else x.optLong("expiresAt")
        if (exp != null && exp < now) continue
        if (minLevel == "red" && x.optString("level") != "red") continue
        active += x
      }
    }
    active.sortWith(compareByDescending<JSONObject> { if (it.optString("kind") == "national") 1 else 0 }.thenByDescending { it.optLong("issuedAt") })
    store.edit()
      .putString(Store.KEY_HAZ_CACHE, cache.toString())
      .putString(Store.KEY_OFFICIAL, JSONArray(active.take(60)).toString())
      .apply()

    if (!cfg.optBoolean("enabled", true)) return 0
    val sent = runCatching { JSONObject(store.getString(Store.KEY_HAZ_SENT, "{}")!!) }.getOrDefault(JSONObject())
    // 30 günden eski gönderim kayıtlarını sil.
    sent.keys().asSequence().toList().forEach { k -> if (now - sent.optLong(k) > 30 * 86_400_000L) sent.remove(k) }
    val firstRun = !store.contains(Store.KEY_HAZ_SENT)
    val quiet = inQuiet(prefs, now) || !prefs.optBoolean("sound", true)
    ensureChannel(ctx)
    var shown = 0
    for (x in active) {
      val id = x.optString("id")
      if (sent.has(id)) continue
      sent.put(id, now)
      // Yalnız yeni/güncel uyarılar bildirilir (ilk çalıştırmada son 12 saat, sonra 48 saat); eskiler listede görünür.
      if (now - x.optLong("issuedAt") > (if (firstRun) 12 else 48) * 3600_000L) continue
      if (shown >= MAX_NOTIFY_PER_RUN) continue
      notify(ctx, x, en, quiet)
      shown++
    }
    store.edit().putString(Store.KEY_HAZ_SENT, sent.toString()).apply()
    if (shown > 0) store.edit().putLong(Store.KEY_WATCH_LAST_NOTIFIED, now).apply()
    return shown
  }

  private fun inQuiet(p: JSONObject, now: Long): Boolean {
    val qh = p.optJSONObject("quietHours") ?: return false
    if (!qh.optBoolean("enabled")) return false
    val hm = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("Europe/Istanbul") }.format(Date(now))
    val s = qh.optString("start", "23:00"); val e = qh.optString("end", "07:00")
    return if (s <= e) hm >= s && hm < e else hm >= s || hm < e
  }

  fun hazardLabel(h: String, en: Boolean): String = when (h) {
    "storm" -> if (en) "Tropical cyclone / hurricane" else "Tropik fırtına / kasırga"
    "flood" -> if (en) "Flood" else "Sel"
    "volcano" -> if (en) "Volcano" else "Volkan"
    "wildfire" -> if (en) "Wildfire" else "Orman yangını"
    "wind" -> if (en) "Wind" else "Fırtına (rüzgâr)"
    "thunderstorm" -> if (en) "Thunderstorm" else "Gök gürültülü fırtına"
    "snow" -> if (en) "Snow / ice" else "Kar / buzlanma"
    "coastal" -> if (en) "Coastal event" else "Kıyı olayı"
    "heat" -> if (en) "Heat" else "Aşırı sıcak"
    "cold" -> if (en) "Cold" else "Aşırı soğuk"
    "fog" -> if (en) "Fog" else "Sis"
    "avalanche" -> if (en) "Avalanche" else "Çığ"
    "tornado" -> if (en) "Tornado" else "Hortum"
    "tsunami" -> "Tsunami"
    else -> if (en) "Weather warning" else "Hava uyarısı"
  }

  private fun notify(ctx: Context, x: JSONObject, en: Boolean, quiet: Boolean) {
    val red = x.optString("level") == "red"
    val lvl = if (en) (if (red) "Red alert" else "Orange alert") else (if (red) "Kırmızı uyarı" else "Turuncu uyarı")
    val national = x.optString("kind") == "national"
    val country = x.optString("country").takeIf { national && it.isNotBlank() }?.let { if (en) it else COUNTRY_TR[it] ?: it }
    val title = "$lvl · ${hazardLabel(x.optString("hazard"), en)}" + (country?.let { " · $it" } ?: "")
    val until = if (x.isNull("expiresAt")) null else SimpleDateFormat("dd.MM HH:mm", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(x.optLong("expiresAt")))
    val body = listOfNotNull(
      x.optString("title").takeIf { it.isNotBlank() },
      x.optString("area").takeIf { it.isNotBlank() && !x.optString("title").contains(it) }?.take(160),
      until?.let { if (en) "until $it" else "$it'e kadar" },
      (if (en) "Source: " else "Kaynak: ") + x.optString("provider") + if (national) (if (en) " (official)" else " (resmi)") else "",
    ).joinToString(" · ")
    val n = NotificationCompat.Builder(ctx, CHANNEL)
      .setSmallIcon(QuakeWatchService.iconId(ctx))
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setPriority(if (red) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
      .setCategory(NotificationCompat.CATEGORY_ALARM)
      .setColor(if (red) 0xFFD32F2F.toInt() else 0xFFF57C00.toInt())
      .setAutoCancel(true)
      .setSilent(quiet)
      .setContentIntent(QuakeWatchService.launchIntent(ctx))
      .build()
    try { NotificationManagerCompat.from(ctx).notify(x.optString("id").hashCode(), n) } catch (_: SecurityException) { }
  }

  fun ensureChannel(ctx: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val nm = ctx.getSystemService(NotificationManager::class.java)
    if (nm.getNotificationChannel(CHANNEL) != null) return
    val ch = NotificationChannel(CHANNEL, "Afet ve resmi uyarılar", NotificationManager.IMPORTANCE_HIGH)
    ch.description = "Kasırga, sel, volkan, orman yangını (GDACS) ve ulusal meteoroloji/afet kurumu uyarıları"
    ch.enableVibration(true)
    ch.vibrationPattern = longArrayOf(0, 400, 200, 400)
    nm.createNotificationChannel(ch)
  }
}
