// Uçtan uca afet bildirimi denetimi (gerçek kaynaklarla). Android'deki HazardWatch.kt kurallarının birebir kopyası:
// GDACS RSS + Afetler listesi (fetchAllMultiHazards) + ulusal (MeteoAlarm / NWS) → kapsam ve seviyeye göre etkin uyarılar.
// Kullanım: node server/scripts/hazard-e2e.ts [TR] [world|country] [green|orange|red] [countryAll=1|0]
import { fetchAllMultiHazards, fetchGdacsHazards } from '../src/sources/hazards.ts';
import { getCountry, inCountryBounds } from '../../web/src/countries.ts';

const [country = 'TR', mode = 'world', minLevel = 'orange', countryAllArg = '1'] = process.argv.slice(2);
const countryAll = countryAllArg !== '0';
const rank = (l: string) => (l === 'red' ? 2 : l === 'orange' ? 1 : 0);
const minRank = rank(minLevel);
const LEVEL = { severe: 'red', warning: 'orange', watch: 'green', advisory: 'green' } as const;
const now = Date.now();
const bbox = getCountry(country).bbox;

const [js, gd] = await Promise.all([fetchAllMultiHazards({ includeGdacs: false }), fetchGdacsHazards().catch(() => [])]);
type A = { id: string; provider: string; hazard: string; level: string; title: string; issuedAt: number; country: string | null; lat: number; lon: number; geo: boolean };
const all: A[] = [
  ...js.filter((e) => now - Date.parse(e.updatedAt || e.originTime) <= 72 * 3600_000).map((e) => ({
    id: e.id, provider: e.source, hazard: e.hazard, level: LEVEL[e.severity], title: e.title, issuedAt: Date.parse(e.updatedAt || e.originTime),
    country: inCountryBounds(e.lat, e.lon, country, e.place) ? country : null, lat: e.lat, lon: e.lon, geo: true,
  })),
  ...gd.map((e) => ({ id: e.id, provider: 'GDACS', hazard: e.hazard, level: LEVEL[e.severity], title: e.title, issuedAt: Date.parse(e.updatedAt), country: null, lat: e.lat, lon: e.lon, geo: false })),
];
const inCountry = (x: A) => x.country === country || (!x.geo && x.lat >= bbox[0] && x.lat <= bbox[1] && x.lon >= bbox[2] && x.lon <= bbox[3]);
const active = all.filter((x) => {
  const home = inCountry(x);
  const r = rank(x.level);
  return home ? r >= (countryAll ? 0 : minRank) : mode !== 'country' && r >= minRank;
});
const notify = active.filter((x) => now - x.issuedAt <= 48 * 3600_000);
const by: Record<string, number> = {};
for (const x of active) by[`${x.provider}|${x.hazard}|${x.level}`] = (by[`${x.provider}|${x.hazard}|${x.level}`] ?? 0) + 1;
console.log(JSON.stringify({ country, mode, minLevel, countryAll, sources: all.length, active: active.length, notifiable: notify.length, home: active.filter(inCountry).length, byKind: by }, null, 2));
for (const x of active.slice(0, 8)) console.log(`${x.level.padEnd(6)} ${x.hazard.padEnd(9)} ${x.provider.padEnd(10)} ${new Date(x.issuedAt).toISOString().slice(0, 16)} ${x.title.slice(0, 70)}`);
