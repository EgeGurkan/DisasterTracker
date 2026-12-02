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
 * Deprem dışı afet bildirimleri ve resmi uyarılar (sunucusuz). Üç girdi tek listede birleşir:
 *  1. GDACS RSS (BM/AB küresel afet uyarı sistemi; tüm seviyeler): kasırga/tropik fırtına, sel, volkan, orman yangını, tsunami.
 *     Yerel hizmet bunu uygulama kapalıyken de 10 dakikada bir çeker.
 *  2. Uygulamanın Afetler listesindeki tüm kaynaklar (NASA EONET, NOAA NWS/IEM fırtına-sel-hortum, USGS volkan,
 *     tsunami bültenleri, GDACS): JS tarafı çeker ve [ingest] ile buraya verir (uygulama açıkken ve arka plan görevinde).
 *  3. Ulusal uyarılar: seçili ülkenin meteoroloji kurumu (MeteoAlarm) ve ABD NWS.
 * Kurallar: seçili ülkedeki olaylar (ayar açıksa) her seviyede, diğerleri yalnız kapsam "tüm dünya" ise ve seçilen seviyeden
 * yüksekse bildirilir. Etkin uyarılar Uyarılar → Yetkili uyarılar'da gösterilmek üzere saklanır.
 */
object HazardWatch {
  const val CHANNEL = "afet-uyari"
  private const val OLD_CHANNEL = "resmi-uyari"
  private const val GROUP = "afet-uyari-grup"
  private const val GDACS_EVERY_MS = 10 * 60_000L
  private const val NATIONAL_EVERY_MS = 15 * 60_000L
  private const val MAX_NOTIFY_PER_RUN = 3
  /** Bu süreden eski güncellemeler bildirilmez (listede görünür). */
  private const val NOTIFY_MAX_AGE_MS = 48 * 3600_000L
  /** Afetler listesinden gelen olaylar bu süre etkin sayılır. */
  private const val EVENT_ACTIVE_MS = 72 * 3600_000L

  /** MeteoAlarm akış adları (uygulamadaki ülke listesinde olan üyeler). */
  private val METEOALARM = mapOf(
    "GR" to "greece", "IT" to "italy", "ES" to "spain", "PT" to "portugal", "FR" to "france",
    "DE" to "germany", "GB" to "united-kingdom", "IS" to "iceland", "CY" to "cyprus",
  )

  private val ISO3 = mapOf(
    "TR" to "TUR", "GR" to "GRC", "IT" to "ITA", "JP" to "JPN", "US" to "USA", "NZ" to "NZL", "ID" to "IDN", "CL" to "CHL",
    "MX" to "MEX", "PH" to "PHL", "IR" to "IRN", "ES" to "ESP", "PT" to "PRT", "FR" to "FRA", "DE" to "DEU", "GB" to "GBR",
    "CA" to "CAN", "AU" to "AUS", "PE" to "PER", "TW" to "TWN", "IN" to "IND", "CN" to "CHN", "IS" to "ISL", "CY" to "CYP", "AZ" to "AZE",
  )

  private val COUNTRY_TR = mapOf(
    "TR" to "Türkiye", "GR" to "Yunanistan", "IT" to "İtalya", "JP" to "Japonya", "US" to "ABD", "NZ" to "Yeni Zelanda",
    "ID" to "Endonezya", "CL" to "Şili", "MX" to "Meksika", "PH" to "Filipinler", "IR" to "İran", "ES" to "İspanya",
    "PT" to "Portekiz", "FR" to "Fransa", "DE" to "Almanya", "GB" to "Birleşik Krallık", "CA" to "Kanada", "AU" to "Avustralya",
    "PE" to "Peru", "TW" to "Tayvan", "IN" to "Hindistan", "CN" to "Çin", "IS" to "İzlanda", "CY" to "Kıbrıs", "AZ" to "Azerbaycan",
  )

  fun hasNationalFeed(country: String) = country in METEOALARM || country == "US"

  private fun rank(level: String) = when (level) { "red" -> 2; "orange" -> 1; else -> 0 }

