# DroidServer Runner

[English](README.en.md)

[DroidServer](https://github.com/kasimtmc/droidserver)'ın Google Play sürümünde bulunmayan işleri yapan eşlik uygulaması:
**otomatik SMS gönderme** (giriş kodları, uyarılar, otomasyonlar). Container çalıştırma (Docker imajları) da sonraki
sürümlerde buraya gelecek.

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
- Derleme: `./gradlew :app:assembleDebug`. Debug derlemesi Android Studio'nun debug anahtarıyla imzalanır ve yalnızca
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
