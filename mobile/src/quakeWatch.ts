// Sunucusuz deprem bildirimi: AFAD, EMSC ve USGS doğrudan telefondan çekilir, kayıtlar birleştirilir ve
// web arayüzünden gelen tercihlerle (kayıtlı konumlar, mevcut konum, büyük deprem eşiği) shared/match.ts
// kurallarıyla eşleştirilir. Eşleşen her olay için bir kez yerel bildirim gösterilir.
// Uygulama açıkken dakikada bir, kapalıyken Android'in izin verdiği aralıkla (en sık ~15 dk) çalışır.

import AsyncStorage from '@react-native-async-storage/async-storage';
import * as Notifications from 'expo-notifications';
import * as Location from 'expo-location';
import type { DevicePrefs, Lang, SourceId, SourceRecord } from '../../shared/src/types';
import { sanitizePrefs } from '../../shared/src/defaults';
import { pickMergeTarget, summarize } from '../../shared/src/merge';
import { buildCatalogText, inQuietHours, matchCatalogEvent, MAX_NOTIFY_AGE_MS } from '../../shared/src/match';
import { haversineKm } from '../../shared/src/geo';
import { fetchAfad, fetchEmsc, fetchUsgs } from '../../server/src/sources/adapters';
import * as SystemEew from '../modules/system-eew';

// Hermes'te AbortSignal.timeout olmayabilir; adaptörler bunu kullanır.
if (typeof (AbortSignal as unknown as { timeout?: unknown }).timeout !== 'function') {
  (AbortSignal as unknown as { timeout: (ms: number) => AbortSignal }).timeout = (ms: number) => {
    const c = new AbortController();
    setTimeout(() => c.abort(), ms);
    return c.signal;
  };
}

const PREFS_KEY = 'native:prefs';
const SENT_KEY = 'native:sent';
const STATUS_KEY = 'native:watchStatus';

export const CH_QUAKE = 'deprem';
export const CH_EEW = 'erken-uyari';

export interface StoredPrefs { prefs: DevicePrefs; lang: Lang; enabled: boolean }
export interface WatchStatus { lastRunAt: string | null; lastOkAt: string | null; lastError: string | null; lastNotified: string | null }

interface Sent { t: number; lat: number; lon: number; mag: number | null }

export async function savePrefs(p: StoredPrefs): Promise<void> {
  await AsyncStorage.setItem(PREFS_KEY, JSON.stringify(p));
  SystemEew.setWatchConfig(JSON.stringify(p));
}

export async function loadPrefs(): Promise<StoredPrefs | null> {
  try {
    const raw = await AsyncStorage.getItem(PREFS_KEY);
    if (!raw) return null;
    const j = JSON.parse(raw) as Partial<StoredPrefs>;
    return { prefs: sanitizePrefs(j.prefs ?? {}), lang: j.lang === 'en' ? 'en' : 'tr', enabled: j.enabled !== false };
  } catch { return null; }
}

export async function loadStatus(): Promise<WatchStatus> {
  try {
    const raw = await AsyncStorage.getItem(STATUS_KEY);
    if (raw) return JSON.parse(raw) as WatchStatus;
  } catch { /* yoksay */ }
  return { lastRunAt: null, lastOkAt: null, lastError: null, lastNotified: null };
}

async function saveStatus(patch: Partial<WatchStatus>): Promise<void> {
  const cur = await loadStatus();
  await AsyncStorage.setItem(STATUS_KEY, JSON.stringify({ ...cur, ...patch }));
}

export async function ensureChannels(): Promise<void> {
  await Notifications.setNotificationChannelAsync(CH_QUAKE, {
    name: 'Depremler',
    description: 'Konumlarına yakın ve eşiğini aşan büyük depremler',
    importance: Notifications.AndroidImportance.HIGH,
    vibrationPattern: [0, 300, 200, 300],
    sound: 'default',
  });
  await Notifications.setNotificationChannelAsync(CH_EEW, {
    name: 'Erken uyarı (Android sistemi)',
    description: 'Android deprem uyarı sisteminden gelen uyarıların aktarımı',
    importance: Notifications.AndroidImportance.MAX,
    sound: 'siren.wav',
    vibrationPattern: [0, 1000, 500, 1000, 500, 1000],
    bypassDnd: true,
    lockscreenVisibility: Notifications.AndroidNotificationVisibility.PUBLIC,
  });
}

