// APK, web arayüzüyle birebir aynı olsun diye derlenmiş web sürümünü (assets/web/index.html) gösterir.
// CI, web'i `build:github` ile tek dosya olarak üretip Android assets klasörüne kopyalar.
// Sunucusuz bildirimler: web arayüzü tercihleri köprüyle buraya yollar; deprem taraması (quakeWatch)
// ve Android sistem erken uyarısı aktarımı (modules/system-eew) yerelde çalışır.
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { AppState, BackHandler, StatusBar, StyleSheet, View } from 'react-native';
import { WebView, type WebViewMessageEvent } from 'react-native-webview';
import * as Notifications from 'expo-notifications';
import { ensureChannels, loadPrefs, loadStatus, runQuakeCheck, savePrefs, CH_QUAKE, type StoredPrefs } from './quakeWatch';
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
  | { type: 'eewOpenAccess' }
  | { type: 'eewSetForward'; on: boolean }
  | { type: 'eewTest' }
  | { type: 'setAlwaysOn'; on: boolean };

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
    SystemEew.ensureWatchRunning();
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
    switch (msg.type) {
      case 'prefs':
        await savePrefs(msg.data);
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
    }
    await sendStatus();
  }, [sendStatus]);

  return (
    <View style={styles.root}>
      <StatusBar barStyle="light-content" backgroundColor="#0A1324" />
      {source && <WebView
        ref={ref}
        source={source}
        originWhitelist={['*']}
        allowFileAccess
        allowUniversalAccessFromFileURLs
        javaScriptEnabled
        domStorageEnabled
        geolocationEnabled
        setSupportMultipleWindows={false}
        onMessage={onMessage}
        onLoadEnd={() => { void sendStatus(); }}
        onNavigationStateChange={(s) => { canGoBack.current = s.canGoBack; }}
        style={styles.web}
      />}
    </View>
  );
}

const styles = StyleSheet.create({ root: { flex: 1, backgroundColor: '#0A1324' }, web: { flex: 1, backgroundColor: '#0A1324' } });
