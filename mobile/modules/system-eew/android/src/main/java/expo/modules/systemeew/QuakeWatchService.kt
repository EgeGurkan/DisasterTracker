package expo.modules.systemeew

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sürekli izleme: ön plan hizmeti 30 saniyede bir AFAD, EMSC ve USGS'yi doğrudan sorgular,
 * web arayüzünden gelen tercihlerle eşleştirir ve eşleşen her deprem için bir kez bildirim gösterir.
 * Uygulama kapalıyken ve telefon yeniden başladıktan sonra da çalışır. Sunucu gerekmez.
 */
class QuakeWatchService : Service() {
  private lateinit var thread: HandlerThread
  private lateinit var handler: Handler
  private var wakeLock: PowerManager.WakeLock? = null

  private val tick = object : Runnable {
    override fun run() {
      try { check(this@QuakeWatchService) } catch (_: Throwable) { }
      try { HazardWatch.check(this@QuakeWatchService) } catch (_: Throwable) { }
      // Kalıcı bildirimi güncelle (Android 14+ kullanıcı kaydırıp kapatırsa bir sonraki taramada geri gelir).
      try { NotificationManagerCompat.from(this@QuakeWatchService).notify(STATUS_ID, statusNotification(this@QuakeWatchService)) } catch (_: SecurityException) { }
      handler.postDelayed(this, INTERVAL_MS)
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    thread = HandlerThread("afet-quake-watch").apply { start() }
    handler = Handler(thread.looper)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (!Store.prefs(this).getBoolean(Store.KEY_ALWAYS_ON, Store.ALWAYS_ON_DEFAULT)) { stopSelf(); return START_NOT_STICKY }
    startInForeground()
    if (wakeLock == null) {
      // Doze sırasında da zamanlayıcının işlemesi için CPU uyanık tutulur.
      wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "afet:quakeWatch").apply { setReferenceCounted(false); acquire() }
    }
    handler.removeCallbacks(tick)
    handler.post(tick)
    return START_STICKY
  }

  override fun onDestroy() {
    handler.removeCallbacks(tick)
    thread.quitSafely()
    wakeLock?.let { if (it.isHeld) it.release() }
    wakeLock = null
    super.onDestroy()
  }

