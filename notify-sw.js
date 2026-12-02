// Afet Takip — sunucusuz web sürümü için küçük Service Worker.
// Yalnız bildirim göstermek içindir (Android Chrome sayfadan doğrudan bildirime izin vermez) ve
// bildirime tıklanınca uygulamayı ilgili olayla açar. Önbellek ya da push kullanmaz.
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()));

self.addEventListener('notificationclick', (e) => {
  e.notification.close();
  const hash = (e.notification.data && e.notification.data.hash) || '#/afetler';
  e.waitUntil((async () => {
    const all = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
    const tab = all.find((c) => new URL(c.url).pathname.startsWith(new URL(self.registration.scope).pathname));
    if (tab) {
      tab.postMessage({ type: 'afet-open', hash });
      return tab.focus();
    }
    return self.clients.openWindow(new URL('./' + hash, self.registration.scope).href);
  })());
});
