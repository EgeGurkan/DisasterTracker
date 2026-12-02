# Afet Takip (Disaster Tracker)

Türkiye'de ve dünyada son depremleri ve diğer doğal afetleri liste ve harita üzerinde gösteren, kompakt ve mobil öncelikli bir web uygulaması. Arayüz **Türkçe ve İngilizce** kullanılabilir ve cihazın ya da tarayıcının diline uyar. Uygulama bu deponun kökündeki tek bir `index.html` dosyası olarak gelir: sunucu gerekmez, GitHub Pages'te çalışır ve Android APK'ya dönüştürülebilir.

**Canlı:** [https://egegurkan.github.io/DisasterTracker/](https://egegurkan.github.io/DisasterTracker/)

## Özellikler

- **Afet Listesi**: Deprem, sel, fırtına, hortum, orman yangını, volkan ve tsunami tek listede, en yeni üstte. Deprem satırlarında büyüklük (renk ve yazılı etiket), saat, derinlik, seçtiğin konuma uzaklık ve kaydı yapan kurumlar görünür. Yenile düğmesi ve telefonda aşağı çekerek yenileme vardır.
- **Özet Kartları**: Listenin üstünde deprem sayısı ve zaman dağılımı, en büyük deprem, sana en yakın deprem ve diğer afetlerin sayısı.
- **Dünya / Türkiye**: Dünya ilk sekmedir ve Türkiye'yi de kapsar. Türkiye ikinci sekmedir; başka bir ülke seçmek için **basılı tut**.
- **Filtreler**: **Filtre** düğmesinde afet türü (deprem, sel, fırtına, hortum, yangın, volkan, tsunami ya da tümü), zaman aralığı, en küçük büyüklük ve deprem kaynağı bulunur. Aynı filtreler liste ve haritada ortaktır.
- **Akıllı Varsayılanlar**: Türkçe bir telefonda ya da tarayıcıda uygulama **Türkiye** ve **yalnız depremler** ile açılır. Diğer dillerde **Dünya** ve **tüm afet türleri** ile açılır.
- **Konum**: Konum düğmesi üst çubukta, tema düğmesinin yanındadır (telefonda yalnız simge). Mevcut konumunu kullanabilir ya da şehir, ilçe veya adres arayabilirsin; mesafeler seçtiğin yere göre ölçülür. Yeni bir yer eklerken bildirim yarıçapını ve en küçük büyüklüğü haritada görerek seçersin.
- **Harita**: Merkez üsleri, her deprem için tahmini hissedilme alanı, diğer afetler, diri fay hatları, konumların ve sismik istasyonlar.
- **Afet Ayrıntısı**: Her kurumun ayrı ölçümü, konumlarına uzaklık, tahmini hissedilme yarıçapı ve kaynağa bağlantı.
- **Acil**: Korunma adımları (Çök, Kapan, Tutun), **düdük** (sürekli ya da SOS), "Güvendeyim" / "Tehlikedeyim" mesaj taslakları (SMS, WhatsApp, kopyala; gönderen sensin) ve **112'yi ara**.
- **Raporlar, Sismik Ağ, Hazırlık**: İstatistikler, istasyon durumu, rehber, aile planı, afet çantası, zemin ve sigorta bilgileri.
- **Görünüm**: Açık, Koyu, AMOLED (`#000000`) ve Sistem temaları; üst çubukta Türkçe (`TR`) / İngilizce (`EN`) geçişi; büyük yazı, azaltılmış hareket ve ekran okuyucu etiketleri. Tablet ve bilgisayarda daraltılabilen kenar menüsü.
- **Hakkında**: Bu metin uygulamada **Menü → Hakkında** altında görünür.

## GitHub'da Yayınla Ve Telefonunda Aç

1. Bu depoyu GitHub'a gönder (ya da en azından **`index.html`** ve **`README.md`** dosyalarını **Add file → Upload files** ile yükle).
2. **Settings → Pages** sayfasını aç. **Source: Deploy from a branch**, **Branch: `main`**, klasör **`/ (root)`** seç ve **Save**'e bas.
3. Bir iki dakika sonra site `https://<kullanıcı-adın>.github.io/<depo>/` adresinde yayında olur.
4. Telefonunda aç:
    - **iPhone**: Safari → Paylaş → **Ana Ekrana Ekle**.
    - **Android**: Chrome → ⋮ → **Ana ekrana ekle**.

Konum yalnız `https://` adreslerinde çalışır (GitHub Pages zaten öyledir). Yerel dosya olarak açılırsa konum ve bazı veriler çalışmayabilir.

## Android APK'ya Dönüştürme

`index.html` tamamen kendi içinde bir dosyadır (betikler, stiller, yazı tipleri, simgeler ve sesler içine gömülüdür), bu yüzden herhangi bir WebView sarmalayıcısı onu doğrudan yükleyebilir:

- GitHub Pages adresini ya da uygulamanın assets klasöründeki `index.html` dosyasını yükle.
- **İnternet** erişimine ve "mevcut konumumu kullan" için **konum** iznine izin ver; WebView'de JavaScript ve DOM depolamayı aç.
- Veri kaynakları HTTPS üzerinden doğrudan cihazdan çekilir; arka uç gerekmez.

Hazır **`DisasterTracker.apk`** dosyası [Releases sayfasında](https://github.com/EgeGurkan/DisasterTracker/releases) bulunur. Uygulama kapalıyken de yakınındaki depremler için bildirim almak istersen konum izninde **"Her zaman izin ver"**i seç; uygulama ilk konum isteğinde bunu açıklayıp sorar.

## Veri Kaynakları

Veriler doğrudan tarayıcın tarafından çekilir; arada sunucu yoktur.

| Kaynak | Kullanım | Not |
| --- | --- | --- |
| [EMSC SeismicPortal](https://www.seismicportal.eu/) | Türkiye ve çevresi, dünya | AFAD ve Kandilli'nin bildirdiği Türkiye depremlerini de yayımlar |
| [USGS](https://earthquake.usgs.gov/earthquakes/feed/) | Dünya depremleri, volkan uyarıları | Deprem akışı ve Volkan Tehlikeleri Programı |
| [NOA-IG](https://bbnet.gein.noa.gr/) | Ege Denizi, Yunanistan, Batı Türkiye | FDSN olay ve istasyon akışları |
| [GFZ GEOFON](https://geofon.gfz.de/) | Dünya olayları ve sismik istasyonlar | FDSN olay ve istasyon akışları |
| [INGV](https://terremoti.ingv.it/) | Akdeniz ve İtalya, MedNet istasyonları | FDSN olay ve istasyon akışları |
| [KOERI EIDA](https://eida.koeri.boun.edu.tr/) | Türkiye sismik istasyonları | FDSN istasyon bilgileri |
| [JMA](https://www.jma.go.jp/jma/indexe.html) | Japonya ve Batı Pasifik | Sismik bülten ve tsunami akışları |
| [GeoNet](https://www.geonet.org.nz/) | Yeni Zelanda ve Güneybatı Pasifik | Quake API v2 |
| [NASA EONET](https://eonet.gsfc.nasa.gov/) | Sel, fırtına, orman yangını, volkan | Doğal olay izleyicisi |
| [GDACS](https://www.gdacs.org/) | Küresel afet uyarıları | Sel, kasırga, volkan, orman yangını |
| [NOAA / NWS](https://www.weather.gov/) | Hortum, sel, fırtına ve tsunami uyarıları | ABD; SPC fırtına raporları dahil |
| [GEM / EMME ve MTA](https://github.com/GEMScienceTools/gem-global-active-faults) | Haritadaki diri fay hatları | CC BY-SA 4.0 |
| [OpenStreetMap](https://www.openstreetmap.org/copyright) | Harita karoları ve yer arama | © OpenStreetMap katkıcıları |

Birden çok kurum aynı depremi bildirdiğinde kayıtlar tek olayda birleştirilir ve ayrıntı görünümünde her kurumun ölçümü yan yana gösterilir. Yer adları kaynağın gönderdiği biçimde gösterilir.

## Tek Dosyalı Sürümde Olmayanlar

- **Tarayıcı kapalıyken bildirimler** (Web Push ile kilit ekranı uyarıları), bildirim geçmişi, sohbet ve "Hissettin mi?". Bunlar sunucu sürümü gerektirir. Sekme açıkken (arka planda ya da küçültülmüş olsa da) tek dosyalı sürüm Chrome, Edge, Firefox, Opera ve Android Chrome'da sistem bildirimi gösterir: **Menü → Ayarlar → Bildirimler** altından aç. Android uygulaması deprem ve afet bildirimlerini telefonda kendisi üretir.
- **AFAD'ın Kendi Servisi**: AFAD tarayıcıdan doğrudan erişime izin vermez; ölçümleri EMSC üzerinden gelir. Kurumlar arasında büyüklükler birkaç onda bir farklı olabilir.
- **Deprem Erken Uyarısı**: Türkiye için kullanım hakları doğrulanmış yetkili bir erken uyarı akışı yoktur.
- **Çevrimdışı Yeniden Açma**: Sayfa açık kaldığı sürece düdük, kişiler, mesaj taslakları ve rehberler internetsiz çalışır; sayfayı çevrimdışıyken yeniden açmak için sunucu (PWA) sürümü ya da `index.html` dosyasını içeren APK gerekir.

## Gizlilik

Konumların, acil kişilerin, aile planın ve çanta listen yalnız cihazında (tarayıcı depolaması) saklanır. Mevcut konumun hiçbir yere gönderilmez; yer aramada yalnız yazdığın metin OpenStreetMap'e gönderilir.

## Önemli

Bu uygulama resmi bir uyarı kanalı değildir. Resmi duyurular için [AFAD](https://www.afad.gov.tr/)'ı ve yerel yetkilileri takip et. Acil durumda **112**'yi ara.

## Sorumluluk Reddi

- **Yalnız bilgilendirme amaçlıdır:** Afet Takip bağımsız, ticari olmayan bir hobi projesidir. Resmi, sertifikalı ya da gerçek zamanlı bir erken uyarı sistemi değildir ve can güvenliğiyle ilgili kararlarda ona güvenilmemelidir. Her zaman AFAD'ın, yerel yetkililerin ve acil servislerin resmi talimatlarına uy.
- **Üçüncü taraf verileri:** Tüm olay, istasyon ve harita verileri yukarıdaki üçüncü taraf kaynaklardan, kendi koşul ve lisanslarıyla gelir. Veriler gecikmeli, eksik, düzeltilmiş ya da hatalı olabilir; büyüklükler, konumlar, hissedilme alanları ve mesafeler tahminidir.
- **Bağlantı yoktur:** Uygulamanın AFAD, Kandilli Rasathanesi (KOERI), EMSC, USGS, NOAA, NASA, GDACS, JMA, GeoNet, INGV, GFZ, NOA, GEM, MTA, OpenStreetMap ya da adı geçen başka bir kurumla bağlantısı, onayı ya da desteği yoktur. Adları yalnız veri kaynaklarını belirtmek için kullanılır.
- **Acil durum özellikleri:** Düdük, mesaj taslakları ve arama düğmeleri kolaylık araçlarıdır. Çalışmaları cihazına, şebekene ve ayarlarına bağlıdır; mesaj taslakları hiçbir zaman otomatik gönderilmez.
- **Garanti yoktur:** Yazılım "olduğu gibi", hiçbir garanti olmadan sunulur. Yasaların izin verdiği en geniş ölçüde, yazar bu uygulamanın ya da verilerinin kullanımından veya kullanılamamasından doğan hiçbir zarar, yaralanma ya da kayıptan sorumlu değildir.
