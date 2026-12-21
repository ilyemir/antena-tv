package com.ilyemir.antena.player

import android.util.Log
import com.ilyemir.antena.data.Channel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * `web://` ve `yt://` önekli dinamik yayın adreslerini gerçek `.m3u8` adresine çevirir.
 *
 * v2 hız iyileştirmeleri:
 *  - Paylaşılan [NetworkClient.http] bağlantı havuzu.
 *  - 25 dakikalık bellek içi önbellek + açılışta arka plan paralel ön-çözümleme ([preResolveAll]).
 *  - Aday `.m3u8` adresleri sırayla değil paralel doğrulanır.
 */
object StreamResolver {

    private const val TAG = "AntenaResolver"
    const val WEB_SCHEME = "web://"
    const val YT_SCHEME = "yt://"

    private const val CACHE_TTL_MS = 25L * 60L * 1000L
    private const val MAX_CANDIDATES = 4
    private const val INNERTUBE_PLAYER_URL =
        "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"

    data class Resolved(val url: String, val userAgent: String?)
    private data class CachedEntry(val resolved: Resolved, val expiresAtMs: Long)

    private val cache = ConcurrentHashMap<String, CachedEntry>()

    private val m3u8Regex = Regex("""https?:\\?/\\?/[^"'\s\\]+?\.m3u8[^"'\s\\]*""")
    private val hlsManifestRegex = Regex(""""hlsManifestUrl"\s*:\s*"(https:[^"]+)"""")
    private val videoIdRegex = Regex(""""videoId"\s*:\s*"([\w-]{11})"""")
    private val watchVRegex = Regex("""[?&]v=([\w-]{11})""")

    fun needsResolution(url: String): Boolean =
        url.startsWith(WEB_SCHEME, ignoreCase = true) || url.startsWith(YT_SCHEME, ignoreCase = true)

    fun invalidate(rawUrl: String) {
        cache.remove(rawUrl)
    }

    /** Uygulama açıldıktan kısa süre sonra tüm `web://` birincil adresleri paralel önbelleğe alır. */
    suspend fun preResolveAll(channels: List<Channel>, initialDelayMs: Long = 600L) {
        if (initialDelayMs > 0) delay(initialDelayMs)
        val targets = channels
            .mapNotNull { it.urls.firstOrNull() }
            .filter { needsResolution(it) }
            .distinct()
        if (targets.isEmpty()) return

        supervisorScope {
            targets.map { rawUrl ->
                async(Dispatchers.IO) {
                    runCatching {
                        val res = resolve(rawUrl, forceRefresh = false)
                        Log.i(TAG, "Pre-resolved $rawUrl -> ok=${!needsResolution(res.url)}")
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun resolve(rawUrl: String, forceRefresh: Boolean = false): Resolved {
        if (!needsResolution(rawUrl)) return Resolved(rawUrl, null)

        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            cache[rawUrl]?.let { entry ->
                if (now < entry.expiresAtMs) return entry.resolved
            }
        }

        val resolved = when {
            rawUrl.startsWith(WEB_SCHEME, ignoreCase = true) -> {
                val page = rawUrl.removePrefix(WEB_SCHEME)
                val found = runCatching { resolveWeb(page) }.getOrNull()
                if (found != null) {
                    val result = Resolved(found, null)
                    cache[rawUrl] = CachedEntry(result, now + CACHE_TTL_MS)
                    result
                } else {
                    Resolved(page, null)
                }
            }
            rawUrl.startsWith(YT_SCHEME, ignoreCase = true) -> {
                val page = rawUrl.removePrefix(YT_SCHEME)
                val found = runCatching { resolveYouTube(page) }.getOrNull()
                val result = Resolved(found ?: page, NetworkClient.MOBILE_UA)
                if (found != null) {
                    cache[rawUrl] = CachedEntry(result, now + CACHE_TTL_MS)
                }
                result
            }
            else -> Resolved(rawUrl, null)
        }
        return resolved
    }

    private suspend fun resolveWeb(pageUrl: String): String? = withContext(Dispatchers.IO) {
        val html = fetchText(pageUrl, NetworkClient.BROWSER_UA) ?: return@withContext null
        val candidates = m3u8Regex.findAll(html)
            .map {
                it.value
                    .replace("\\/", "/")
                    .replace("&amp;", "&")
                    .trimEnd('\\')
            }
            .distinct()
            .take(MAX_CANDIDATES)
            .toList()
        if (candidates.isEmpty()) return@withContext null
        if (candidates.size == 1) return@withContext candidates.first()

        val referer = runCatching {
            val u = URI(pageUrl)
            "${u.scheme}://${u.host}/"
        }.getOrNull()

        // Birden fazla aday varsa (Teve2 gibi) paralel doğrula, ilk çalışanı al.
        val checks = coroutineScope {
            candidates.map { candidate ->
                async(Dispatchers.IO) {
                    if (isLivePlaylist(candidate, referer)) candidate else null
                }
            }.awaitAll()
        }
        checks.firstOrNull { it != null } ?: candidates.first()
    }

    private fun isLivePlaylist(url: String, referer: String?): Boolean = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", NetworkClient.BROWSER_UA)
            .apply { if (referer != null) header("Referer", referer) }
            .build()
        NetworkClient.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use false
            val body = resp.body ?: return@use false
            val buf = ByteArray(128)
            val n = body.byteStream().read(buf)
            if (n <= 0) return@use false
            val head = String(buf, 0, n, Charsets.UTF_8)
            head.contains("#EXTM3U") || head.contains("#EXTINF") || head.contains("#EXT-X-STREAM-INF")
        }
    }.getOrDefault(false)

    private suspend fun resolveYouTube(liveUrl: String): String? = withContext(Dispatchers.IO) {
        val liveHtml = fetchText(liveUrl, NetworkClient.MOBILE_UA)
        liveHtml?.let(::extractHls)?.let { return@withContext it }

        val videoId = liveHtml?.let { videoIdRegex.find(it)?.groupValues?.get(1) }
            ?: watchVRegex.find(liveUrl)?.groupValues?.get(1)
            ?: return@withContext null

        val watchHtml = fetchText("https://www.youtube.com/watch?v=$videoId", NetworkClient.MOBILE_UA)
        watchHtml?.let(::extractHls) ?: fetchPlayerResponseHls(videoId)
    }

    private fun extractHls(text: String): String? =
        hlsManifestRegex.find(text)?.groupValues?.getOrNull(1)?.replace("\\/", "/")

    private fun fetchText(url: String, userAgent: String): String? = try {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .build()
        NetworkClient.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun fetchPlayerResponseHls(videoId: String): String? = runCatching {
        val json = "{\"context\":{\"client\":{\"clientName\":\"WEB\",\"clientVersion\":\"2.20240726.00.00\"," +
            "\"hl\":\"tr\",\"gl\":\"TR\"}},\"videoId\":\"$videoId\"}"
        val req = Request.Builder()
            .url(INNERTUBE_PLAYER_URL)
            .header("User-Agent", NetworkClient.BROWSER_UA)
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        NetworkClient.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body?.string()?.let(::extractHls)
        }
    }.getOrNull()
}
