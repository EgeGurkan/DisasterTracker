import { Icon } from '../icons.tsx';
import { eewNotAvailableText, reasonLabel } from '../../../shared/src/match.ts';
import { serverOnlyText, STANDALONE } from '../standalone.ts';
import { useEffect, useState } from 'preact/hooks';
import { NATIVE, nativeStatus, onNativeStatus, postNative } from '../native.ts';
import { countryLabel } from '../countries.ts';
import type { OfficialAlert } from '../../../shared/src/types.ts';
import type { Route } from '../router.ts';
import { useAppState } from '../state.ts';
import { Notice, useFetch } from '../ui.tsx';
import type { DeliveryInfo } from './events.tsx';
import { fmtDateTime, fmtTime, lang, tx } from '../i18n.ts';

interface AlertsResp {
  eew: { available: boolean; text: string };
  alerts: { key: string; provider: string; alertId: string; version: number; msgType: string; status: string; state: string; issuedAt: string; expiresAt: string; updatedAt: string; area: { circles: { lat: number; lon: number; radiusKm: number }[] }; magnitude: number | null; headline: string | null }[];
}

export function AlertsPage({ r: _r }: { r: Route }) {
  const s = useAppState();
  const l = lang();
  const [showAll, setShowAll] = useState(false);
  const [official, setOfficial] = useState<OfficialAlert[]>(nativeStatus()?.officialAlerts ?? []);
  useEffect(() => onNativeStatus((st) => setOfficial(st.officialAlerts ?? [])), []);
  useEffect(() => { if (NATIVE) postNative({ type: 'hello' }); }, []);
  const { data } = useFetch<AlertsResp>(`/api/alerts${s.env === 'drill' ? '?test=1' : ''}`, [s.lang], 15_000);
  const { data: mine } = useFetch<DeliveryInfo[] & { __offline?: boolean }>(s.device ? '/api/devices/me/deliveries' : null, [s.lang], 15_000);

  const stateLabel: Record<string, [string, string, string]> = {
    active: [tx('Etkin', 'Active'), 'red', 'alert'],
    expired: [tx('Süresi doldu', 'Expired'), 'neutral', 'clock'],
    cancelled: [tx('Geri çekildi', 'Cancelled'), 'amber', 'close'],
  };

  const kindLabel: Record<string, [string, string]> = {
    catalog: [tx('Deprem bildirimi', 'Earthquake alert'), 'teal'],
    retraction: [tx('Geri çekildi', 'Retracted'), 'amber'],
    eew: [tx('Sarsıntı uyarısı', 'Shaking alert'), 'red'],
    'eew-cancel': [tx('Uyarı geri çekildi', 'Alert cancelled'), 'amber'],
    test: [tx('Bildirim denemesi', 'Notification test'), 'neutral'],
  };

  return (
    <div class="stack" style="margin-top:12px">
      {NATIVE ? (
        <Notice kind="green" icon="check">
          <strong>{tx('Sarsıntı erken uyarısı:', 'Earthquake early warning:')}</strong> {tx(
            'Mevcut konumun için Android’in kendi deprem uyarı sistemi uyarır ve uyarıyı doğrudan gösterir. Kayıtlı yerlerin ve büyük depremler için bildirimleri telefon sunucusuz üretir.',
            'Android’s own earthquake alert system warns you for your current location and shows the alert directly. Notifications for saved places and major quakes are generated on the phone without a server.')}
          <div class="small" style="margin-top:4px">
            {nativeStatus()?.lastSystemAlert ? `${tx('Son sistem uyarısı', 'Last system alert')}: ${nativeStatus()!.lastSystemAlert!.title} · ${fmtDateTime(new Date(nativeStatus()!.lastSystemAlert!.receivedAt).toISOString(), true)}` : tx('Henüz sistem uyarısı alınmadı.', 'No system alert received yet.')}
            {' '}<a href="#/ayarlar/bildirimler">{tx('Bildirim ayarları', 'Notification settings')}</a>
          </div>
        </Notice>
      ) : <Notice kind="amber" icon="info">
        <strong>{tx('Sarsıntı erken uyarısı:', 'Earthquake early warning:')}</strong> {eewNotAvailableText(l)}
        <div class="small" style="margin-top:4px">{tx(
          'Erken uyarı yalnız yetkili ve dağıtım izni doğrulanmış bir sağlayıcıdan gelirse çalışır. Merkez üssüne yakın yerlerde sarsıntı uyarıdan önce ulaşabilir. Deprem kataloğundaki ilk ölçüm (ön çözüm) erken uyarı değildir.',
          'Early warning operates only when provided by an authorized feed with verified distribution rights. Near the epicenter, shaking may arrive before any alert. Preliminary catalog solutions are not early warnings.',
        )}</div>
      </Notice>}

      <div class="section-title">{tx('Yetkili uyarılar', 'Authorized alerts')}</div>
      {NATIVE && (
        <p class="small muted" style="margin:-4px 0 0">
          {tx('Etkin afet uyarıları (GDACS, NOAA, NASA, USGS, JMA ve ulusal kurumlar)', 'Active disaster alerts (GDACS, NOAA, NASA, USGS, JMA and national agencies)')} · {s.prefs.scope.mode === 'country' ? countryLabel(s.prefs.scope.country, l) : tx('Tüm dünya', 'Whole world')}
          {' · '}<a href="#/ayarlar/bildirimler">{tx('Kapsamı değiştir', 'Change scope')}</a>
        </p>
      )}
      {NATIVE && official.slice(0, showAll ? official.length : 20).map((a) => <OfficialAlertCard key={a.id} a={a} />)}
      {NATIVE && !showAll && official.length > 20 && <button class="btn block" onClick={() => setShowAll(true)}>{tx(`Tümünü göster (${official.length})`, `Show all (${official.length})`)}</button>}
      {data && data.alerts.length === 0 && (!NATIVE || official.length === 0) && <div class="card empty">{tx('Şu an etkin yetkili uyarı yok.', 'No active authorized alerts right now.')}</div>}
      {data?.alerts.map((a) => {
        const [lbl, cls, ic] = stateLabel[a.state] ?? [a.state, 'neutral', 'info'];
        return (
          <div class="card" key={a.key}>
            <div class="row wrap">
              <span class={`pill ${cls}`}><Icon name={ic} />{lbl}</span>
              {a.status === 'test' && <span class="pill amber">TEST</span>}
              <strong>{tx('Sarsıntı erken uyarısı', 'Earthquake early warning')}</strong>
            </div>
            <dl class="kv" style="margin-top:8px">
              <dt>{tx('Yayımlayan', 'Provider')}</dt><dd>{a.provider}</dd>
              <dt>{tx('Yayımlanma', 'Issued')}</dt><dd>{fmtDateTime(a.issuedAt, true)}</dd>
              <dt>{tx('Son değişiklik', 'Updated')}</dt><dd>{fmtDateTime(a.updatedAt, true)} ({tx('sürüm', 'version')} {a.version}{a.msgType === 'update' ? tx(', güncellendi', ', updated') : ''})</dd>
              <dt>{tx('Geçerlilik', 'Valid until')}</dt><dd>{fmtTime(a.expiresAt, true)}</dd>
              <dt>{tx('Hedef alan', 'Target area')}</dt><dd>{a.area.circles.map((c) => `${c.lat.toFixed(2)}, ${c.lon.toFixed(2)} (${c.radiusKm} km)`).join('; ')}</dd>
            </dl>
          </div>
        );
      })}

      <div class="section-title">{tx('Bu cihaza gelen bildirimler', 'Notifications sent to this device')}</div>
      {STANDALONE && NATIVE ? <Notice icon="bell">{tx('Bildirimler bu telefonda üretilir ve Android bildirim panelinde görünür.', 'Notifications are generated on this phone and appear in the Android notification shade.')} <a href="#/ayarlar/bildirimler">{tx('Bildirim ayarları', 'Notification settings')}</a></Notice>
        : STANDALONE ? <Notice icon="bell">{serverOnlyText()}</Notice>
        : !s.device && <Notice icon="bell">{tx('Bildirim geçmişi için', 'For notification history,')} <a href="#/ayarlar/bildirimler">{tx('bildirimleri aç', 'enable notifications')}</a>.</Notice>}
      {mine && mine.length === 0 && <div class="card empty">{tx('Henüz bildirim yok.', 'No notifications yet.')}</div>}
      {mine?.map((d) => {
        const [lbl, cls] = kindLabel[d.kind] ?? [d.kind, 'neutral'];
        const href = (d as unknown as { eventId: string | null }).eventId ? `#/olay/${encodeURIComponent((d as unknown as { eventId: string }).eventId)}?d=${d.id}` : undefined;
        return (
          <div class="card" key={d.id}>
            <div class="row wrap"><span class={`pill ${cls}`}>{lbl}</span><span class="small muted">{fmtDateTime(d.stages.queuedAt!, true)}</span></div>
            <p style="margin:6px 0 2px"><strong>{d.title}</strong></p>
            <p class="small">{d.body}</p>
            <p class="small muted">{tx('Durum:', 'Status:')} {d.state}{d.reasons ? ` · ${tx('Neden:', 'Reason:')} ${d.reasons.map((x) => reasonLabel(x, l)).join(', ')}` : ''}</p>
            {href && <a class="btn sm" href={href}>{tx('Ayrıntı ve süreler', 'Details & timings')}</a>}
          </div>
        );
      })}
    </div>
  );
}

