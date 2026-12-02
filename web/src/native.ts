// Android uygulaması (WebView) köprüsü. APK içinde bildirimleri sunucu olmadan telefon üretir:
// tercihler buradan yerel tarafa gönderilir, yerel taraf durumunu window.__afetNative ile geri bildirir.

import { getState, setState, subscribe } from './state.ts';
import { sanitizePrefs } from '../../shared/src/defaults.ts';
import type { DevicePrefs, Lang, OfficialAlert } from '../../shared/src/types.ts';

const STATE_KEY = 'afet:v1';

interface RNWebView { postMessage(data: string): void }
const rn = (): RNWebView | undefined => (window as unknown as { ReactNativeWebView?: RNWebView }).ReactNativeWebView;

export const NATIVE: boolean = typeof window !== 'undefined' && !!rn();

export interface SystemAlert { source: string; title: string; text: string; receivedAt: number }
export interface NativeStatus {
  permission: 'granted' | 'denied' | 'default';
  eewAvailable: boolean;
  eewAccess: boolean;
  eewForward: boolean;
  lastSystemAlert: SystemAlert | null;
  /** Sürekli izleme (30 sn). Kapalıyken açıkken 1 dk, kapalıyken ~15 dk. */
  alwaysOn: boolean;
  /** Telefonda izlenen etkin resmi uyarılar (GDACS + ulusal kurumlar). */
  officialAlerts?: OfficialAlert[];
  /** Konum izni: always = "Her zaman izin ver" (uygulama kapalıyken de mevcut konum kullanılır). */
  location?: 'always' | 'foreground' | 'denied' | 'default';
  watch: { lastRunAt: string | null; lastOkAt: string | null; lastError: string | null; lastNotified: string | null };
}

let status: NativeStatus | null = null;
const subs = new Set<(s: NativeStatus) => void>();

export function nativeStatus(): NativeStatus | null { return status; }
export function onNativeStatus(f: (s: NativeStatus) => void): () => void {
  subs.add(f);
  return () => { subs.delete(f); };
}

export function postNative(msg: Record<string, unknown>): void {
  try { rn()?.postMessage(JSON.stringify(msg)); } catch { /* yoksay */ }
}

const NOTIFY_KEY = 'afet:nativeNotify';
export function nativeNotifyEnabled(): boolean {
  try { return localStorage.getItem(NOTIFY_KEY) !== '0'; } catch { return true; }
}
export function setNativeNotifyEnabled(on: boolean): void {
  try { localStorage.setItem(NOTIFY_KEY, on ? '1' : '0'); } catch { /* yoksay */ }
  syncPrefs();
}

function syncPrefs(): void {
  const s = getState();
  postNative({ type: 'prefs', data: { prefs: s.prefs, lang: s.lang, enabled: nativeNotifyEnabled() } });
}

export function initNativeBridge(): void {
  if (!NATIVE) return;
  (window as unknown as { __afetNative: (s: { type: string } & NativeStatus) => void }).__afetNative = (s) => {
    if (s?.type !== 'status') return;
    status = s;
    subs.forEach((f) => f(s));
  };
  let last = '';
  const push = () => {
    const s = getState();
    const key = JSON.stringify([s.prefs, s.lang, nativeNotifyEnabled()]);
    if (key === last) return;
    last = key;
    syncPrefs();
  };
  const begin = () => { push(); subscribe(push); postNative({ type: 'hello' }); };

  // Bu kökende kayıt yoksa (ilk açılış ya da önceki file:// sürümünden geçiş) telefondaki tercihleri geri yükle;
  // aksi halde varsayılan tercihler telefondakilerin üzerine yazılırdı.
  let fresh = false;
  try { fresh = localStorage.getItem(STATE_KEY) == null; } catch { fresh = false; }
  if (!fresh) { begin(); return; }
  let started = false;
  const start = () => { if (!started) { started = true; begin(); } };
  (window as unknown as { __afetNativeRestore: (d: { prefs?: DevicePrefs; lang?: Lang; enabled?: boolean } | null) => void }).__afetNativeRestore = (d) => {
    if (d?.prefs) {
      setState((s) => ({ prefs: sanitizePrefs({ ...d.prefs, lang: s.lang }) }));
      if (d.enabled === false) { try { localStorage.setItem(NOTIFY_KEY, '0'); } catch { /* yoksay */ } }
    }
    start();
  };
  postNative({ type: 'getPrefs' });
  setTimeout(start, 3000);
}
