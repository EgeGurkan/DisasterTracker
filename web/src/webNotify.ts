// Sunucusuz web sürümü (GitHub Pages): sekme açıkken (arka planda ya da küçültülmüş olsa da) bildirim.
// Sayfa verileri kendisi çeker; Android uygulamasıyla aynı kurallarla eşleşen depremler ve afetler için
// işletim sisteminin bildirimi gösterilir (Windows bildirim merkezi, Android bildirim çubuğu, macOS…).
// Tarayıcı kapalıyken bildirim gelmez: bunun için Web Push ve sunucu gerekir.

import type { DisasterEvent, EventSummary } from '../../shared/src/types.ts';
import { buildCatalogText, inQuietHours, matchCatalogEvent, MAX_NOTIFY_AGE_MS } from '../../shared/src/match.ts';
import { haversineKm } from '../../shared/src/geo.ts';
import { api } from './api.ts';
import { inCountryBounds, countryLabel } from './countries.ts';
import { NATIVE } from './native.ts';
import { STANDALONE } from './standalone.ts';
import { getState, subscribe } from './state.ts';
import { tx } from './i18n.ts';
import { hazardMeta } from './pages/events.tsx';

export const WEB_NOTIFY_SUPPORTED: boolean =
  STANDALONE && !NATIVE && typeof window !== 'undefined' && 'Notification' in window && window.isSecureContext;

const KEY_ON = 'afet:webNotify';
const KEY_SENT = 'afet:webNotify:sent';
const KEY_HZ = 'afet:webNotify:hazards';
const KEY_LAST = 'afet:webNotify:last';
const CHECK_EVERY_MS = 60_000;
const HAZARD_EVERY_MS = 5 * 60_000;
const HAZARD_ACTIVE_MS = 72 * 3600_000;

type Sent = { t: number; lat: number; lon: number };
const LEVEL: Record<DisasterEvent['severity'], 'green' | 'orange' | 'red'> = { severe: 'red', warning: 'orange', watch: 'green', advisory: 'green' };
const RANK = { green: 0, orange: 1, red: 2 } as const;

const subs = new Set<() => void>();
export function onWebNotifyChange(f: () => void): () => void { subs.add(f); return () => { subs.delete(f); }; }
const changed = () => subs.forEach((f) => f());

const read = <T,>(k: string, d: T): T => { try { const v = localStorage.getItem(k); return v == null ? d : (JSON.parse(v) as T); } catch { return d; } };
const write = (k: string, v: unknown) => { try { localStorage.setItem(k, JSON.stringify(v)); } catch { /* yoksay */ } };

export function webPermission(): NotificationPermission | 'unsupported' {
  return WEB_NOTIFY_SUPPORTED ? Notification.permission : 'unsupported';
}
export function webNotifyEnabled(): boolean { return read<boolean>(KEY_ON, false); }
export function webNotifyLast(): { okAt: number | null; notifiedAt: number | null } {
  return read(KEY_LAST, { okAt: null, notifiedAt: null });
}

/** İzin ister, açar ve mevcut kayıtları "görüldü" sayar (açınca eski olaylar için bildirim yağmaz). */
export async function enableWebNotify(): Promise<NotificationPermission> {
  if (!WEB_NOTIFY_SUPPORTED) return 'denied';
  const p = Notification.permission === 'granted' ? 'granted' : await Notification.requestPermission();
  if (p === 'granted') {
    write(KEY_ON, true);
    void registerSw();
    await runCheck({ prime: true });
  }
  changed();
  return p;
}

export function disableWebNotify(): void { write(KEY_ON, false); changed(); }

// ---------------- Gösterim ----------------
let swReg: Promise<ServiceWorkerRegistration | null> | null = null;
/** Android Chrome sayfadan doğrudan bildirime izin vermez; küçük bir Service Worker üzerinden gösterilir. */
function registerSw(): Promise<ServiceWorkerRegistration | null> {
  swReg ??= ('serviceWorker' in navigator && location.protocol.startsWith('http')
    ? navigator.serviceWorker.register('./notify-sw.js').then(() => navigator.serviceWorker.ready).catch(() => null)
    : Promise.resolve(null));
  return swReg;
}

function iconUrl(): string | undefined {
  return (document.querySelector('link[rel="icon"]') as HTMLLinkElement | null)?.href || undefined;
}

export async function showWebNotification(title: string, body: string, tag: string, hash: string, silent = false): Promise<void> {
  if (!WEB_NOTIFY_SUPPORTED || Notification.permission !== 'granted') return;
  const opts: NotificationOptions = { body, tag, icon: iconUrl(), silent, data: { hash } };
  const reg = await registerSw();
  if (reg) { await reg.showNotification(title, opts); return; }
  try {
    const n = new Notification(title, opts);
    n.onclick = () => { window.focus(); location.hash = hash; n.close(); };
  } catch { /* bu tarayıcı yalnız Service Worker ile bildirim gösterebiliyor */ }
}

export function sendWebTest(): Promise<void> {
  return showWebNotification(
    tx('TEST · Bildirim denemesi', 'TEST · Notification test'),
    tx('Bu tarayıcıda deprem bildirimleri çalışıyor. Sekme açık kaldıkça bildirim gelir.', 'Earthquake notifications work in this browser. Alerts arrive while this tab stays open.'),
    'afet-test', '#/afetler',
  );
}

// ---------------- Tarama ----------------
interface EventsResp { events: EventSummary[] }
interface DisastersResp { disasters: DisasterEvent[] }
let lastHazardAt = 0;