const HAZARD_LABELS: Record<string, [string, string, string]> = {
  storm: ['Fırtına / kasırga', 'Storm / hurricane', 'storm'],
  flood: ['Sel', 'Flood', 'flood'],
  volcano: ['Volkan', 'Volcano', 'volcano'],
  wildfire: ['Orman yangını', 'Wildfire', 'fire'],
  wind: ['Fırtına (rüzgâr)', 'Wind', 'storm'],
  thunderstorm: ['Gök gürültülü fırtına', 'Thunderstorm', 'storm'],
  snow: ['Kar / buzlanma', 'Snow / ice', 'alert'],
  coastal: ['Kıyı olayı', 'Coastal event', 'flood'],
  heat: ['Aşırı sıcak', 'Heat', 'alert'],
  cold: ['Aşırı soğuk', 'Cold', 'alert'],
  fog: ['Sis', 'Fog', 'alert'],
  avalanche: ['Çığ', 'Avalanche', 'alert'],
  tornado: ['Hortum', 'Tornado', 'tornado'],
  tsunami: ['Tsunami', 'Tsunami', 'tsunami'],
};

function OfficialAlertCard({ a }: { a: OfficialAlert }) {
  const l = lang();
  const [tr, en, icon] = HAZARD_LABELS[a.hazard] ?? ['Hava uyarısı', 'Weather warning', 'alert'];
  const red = a.level === 'red';
  return (
    <div class="card">
      <div class="row wrap">
        <span class={`pill ${red ? 'red' : a.level === 'orange' ? 'amber' : 'teal'}`}><Icon name={a.level === 'green' ? 'info' : 'alert'} />{red ? tx('Kırmızı', 'Red') : a.level === 'orange' ? tx('Turuncu', 'Orange') : tx('Bilgi', 'Advisory')}</span>
        {a.home && a.country && <span class="pill neutral"><Icon name="pin" />{countryLabel(a.country, l)}</span>}
        {a.kind === 'national' && <span class="pill neutral">{tx('Ulusal · resmi', 'National · official')}</span>}
        <strong class="row" style="gap:6px"><Icon name={icon} />{l === 'en' ? en : tr}</strong>
      </div>
      {a.title && <p style="margin:8px 0 2px"><strong>{a.title}</strong></p>}
      <dl class="kv" style="margin-top:8px">
        <dt>{tx('Yayımlayan', 'Provider')}</dt><dd>{a.provider}</dd>
        {a.area && <><dt>{tx('Bölge', 'Area')}</dt><dd>{a.area.length > 220 ? `${a.area.slice(0, 220)}…` : a.area}</dd></>}
        {a.kind === 'national' && a.country && !a.home && <><dt>{tx('Ülke', 'Country')}</dt><dd>{countryLabel(a.country, l)}</dd></>}
        <dt>{tx('Son güncelleme', 'Updated')}</dt><dd>{fmtDateTime(new Date(a.issuedAt).toISOString(), true)}</dd>
        {a.expiresAt != null && <><dt>{tx('Geçerlilik', 'Valid until')}</dt><dd>{fmtDateTime(new Date(a.expiresAt).toISOString(), true)}</dd></>}
      </dl>
      {a.url && <a class="btn sm" href={a.url} target="_blank" rel="noopener noreferrer" style="margin-top:8px">{tx('Kaynakta aç', 'Open source')}</a>}
    </div>
  );
}
