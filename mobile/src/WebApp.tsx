// APK, web arayüzüyle birebir aynı olsun diye derlenmiş web sürümünü (assets/web/index.html) gösterir.
// CI, web'i `build:github` ile tek dosya olarak üretip Android assets klasörüne kopyalar.
// Sunucusuz bildirimler: web arayüzü tercihleri köprüyle buraya yollar; deprem taraması (quakeWatch)
// ve Android sistem erken uyarısı aktarımı (modules/system-eew) yerelde çalışır.
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, AppState, BackHandler, Linking, StatusBar, StyleSheet, View } from 'react-native';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { WebView, type WebViewMessageEvent } from 'react-native-webview';
import * as Notifications from 'expo-notifications';
import * as Location from 'expo-location';
import { ensureChannels, loadPrefs, loadStatus, runHazardIngest, runQuakeCheck, savePrefs, CH_QUAKE, type StoredPrefs } from './quakeWatch';
import { registerQuakeTask } from './backgroundTask';
import * as SystemEew from '../modules/system-eew';

// file:// kökeni harita karolarını, yer aramayı ve bazı kaynakları engeller; gömülü sayfa gerçek https kökenle açılır.
// Sayfa APK içindeki assets/web/index.html dosyasından okunur (JS paketine gömülmez).
const BASE_URL = 'https://egegurkan.github.io/DisasterTracker/';
const FILE_SOURCE = { uri: 'file:///android_asset/web/index.html' };
const FOREGROUND_INTERVAL_MS = 60_000;

Notifications.setNotificationHandler({
  handleNotification: async () => ({ shouldShowBanner: true, shouldShowList: true, shouldPlaySound: true, shouldSetBadge: false }),
});

type FromWeb =
  | { type: 'hello' }
  | { type: 'getPrefs' }
  | { type: 'prefs'; data: StoredPrefs }
  | { type: 'requestPermission' }
  | { type: 'test' }
  | { type: 'checkNow' }
  | { type: 'checkHazards' }
  | { type: 'eewOpenAccess' }
  | { type: 'eewSetForward'; on: boolean }
  | { type: 'eewTest' }
  | { type: 'setAlwaysOn'; on: boolean }
  | { type: 'requestBackgroundLocation' }
  | { type: 'geo'; id: number; highAccuracy?: boolean; maxAge?: number; lang?: string };

// WebView'in kendi konum izni akışı (react-native-webview) yalnız ACCESS_FINE_LOCATION ister; Android 12+
// bunu COARSE olmadan yok sayar, "yaklaşık konum" seçilirse de reddedilmiş sayar. Bu yüzden sayfadaki
// navigator.geolocation, expo-location kullanan yerel köprüyle değiştirilir.
const GEO_SHIM = `(function(){
  if (window.__afetGeoShim || !window.ReactNativeWebView) return; window.__afetGeoShim = true;
  var seq = 0, pending = {}, watches = {};
  function err(code, msg){ return { code: code, message: msg || '', PERMISSION_DENIED: 1, POSITION_UNAVAILABLE: 2, TIMEOUT: 3 }; }
  function ask(opts, ok, fail){
    var id = ++seq, done = false, t = null;
    var timeout = opts && typeof opts.timeout === 'number' && isFinite(opts.timeout) ? Math.max(opts.timeout, 30000) : 0;
    pending[id] = function(r){ if (done) return; done = true; if (t) clearTimeout(t); delete pending[id];
      if (r && r.coords) { ok && ok(r); } else { fail && fail(err((r && r.code) || 2, r && r.message)); } };
    if (timeout) t = setTimeout(function(){ if (pending[id]) pending[id]({ code: 3, message: 'Timeout' }); }, timeout);
    window.ReactNativeWebView.postMessage(JSON.stringify({ type: 'geo', id: id, highAccuracy: !!(opts && opts.enableHighAccuracy), maxAge: (opts && opts.maximumAge) || 0, lang: document.documentElement.lang || '' }));
  }
  window.__afetGeo = function(id, r){ var f = pending[id]; if (f) f(r); };
  var geo = {
    getCurrentPosition: function(ok, fail, opts){ ask(opts, ok, fail); },
    watchPosition: function(ok, fail, opts){ var w = ++seq + 100000; watches[w] = setInterval(function(){ if (watches[w]) ask(opts, ok, fail); }, 15000); ask(opts, ok, fail); return w; },
    clearWatch: function(w){ if (watches[w]) { clearInterval(watches[w]); delete watches[w]; } }
  };
  try { Object.defineProperty(Navigator.prototype, 'geolocation', { configurable: true, get: function(){ return geo; } }); } catch (e) {}
  try { Object.defineProperty(navigator, 'geolocation', { configurable: true, get: function(){ return geo; } }); } catch (e) {}
})(); true;`;

