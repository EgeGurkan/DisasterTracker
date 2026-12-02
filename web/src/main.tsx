import { render } from 'preact';
import './fonts.css';
import 'leaflet/dist/leaflet.css';
import './styles.css';
import { App } from './app.tsx';
import { getState, subscribe } from './state.ts';
import { STANDALONE } from './standalone.ts';
import { initNativeBridge } from './native.ts';
import { startWebNotify } from './webNotify.ts';

function applyLook() {
  const s = getState();
  const root = document.documentElement;
  root.lang = s.lang;
  if (s.theme === 'system') root.removeAttribute('data-theme');
  else root.setAttribute('data-theme', s.theme);
  root.style.setProperty('--scale', String(s.textScale));
  if (s.reduceMotion) root.setAttribute('data-reduce-motion', '1');
  else root.removeAttribute('data-reduce-motion');

  const sysDark = window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? false;
  const themeColor =
    s.theme === 'amoled' ? '#000000'
    : s.theme === 'dark' ? '#0A1729'
    : s.theme === 'light' ? '#EEF3F9'
    : sysDark ? '#0A1729' : '#EEF3F9';
  document.querySelectorAll('meta[name="theme-color"]').forEach((m) => m.setAttribute('content', themeColor));
}
applyLook();
subscribe(applyLook);

// Başlıklar CSS ile (text-transform: capitalize) her kelimede büyük harfle başlar. Bazı Android WebView'ler bunu
// dil kuralı olmadan yapar ve "içinde" → "Içinde" olur. Türkçede bu başlıklarda kelime başındaki "i" metinde "İ" yapılır.
const CAP_SEL = 'h1, h2, h3, h4, .sheet-head strong, .tabs button, .list-link .t, summary, .kpi-k, .toggle-row .txt > strong, .toggle-row .txt > .row > strong, .chips.cap > .chip, .map-legend.cap span';
function fixTurkishCaps(): void {
  if (document.documentElement.lang !== 'tr') return;
  document.querySelectorAll<HTMLElement>(CAP_SEL).forEach((el) => {
    if (el.closest('.data-title, .md')) return;
    const walk = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    for (let n = walk.nextNode() as Text | null; n; n = walk.nextNode() as Text | null) {
      const next = n.data.replace(/(^|[\s(/\-–—“"'])i/g, '$1İ');
      if (next !== n.data) n.data = next;
    }
  });
}
let capQueued = false;
new MutationObserver(() => {
  if (capQueued) return;
  capQueued = true;
  requestAnimationFrame(() => { capQueued = false; fixTurkishCaps(); });
}).observe(document.documentElement, { subtree: true, childList: true, characterData: true, attributes: true, attributeFilter: ['lang'] });
window.matchMedia?.('(prefers-color-scheme: dark)').addEventListener?.('change', applyLook);

if ('serviceWorker' in navigator && window.isSecureContext && !import.meta.env.DEV && !STANDALONE) {
  window.addEventListener('load', () => { void navigator.serviceWorker.register('/sw.js').catch(() => {}); });
  navigator.serviceWorker.addEventListener('message', (e: MessageEvent) => {
    const d = e.data as { type?: string; url?: string };
    if (d?.type === 'navigate' && d.url) location.hash = d.url.replace(/^\/?#/, '');
    window.dispatchEvent(new CustomEvent('afet-sw', { detail: d }));
  });
}

initNativeBridge();
startWebNotify();

render(<App />,document.getElementById('app')!);
