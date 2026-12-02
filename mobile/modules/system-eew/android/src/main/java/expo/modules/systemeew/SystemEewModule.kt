package expo.modules.systemeew

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import org.json.JSONObject

class SystemEewModule : Module() {
  private val ctx get() = requireNotNull(appContext.reactContext)

  override fun definition() = ModuleDefinition {
    Name("SystemEew")
    Events("onSystemAlert")

    OnCreate { instance = this@SystemEewModule }
    OnDestroy { if (instance === this@SystemEewModule) instance = null }

    Function("hasAccess") {
      NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    }

    Function("openAccessSettings") {
      var opened = false
      if (Build.VERSION.SDK_INT >= 30) {
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
          .putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            ComponentName(ctx, SystemEewListener::class.java).flattenToString(),
          )
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        opened = try { ctx.startActivity(detail); true } catch (_: Exception) { false }
      }
      if (!opened) {
        ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      }
    }

    Function("setForward") { on: Boolean ->
      Store.prefs(ctx).edit().putBoolean(Store.KEY_FORWARD, on).apply()
    }

    Function("getForward") { Store.prefs(ctx).getBoolean(Store.KEY_FORWARD, true) }

    Function("getLastAlert") { Store.prefs(ctx).getString(Store.KEY_LAST_JSON, null) }

    Function("setWatchConfig") { json: String ->
      Store.prefs(ctx).edit().putString(Store.KEY_WATCH_CFG, json).apply()
    }

    Function("setAlwaysOn") { on: Boolean ->
      Store.prefs(ctx).edit().putBoolean(Store.KEY_ALWAYS_ON, on).commit()
      if (on) QuakeWatchService.start(ctx) else QuakeWatchService.stop(ctx)
    }

    Function("getAlwaysOn") { Store.prefs(ctx).getBoolean(Store.KEY_ALWAYS_ON, Store.ALWAYS_ON_DEFAULT) }

    Function("getWatchInfo") {
      val p = Store.prefs(ctx)
      mapOf("lastOkAt" to p.getLong(Store.KEY_WATCH_LAST_OK, 0L).toDouble(), "lastNotifiedAt" to p.getLong(Store.KEY_WATCH_LAST_NOTIFIED, 0L).toDouble())
    }

    // Uygulama içi tarama ile sürekli izleme aynı "gönderildi" listesini paylaşır (aynı deprem için tek bildirim).
    Function("getWatchSent") { QuakeWatchService.sentJson(ctx) }

    Function("recordWatchSent") { t: Double, lat: Double, lon: Double ->
      QuakeWatchService.recordSent(ctx, t.toLong(), lat, lon)
    }

    Function("ensureWatchRunning") {
      if (Store.prefs(ctx).getBoolean(Store.KEY_ALWAYS_ON, Store.ALWAYS_ON_DEFAULT)) {
        try { QuakeWatchService.start(ctx) } catch (_: Exception) { }
      }
    }

    // Afet (GDACS) ve ulusal resmi uyarılar: arka plan iş parçacığında tarar, gösterilen bildirim sayısını döner.
    AsyncFunction("checkHazards") { force: Boolean ->
      HazardWatch.check(ctx, force)
    }

    // Afetler listesinden (JS) gelen olayları birleştirir ve gerekiyorsa bildirir.
    AsyncFunction("ingestHazards") { json: String ->
      HazardWatch.ingest(ctx, json)
    }

    Function("getOfficialAlerts") { Store.prefs(ctx).getString(Store.KEY_OFFICIAL, "[]") }

    // Gömülü web arayüzünü (assets/web/index.html) okur; WebView onu https kökenle açar.
    AsyncFunction("readWebHtml") {
      ctx.assets.open("web/index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    Function("testForward") {
      SystemEewListener.forward(ctx, "TEST · deneme", "TEST · Bu bir aktarım denemesidir, gerçek uyarı değildir.", "test")
    }
  }

  companion object {
    @Volatile private var instance: SystemEewModule? = null

    fun emit(json: JSONObject) {
      instance?.sendEvent("onSystemAlert", mapOf("json" to json.toString()))
    }
  }
}
