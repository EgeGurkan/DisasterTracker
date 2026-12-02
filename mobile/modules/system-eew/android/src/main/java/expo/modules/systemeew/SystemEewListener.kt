package expo.modules.systemeew

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

/**
 * Android'in kendi deprem uyarılarını (Google Play Hizmetleri "Android Deprem Uyarı Sistemi" ve
 * hücresel yayın / ETWS acil durum uyarıları) dinler ve uygulamanın siren kanalında yeniden gösterir.
 * Sunucu gerekmez; uyarıyı Android üretir, uygulama yalnız aktarır.
 */
class SystemEewListener : NotificationListenerService() {

  override fun onNotificationPosted(sbn: StatusBarNotification?) {
    sbn ?: return
    if (sbn.packageName == packageName) return
    if (sbn.packageName !in SOURCE_PACKAGES) return
    val prefs = Store.prefs(this)
    if (!prefs.getBoolean(Store.KEY_FORWARD, true)) return

    val extras = sbn.notification.extras
    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
    if (!KEYWORDS.containsMatchIn("$title $text")) return

    // Aynı uyarı güncellenirken siren tekrar tekrar çalmasın.
    val dedupe = "${sbn.packageName}|${sbn.key}|$title"
    val now = System.currentTimeMillis()
    if (prefs.getString(Store.KEY_LAST_DEDUPE, null) == dedupe && now - prefs.getLong(Store.KEY_LAST_AT, 0) < 10 * 60_000) return

    val json = JSONObject()
      .put("source", sbn.packageName)
      .put("title", title)
      .put("text", text)
      .put("receivedAt", now)
    prefs.edit()
      .putString(Store.KEY_LAST_DEDUPE, dedupe)
      .putLong(Store.KEY_LAST_AT, now)
      .putString(Store.KEY_LAST_JSON, json.toString())
      .apply()

    forward(this, title, text, sbn.packageName)
    SystemEewModule.emit(json)
  }

  companion object {
    val SOURCE_PACKAGES = setOf(
      "com.google.android.gms",                 // Android Deprem Uyarı Sistemi
      "com.google.android.apps.safetyhub",      // Kişisel Güvenlik
      "com.android.cellbroadcastreceiver",      // Hücresel yayın / ETWS
      "com.google.android.cellbroadcastreceiver",
      "com.android.cellbroadcastreceiver.module",
      "com.samsung.android.cellbroadcastreceiver",
    )
    val KEYWORDS = Regex("deprem|sars[ıi]nt[ıi]|earthquake|shaking|seismic|tsunami", RegexOption.IGNORE_CASE)
    const val CHANNEL_ID = "erken-uyari"

    fun ensureChannel(ctx: Context) {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
      val nm = ctx.getSystemService(NotificationManager::class.java)
      if (nm.getNotificationChannel(CHANNEL_ID) != null) return
      val ch = NotificationChannel(CHANNEL_ID, "Erken uyarı (Android sistemi)", NotificationManager.IMPORTANCE_HIGH)
      ch.description = "Android deprem uyarı sisteminden gelen uyarıların aktarımı"
      ch.enableVibration(true)
      ch.vibrationPattern = longArrayOf(0, 1000, 500, 1000, 500, 1000)
      ch.setBypassDnd(true)
      ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
      ch.setSound(
        sirenUri(ctx),
        AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ALARM)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build(),
      )
      nm.createNotificationChannel(ch)
    }

    private fun sirenUri(ctx: Context): Uri {
      val id = ctx.resources.getIdentifier("siren", "raw", ctx.packageName)
      return if (id != 0) Uri.parse("android.resource://${ctx.packageName}/$id")
      else android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI
    }

    fun forward(ctx: Context, title: String, text: String, source: String) {
      ensureChannel(ctx)
      val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
      val pi = launch?.let {
        PendingIntent.getActivity(ctx, 7001, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      }
      val from = when {
        source == "test" -> "test"
        source.contains("cellbroadcast") -> "hücresel acil durum yayını"
        else -> "Android deprem uyarı sistemi"
      }
      val body = "${text.ifBlank { title }}\nÇök, Kapan, Tutun. Kaynak: $from"
      val iconId = ctx.resources.getIdentifier("notification_icon", "drawable", ctx.packageName)
        .takeIf { it != 0 } ?: ctx.applicationInfo.icon
      val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
        .setSmallIcon(iconId)
        .setContentTitle("Sarsıntı uyarısı · ${title.ifBlank { "deprem" }}")
        .setContentText(body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setAutoCancel(true)
        .apply { if (pi != null) setContentIntent(pi) }
        .build()
      try {
        NotificationManagerCompat.from(ctx).notify(7001, n)
      } catch (_: SecurityException) {
        // Bildirim izni verilmemiş.
      }
    }
  }
}

internal object Store {
  const val NAME = "system_eew"
  const val KEY_FORWARD = "forward"
  const val KEY_LAST_JSON = "last"
  const val KEY_LAST_DEDUPE = "lastDedupe"
  const val KEY_LAST_AT = "lastAt"
  const val KEY_ALWAYS_ON = "alwaysOn"
  const val KEY_WATCH_CFG = "watchCfg"
  const val KEY_WATCH_SENT = "watchSent"
  const val KEY_WATCH_LAST_OK = "watchLastOk"
  const val KEY_WATCH_LAST_NOTIFIED = "watchLastNotified"
  const val KEY_HAZ_CACHE = "hazCache"
  const val KEY_HAZ_SENT = "hazSent"
  const val KEY_OFFICIAL = "officialAlerts"
  /** Sürekli izleme varsayılan olarak açık (kalıcı bildirim + 30 sn tarama). */
  const val ALWAYS_ON_DEFAULT = true
  fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}
