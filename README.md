# DwgCep v1.4.0 — Samsung Galaxy S20

## Yenilikler (v1.4.0)
- **Gerçek İzole Android Süreci (`android:process=":dwgworker"`):** LibreDWG artık ana arayüzden tamamen ayrı bir Android servis sürecinde çalışır; R2018/ODA dosyalarda yerel hata olsa bile uygulama asla çökmez ve "önbelleği temizle" uyarısı çıkarmaz.
- **0 Nesne Sorununa Kesin Çözüm (Doğrudan C Geometri Çıkarıcı):** Standart DXF çıktısı boş veya 0 nesne döndürürse uygulama otomatik olarak C düzeyinde `LINE`, `LWPOLYLINE`, `CIRCLE`, `ARC`, `TEXT`, `MTEXT`, `SOLID` ve katmanları doğrudan DWG nesne belleğinden çıkarıp çizer.
