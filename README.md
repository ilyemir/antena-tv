# ANTENA v2

Xiaomi TV Box S (3. Nesil) ve Android TV cihazları için **sıfırdan yeniden yazılmış, ultra hafif, hızlı zap odaklı** canlı Türk TV uygulaması.

| | |
|---|---|
| Paket ID | `com.ilyemir.antena` |
| Sürüm | `2.1.0` (code 3) |
| Min / Target SDK | 26 / 34 |
| Mimari | Klasik Android View (`PlayerView` + `RecyclerView`), Jetpack Compose / Room / Ktor yok |
| Oynatıcı | AndroidX Media3 `1.4.1` + OkHttp `4.12.0` |
| İzinler | Yalnızca `INTERNET`, `ACCESS_NETWORK_STATE` |

## Mimari

```
com.ilyemir.antena
├── MainActivity.kt                  → Tek Activity: tam ekran yayın, OSD, saat, D-pad, ağ takibi
├── WakeService.kt                   → Sıfır olaylı erişilebilirlik servisi (uyanış ve açılışta Antena'yı açar)
├── data/
│   ├── Channel.kt                   → Kanal modeli (birincil + yedek + uzak URL listesi)
│   ├── M3uParser.kt                 → Genişletilmiş M3U/M3U8 ayrıştırıcı
│   ├── ChannelCatalog.kt            → Gömülü 47 Türk kanalını <5 ms'de yükler + uzak yedek birleştirir
│   ├── RemoteChannelSync.kt         → 12 saatte bir iptv-org tr.m3u üzerinden sessiz yedek tazeleme
│   └── Prefs.kt                     → SharedPreferences (son kanal, son senkron zamanı)
├── player/
│   ├── NetworkClient.kt             → Paylaşılan OkHttp bağlantı havuzu
│   ├── LiveTailHlsPlaylistTrimmer.kt→ TRT gibi 24 saatlik dev (~870 KB) canlı listeleri son 12 parçaya kırpar
│   ├── StreamResolver.kt            → web:// ve yt:// ön-çözümleyici + 25 dk TTL önbellek + paralel doğrulama
│   └── PlayerEngine.kt              → 1080p sınırı, 600 ms ilk tampon, chunkless prep, yedek URL ve hızlı dönüş
└── ui/
    └── ChannelAdapter.kt            → Sıfır tahsisli RecyclerView kanal satırı adaptörü
```

## Öne Çıkan Özellikler

- **Anında açılış:** Veritabanı veya web sunucusu beklenmeden gömülü listeden son izlenen kanal doğrudan başlar.
- **Her açılış ve uyanışta otomatik başlatma (`WakeService`):** Sıfır olaylı (0% CPU) erişilebilirlik servisi, arayüz içeriği okumadan ve Home tuşuna dokunmadan yalnızca `ACTION_SCREEN_ON` ve soğuk açılışta Antena'yı öne getirir. `tvOS Launcher` ile sorunsuz birlikte çalışır.
- **TRT canlı liste kırpıcısı:** 14.400 satırlık (~870 KB) 24 saatlik HLS medya listeleri ayrıştırılmadan önce yalnızca son 12 canlı parçaya indirgenir.
- **Hızlı zap & freeze-frame:** `bufferForPlaybackMs = 600 ms`, `setAllowChunklessPreparation(true)`, `keepContentOnPlayerReset(true)` — siyah ekran flaşı yok.
- **Paralel ön-çözümleme:** `web://` kanalları (DMAX, TLC) açılışta arka planda çözülüp 25 dakika önbellekte tutulur.
- **Kendi kendini onaran kanal havuzu:** `iptv-org` Türkiye listesinden 12 saatte bir yalnızca kürasyonlu kanalların `tvg-id` eşleşen yedek adresleri sessizce eklenir.
- **47 doğrulanmış Türk kanalı:** 26 kanal `ANA KANALLAR` listesinde, tamamı `TÜM KANALLAR` sekmesinde (Beyaz TV, Teve2, TV8.5, 360 TV, 24 TV, HT Spor, TRT Müzik, TRT Türk, TGRT Haber, Tele 1, KRT TV, Flash Haber dahil).
- **Sade kumanda kullanımı:**
  - `▲ / ▼` (`CH+ / CH−`): Kanal değiştir
  - `OK / ◀`: Büyük puntolu kanal listesi (`◀ / ▶` sekme değiştirir)
  - `▶`: Önceki kanala dön
  - `Geri`: Çekmeceyi kapat veya çift basışla çık

## Derleme ve Test

```bash
./gradlew testDebugUnitTest
./gradlew assembleRelease
adb -s 192.168.1.9:5555 install -r app/build/outputs/apk/release/app-release.apk
```
