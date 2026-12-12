# DwgCep — Çevrimdışı DWG, DXF ve NetCAD NCZ Görüntüleyici (Android)

**DwgCep**, reklam, abonelik veya bulut yüklemesi olmadan doğrudan telefon üzerinde **DWG**, **DXF** ve **NetCAD (.NCZ)** çizimlerini açan ve **DXF** formatına dönüştüren hafif, açık kaynaklı bir Android uygulamasıdır.

## Özellikler

- **Geniş CAD & Harita Format Desteği:** AutoCAD **DWG** (R2000–R2018), **DXF** ve **NetCAD (.NCZ)** dosyalarını tamamen çevrimdışı açar.
- **İzole LibreDWG 0.15 Motoru:** Yerel `arm64-v8a` C motoru ayrı bir Android sürecinde (`:dwgworker`) çalışır; büyük veya sorunlu DWG dosyalarında uygulamanın çökmesini önler.
- **Çevrimdışı DXF Dönüştürme:** Tekil veya **Toplu DXF** moduyla DWG ve NCZ dosyalarını R2000 / R2004 / R2010 / R2013 / R2018 DXF olarak kaydeder ve paylaşır.
- **Saha Ölçüm Araçları:** Köşeye otomatik yakalama (vertex snap) ile **Mesafe** ve çokgen **Alan / Çevre (m²)** ölçümü.
- **Türkçe Karakter & Metin Arama:** Çizim içinde Türkçe karakter duyarlı ada/parsel/metin araması yapıp hedefe odaklanır; `Ø / Φ / ± / °` gibi mühendislik sembollerini doğru gösterir.
- **Akıcı 2D Görüntüleyici:** 1 parmak kaydırma, 2 parmak yakınlaştırma ve serbest döndürme, 90° döndürme, katman açma/kapama, koyu/açık zemin.

## İndirme ve Kurulum (Android 8.0+ / 64-bit `arm64-v8a`)

1. Sağdaki **[Releases](../../releases)** bölümünden en güncel **`DwgCep-vX.X.X-arm64.apk`** dosyasını indirin.
2. İndirilen APK dosyasına dokunup kurun (gerekirse *"Bilinmeyen kaynaklardan yüklemeye izin ver"* seçeneğini açın).
3. Yeni sürüm güncellerken imza çakışması olmaması için önce eski sürümü kaldırıp yeni APK'yı kurun. Google Play Protect taraması uzun sürerse kurulum sırasında interneti 10 saniyeliğine kapatıp tekrar deneyebilirsiniz.

## Kaynaktan Derleme

Proje **GitHub Actions** ile otomatik derlenir. Yerel derleme için Android NDK ve JDK 17 gerekir:

```bash
chmod +x scripts/build_libredwg_arm64.sh
./scripts/build_libredwg_arm64.sh
./gradlew assembleRelease