/** Bir sekmede tarama yapılır (Web Locks); birden çok sekme açıkken aynı olay iki kez bildirilmez. */
function withLock(fn: () => Promise<void>): Promise<void> {
  const locks = (navigator as Navigator & { locks?: LockManager }).locks;
  if (!locks) return fn();
  return locks.request('afet-web-notify', { ifAvailable: true }, async (lock) => { if (lock) await fn(); }).then(() => undefined);
}

export function runCheck(opt: { prime?: boolean; forceHazards?: boolean } = {}): Promise<void> {
  if (!WEB_NOTIFY_SUPPORTED || !webNotifyEnabled() || Notification.permission !== 'granted') return Promise.resolve();
  return withLock(async () => {
    const st = getState();
    const prefs = st.prefs;
    const lang = st.lang;
    const now = Date.now();
    const quiet = inQuietHours(prefs, now) || !prefs.sound;
    let shown = 0;

    // Depremler: konumların, mevcut konum ve büyük depremler (Android uygulamasıyla aynı eşleştirme). Olay başına tek bildirim.
    try {
      const r = await api<EventsResp>('/api/events?region=all&hours=1&minMag=0&limit=400');
      const sent = read<Sent[]>(KEY_SENT, []).filter((s) => now - s.t < 6 * 3600_000);
      for (const ev of r.events) {
        const t = Date.parse(ev.originTime);
        if (now - t > MAX_NOTIFY_AGE_MS) continue;
        if (sent.some((s) => Math.abs(s.t - t) <= 90_000 && haversineKm(s.lat, s.lon, ev.lat, ev.lon) <= 150)) continue;
        const m = matchCatalogEvent(ev, prefs, now);
        if (!m) continue;
        sent.push({ t, lat: ev.lat, lon: ev.lon });
        if (opt.prime) continue;
        const { title, body } = buildCatalogText(ev, m, lang);
        await showWebNotification(title, body, `eq-${ev.id}`, `#/olay/${encodeURIComponent(ev.id)}`, quiet);
        shown++;
      }
      write(KEY_SENT, sent.slice(-200));
    } catch { /* kaynak erişilemedi; bir sonraki turda */ }

    // Diğer afetler: seçili ülke her seviyede (ya da eşikle), tüm dünya kapsamında en düşük seviyeye göre.
    const hz = prefs.hazards;
    if (hz.enabled && (opt.prime || opt.forceHazards || now - lastHazardAt >= HAZARD_EVERY_MS)) {
      lastHazardAt = now;
      try {
        const r = await api<DisastersResp>('/api/disasters?hazard=all');
        const seen = read<Record<string, number>>(KEY_HZ, {});
        for (const [k, at] of Object.entries(seen)) if (now - at > 7 * 24 * 3600_000) delete seen[k];
        const sc = prefs.scope;
        const minRank = RANK[hz.minLevel] ?? 1;
        let hzShown = 0;
        for (const d of r.disasters) {
          const issued = Date.parse(d.updatedAt || d.originTime);
          if (now - issued > HAZARD_ACTIVE_MS) continue;
          const level = LEVEL[d.severity] ?? 'green';
          const home = inCountryBounds(d.lat, d.lon, sc.country, d.place);
          const ok = home ? RANK[level] >= (hz.countryAll ? 0 : minRank) : sc.mode !== 'country' && RANK[level] >= minRank;
          if (!ok) continue;
          const key = `${d.id}|${level}`;
          if (seen[key]) continue;
          seen[key] = now;
          // Kapsam genişletilince birden çok eski afet eşleşebilir: bir turda en fazla 5 bildirim, kalanı görüldü sayılır.
          if (opt.prime || hzShown >= 5) continue;
          hzShown++;
          const lvl = level === 'red' ? tx('Kırmızı uyarı', 'Red alert') : level === 'orange' ? tx('Turuncu uyarı', 'Orange alert') : tx('Bilgi', 'Advisory');
          const title = `${lvl} · ${hazardMeta(d.hazard).label} — ${d.title}`;
          const body = [d.place, home ? countryLabel(sc.country, lang) : null, `${tx('Kaynak', 'Source')}: ${d.source}`].filter(Boolean).join(' · ');
          await showWebNotification(title, body, `hz-${d.id}`, `#/afet/${encodeURIComponent(d.id)}`, quiet);
          shown++;
        }
        write(KEY_HZ, seen);
      } catch { /* kaynak erişilemedi */ }
    }

    const last = webNotifyLast();
    write(KEY_LAST, { okAt: now, notifiedAt: shown ? now : last.notifiedAt });
    changed();
  });
}

/** Uygulama açılınca başlar: dakikada bir ve sekmeye dönüldüğünde kontrol eder. */
export function startWebNotify(): void {
  if (!WEB_NOTIFY_SUPPORTED) return;
  if (webNotifyEnabled() && Notification.permission === 'granted') void registerSw();
  // Bildirime tıklanınca Service Worker sayfaya hangi olayın açılacağını iletir.
  navigator.serviceWorker?.addEventListener('message', (e: MessageEvent) => {
    const d = e.data as { type?: string; hash?: string } | null;
    if (d?.type === 'afet-open' && d.hash) location.hash = d.hash;
  });
  setTimeout(() => void runCheck(), 4000);
  setInterval(() => void runCheck(), CHECK_EVERY_MS);
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible') void runCheck(); });
  // Kapsam/eşik değişince afet listesi yeniden değerlendirilir.
  let sig = JSON.stringify([getState().prefs.hazards, getState().prefs.scope]);
  subscribe(() => {
    const next = JSON.stringify([getState().prefs.hazards, getState().prefs.scope]);
    if (next !== sig) { sig = next; lastHazardAt = 0; }
  });
}
