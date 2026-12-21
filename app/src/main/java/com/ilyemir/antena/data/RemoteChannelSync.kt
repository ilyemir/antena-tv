package com.ilyemir.antena.data

import android.content.Context
import android.util.Log
import com.ilyemir.antena.player.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Arka planda 12 saatte bir açık `iptv-org` Türkiye listesini indirip yalnızca
 * kürasyonlu kanallarımızın yedek yayın adreslerini sessizce günceller.
 * İnternet yoksa veya sunucu yanıt vermezse hiçbir hata göstermez.
 */
object RemoteChannelSync {

    private const val TAG = "AntenaSync"
    private const val REMOTE_URL = "https://iptv-org.github.io/iptv/countries/tr.m3u"
    private const val SYNC_INTERVAL_MS = 12L * 60L * 60L * 1000L

    suspend fun syncIfDue(
        context: Context,
        channels: List<Channel>,
        force: Boolean = false,
    ): List<Channel>? = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.lastSyncMs < SYNC_INTERVAL_MS) return@withContext null

        runCatching {
            val request = Request.Builder()
                .url(REMOTE_URL)
                .header("User-Agent", NetworkClient.BROWSER_UA)
                .build()
            val body = NetworkClient.http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            } ?: return@withContext null

            val overrides = ChannelCatalog.mergeRemoteM3u(channels, body)
            if (overrides.isEmpty()) return@withContext null

            ChannelCatalog.saveOverrides(context, overrides)
            prefs.lastSyncMs = now
            Log.i(TAG, "Synced remote backups for ${overrides.size} channels")
            ChannelCatalog.applyOverrides(channels, overrides)
        }.onFailure { err ->
            Log.w(TAG, "Remote sync skipped: ${err.message}")
        }.getOrNull()
    }
}