  private fun alert(
    id: String, kind: String, provider: String, hazard: String, level: String, title: String, area: String,
    country: String?, issuedAt: Long, expiresAt: Long?, url: String?, lat: Double?, lon: Double?,
  ): JSONObject = JSONObject()
    .put("id", id).put("kind", kind).put("provider", provider).put("hazard", hazard).put("level", level)
    .put("title", title).put("area", area).put("country", country ?: JSONObject.NULL).put("issuedAt", issuedAt)
    .put("expiresAt", expiresAt ?: JSONObject.NULL).put("url", url ?: JSONObject.NULL)
    .put("lat", lat ?: JSONObject.NULL).put("lon", lon ?: JSONObject.NULL)

  private fun get(url: String, accept: String = "application/json"): String? {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 10_000
    c.readTimeout = 25_000
    c.setRequestProperty("Accept", accept)
    c.setRequestProperty("User-Agent", "afet-takip-android/0.3")
    return try {
      if (c.responseCode != 200) null else c.inputStream.bufferedReader().use { it.readText() }
    } finally { c.disconnect() }
  }

  private fun parseTime(s: String?): Long? {
    if (s.isNullOrBlank() || s == "null") return null
    val tries = listOf(
      "yyyy-MM-dd'T'HH:mm:ssXXX" to 25, "yyyy-MM-dd'T'HH:mm:ss" to 19, "EEE, dd MMM yyyy HH:mm:ss zzz" to 40,
    )
    for ((f, n) in tries) {
      try {
        val df = SimpleDateFormat(f, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        df.parse(s.trim().take(n))?.let { return it.time }
      } catch (_: Exception) { }
    }
    return null
  }

  // ---------------- GDACS RSS (tüm seviyeler) ----------------
  private fun xmlTag(block: String, tag: String): String {
    val m = Regex("<$tag[^>]*>([\\s\\S]*?)</$tag>", RegexOption.IGNORE_CASE).find(block) ?: return ""
    return m.groupValues[1].replace(Regex("<!\\[CDATA\\[([\\s\\S]*?)]]>"), "$1")
      .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").trim()
  }

  private fun gdacs(now: Long): JSONArray {
    val body = get("https://www.gdacs.org/xml/rss.xml", "application/rss+xml, application/xml") ?: return JSONArray()
    val out = JSONArray()
    for (m in Regex("<item>[\\s\\S]*?</item>", RegexOption.IGNORE_CASE).findAll(body)) {
      val item = m.value
      val type = xmlTag(item, "gdacs:eventtype").uppercase(Locale.ENGLISH)
      val hazard = when (type) { "TC" -> "storm"; "FL" -> "flood"; "VO" -> "volcano"; "WF" -> "wildfire"; "TS" -> "tsunami"; else -> continue }
      val lat = xmlTag(item, "geo:lat").toDoubleOrNull() ?: continue
      val lon = xmlTag(item, "geo:long").toDoubleOrNull() ?: continue
      val to = parseTime(xmlTag(item, "gdacs:todate"))
      val current = xmlTag(item, "gdacs:iscurrent").equals("true", true) || (to != null && now - to <= 36 * 3600_000L)
      if (!current) continue
      val lvl = xmlTag(item, "gdacs:alertlevel").lowercase(Locale.ENGLISH)
      val level = if (lvl == "red") "red" else if (lvl == "orange") "orange" else "green"
      val guid = xmlTag(item, "guid").ifBlank { "$type-$lat-$lon" }
      val country = xmlTag(item, "gdacs:country")
      val iso3 = xmlTag(item, "gdacs:iso3")
      val title = xmlTag(item, "title")
      val issued = parseTime(xmlTag(item, "gdacs:datemodified")) ?: parseTime(xmlTag(item, "pubDate")) ?: parseTime(xmlTag(item, "gdacs:fromdate")) ?: now
      out.put(alert(
        id = "gdacs-" + guid.replace(Regex("[^a-zA-Z0-9_-]"), "_"), kind = "international", provider = "GDACS",
        hazard = hazard, level = level, title = title, area = country, country = null, issuedAt = issued, expiresAt = null,
        url = xmlTag(item, "link").ifBlank { "https://www.gdacs.org/" }.replace(Regex("^http://", RegexOption.IGNORE_CASE), "https://"),
        lat = lat, lon = lon,
      ).put("iso3", iso3))
    }
    return out
  }

  // ---------------- Ulusal: MeteoAlarm ----------------
  private fun meteoAlarm(country: String, now: Long): JSONArray {
    val out = JSONArray()
    val slug = METEOALARM[country] ?: return out
    val body = get("https://feeds.meteoalarm.org/api/v1/warnings/feeds-$slug") ?: return out
    val arr = JSONObject(body).optJSONArray("warnings") ?: return out
    for (i in 0 until arr.length()) {
      val a = arr.getJSONObject(i).optJSONObject("alert") ?: continue
      if (a.optString("msgType").equals("Cancel", true) || !a.optString("status").equals("Actual", true)) continue
      val infos = a.optJSONArray("info") ?: continue
      var picked: JSONObject? = null
      for (k in 0 until infos.length()) { val x = infos.getJSONObject(k); if (x.optString("language").startsWith("en")) { picked = x; break } }
      val info: JSONObject = picked ?: infos.optJSONObject(0) ?: continue
      var levelN = 0
      var typeName = ""
      val ps = info.optJSONArray("parameter") ?: JSONArray()
      for (k in 0 until ps.length()) {
        val p = ps.getJSONObject(k)
        if (p.optString("valueName") == "awareness_level") levelN = p.optString("value").substringBefore(";").trim().toIntOrNull() ?: 0
        if (p.optString("valueName") == "awareness_type") typeName = p.optString("value").substringAfter(";").trim()
      }
      if (levelN < 2) continue // 1 = yeşil (uyarı yok)
      val expires = parseTime(info.optString("expires"))
      if (expires != null && expires < now) continue
      val areas = mutableListOf<String>()
      val ar = info.optJSONArray("area") ?: JSONArray()
      for (k in 0 until ar.length()) ar.optJSONObject(k)?.optString("areaDesc")?.takeIf { it.isNotBlank() }?.let { areas.add(it) }
      val level = when { levelN >= 4 -> "red"; levelN == 3 -> "orange"; else -> "green" }
      out.put(alert(
        id = "ma:$country:${areas.joinToString("|").take(120)}:$typeName:$level:${info.optString("onset")}",
        kind = "national", provider = info.optString("senderName").ifBlank { "MeteoAlarm" }, hazard = hazardOfType(typeName), level = level,
        title = info.optString("headline").ifBlank { info.optString("event") }, area = areas.joinToString(", "), country = country,
        issuedAt = parseTime(a.optString("sent")) ?: now, expiresAt = expires,
        url = info.optString("web").ifBlank { "https://meteoalarm.org/" }, lat = null, lon = null,
      ))
    }
    return out
  }

  private fun hazardOfType(t: String): String {
    val s = t.lowercase(Locale.ENGLISH)
    return when {
      "hurricane" in s || "tropical" in s || "typhoon" in s -> "storm"
      "tornado" in s -> "tornado"
      "tsunami" in s -> "tsunami"
      "wind" in s -> "wind"
      "thunder" in s -> "thunderstorm"
      "flood" in s || "rain" in s -> "flood"
      "snow" in s || "ice" in s || "blizzard" in s || "winter" in s -> "snow"
      "fire" in s -> "wildfire"
      "coastal" in s || "surf" in s -> "coastal"
      "temperature" in s || "heat" in s -> "heat"
      "cold" in s || "frost" in s || "freeze" in s -> "cold"
      "fog" in s -> "fog"
      "avalanche" in s -> "avalanche"
      else -> "weather"
    }
  }

  // ---------------- Ulusal: ABD NWS ----------------
  private fun nws(now: Long): JSONArray {
    val out = JSONArray()
    val body = get("https://api.weather.gov/alerts/active?status=actual&severity=Extreme,Severe", "application/geo+json") ?: return out
    val f = JSONObject(body).optJSONArray("features") ?: return out
    for (i in 0 until f.length()) {
      val p = f.getJSONObject(i).optJSONObject("properties") ?: continue
      if (p.optString("messageType").equals("Cancel", true)) continue
      val expires = parseTime(p.optString("ends").ifBlank { p.optString("expires") })
      if (expires != null && expires < now) continue
      val ev = p.optString("event")
      out.put(alert(
        id = "nws:$ev:${p.optString("areaDesc").take(80)}:${p.optString("onset")}",
        kind = "national", provider = p.optString("senderName").ifBlank { "NWS" }, hazard = hazardOfType(ev),
        level = if (p.optString("severity") == "Extreme") "red" else "orange",
        title = p.optString("headline").ifBlank { ev }, area = p.optString("areaDesc"), country = "US",
        issuedAt = parseTime(p.optString("sent")) ?: now, expiresAt = expires,
        url = "https://alerts.weather.gov/", lat = null, lon = null,
      ))
    }
    return out
  }

  // ---------------- Birleştirme ve bildirim ----------------
  private fun cache(ctx: Context): JSONObject =
    runCatching { JSONObject(Store.prefs(ctx).getString(Store.KEY_HAZ_CACHE, "{}")!!) }.getOrDefault(JSONObject())

  /** JS'in Afetler listesinden gelen olaylar (zaten uyarı biçiminde). Listeyi yeniden hesaplar ve gerekiyorsa bildirir. */
  @Synchronized
  fun ingest(ctx: Context, json: String): Int {
    val arr = runCatching { JSONArray(json) }.getOrNull() ?: return 0
    val c = cache(ctx)
    c.put("js", arr).put("jsAt", System.currentTimeMillis())
    Store.prefs(ctx).edit().putString(Store.KEY_HAZ_CACHE, c.toString()).commit()
    return check(ctx, false, recompute = true)
  }

  /** Süre dolan kaynakları çeker (force: hepsini), listeyi yeniden hesaplar ve yeni uyarıları bildirir. */
  @Synchronized
  fun check(ctx: Context, force: Boolean = false, recompute: Boolean = false): Int {
    val store = Store.prefs(ctx)
    val cfgRaw = store.getString(Store.KEY_WATCH_CFG, null) ?: return 0
    val cfg = JSONObject(cfgRaw)
    val prefs = cfg.optJSONObject("prefs") ?: return 0
    val en = cfg.optString("lang") == "en"
    val hz = prefs.optJSONObject("hazards") ?: JSONObject()
    val scope = prefs.optJSONObject("scope") ?: JSONObject()
    val country = scope.optString("country", "TR").ifBlank { "TR" }
    val countryMode = scope.optString("mode") == "country"
    val bbox = scope.optJSONArray("bbox")
    val minRank = when (hz.optString("minLevel", "orange")) { "red" -> 2; "green" -> 0; else -> 1 }
    val countryAll = hz.optBoolean("countryAll", true)
    val wantIntl = hz.optBoolean("enabled", true)
    val wantNat = hz.optBoolean("national", true) && hasNationalFeed(country)
    val now = System.currentTimeMillis()

    val c = cache(ctx)
    if (c.optString("natKey") != country) { c.remove("nat"); c.remove("natAt"); c.put("natKey", country) }
    var changed = recompute || force
    if (wantIntl && (force || now - c.optLong("gdacsAt") >= GDACS_EVERY_MS)) {
      try { c.put("gdacs", gdacs(now)).put("gdacsAt", now); changed = true } catch (_: Throwable) { }
    }
    if (wantNat && (force || now - c.optLong("natAt") >= NATIONAL_EVERY_MS)) {
      try { c.put("nat", if (country == "US") nws(now) else meteoAlarm(country, now)).put("natAt", now); changed = true } catch (_: Throwable) { }
    }
    val sig = "$country|$countryMode|$minRank|$countryAll|$wantIntl|$wantNat"
    if (c.optString("sig") != sig) { changed = true; c.put("sig", sig) }
    store.edit().putString(Store.KEY_HAZ_CACHE, c.toString()).commit()
    if (!changed && store.contains(Store.KEY_OFFICIAL)) return 0

    fun inCountry(x: JSONObject): Boolean {
      if (x.optString("country") == country) return true
      val iso3 = x.optString("iso3")
      if (iso3.isNotBlank() && ISO3[country] != null && iso3.split(",", ";", " ").any { it.trim() == ISO3[country] }) return true
      // JS tarafı ülke sınırını (Türkiye için ayrıntılı sınırla) zaten denetlediyse kutu denetimi yapılmaz.
      if (x.optBoolean("geoChecked")) return false
      if (x.isNull("lat") || x.isNull("lon") || bbox == null || bbox.length() != 4) return false
      val lat = x.optDouble("lat"); val lon = x.optDouble("lon")
      return lat >= bbox.optDouble(0) && lat <= bbox.optDouble(1) && lon >= bbox.optDouble(2) && lon <= bbox.optDouble(3)
    }

    // Kurallara uyan etkin uyarılar (kimliğe göre tekil).
    val byId = LinkedHashMap<String, JSONObject>()
    fun consider(x: JSONObject, national: Boolean) {
      val r = rank(x.optString("level"))
      val exp = if (x.isNull("expiresAt")) null else x.optLong("expiresAt")
      if (exp != null && exp < now) return
      if (!national && now - x.optLong("issuedAt") > EVENT_ACTIVE_MS && x.optString("provider") != "GDACS") return
      val home = national || inCountry(x)
      val ok = if (home) r >= (if (countryAll) 0 else minRank) else !countryMode && r >= minRank
      if (!ok) return
      if (home && x.isNull("country")) x.put("country", country)
      x.put("home", home)
      val prev = byId[x.optString("id")]
      if (prev == null || x.optLong("issuedAt") > prev.optLong("issuedAt")) byId[x.optString("id")] = x
    }
    if (wantIntl) for (key in listOf("gdacs", "js")) {
      val a = c.optJSONArray(key) ?: continue
      for (i in 0 until a.length()) a.optJSONObject(i)?.let { consider(JSONObject(it.toString()), false) }
    }
    if (wantNat) c.optJSONArray("nat")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { consider(JSONObject(it.toString()), true) } }

    val active = byId.values.sortedWith(
      compareByDescending<JSONObject> { if (it.optBoolean("home")) 1 else 0 }
        .thenByDescending { rank(it.optString("level")) }
        .thenByDescending { it.optLong("issuedAt") },
    )
    store.edit().putString(Store.KEY_OFFICIAL, JSONArray(active.take(150)).toString()).commit()

    if (!cfg.optBoolean("enabled", true)) return 0
    val sent = runCatching { JSONObject(store.getString(Store.KEY_HAZ_SENT, "{}")!!) }.getOrDefault(JSONObject())
    sent.keys().asSequence().toList().forEach { k -> if (now - sent.optLong(k) > 30 * 86_400_000L) sent.remove(k) }
    val quiet = inQuiet(prefs, now) || !prefs.optBoolean("sound", true)
    ensureChannel(ctx)
    val fresh = mutableListOf<JSONObject>()
    for (x in active) {
      val key = x.optString("id") + "#" + x.optString("level")
      if (sent.has(key)) continue
      sent.put(key, now)
      if (now - x.optLong("issuedAt") > NOTIFY_MAX_AGE_MS) continue
      fresh += x
    }
    fresh.take(MAX_NOTIFY_PER_RUN).forEach { notify(ctx, it, en, quiet) }
    if (fresh.size > MAX_NOTIFY_PER_RUN) summary(ctx, fresh.size - MAX_NOTIFY_PER_RUN, en, quiet)
    store.edit().putString(Store.KEY_HAZ_SENT, sent.toString()).commit()
    if (fresh.isNotEmpty()) store.edit().putLong(Store.KEY_WATCH_LAST_NOTIFIED, now).apply()
    return fresh.size
  }

