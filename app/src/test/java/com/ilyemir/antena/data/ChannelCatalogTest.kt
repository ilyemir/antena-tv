package com.ilyemir.antena.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelCatalogTest {

    @Test
    fun groupsDuplicateNamesAsPrimaryAndBackupAndRanksFavorites() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="ATV.tr" group-title="Ana Akış",ATV
            https://cdn1.example/atv.m3u8
            #EXTINF:-1 tvg-id="ATV.tr" group-title="Ana Akış",ATV
            https://cdn2.example/atv_720.m3u8
            #EXTINF:-1 tvg-id="Extra.tr" group-title="Kültür",Extra TV
            https://cdn1.example/extra.m3u8
        """.trimIndent()

        val channels = ChannelCatalog.buildFromM3u(m3u, listOf("ATV"))
        assertEquals(2, channels.size)

        assertEquals(1, channels[0].number)
        assertEquals(listOf("https://cdn1.example/atv.m3u8", "https://cdn2.example/atv_720.m3u8"), channels[0].urls)
        assertTrue(channels[0].isFavorite)
        assertEquals(1, channels[0].favoriteOrder)

        assertEquals(2, channels[1].number)
        assertFalse(channels[1].isFavorite)
        assertEquals(0, channels[1].favoriteOrder)
    }

    @Test
    fun normalizeTvgIdStripsQualitySuffix() {
        assertEquals("trt1.tr", ChannelCatalog.normalizeTvgId("TRT1.tr@HD"))
        assertEquals("showtv.tr", ChannelCatalog.normalizeTvgId(" ShowTV.tr@SD "))
        assertNull(ChannelCatalog.normalizeTvgId("  "))
    }

    @Test
    fun mergeRemoteM3uOnlyMatchesCuratedIdsAndPreservesOrder() {
        val local = ChannelCatalog.buildFromM3u(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="TRT1.tr" group-title="Ana",TRT 1
            https://local.example/trt1.m3u8
            #EXTINF:-1 tvg-id="360.tr" group-title="Ana",360 TV
            https://local.example/360.m3u8
            """.trimIndent(),
            listOf("TRT 1"),
        )
        val remote = """
            #EXTM3U
            #EXTINF:-1 tvg-id="UnknownLocal.tr@SD",Unknown
            https://remote.example/unknown.m3u8
            #EXTINF:-1 tvg-id="360.tr@SD",360
            https://remote.example/360_new.m3u8
            #EXTINF:-1 tvg-id="TRT1.tr@HD",TRT 1
            https://local.example/trt1.m3u8
            #EXTINF:-1 tvg-id="TRT1.tr@SD",TRT 1 Backup
            https://remote.example/trt1_backup.m3u8
        """.trimIndent()

        val overrides = ChannelCatalog.mergeRemoteM3u(local, remote)
        assertEquals(setOf("360.tr", "trt1.tr"), overrides.keys)

        val merged = ChannelCatalog.applyOverrides(local, overrides)
        assertEquals(listOf("TRT 1", "360 TV"), merged.map { it.name })
        assertEquals(
            listOf("https://local.example/trt1.m3u8", "https://remote.example/trt1_backup.m3u8"),
            merged[0].urls,
        )
        assertEquals(
            listOf("https://local.example/360.m3u8", "https://remote.example/360_new.m3u8"),
            merged[1].urls,
        )
    }
}
