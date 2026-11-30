// Derlenmiş tek dosya web arayüzünü (../index.html) uygulama paketine gömer.
// WebView bunu gerçek bir https kökenle (baseUrl) açar; file:// kökeninde harita karoları,
// yer arama ve bazı deprem kaynakları engellendiği için bu gerekir.
import { readFileSync, writeFileSync } from 'node:fs';
const html = readFileSync(new URL('../../index.html', import.meta.url), 'utf8');
writeFileSync(new URL('../src/webHtml.generated.ts', import.meta.url),
  `// Otomatik üretildi (scripts/embed-web.mjs). Düzenlemeyin.\nexport const WEB_HTML: string = ${JSON.stringify(html)};\n`);
console.log(`embedded ${html.length} chars`);