  private fun inQuiet(p: JSONObject, now: Long): Boolean {
    val qh = p.optJSONObject("quietHours") ?: return false
    if (!qh.optBoolean("enabled")) return false
    val hm = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("Europe/Istanbul") }.format(Date(now))
    val s = qh.optString("start", "23:00"); val e = qh.optString("end", "07:00")
    return if (s <= e) hm >= s && hm < e else hm >= s || hm < e
  }

  fun hazardLabel(h: String, en: Boolean): String = when (h) {
    "storm" -> if (en) "Storm / hurricane" else "Fırtına / kasırga"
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

  private fun levelLabel(level: String, en: Boolean) = when (level) {
    "red" -> if (en) "Red alert" else "Kırmızı uyarı"
    "orange" -> if (en) "Orange alert" else "Turuncu uyarı"
    else -> if (en) "Advisory" else "Bilgi"
  }

  private fun notify(ctx: Context, x: JSONObject, en: Boolean, quiet: Boolean) {
    val level = x.optString("level")
    val national = x.optString("kind") == "national"
    val code = x.optString("country").takeIf { x.optBoolean("home") && it.isNotBlank() }
    val country = code?.let { if (en) it else COUNTRY_TR[it] ?: it }
    val title = "${levelLabel(level, en)} · ${hazardLabel(x.optString("hazard"), en)}" + (country?.let { " · $it" } ?: "")
    val until = if (x.isNull("expiresAt")) null else SimpleDateFormat("dd.MM HH:mm", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(x.optLong("expiresAt")))
    val t = x.optString("title")
    val body = listOfNotNull(
      t.takeIf { it.isNotBlank() },
      x.optString("area").takeIf { it.isNotBlank() && !t.contains(it) }?.take(160),
      until?.let { if (en) "until $it" else "$it'e kadar" },
      (if (en) "Source: " else "Kaynak: ") + x.optString("provider") + if (national) (if (en) " (official)" else " (resmi)") else "",
    ).joinToString(" · ")
    val n = NotificationCompat.Builder(ctx, CHANNEL)
      .setSmallIcon(QuakeWatchService.iconId(ctx))
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setCategory(NotificationCompat.CATEGORY_EVENT)
      .setDefaults(if (quiet) 0 else NotificationCompat.DEFAULT_ALL)
      .setColor(when (level) { "red" -> 0xFFD32F2F.toInt(); "orange" -> 0xFFF57C00.toInt(); else -> 0xFF2E7D6B.toInt() })
      .setGroup(GROUP)
      .setAutoCancel(true)
      .setSilent(quiet)
      .setContentIntent(QuakeWatchService.launchIntent(ctx))
      .build()
    try { NotificationManagerCompat.from(ctx).notify(x.optString("id").hashCode(), n) } catch (_: SecurityException) { }
  }

  private fun summary(ctx: Context, more: Int, en: Boolean, quiet: Boolean) {
    val text = if (en) "$more more disaster alert(s) — open Alerts" else "$more afet uyarısı daha — Uyarılar'da gör"
    val n = NotificationCompat.Builder(ctx, CHANNEL)
      .setSmallIcon(QuakeWatchService.iconId(ctx))
      .setContentTitle(if (en) "Disaster alerts" else "Afet uyarıları")
      .setContentText(text)
      .setGroup(GROUP)
      .setGroupSummary(true)
      .setAutoCancel(true)
      .setSilent(true)
      .setContentIntent(QuakeWatchService.launchIntent(ctx))
      .build()
    try { NotificationManagerCompat.from(ctx).notify(7200, n) } catch (_: SecurityException) { }
  }

  fun ensureChannel(ctx: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val nm = ctx.getSystemService(NotificationManager::class.java)
    if (nm.getNotificationChannel(OLD_CHANNEL) != null) nm.deleteNotificationChannel(OLD_CHANNEL)
    if (nm.getNotificationChannel(CHANNEL) != null) return
    // IMPORTANCE_HIGH: ekranın üstünde açılır (heads-up) bildirim.
    val ch = NotificationChannel(CHANNEL, "Afet uyarıları", NotificationManager.IMPORTANCE_HIGH)
    ch.description = "Kasırga, sel, hortum, volkan, orman yangını, tsunami ve ulusal meteoroloji/afet kurumu uyarıları"
    ch.enableVibration(true)
    ch.vibrationPattern = longArrayOf(0, 400, 200, 400)
    nm.createNotificationChannel(ch)
  }
}