  private fun startInForeground() {
    val n = statusNotification(this)
    if (Build.VERSION.SDK_INT >= 34) {
      startForeground(STATUS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
      startForeground(STATUS_ID, n)
    }
  }

  companion object {
    const val INTERVAL_MS = 30_000L
    /** v2: önceki kanal IMPORTANCE_MIN idi (bildirim panelinde gizli/küçültülmüş görünüyordu). Kanal önemi sonradan değiştirilemediği için yeni kimlik. */
    const val STATUS_CHANNEL = "deprem-izleme-v2"
    private const val OLD_STATUS_CHANNEL = "deprem-izleme"
    const val QUAKE_CHANNEL = "deprem"
    const val STATUS_ID = 7100
    private const val MAX_AGE_MS = 30 * 60_000L
    private const val ACTIVE_MAX_AGE_MS = 6 * 3600_000L

    fun statusNotification(ctx: Context): Notification {
      val store = Store.prefs(ctx)
      val en = try { JSONObject(store.getString(Store.KEY_WATCH_CFG, "{}")!!).optString("lang") == "en" } catch (_: Exception) { false }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(OLD_STATUS_CHANNEL) != null) nm.deleteNotificationChannel(OLD_STATUS_CHANNEL)
        if (nm.getNotificationChannel(STATUS_CHANNEL) == null) {
          val ch = NotificationChannel(STATUS_CHANNEL, if (en) "Monitoring status" else "İzleme durumu", NotificationManager.IMPORTANCE_LOW)
          ch.description = "Sürekli izleme açıkken görünen kalıcı bildirim"
          ch.setShowBadge(false)
          ch.setSound(null, null)
          ch.enableVibration(false)
          nm.createNotificationChannel(ch)
        }
      }
      val lastOk = store.getLong(Store.KEY_WATCH_LAST_OK, 0L)
      val hm = if (lastOk > 0) SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(lastOk)) else null
      val active = try { JSONArray(store.getString(Store.KEY_OFFICIAL, "[]")).length() } catch (_: Exception) { 0 }
      val title = if (en) "Earthquake & disaster monitoring on" else "Deprem ve afet izleme açık"
      val text = listOfNotNull(
        hm?.let { if (en) "Last check $it" else "Son kontrol $it" } ?: (if (en) "Starting…" else "Başlatılıyor…"),
        if (active > 0) (if (en) "$active active official alert(s)" else "$active etkin resmi uyarı") else null,
        "AFAD · EMSC · USGS · GDACS",
      ).joinToString(" · ")
      return NotificationCompat.Builder(ctx, STATUS_CHANNEL)
        .setSmallIcon(iconId(ctx))
        .setContentTitle(title)
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setShowWhen(false)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(launchIntent(ctx))
        .build()
    }

    fun start(ctx: Context) {
      ContextCompat.startForegroundService(ctx, Intent(ctx, QuakeWatchService::class.java))
    }

    fun stop(ctx: Context) {
      ctx.stopService(Intent(ctx, QuakeWatchService::class.java))
    }

    fun iconId(ctx: Context): Int =
      ctx.resources.getIdentifier("notification_icon", "drawable", ctx.packageName).takeIf { it != 0 } ?: ctx.applicationInfo.icon

    fun launchIntent(ctx: Context): PendingIntent? =
      ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
        PendingIntent.getActivity(ctx, 7101, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      }

    // ---------------- Kaynaklar ----------------
    private data class Quake(val src: String, val t: Long, val lat: Double, val lon: Double, val mag: Double?, val magType: String?, val place: String)

    private val isoNoZone = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    private fun get(url: String): String? {
      val c = URL(url).openConnection() as HttpURLConnection
      c.connectTimeout = 10_000
      c.readTimeout = 15_000
      c.setRequestProperty("Accept", "application/json")
      c.setRequestProperty("User-Agent", "afet-takip-android/0.1")
      return try {
        if (c.responseCode != 200) null else c.inputStream.bufferedReader().use { it.readText() }
      } finally { c.disconnect() }
    }

    private fun parseIso(s: String): Long? = try {
      val base = s.take(19)
      isoNoZone.parse(base)?.time?.let { ms ->
        // EMSC "....123Z" gibi milisaniye içerebilir; saniye hassasiyeti yeterli.
        ms
      }
    } catch (_: Exception) { null }

    private fun fetchAfad(now: Long): List<Quake> {
      val from = isoNoZone.format(Date(now - 45 * 60_000))
      val to = isoNoZone.format(Date(now + 60_000))
      val body = get("https://deprem.afad.gov.tr/apiv2/event/filter?start=$from&end=$to&format=json&orderby=timedesc&limit=200") ?: return emptyList()
      val arr = JSONArray(body)
      return (0 until arr.length()).mapNotNull { i ->
        val e = arr.getJSONObject(i)
        val t = parseIso(e.optString("date")) ?: return@mapNotNull null
        val lat = e.optString("latitude").toDoubleOrNull() ?: return@mapNotNull null
        val lon = e.optString("longitude").toDoubleOrNull() ?: return@mapNotNull null
        Quake("AFAD", t, lat, lon, e.optString("magnitude").toDoubleOrNull(), e.optString("type").ifBlank { null }, e.optString("location").ifBlank { "Bilinmeyen yer" })
      }
    }

    private fun fetchEmsc(now: Long): List<Quake> {
      val from = isoNoZone.format(Date(now - 45 * 60_000))
      val body = get("https://www.seismicportal.eu/fdsnws/event/1/query?format=json&starttime=$from&limit=300&orderby=time") ?: return emptyList()
      val f = JSONObject(body).optJSONArray("features") ?: return emptyList()
      return (0 until f.length()).mapNotNull { i ->
        val p = f.getJSONObject(i).getJSONObject("properties")
        val ev = p.optString("evtype")
        if (ev.isNotBlank() && ev !in setOf("ke", "se", "ue")) return@mapNotNull null
        val t = parseIso(p.optString("time")) ?: return@mapNotNull null
        val region = p.optString("flynn_region").lowercase(Locale.ENGLISH).split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.ENGLISH) } }
        Quake("EMSC", t, p.optDouble("lat"), p.optDouble("lon"), if (p.isNull("mag")) null else p.optDouble("mag"), p.optString("magtype").ifBlank { null }, region.ifBlank { "Bilinmeyen yer" })
      }
    }

    private fun fetchUsgs(): List<Quake> {
      val body = get("https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/2.5_hour.geojson") ?: return emptyList()
      val f = JSONObject(body).optJSONArray("features") ?: return emptyList()
      return (0 until f.length()).mapNotNull { i ->
        val o = f.getJSONObject(i)
        val p = o.getJSONObject("properties")
        if (p.optString("type") != "earthquake") return@mapNotNull null
        val c = o.getJSONObject("geometry").getJSONArray("coordinates")
        Quake("USGS", p.optLong("time"), c.getDouble(1), c.getDouble(0), if (p.isNull("mag")) null else p.optDouble("mag"), p.optString("magType").ifBlank { null }, p.optString("place").ifBlank { "Bilinmeyen yer" })
      }
    }

    private fun km(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
      val r = 6371.0
      val dLat = Math.toRadians(bLat - aLat)
      val dLon = Math.toRadians(bLon - aLon)
      val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLon / 2).pow(2)
      return 2 * r * asin(sqrt(h))
    }

    private fun inTurkey(lat: Double, lon: Double) = lat in 34.0..43.5 && lon in 24.0..46.0

    /** Aynı depremin farklı kurum kayıtlarını birleştirir; Türkiye'de AFAD, dünyada USGS özeti öncelikli. */
    private fun merge(all: List<Quake>): List<Quake> {
      val groups = mutableListOf<MutableList<Quake>>()
      for (q in all.sortedBy { it.t }) {
        val g = groups.firstOrNull { g -> g.none { it.src == q.src } && kotlin.math.abs(g[0].t - q.t) <= 30_000 && km(g[0].lat, g[0].lon, q.lat, q.lon) <= 100 }
        if (g != null) g.add(q) else groups.add(mutableListOf(q))
      }
      return groups.map { g ->
        val order = if (inTurkey(g[0].lat, g[0].lon)) listOf("AFAD", "EMSC", "USGS") else listOf("USGS", "EMSC", "AFAD")
        g.minByOrNull { order.indexOf(it.src) }!!
      }
    }

    // ---------------- Eşleştirme ----------------
    private data class Hit(val kind: String, val name: String, val km: Double)

    private fun magOk(m: Double?, min: Double) = m != null && (m * 10).roundToInt() / 10.0 >= min

    private fun lastKnown(ctx: Context): android.location.Location? {
      val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
      val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
      if (!fine && !coarse) return null
      return try {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
      } catch (_: SecurityException) { null }
    }

    private fun match(ctx: Context, q: Quake, p: JSONObject, now: Long): List<Hit> {
      val hits = mutableListOf<Hit>()
      p.optJSONArray("saved")?.let { arr ->
        for (i in 0 until arr.length()) {
          val l = arr.getJSONObject(i)
          if (!l.optBoolean("enabled", true)) continue
          val d = km(l.getDouble("lat"), l.getDouble("lon"), q.lat, q.lon)
          if (d <= l.optDouble("radiusKm", 100.0) && magOk(q.mag, l.optDouble("minMag", 3.5))) {
            val name = l.optString("label").ifBlank { l.optString("place") }
            hits.add(Hit("saved", name, d))
          }
        }
      }
      p.optJSONObject("active")?.let { a ->
        if (a.optBoolean("enabled")) {
          var lat: Double? = if (a.isNull("lat")) null else a.optDouble("lat")
          var lon: Double? = if (a.isNull("lon")) null else a.optDouble("lon")
          var at: Long? = a.optString("measuredAt").takeIf { it.isNotBlank() && it != "null" }?.let { parseIso(it) }
          lastKnown(ctx)?.let { loc -> if (at == null || loc.time > at!!) { lat = loc.latitude; lon = loc.longitude; at = loc.time } }
          if (lat != null && lon != null && at != null && now - at!! <= ACTIVE_MAX_AGE_MS) {
            val d = km(lat!!, lon!!, q.lat, q.lon)
            if (d <= a.optDouble("radiusKm", 100.0) && magOk(q.mag, a.optDouble("minMag", 3.5))) hits.add(Hit("active", "", d))
          }
        }
      }
      p.optJSONObject("world")?.let { w ->
        if (w.optBoolean("enabled") && magOk(q.mag, w.optDouble("minMag", 6.5)) && inScope(p, q.lat, q.lon)) hits.add(Hit("world", "", 0.0))
      }
      return hits
    }

    /** Bildirim kapsamı "seçili ülke" ise büyük depremler yalnız ülke sınırı içindeyse bildirilir. */
    private fun inScope(p: JSONObject, lat: Double, lon: Double): Boolean {
      val sc = p.optJSONObject("scope") ?: return true
      if (sc.optString("mode") != "country") return true
      val bb = sc.optJSONArray("bbox") ?: return true
      if (bb.length() != 4) return true
      return lat >= bb.optDouble(0) && lat <= bb.optDouble(1) && lon >= bb.optDouble(2) && lon <= bb.optDouble(3)
    }

    private fun inQuiet(p: JSONObject, now: Long): Boolean {
      val qh = p.optJSONObject("quietHours") ?: return false
      if (!qh.optBoolean("enabled")) return false
      val hm = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("Europe/Istanbul") }.format(Date(now))
      val s = qh.optString("start", "23:00"); val e = qh.optString("end", "07:00")
      return if (s <= e) hm >= s && hm < e else hm >= s || hm < e
    }

    private fun fmtKm(d: Double) = if (d < 10) String.format(Locale("tr"), "%.1f km", d) else "${d.roundToInt()} km"
    private fun fmtMag(q: Quake) = "M " + (q.mag?.let { String.format(Locale("tr"), "%.1f", it) } ?: "?") + (q.magType?.let { " ($it)" } ?: "")

    private fun text(q: Quake, hits: List<Hit>, en: Boolean): Pair<String, String> {
      val local = hits.filter { it.kind != "world" }.minByOrNull { it.km }
      val time = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(q.t))
      val title = when {
        local?.kind == "saved" -> if (en) "Earthquake ${fmtKm(local.km)} from ${local.name}" else "${local.name} yakınında deprem · ${fmtKm(local.km)}"
        local?.kind == "active" -> if (en) "Earthquake ${fmtKm(local.km)} from your location" else "Mevcut konumuna ${fmtKm(local.km)} uzaklıkta deprem"
        else -> if (en) "Major earthquake" else "Büyük deprem"
      }
      val body = listOf(fmtMag(q), time, q.place, (if (en) "Source: " else "Kaynak: ") + q.src).joinToString(" · ")
      return title to body
    }

    // ---------------- Gönderilenler (tek liste) ----------------
    // Uygulama içi tarama (JS) ve sürekli izleme hizmeti aynı listeyi kullanır: izleme açılıp kapansa da
    // bir deprem için ikinci bildirim gitmez.

    /** Son 6 saatte bildirilen depremler: [{t, lat, lon}]. */
    @Synchronized
    fun sentJson(ctx: Context): String = Store.prefs(ctx).getString(Store.KEY_WATCH_SENT, "[]") ?: "[]"

    /** JS taramasının gönderdiği bildirimi ortak listeye ekler. */
    @Synchronized
    fun recordSent(ctx: Context, t: Long, lat: Double, lon: Double) {
      val store = Store.prefs(ctx)
      val now = System.currentTimeMillis()
      val sent = try { JSONArray(store.getString(Store.KEY_WATCH_SENT, "[]")) } catch (_: Exception) { JSONArray() }
      val keep = JSONArray()
      for (i in 0 until sent.length()) { val s = sent.getJSONObject(i); if (now - s.getLong("t") < 6 * 3600_000) keep.put(s) }
      keep.put(JSONObject().put("t", t).put("lat", lat).put("lon", lon))
      store.edit().putString(Store.KEY_WATCH_SENT, keep.toString()).putLong(Store.KEY_WATCH_LAST_NOTIFIED, now).commit()
    }

    // ---------------- Tarama ----------------
    @Synchronized
    fun check(ctx: Context) {
      val store = Store.prefs(ctx)
      val cfgRaw = store.getString(Store.KEY_WATCH_CFG, null) ?: return
      val cfg = JSONObject(cfgRaw)
      if (!cfg.optBoolean("enabled", true)) return
      val prefs = cfg.optJSONObject("prefs") ?: return
      val en = cfg.optString("lang") == "en"
      val now = System.currentTimeMillis()

      val all = mutableListOf<Quake>()
      var ok = false
      for (f in listOf({ fetchAfad(now) }, { fetchEmsc(now) }, { fetchUsgs() })) {
        try { all += f(); ok = true } catch (_: Throwable) { }
      }
      if (!ok) return
      store.edit().putLong(Store.KEY_WATCH_LAST_OK, now).apply()

      val sent = JSONArray(store.getString(Store.KEY_WATCH_SENT, "[]"))
      val keep = JSONArray()
      for (i in 0 until sent.length()) { val s = sent.getJSONObject(i); if (now - s.getLong("t") < 6 * 3600_000) keep.put(s) }

      val quiet = inQuiet(prefs, now) || !prefs.optBoolean("sound", true)
      ensureQuakeChannel(ctx)
      for (q in merge(all)) {
        if (now - q.t > MAX_AGE_MS) continue
        var dup = false
        for (i in 0 until keep.length()) {
          val s = keep.getJSONObject(i)
          if (kotlin.math.abs(s.getLong("t") - q.t) <= 90_000 && km(s.getDouble("lat"), s.getDouble("lon"), q.lat, q.lon) <= 150) { dup = true; break }
        }
        if (dup) continue
        val hits = match(ctx, q, prefs, now)
        if (hits.isEmpty()) continue
        val (title, body) = text(q, hits, en)
        val n = NotificationCompat.Builder(ctx, QUAKE_CHANNEL)
          .setSmallIcon(iconId(ctx))
          .setContentTitle(title)
          .setContentText(body)
          .setStyle(NotificationCompat.BigTextStyle().bigText(body))
          .setPriority(NotificationCompat.PRIORITY_HIGH)
          .setAutoCancel(true)
          .setSilent(quiet)
          .setContentIntent(launchIntent(ctx))
          .build()
        try { NotificationManagerCompat.from(ctx).notify((q.t / 1000 % Int.MAX_VALUE).toInt(), n) } catch (_: SecurityException) { }
        keep.put(JSONObject().put("t", q.t).put("lat", q.lat).put("lon", q.lon))
        store.edit().putLong(Store.KEY_WATCH_LAST_NOTIFIED, now).apply()
      }
      store.edit().putString(Store.KEY_WATCH_SENT, keep.toString()).apply()
    }

    private fun ensureQuakeChannel(ctx: Context) {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
      val nm = ctx.getSystemService(NotificationManager::class.java)
      if (nm.getNotificationChannel(QUAKE_CHANNEL) != null) return
      val ch = NotificationChannel(QUAKE_CHANNEL, "Depremler", NotificationManager.IMPORTANCE_HIGH)
      ch.description = "Konumlarına yakın ve eşiğini aşan büyük depremler"
      nm.createNotificationChannel(ch)
    }
  }
}

/** Telefon yeniden başladığında ya da uygulama güncellendiğinde sürekli izlemeyi geri açar. */
class QuakeWatchBootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
    if (Store.prefs(context).getBoolean(Store.KEY_ALWAYS_ON, Store.ALWAYS_ON_DEFAULT)) {
      try { QuakeWatchService.start(context) } catch (_: Exception) { }
    }
  }
}
