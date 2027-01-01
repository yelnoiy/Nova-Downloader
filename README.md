# Zembil

Android için video, görsel ve dosya indirme yöneticisi. Kotlin, Jetpack Compose ve Material 3 ile yazıldı. Android 10 ve üstünde çalışır.

Adı, eskiden pencereden iple sarkıtılan hasır sepetten gelir. 2.0 öncesinde adı NOVA idi; o sürümler Ayarlar üzerinden Zembil'e güncellenir. Güncelleme bozulmasın diye paket adı (`com.nova.downloader`) ve depo adresi değişmedi.

## Özellikler

- **Tek bağlantı analizi:** Yapıştırılan, paylaşılan veya dahili tarayıcıdan gelen bağlantının türünü bulur ve doğru bölümü açar.
- **Video:** HTML5, HLS ve DASH kaynakları; yalnızca gerçekten var olan kaliteler; MP4/MKV/WebM; MP3/M4A/AAC/FLAC/WAV; SRT/VTT altyazı.
- **Görsel:** Özgün boyutu tercih etme, çözünürlük okuma, yinelenenleri gizleme, çoklu seçim, ZIP, Pixiv ve DeviantArt'a dahili tarayıcıda kendi hesabınla giriş.
- **Toplu link:** Fotoğraf ve video bağlantılarını karışık ekleyip hepsini tek seferde indirme.
- **Paylaş, hemen insin:** Paylaş menüsündeki "Zembil ile hemen indir", uygulamayı açmadan ayardaki kaliteyle indirir.
- **Oynatma listesi:** YouTube listesinin tamamı açılır (en çok 500 video), istenenler işaretlenip indirilir.
- **YouTube gönderileri:** Kanalların topluluk gönderilerindeki fotoğraflar özgün boyutuyla iner; gönderiye eklenen video da açılır.
- **Müzik bilgisi:** MP3 dosyalarına kapak, parça ve sanatçı adı yazılır.
- **Altyazı dili:** Ayarda seçilen dil videoda varsa altyazı dosyası da kendiliğinden iner.
- **Kısmi indirme:** Çubuk sürüklenerek ya da süre yazılarak videonun yalnızca o kısmı indirilir. Görüntü yeniden işlenmediği için bölüm birkaç saniye erken başlayabilir.
- **Kısa yazılar:** Kısayollarla indirirken altta çıkan yazılar ve uygulamanın altındaki indirme çubuğu ayarlardan ayrı ayrı kapatılır.
- **Klasörde var uyarısı:** İndirmeden önce seçilen klasöre bakılır; aynı dosya duruyorsa haber verilir. İndirme geçmişi kullanılmaz.
- **Sponsorları atla:** YouTube videolarındaki sponsor, kendi reklamı, giriş ve kapanış gibi bölümler kesilir. Veriler [SponsorBlock](https://sponsor.ajay.app) topluluğundan gelir (CC BY-NC-SA 4.0).
- **Dosyanın içine gömme:** Kapak fotoğrafı, ad ve kaynak adresi, bölüm başlıkları, altyazı.
- **Önizleme:** Seçilen kısım indirilmeden, döngüyle izlenir. Görüntü ile sesi ayrı veren sitelerde ikisi birlikte oynatılır.
- **Düzenleme:** Telefondaki video ve sesler için kesme, birleştirme, döndürme, aynalama, kenar kırpma, 9:16 / 1:1 / 4:5 / 16:9 oran, hız, tersten oynatma, ses düzeyi, müzik ekleme, GIF, kareyi fotoğraf kaydetme, MP4/MKV/WebM/MP3/M4A/WAV/FLAC çevirme ve altyazı gömme. Ana sayfadan ve kitaplıktan açılır.
- **Dönüştürme:** Telefondaki bir video MP3'e çevrilir ya da seçilen boyuta küçültülür; ana sayfadan da kitaplıktan da başlatılır. Asıl dosya yerinde kalır ve internet gerekmez.
- **Kısayollar:** Bildirim paneli düğmesi ve ana ekran widget'ı, kopyalanan bağlantıyı uygulamayı açmadan indirir. Ayarda açılırsa, birden fazla fotoğraf olduğunda küçük bir pencerede hangilerinin ineceğini sorar. Tek fotoğraf ve video sormadan iner. Bağlantının okunması uzarsa altta küçük bir kutu görünür; kutunun dışına dokununca telefon hemen bırakılır, okuma arkada sürer ve seçim gerekirse bildirimle sorulur.
- **Renkler:** Beş hazır renk; Android 12 ve üstünde duvar kâğıdına uyan renk.
- **Kilitli klasör:** Seçilen dosyalar uygulamanın özel alanına taşınır, parmak izi ya da ekran kilidiyle açılır. Videoların kapağı kendi karelerinden gelir, fotoğraf ve videolar arasında kaydırarak geçilir, kategoriler ayarlardan kapatılabilir. Uygulama kaldırılırsa bu dosyalar da silinir.
- **İndirme motoru:** Çok bağlantı, HTTP Range, kaldığı yerden devam, kuyruk, öncelik, hız sınırı, yeniden deneme.
- **Kitaplık, oynatıcı, tarayıcı, açık/koyu tema ve tablet düzeni.**
- **Güncelleme:** Yeni sürümü GitHub'dan bulur, SHA-256 ile doğrular; kurulumu Android onaylatır.

## Durum

Motor, analiz, adaptörler, güncelleyici ve ekranlar otomatik testlerden geçer. Testler yerel sunucu ve örnek yanıtlarla çalışır. Şunlar henüz **doğrulanmadı**:

- Gerçek telefonda çalışma, pil ve bellek ölçümü.
- yt-dlp ve FFmpeg'in telefonda çalışması.
- Pixiv, YouTube, Instagram ve diğer sitelerin canlı yanıtları. Uygulama bu siteleri deneysel gösterir.
- Sayfayı arkada açıp video arama (WebView yalnızca telefonda çalışır).
- Başka uygulamadan paylaşınca, Zembil kapalıyken indirmenin başlaması.
- Parmak izi penceresi.
- Bildirim paneli düğmesinin ve widget'ın gerçek telefonda eklenmesi ve çalışması; duvar kâğıdından renk alma.
- Dönüştürmenin telefondaki hızı ve ısınma. Dönüştürme ve bölüm indirme bilgisayardaki FFmpeg ve yt-dlp ile denendi (`NOVA_FFMPEG` ve `NOVA_KESIT` ile `ConverterTest`).
- Düzenleme ekranı, seçilen kısmın önizlemesi ve kısmi indirme çubuğu; YouTube gönderileri; klasörde var uyarısı, sponsor atlama ve dosyanın içine gömme: telefonda denenmedi.
- Kilitli klasördeki videoların kapağı (gerçek video dosyasıyla) ve seçim bildiriminin telefonda ekranın üstünde belirmesi.
- Android 13 ve üstünde camın kenarlarındaki bükülme ile kaydırırken bulanıklığın akıcılığı.
- MP3 kapağının müzik uygulamalarında görünmesi (etiket, dosya üzerinde ayrı bir okuyucuyla denetlendi).

Internet Archive canlı sitede denendi: kamu malı bir filmin kaliteleri bulundu, kısa bir film indirildi (`NOVA_ARCHIVE=1` ile `LiveArchiveTest`).

Bilinen sınırlar: büyük dosyalar kaydedilirken kısa süre iki kat yer gerekir; Imgur albümleri desteklenmez; canlı yayınlar indirilmez.

## Kapsam dışı

Zembil DRM korumalı içerikleri indirmez ve erişim kontrollerini aşmaz. Yalnızca indirme hakkınız olan içerikler için kullanın.

## Derleme

JDK 21 ve Android SDK 35 gerekir.

```
gradlew testDebugUnitTest :core:test
gradlew :app:assembleRelease
```

`yayinla.ps1` testleri çalıştırır, APK'ları derler, imzayı ve sürümü denetler, sonra GitHub sürümü oluşturur.

## Modüller

`app`, `core`, `ui`, `database`, `download-engine`, `media-analyzer`, `platform-adapters`, `video-downloader`, `image-downloader`, `browser`, `settings`

## Lisans

GPL-3.0. [youtubedl-android](https://github.com/yausername/youtubedl-android), [yt-dlp](https://github.com/yt-dlp/yt-dlp) ve [FFmpeg](https://ffmpeg.org) kullanır.
