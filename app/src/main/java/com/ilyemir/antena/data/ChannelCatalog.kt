package com.ilyemir.antena.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Kanal listesini APK'ya gömülü dosyalardan senkron ve <5 ms içinde yükler.
 * Room veya DataStore yoktur; açılışta ilk kanal anında oynamaya başlar.
 *
 * Arka planda [RemoteChannelSync] tarafından indirilen `iptv-org` Türkiye yedek
 * adresleri yalnızca `tvg-id` eşleşmesiyle kanalın [Channel.urls] listesinin sonuna
 * eklenir — kanal sırası, isimleri ve Ana Kanallar listesi asla bozulmaz.
 */
object ChannelCatalog {

    private const val OVERRIDES_FILE = "remote_overrides.json"
    private const val FAVORITES_ASSET = "default_favorites.txt"
    private const val M3U_ASSET = "default_tr.m3u"

    fun load(context: Context): List<Channel> {
        val m3uText = context.assets.open(M3U_ASSET)
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val favorites = context.assets.open(FAVORITES_ASSET)
            .bufferedReader(Charsets.UTF_8).use { it.readLines() }
        val base = buildFromM3u(m3uText, favorites)
        val overrides = readOverrides(File(context.filesDir, OVERRIDES_FILE))
        return applyOverrides(base, overrides)
    }

    /** Saf yardımcı: M3U metni ve favori listesinden sıralı kanal listesi üretir. */
    fun buildFromM3u(m3uText: String, favoriteNames: List<String>): List<Channel> {
        val entries = M3uParser.parse(m3uText)
        val favRank = favoriteNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .withIndex()
            .associate { (index, name) -> name.lowercase(Locale.ROOT) to index + 1 }

        val grouped = ArrayList<MutableEntry>(entries.size)
        for (entry in entries) {
            val prev = grouped.lastOrNull()
            if (prev != null && prev.entry.name.equals(entry.name, ignoreCase = true)) {
                if (entry.url !in prev.urls) prev.urls += entry.url
            } else {
                grouped += MutableEntry(entry, mutableListOf(entry.url))
            }
        }

        return grouped.mapIndexed { idx, item ->
            val rank = favRank[item.entry.name.lowercase(Locale.ROOT)] ?: 0
            Channel(
                number = idx + 1,
                name = item.entry.name,
                group = item.entry.group ?: "Genel",
                tvgId = item.entry.tvgId,
                urls = item.urls.toList(),
                isFavorite = rank > 0,
                favoriteOrder = rank,
                userAgent = item.entry.userAgent,
                referrer = item.entry.referrer,
            )
        }
    }

    /**
     * `tvg-id` normalleştirme: `@SD`, `@HD` vb. ekleri atar ve küçük harfe çevirir.
     * Örn. `"TRT1.tr@HD"` -> `"trt1.tr"`.
     */
    fun normalizeTvgId(id: String?): String? {
        val clean = id?.trim()?.substringBefore('@')?.trim()?.lowercase(Locale.ROOT)
        return clean?.ifEmpty { null }
    }

    /**
     * Uzak `iptv-org` M3U metnini ayrıştırıp yalnızca [channels] içinde bulunan
     * `tvg-id` kimlikleriyle eşleşen doğrudan http(s) adreslerini çıkarır.
     */
    fun mergeRemoteM3u(channels: List<Channel>, remoteM3uText: String): Map<String, List<String>> {
        val wantedIds = channels.mapNotNull { normalizeTvgId(it.tvgId) }.toSet()
        if (wantedIds.isEmpty()) return emptyMap()

        val result = LinkedHashMap<String, MutableList<String>>()
        for (entry in M3uParser.parse(remoteM3uText)) {
            val id = normalizeTvgId(entry.tvgId) ?: continue
            if (id !in wantedIds) continue
            val url = entry.url.trim()
            if (!url.startsWith("http://", ignoreCase = true) &&
                !url.startsWith("https://", ignoreCase = true)
            ) {
                continue
            }
            val list = result.getOrPut(id) { mutableListOf() }
            if (url !in list) list += url
        }
        return result
    }

    /** Önbelleğe alınmış uzak yedek adresleri mevcut kanallara ekler (sırayı bozmadan). */
    fun applyOverrides(
        channels: List<Channel>,
        overrides: Map<String, List<String>>,
    ): List<Channel> {
        if (overrides.isEmpty()) return channels
        return channels.map { ch ->
            val id = normalizeTvgId(ch.tvgId) ?: return@map ch
            val extras = overrides[id]?.filter { it !in ch.urls }.orEmpty()
            if (extras.isEmpty()) ch else ch.copy(urls = ch.urls + extras)
        }
    }

    internal fun saveOverrides(context: Context, overrides: Map<String, List<String>>) {
        val root = JSONObject()
        for ((key, urls) in overrides) {
            val arr = JSONArray()
            urls.forEach(arr::put)
            root.put(key, arr)
        }
        val file = File(context.filesDir, OVERRIDES_FILE)
        val tmp = File(context.filesDir, "$OVERRIDES_FILE.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        tmp.renameTo(file)
    }

    private fun readOverrides(file: File): Map<String, List<String>> {
        if (!file.exists()) return emptyMap()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val map = LinkedHashMap<String, List<String>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val arr = root.optJSONArray(key) ?: continue
                val urls = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i)
                    if (u.isNotEmpty()) urls += u
                }
                if (urls.isNotEmpty()) map[key] = urls
            }
            map
        }.getOrDefault(emptyMap())
    }

    private class MutableEntry(val entry: M3uEntry, val urls: MutableList<String>)
}
