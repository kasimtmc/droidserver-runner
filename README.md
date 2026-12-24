# DroidServer Runner

[English](README.en.md)

[DroidServer](https://plyground.org/droidserver/)'ın Google Play sürümünde bulunmayan işleri yapan eşlik uygulaması:
**otomatik SMS gönderme** (giriş kodları, uyarılar, otomasyonlar) ve **container çalıştırma** (Docker imajları, root
gerekmeden).

Runner tek başına bir şey yapmaz. Yalnızca aynı telefondaki DroidServer'a hizmet verir.

## Bu işler neden Play sürümünde yok?

- **SMS izni.** Google Play, `SEND_SMS` gibi SMS izinlerini yalnızca telefonun varsayılan SMS uygulaması olan ya da
  birkaç dar istisnaya giren uygulamalara veriyor. Kendi sunucunuzun doğrulama kodlarını telefonun SIM'inden göndermek
  bu istisnalara girmiyor. Play'deki DroidServer bu yüzden SMS'i ya bir SMS sağlayıcısıyla (Netgsm, İleti Merkezi,
  Twilio) ya da her mesajda sizin onayınızla (bildirime dokununca SMS uygulamanız açılır) gönderir.
- **İndirilen kod ve container'lar.** Play kuralları, uygulamanın Play dışından çalıştırılabilir kod indirip
  çalıştırmasına izin vermiyor. Güncel Android hedefleyen uygulamalar da kendi klasörlerine indirdikleri programları
  çalıştıramıyor. Docker imajlarını çalıştırmak ikisine de takılıyor.

Bunlar Play'in kuralları; DroidServer bu kuralları dolanmaz. Play sürümü Runner olmadan da eksiksiz çalışır. Runner,
Play dışından kurmayı kendisi seçen kullanıcılar içindir.

## Güvenlik

- Runner yalnızca **DroidServer'la aynı anahtarla imzalanmış** uygulamalara hizmet verir. Her istekte arayanın imzası
  denetlenir; başka bir uygulama Runner üzerinden SMS gönderemez.
- DroidServer da yalnızca kendi imzasını taşıyan Runner'a bağlanır. Aynı adı taşıyan sahte bir uygulamaya bağlanmaz.
- Kimin, ne zaman, günde kaç SMS gönderebileceği DroidServer'da belirlenir (günlük sınır, denetim kaydı). Runner yalnızca
  gönderir; numaraları ve mesaj metinlerini saklamaz. Ekranında yalnızca gönderilen SMS sayısı ve son hata görünür.
- İnternete yalnızca "Güncellemeleri denetle"ye bastığınızda, GitHub'daki son sürümü öğrenmek için çıkar.

## Container'lar

DroidServer'da Uygulamalar → **+** → Nasıl çalışsın: **Container** seçilip bir imaj adı (örn. `nginx:alpine`) verilince
imaj Runner'da indirilir ve çalıştırılır. Yayın, HTTPS, erişim kuralları ve güvenlik duvarı DroidServer'dadır; ayrıntılar
DroidServer'ın README'sinde (Kendi uygulamalarınız → Container).

- **Root gerekmez.** İmaj [PRoot](https://proot-me.github.io) ile kendi kök dizininde çalışır. PRoot [Termux'un
  sürümünden](https://github.com/termux/proot) derlenir; DroidServer için küçük bir ağ eklentisi eklenir
  ([`native/`](native)).
- **İndirme.** Herkese açık kayıt defterlerinden (Docker Hub, GHCR, Quay…), yalnızca arm64 imajları. Her katman sha256 ile
  doğrulanır; katmanlar açılırken kök dizinin dışına yazan, setuid ve aygıt dosyası girdileri uygulanmaz.
- **Ağ.** Container'ın dinlediği her port `127.0.0.1`'e çevrilir: yerel ağa kendi portunu açamaz, dışarıya yalnızca
  DroidServer üzerinden ulaşılır. İnternet ve DNS çalışır. Telefonun içinde (`127.0.0.1`) yalnızca DroidServer'ın
  izin verdiği portlara bağlanabilir: DroidServer'ın kendisi, container'ın kendi portları, bağlı olduğu uygulama ve
  (ortak ortam değişkenleri ya da kendi veritabanı varsa) bileşenler; diğerleri "bağlantı reddedildi" alır. Böylece
  başka bir servisin iç portuna DroidServer'ın erişim denetimini atlayarak ulaşamaz. Sınırlar: `sendmsg` ile
  `127.0.0.1`'e gönderilen UDP süzülmez; container olmayan uygulamalar ve telefondaki diğer uygulamalar için böyle bir
  ayrım yoktur (Android'de root olmadan yapılamaz).
- **Yaşam süresi.** Container'ları DroidServer başlatır ve durdurur; DroidServer kapanırsa ya da çökerse Runner başlattığı
  container'ları durdurur. DroidServer 60 sn hiç haber vermezse de (örn. donduysa) container'ları durdurulur. Çalışırken bildirimde "N container çalışıyor" görünür.
- **Terminal.** DroidServer'daki Terminal düğmesi çalışan container'ın içinde, aynı ortam ve birimlerle bir kabuk (`sh`)
  açar: komutlar satır satır gider, çıktısı DroidServer'da görünür. Gerçek bir terminal değildir; tam ekran programlar
  (vi, top) ve girdi bekleyen komutlar çalışmaz. İmajda `/bin/sh` olmalı.
- **Kısıtlar.** PRoot sistem çağrılarını izlediği için yavaştır. Root ya da çekirdek özelliği isteyen imajlar (systemd,
  iptables, FUSE) çalışmaz. Yalnızca arm64 telefonlarda; diğerlerinde Runner yalnızca SMS için kullanılır.
- **Veri.** İmajlar, kök dizinler ve birimler Runner'ın kendi klasöründedir. Uygulama DroidServer'da silinince kök dizini
  ve birimleri de silinir. Runner kaldırılırsa hepsi silinir.
- **Müzik ve video klasörleri.** DroidServer'daki müzik ya da video klasörü container'a salt okunur birim olarak
  bağlanabilir (örn. bir medya aracı kitaplığı okur). Bunun için Runner'ın medya okuma izni gerekir: Runner'ı açıp
  **Medya izni ver**'e basın. Runner yalnızca DroidServer'ın verdiği klasörü bağlar; başka dosyalara dokunmaz.

## Kurulum

1. [Sürümler](https://github.com/kasimtmc/droidserver-runner/releases/latest) sayfasından `droidserver-runner-<sürüm>.apk`'yı
   indirin. İsterseniz yanındaki `.sha256` dosyasıyla doğrulayın.
2. APK'yı açıp kurun. Android, tarayıcıya ya da dosya yöneticisine "bilinmeyen uygulamaları yükleme" izni vermenizi
   isteyebilir.
3. Runner'ı açın ve **SMS iznini ver**'e basın.
   - İzin penceresi açılmıyorsa ya da izin soluk görünüyorsa: Android 13 ve sonrası, Play dışından kurulan
     uygulamaların hassas izinlerini kısıtlar. **Ayarlar → Uygulamalar → DroidServer Runner → ⋮ → Kısıtlı ayarlara izin
     ver**'i açın, sonra izni verin.
4. DroidServer'da **Sihirbaz → Genel → Telefon özellikleri → SMS → Doğrudan (otomatik)**'u seçin. Ana ekrandaki Runner
   kartında "bağlı" ve "SMS izni: var" yazmalı.

**Gelişmiş Koruma:** Android 16'nın Gelişmiş Koruma kipi açıksa Play dışından uygulama hiç kurulamaz. Bu durumda
Runner kullanılamaz; DroidServer'ın SMS sağlayıcısı ya da onaylı gönderim yolları çalışmaya devam eder.

## DroidServer'ın GitHub sürümünü kullananlar

GitHub sürümündeki yerleşik SMS gönderme ileride kaldırılacak ve yerini Runner alacak; böylece Play ve GitHub sürümleri
aynı olacak. Geçiş döneminde ikisi birlikte çalışır: Runner kurulu ve izinliyse SMS onunla gider, değilse yerleşik yolla.
Kaldırma yapılmadan önce uygulamada ve sürüm notunda haber verilecek.

## Geliştirme

- Protokol: [`IRunner.aidl`](app/src/main/aidl/com/plyg/droidserver/runner/IRunner.aidl). DroidServer deposundaki kopyasıyla
  aynı tutulur; yalnızca sona yöntem eklenir, sürüm `protocol` alanıyla bildirilir.
- Derleme: `./gradlew :app:assembleDebug`. NDK 29.0.14206865 gerekir; PRoot ve talloc kaynakları sabit sürümleriyle ve
  sha256 denetimiyle `native/.cache`'e indirilir (`native/build-proot.sh`). Katman açmanın güvenlik testleri telefonda
  çalışır: `./gradlew :app:connectedDebugAndroidTest`. Debug derlemesi Android Studio'nun debug anahtarıyla imzalanır ve yalnızca
  DroidServer'ın debug derlemesiyle (`com.plyg.droidserver.debug`) eşleşir.
- Sürüm yayınlama: `v<sürüm>` etiketi (örn. `v0.1.0`) gönderilince iş akışı imzalı APK'yı ve sha256'sını Sürümler'e
  yükler. Depoda DroidServer'la aynı secret'lar gerekir: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
  `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. Anahtar DroidServer'ınkiyle aynı olmalı; başka anahtarla imzalanan Runner'a
  DroidServer bağlanmaz.

## Lisans

GPLv3, bkz. [LICENSE](LICENSE).

---

**Özetle çözüm:** Otomatik SMS istiyorsanız ve Play dışından uygulama kurmayı kabul ediyorsanız, Runner'ı kurun:
[son sürümün APK'sı](https://github.com/kasimtmc/droidserver-runner/releases/latest).
