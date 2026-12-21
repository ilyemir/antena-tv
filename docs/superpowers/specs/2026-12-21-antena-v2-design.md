# Antena v2 — Tasarım Belgesi

**Tarih:** 2026-12-21
**Hedef Cihaz:** Xiaomi TV Box S 3. Nesil (`MiTV-AFMU0`, Android 14 / API 34, 2 GB RAM, Amlogic s7d, `1920x1080` @ 320dpi)
**Paket:** `com.ilyemir.antena` (`versionCode = 2`, `versionName = 2.0.0`)

## Amaç ve Neden
Uygulamayı anane ve ebeveynlerin geleneksel televizyon gibi zahmetsizce kullanabileceği, anında açılan, kanal geçişleri hızlı ve 2 GB RAM'li kutuyu yormayan bir canlı TV oynatıcısına dönüştürmek.

Televizyon açılınca otomatik başlatma sorunu Projectivy Launcher'ın "Autostart on boot / resuming from standby" ayarıyla çözüldüğü için açılış servisleri ve `BOOT_COMPLETED` alıcısı v2'de tamamen kaldırıldı.

## Hedefler
- Soğuk açılışta sıfır bekleme ile son izlenen kanalı başlatma.
- Düşük bellek tüketimi (~45–60 MB PSS bandı; v1'de ~130 MB).
- TRT gibi 14.400 satırlık (~870 KB) canlı HLS medya listelerini ~1 KB'a kırparak hızlı kanal açılışı.
- `web://` kanallarını (DMAX, TLC vb.) açılışta arka planda paralel ön-çözümleme ve önbellekleme.
- Güncel açık Türk kaynaklarından (`iptv-org`) 12 saatte bir sessiz yedek adres yenileme.
- Uzaktan okunabilir, hataya dayanıklı, sadece gerekli tuşları kullanan sade arayüz.

## Kapsam Dışı (Bilinçli Olarak Kaldırılanlar)
- Jetpack Compose, Room, DataStore.
- Ktor web sunucusu (:8080), telefon paneli, mDNS/NSD, QR kodu.
- NumPad şeridi, kilit modu, uyku zamanlayıcısı, görüntü oranı döngüsü.
- `BootReceiver`, `BootLaunchService`, `SYSTEM_ALERT_WINDOW`, foreground service izinleri.

## Seçilen Yaklaşım
**Yaklaşım 1 — Sıfırdan Ultra-Hafif Klasik Android TV** seçildi:
- Klasik Android View (`PlayerView` + `RecyclerView`) + `SharedPreferences` + senkron M3U katalog yükleme.
- Paylaşılan `OkHttpClient` havuzu + `Media3` `1.4.1` (`HlsMediaSource` + `setAllowChunklessPreparation(true)` + `LiveTailHlsPlaylistParserFactory`).
- 1080p üst sınır (TRT'nin ağır 1440p akışını engeller) + `bufferForPlaybackMs = 600 ms`.
- Çoklu URL yedekleme ve oturum içi "kazanan URL" hafızası.
- Ağ dönüşünde (`ConnectivityManager.NetworkCallback`) beklemeden yeniden bağlanma.

## Kumanda Haritası
- `▲ / ▼` (`CH+ / CH−`): Aktif liste (Ana Kanallar veya Tüm Kanallar) içinde kanal değiştirme.
- `OK / ◀`: Sol kanal çekmecesi (`ANA KANALLAR` / `TÜM KANALLAR`). Çekmece açıkken `◀ / ▶` sekme değiştirir.
- `▶` (`LAST_CHANNEL`): Önceki kanala geri dön.
- `Geri`: Çekmece açıksa kapat; değilse çift basışta çıkış.