type GeoReply = { code: number; message: string } | { timestamp: number; coords: Record<string, number | null> };

async function nativePosition(highAccuracy: boolean, maxAge: number): Promise<GeoReply> {
  let perm = await Location.getForegroundPermissionsAsync();
  if (!perm.granted && perm.canAskAgain) perm = await Location.requestForegroundPermissionsAsync();
  if (!perm.granted) return { code: 1, message: 'Permission denied' };
  if (!(await Location.hasServicesEnabledAsync().catch(() => true))) {
    // Konum servisleri kapalıysa Android'in "Konumu aç" penceresini göster.
    await Location.enableNetworkProviderAsync().catch(() => {});
    if (!(await Location.hasServicesEnabledAsync().catch(() => false))) return { code: 2, message: 'Location services off' };
  }
  const toWeb = (p: Location.LocationObject): GeoReply => ({
    timestamp: p.timestamp,
    coords: {
      latitude: p.coords.latitude, longitude: p.coords.longitude, accuracy: p.coords.accuracy ?? 1000,
      altitude: p.coords.altitude ?? null, altitudeAccuracy: p.coords.altitudeAccuracy ?? null,
      heading: p.coords.heading ?? null, speed: p.coords.speed ?? null,
    },
  });
  if (maxAge > 0) {
    const last = await Location.getLastKnownPositionAsync({ maxAge }).catch(() => null);
    if (last) return toWeb(last);
  }
  try {
    return toWeb(await Location.getCurrentPositionAsync({ accuracy: highAccuracy ? Location.Accuracy.High : Location.Accuracy.Balanced }));
  } catch {
    const last = await Location.getLastKnownPositionAsync().catch(() => null);
    return last ? toWeb(last) : { code: 2, message: 'Position unavailable' };
  }
}

type LocationAccess = 'always' | 'foreground' | 'denied' | 'default';

async function locationAccess(): Promise<LocationAccess> {
  const fg = await Location.getForegroundPermissionsAsync().catch(() => null);
  if (!fg?.granted) return fg && !fg.canAskAgain ? 'denied' : 'default';
  const bg = await Location.getBackgroundPermissionsAsync().catch(() => null);
  return bg?.granted ? 'always' : 'foreground';
}

// "Her zaman izin ver" Android 11+ sistemde ayrı adımdır: önce uygulama kullanılırken izni alınır, ardından
// arka plan isteği uygulamanın konum izni sayfasını açar. İkisi aynı anda istenirse Android ikisini de yok sayar.
async function requestBackgroundLocation(): Promise<void> {
  let fg = await Location.getForegroundPermissionsAsync();
  if (!fg.granted && fg.canAskAgain) fg = await Location.requestForegroundPermissionsAsync();
  if (!fg.granted) { await Linking.openSettings().catch(() => {}); return; }
  const bg = await Location.getBackgroundPermissionsAsync();
  if (bg.granted) return;
  const r = bg.canAskAgain ? await Location.requestBackgroundPermissionsAsync().catch(() => null) : null;
  if (!r?.granted && !(r?.canAskAgain ?? false)) await Linking.openSettings().catch(() => {});
}

// İlk konum isteğinde "uygulama kullanılırken" izni verildikten hemen sonra "Her zaman izin ver" adımı açıklamayla
// bir kez önerilir; kullanıcı ayarlarda kendisi aramak zorunda kalmaz. Reddederse Ayarlar → Bildirimler'deki uyarı kalır.
const BG_OFFERED_KEY = 'afet.bgLocationOffered';
let bgOfferBusy = false;