/** Kayıtları birleştirip olay özetlerine dönüştürür (her kurumdan tek kayıt, ≤20 sn, ≤60 km). */
function mergeRecords(records: SourceRecord[]) {
  const groups: { id: string; records: SourceRecord[]; anchor: SourceRecord }[] = [];
  for (const r of records.sort((a, b) => Date.parse(a.originTime) - Date.parse(b.originTime))) {
    const t = Date.parse(r.originTime);
    const cands = groups.filter((g) => Math.abs(Date.parse(g.anchor.originTime) - t) <= 120_000);
    const target = pickMergeTarget(r,
      cands.map((g) => ({ id: g.id, originTime: g.anchor.originTime, lat: g.anchor.lat, lon: g.anchor.lon, depthKm: g.anchor.depthKm, magnitude: g.anchor.magnitude, isTest: false })),
      (id) => groups.find((g) => g.id === id)!.records.map((x) => x.source as SourceId));
    if (target) groups.find((g) => g.id === target.id)!.records.push(r);
    else groups.push({ id: `${r.source}-${r.sourceEventId}`, records: [r], anchor: r });
  }
  return groups.map((g) => ({ ...summarize(g.id, 1, g.records), version: 1 }));
}

/** Uygulamada konum izni varsa son bilinen konumu tercihlere işler (arka planda yeni ölçüm yapılmaz). */
async function refreshActive(prefs: DevicePrefs): Promise<DevicePrefs> {
  if (!prefs.active.enabled) return prefs;
  try {
    const perm = await Location.getForegroundPermissionsAsync();
    if (!perm.granted) return prefs;
    const pos = await Location.getLastKnownPositionAsync({ maxAge: 6 * 3600_000 });
    if (!pos) return prefs;
    const measuredAt = new Date(pos.timestamp).toISOString();
    if (prefs.active.measuredAt && measuredAt <= prefs.active.measuredAt) return prefs;
    return { ...prefs, active: { ...prefs.active, permission: 'granted', lat: pos.coords.latitude, lon: pos.coords.longitude, measuredAt, accuracyM: pos.coords.accuracy ?? null } };
  } catch { return prefs; }
}

let running: Promise<number> | null = null;

/** Bir tarama yapar; gösterilen bildirim sayısını döner. Aynı anda yalnız bir tarama çalışır. */
export function runQuakeCheck(): Promise<number> {
  running ??= doCheck().finally(() => { running = null; });
  return running;
}

async function doCheck(): Promise<number> {
  const stored = await loadPrefs();
  if (!stored || !stored.enabled) return 0;
  // Sürekli izleme açıksa taramayı yerel hizmet yapar; burada tekrar bildirim üretilmez.
  if (SystemEew.getAlwaysOn()) return 0;
  // Kasırga/sel/volkan/orman yangını (GDACS) ve ulusal resmi uyarılar yerel modülde taranır (kendi aralığıyla).
  const hazardShown = await SystemEew.checkHazards(false);
  const now = Date.now();
  await saveStatus({ lastRunAt: new Date(now).toISOString() });

  const from = now - 45 * 60_000;
  const results = await Promise.allSettled([fetchAfad(from, now + 60_000), fetchEmsc(from), fetchUsgs('2.5_hour')]);
  const records = results.flatMap((r) => (r.status === 'fulfilled' ? r.value : []));
  const errors = results.filter((r) => r.status === 'rejected').map((r) => String((r as PromiseRejectedResult).reason?.message ?? r));
  if (records.length === 0 && errors.length === results.length) {
    await saveStatus({ lastError: errors.join(' · ') });
    return 0;
  }

  const prefs = await refreshActive(stored.prefs);
  const quiet = inQuietHours(prefs, now);
  let sent: Sent[] = [];
  try { sent = JSON.parse((await AsyncStorage.getItem(SENT_KEY)) ?? '[]') as Sent[]; } catch { sent = []; }
  sent = sent.filter((s) => now - s.t < 6 * 3600_000);

  let shown = 0;
  for (const ev of mergeRecords(records)) {
    const t = Date.parse(ev.originTime);
    if (now - t > MAX_NOTIFY_AGE_MS) continue;
    // Aynı fiziksel olay için daha önce bildirim gittiyse tekrar gönderme (kaynaklar sonradan gelse bile).
    if (sent.some((s) => Math.abs(s.t - t) <= 90_000 && haversineKm(s.lat, s.lon, ev.lat, ev.lon) <= 150)) continue;
    const m = matchCatalogEvent(ev, prefs, now);
    if (!m) continue;
    const { title, body } = buildCatalogText(ev, m, stored.lang);
    await Notifications.scheduleNotificationAsync({
      content: {
        title, body,
        sound: quiet || !prefs.sound ? undefined : 'default',
        data: { url: '#/depremler', eventId: ev.id },
      },
      trigger: { channelId: CH_QUAKE },
    });
    sent.push({ t, lat: ev.lat, lon: ev.lon, mag: ev.magnitude });
    shown++;
  }
  await AsyncStorage.setItem(SENT_KEY, JSON.stringify(sent.slice(-200)));
  await saveStatus({ lastOkAt: new Date().toISOString(), lastError: errors.length ? errors.join(' · ') : null, ...(shown ? { lastNotified: new Date().toISOString() } : {}) });
  return shown + hazardShown;
}
