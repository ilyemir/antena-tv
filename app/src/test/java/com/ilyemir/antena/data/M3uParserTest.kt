package com.ilyemir.antena.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M3uParserTest {

    @Test
    fun parsesTvgIdGroupVlcHeadersAndHtmlEntities() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="TRT1.tr@HD" tvg-logo="https://x/l.png" group-title="Ana &amp; Akış",TRT 1
            #EXTVLCOPT:http-user-agent=CustomUA/1.0
            #EXTVLCOPT:http-referrer=https://trt.com.tr/
            https://tv-trt1.medya.trt.com.tr/master.m3u8
            #EXTINF:-1 tvg-id="Test.tr@SD",Test Kanal
            #EXTGRP:Haber
            https://example.com/live.m3u8|User-Agent=PipeUA&Referer=https://ref.tr/
        """.trimIndent()

        val entries = M3uParser.parse(m3u)
        assertEquals(2, entries.size)

        assertEquals("TRT1.tr@HD", entries[0].tvgId)
        assertEquals("Ana & Akış", entries[0].group)
        assertEquals("TRT 1", entries[0].name)
        assertEquals("CustomUA/1.0", entries[0].userAgent)
        assertEquals("https://trt.com.tr/", entries[0].referrer)

        assertEquals("Test.tr@SD", entries[1].tvgId)
        assertEquals("Haber", entries[1].group)
        assertEquals("https://example.com/live.m3u8", entries[1].url)
        assertEquals("PipeUA", entries[1].userAgent)
        assertEquals("https://ref.tr/", entries[1].referrer)
    }

    @Test
    fun handlesMissingAttributesGracefully() {
        val entries = M3uParser.parse("#EXTINF:-1,Sade Kanal\nhttps://a.com/s.m3u8")
        assertEquals(1, entries.size)
        assertNull(entries[0].tvgId)
        assertNull(entries[0].group)
        assertEquals("Sade Kanal", entries[0].name)
    }
}