async function offerBackgroundLocation(lang: string): Promise<boolean> {
  if (bgOfferBusy) return false;
  bgOfferBusy = true;
  try {
    if (await AsyncStorage.getItem(BG_OFFERED_KEY)) return false;
    const fg = await Location.getForegroundPermissionsAsync();
    if (!fg.granted) return false;
    const bg = await Location.getBackgroundPermissionsAsync();
    if (bg.granted) { await AsyncStorage.setItem(BG_OFFERED_KEY, '1'); return false; }
    const en = !lang.toLowerCase().startsWith('tr');
    const ok = await new Promise<boolean>((resolve) => {
      Alert.alert(
        en ? 'Alerts while the app is closed' : 'Uygulama kapalıyken uyarı',
        en
          ? 'To be notified about earthquakes near where you are even when the app is closed, choose "Allow all the time" on the next screen. Your location stays on this phone.'
          : 'Uygulama kapalıyken de bulunduğun yere yakın depremler için bildirim alabilmen için açılacak ekranda "Her zaman izin ver"i seç. Konumun bu telefonda kalır.',
        [
          { text: en ? 'Not now' : 'Şimdi değil', style: 'cancel', onPress: () => resolve(false) },
          { text: en ? 'Continue' : 'Devam', onPress: () => resolve(true) },
        ],
        { cancelable: true, onDismiss: () => resolve(false) },
      );
    });
    await AsyncStorage.setItem(BG_OFFERED_KEY, '1');
    if (!ok) return false;
    const r = bg.canAskAgain ? await Location.requestBackgroundPermissionsAsync().catch(() => null) : null;
    if (!r?.granted && !(r?.canAskAgain ?? false)) await Linking.openSettings().catch(() => {});
    return true;
  } finally {
    bgOfferBusy = false;
  }
}

