import { Platform } from 'react-native';
import { requireOptionalNativeModule } from 'expo-modules-core';

interface Sub { remove(): void }
interface SystemEewNative {
  hasAccess(): boolean;
  openAccessSettings(): void;
  setForward(on: boolean): void;
  getForward(): boolean;
  getLastAlert(): string | null;
  testForward(): void;
  setWatchConfig(json: string): void;
  setAlwaysOn(on: boolean): void;
  getAlwaysOn(): boolean;
  getWatchInfo(): { lastOkAt: number; lastNotifiedAt: number };
  ensureWatchRunning(): void;
  getWatchSent(): string;
  recordWatchSent(t: number, lat: number, lon: number): void;
  readWebHtml(): Promise<string>;
  checkHazards(force: boolean): Promise<number>;
  ingestHazards(json: string): Promise<number>;
  getOfficialAlerts(): string;
  addListener(name: 'onSystemAlert', cb: (e: { json: string }) => void): Sub;
}

export interface SystemAlert { source: string; title: string; text: string; receivedAt: number }

const N = Platform.OS === 'android' ? requireOptionalNativeModule<SystemEewNative>('SystemEew') : null;

export const systemEewAvailable = !!N;
export const hasAccess = (): boolean => N?.hasAccess() ?? false;
export const openAccessSettings = (): void => N?.openAccessSettings();
export const setForward = (on: boolean): void => N?.setForward(on);
export const getForward = (): boolean => N?.getForward() ?? false;
export const testForward = (): void => N?.testForward();
/** Sürekli izleme (30 sn ön plan hizmeti). Kapalıyken normal mod (açıkken 1 dk, kapalıyken ~15 dk) çalışır. */
export const setWatchConfig = (json: string): void => N?.setWatchConfig(json);
export const setAlwaysOn = (on: boolean): void => N?.setAlwaysOn(on);
export const getAlwaysOn = (): boolean => N?.getAlwaysOn() ?? false;
export const getWatchInfo = () => N?.getWatchInfo() ?? null;
export const ensureWatchRunning = (): void => N?.ensureWatchRunning();
/** Sürekli izleme hizmetinin son 6 saatte bildirdiği depremler (uygulama içi tarama ile ortak liste). */
export function getWatchSent(): { t: number; lat: number; lon: number }[] {
  try { return JSON.parse(N?.getWatchSent() ?? '[]') as { t: number; lat: number; lon: number }[]; } catch { return []; }
}
export const recordWatchSent = (t: number, lat: number, lon: number): void => { try { N?.recordWatchSent(t, lat, lon); } catch { /* yoksay */ } };
export const readWebHtml = async (): Promise<string | null> => { try { return (await N?.readWebHtml()) ?? null; } catch { return null; } };

/** Afet (GDACS) ve ulusal resmi uyarıları tarar (süre dolduysa ya da force). Gösterilen bildirim sayısı. */
export const checkHazards = async (force = false): Promise<number> => { try { return (await N?.checkHazards(force)) ?? 0; } catch { return 0; } };

/** Afetler listesindeki olayları yerel uyarı listesine verir (birleştirir, kurallara göre bildirir). */
export const ingestHazards = async (json: string): Promise<number> => { try { return (await N?.ingestHazards(json)) ?? 0; } catch { return 0; } };

export interface OfficialAlert {
  id: string; kind: 'international' | 'national'; provider: string; hazard: string; level: 'green' | 'orange' | 'red'; home?: boolean;
  title: string; area: string; country: string | null; issuedAt: number; expiresAt: number | null; url: string | null; lat: number | null; lon: number | null;
}
export function getOfficialAlerts(): OfficialAlert[] {
  try { return JSON.parse(N?.getOfficialAlerts() ?? '[]') as OfficialAlert[]; } catch { return []; }
}

export function getLastAlert(): SystemAlert | null {
  const raw = N?.getLastAlert();
  try { return raw ? (JSON.parse(raw) as SystemAlert) : null; } catch { return null; }
}

export function onSystemAlert(cb: (a: SystemAlert) => void): () => void {
  const sub = N?.addListener('onSystemAlert', (e) => {
    try { cb(JSON.parse(e.json) as SystemAlert); } catch { /* yoksay */ }
  });
  return () => sub?.remove();
}
