# DwgCep — Samsung Galaxy S20 için Hafif Çevrimdışı DWG/DXF Görüntüleyici ve Dönüştürücü

**DwgCep**, reklam veya bulut yüklemesi olmadan doğrudan telefon üzerinde **DWG → DXF dönüşümü** (LibreDWG 0.13.3 `arm64-v8a` yerel C motoru) ve hızlı **2D CAD görüntüleme** yapan hafif bir Android uygulamasıdır.

## Özellikler
- **Tamamen Çevrimdışı DWG → DXF:** Tek dosya veya toplu (çoklu) DWG seçimini R2000 / R2004 / R2010 / R2013 / R2018 DXF formatına çevirir.
- **Hafif 2D Görüntüleyici:** 1 parmak kaydırma, 2 parmak yakınlaştırma ve serbest döndürme, 90° sol/sağ döndürme, ekrana sığdırma, koyu/açık zemin.
- **Katman (Layer) Yönetimi:** Katmanları tek tek veya topluca açıp kapatma.
- **Köşe Yakalamalı Mesafe Ölçümü:** İki nokta arası mesafe, ΔX ve ΔY okuma.
- **Paylaş & Kaydet:** Çevrilen DXF'i telefona kaydetme veya WhatsApp / Mail / Drive ile paylaşma.

## Bilgisayara Android Studio Kurmadan APK Üretme (GitHub Actions)

1. [GitHub](https://github.com) hesabınızda yeni bir depo (Repository) oluşturun (ör. `DwgCep`, Public veya Private olabilir).
2. Bu ZIP dosyasının içindeki **tüm dosya ve klasörleri** (`.github/workflows/build-apk.yml` dahil!) deponun ana dizinine yükleyin.
   - *İpucu:* GitHub web arayüzünde gizli `.github` klasörü bazen sürükle-bırak ile atlanabilir. En temiz yol bilgisayarda `git init && git add . && git commit -m "init" && git push` yapmak veya web arayüzünden `.github/workflows/build-apk.yml` dosyasını "Add file → Create new file" ile eklemektir.
3. GitHub deponuzda üst menüden **Actions** sekmesine tıklayın.
4. **Build DwgCep APK (Galaxy S20 arm64)** iş akışı otomatik başlar (başlamazsa sağdan **Run workflow** butonuna basın).
5. Yaklaşık **4–6 dakika** sonra derleme yeşil tik ile tamamlandığında, iş akışı sayfasının en altındaki **Artifacts** bölümünden `DwgCep-GalaxyS20-arm64-APK` dosyasını indirin.
6. İndirilen ZIP içindeki `app-release.apk` dosyasını Samsung Galaxy S20'nize aktarıp dokunarak kurun (*Bilinmeyen kaynaklardan yüklemeye izin ver* uyarısı çıkarsa onaylayın).