export default function WebApp() {
  const ref = useRef<WebView>(null);
  const canGoBack = useRef(false);
  const [source, setSource] = useState<{ html: string; baseUrl: string } | { uri: string } | null>(null);
  useEffect(() => {
    void SystemEew.readWebHtml().then((html) => setSource(html ? { html, baseUrl: BASE_URL } : FILE_SOURCE));
  }, []);

  const sendStatus = useCallback(async () => {
    const perm = await Notifications.getPermissionsAsync().catch(() => null);
    const status = {
      type: 'status',
      permission: perm?.granted ? 'granted' : perm?.canAskAgain === false ? 'denied' : 'default',
      eewAvailable: SystemEew.systemEewAvailable,
      eewAccess: SystemEew.hasAccess(),
      eewForward: SystemEew.getForward(),
      lastSystemAlert: SystemEew.getLastAlert(),
      alwaysOn: SystemEew.getAlwaysOn(),
      officialAlerts: SystemEew.getOfficialAlerts(),
      location: await locationAccess(),
      watch: await loadStatus(),
    };
    // Sürekli izleme açıkken son kontrol zamanını yerel hizmetten al.
    const info = status.alwaysOn ? SystemEew.getWatchInfo() : null;
    if (info) {
      if (info.lastOkAt > 0) status.watch.lastOkAt = new Date(info.lastOkAt).toISOString();
      if (info.lastNotifiedAt > 0) status.watch.lastNotified = new Date(info.lastNotifiedAt).toISOString();
    }
    ref.current?.injectJavaScript(`window.__afetNative && window.__afetNative(${JSON.stringify(status)}); true;`);
  }, []);

  useEffect(() => {
    void ensureChannels().catch(() => {});
    void registerQuakeTask();
    // Android 13+: izin yoksa kalıcı izleme bildirimi ve uyarılar görünmez; ilk açılışta izin istenir.
    void (async () => {
      const perm = await Notifications.getPermissionsAsync().catch(() => null);
      if (perm && !perm.granted && perm.canAskAgain) await Notifications.requestPermissionsAsync().catch(() => null);
      SystemEew.ensureWatchRunning();
      void sendStatus();
    })();
    const back = BackHandler.addEventListener('hardwareBackPress', () => {
      if (canGoBack.current) { ref.current?.goBack(); return true; }
      return false;
    });
    let timer: ReturnType<typeof setInterval> | null = null;
    const start = () => {
      if (timer) return;
      void runQuakeCheck().catch(() => {}).finally(() => { void sendStatus(); });
      timer = setInterval(() => { void runQuakeCheck().catch(() => {}).finally(() => { void sendStatus(); }); }, FOREGROUND_INTERVAL_MS);
    };
    const stop = () => { if (timer) clearInterval(timer); timer = null; };
    start();
    const app = AppState.addEventListener('change', (s) => {
      if (s === 'active') { start(); void sendStatus(); } else stop();
    });
    const offAlert = SystemEew.onSystemAlert(() => { void sendStatus(); });
    return () => { back.remove(); app.remove(); offAlert(); stop(); };
  }, [sendStatus]);

  const onMessage = useCallback(async (e: WebViewMessageEvent) => {
    let msg: FromWeb;
    try { msg = JSON.parse(e.nativeEvent.data) as FromWeb; } catch { return; }
    if (msg.type === 'geo') {
      const r = await nativePosition(!!msg.highAccuracy, Number(msg.maxAge) || 0).catch((): GeoReply => ({ code: 2, message: 'Position unavailable' }));
      ref.current?.injectJavaScript(`window.__afetGeo && window.__afetGeo(${Number(msg.id)}, ${JSON.stringify(r)}); true;`);
      if ('coords' in r) void offerBackgroundLocation(msg.lang ?? '').then((asked) => { if (asked) void sendStatus(); });
      return;
    }
    switch (msg.type) {
      case 'prefs':
        await savePrefs(msg.data);
        // Kapsam/ülke değiştiyse resmi uyarı listesi yeniden hesaplanır (gerekirse yeniden çekilir).
        void runHazardIngest(false).finally(() => { void sendStatus(); });
        break;
      case 'getPrefs': {
        const p = await loadPrefs();
        ref.current?.injectJavaScript(`window.__afetNativeRestore && window.__afetNativeRestore(${JSON.stringify(p)}); true;`);
        break;
      }
      case 'requestPermission':
        await Notifications.requestPermissionsAsync().catch(() => null);
        break;
      case 'test':
        await Notifications.scheduleNotificationAsync({
          content: { title: 'TEST · Bildirim denemesi', body: 'Deprem bildirimleri bu telefonda çalışıyor.' },
          trigger: { channelId: CH_QUAKE },
        }).catch(() => {});
        break;
      case 'checkNow':
        await runQuakeCheck().catch(() => {});
        await runHazardIngest(true).catch(() => 0);
        break;
      case 'checkHazards':
        await runHazardIngest(true).catch(() => 0);
        break;
      case 'eewOpenAccess':
        SystemEew.openAccessSettings();
        break;
      case 'eewSetForward':
        SystemEew.setForward(msg.on);
        break;
      case 'eewTest':
        SystemEew.testForward();
        break;
      case 'setAlwaysOn':
        if (msg.on) await Notifications.requestPermissionsAsync().catch(() => null);
        SystemEew.setAlwaysOn(msg.on);
        break;
      case 'requestBackgroundLocation':
        await requestBackgroundLocation().catch(() => {});
        break;
    }
    await sendStatus();
  }, [sendStatus]);

  return (
    <View style={styles.root}>
      <StatusBar barStyle="light-content" backgroundColor="#0A1729" />
      {source && <WebView
        ref={ref}
        source={source}
        originWhitelist={['*']}
        allowFileAccess
        allowUniversalAccessFromFileURLs
        javaScriptEnabled
        domStorageEnabled
        geolocationEnabled
        injectedJavaScriptBeforeContentLoaded={GEO_SHIM}
        injectedJavaScript={GEO_SHIM}
        setSupportMultipleWindows={false}
        onMessage={onMessage}
        onLoadEnd={() => { void sendStatus(); }}
        onNavigationStateChange={(s) => { canGoBack.current = s.canGoBack; }}
        style={styles.web}
      />}
    </View>
  );
}

const styles = StyleSheet.create({ root: { flex: 1, backgroundColor: '#0A1729' }, web: { flex: 1, backgroundColor: '#0A1729' } });
