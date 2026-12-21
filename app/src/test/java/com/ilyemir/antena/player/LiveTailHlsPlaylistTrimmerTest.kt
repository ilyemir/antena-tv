package com.ilyemir.antena.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTailHlsPlaylistTrimmerTest {

    @Test
    fun trimsHugeTrtStylePlaylistToLast12Segments() {
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        sb.append("#EXT-X-VERSION:3\n")
        sb.append("#EXT-X-TARGETDURATION:7\n")
        sb.append("#EXT-X-INDEPENDENT-SEGMENTS\n")
        sb.append("#EXT-X-MEDIA-SEQUENCE:32777\n")
        for (i in 0 until 14_400) {
            sb.append("#EXTINF:6.00000,\n")
            sb.append("master_720_primary_20261220_").append(32777 + i).append(".ts\n")
        }
        val raw = sb.toString().toByteArray(Charsets.UTF_8)
        assertTrue("expected synthetic playlist > 500KB", raw.size > 500_000)

        val trimmedBytes = LiveTailHlsPlaylistTrimmer.trimIfHuge(raw)
        val trimmed = trimmedBytes.toString(Charsets.UTF_8)

        assertTrue("trimmed playlist should be < 2KB, was ${trimmedBytes.size}", trimmedBytes.size < 2_048)
        assertTrue(trimmed.contains("#EXT-X-INDEPENDENT-SEGMENTS"))
        assertTrue(trimmed.contains("#EXT-X-TARGETDURATION:7"))
        assertTrue(trimmed.contains("#EXT-X-MEDIA-SEQUENCE:${32777 + 14_388}"))
        val segCount = Regex("#EXTINF:").findAll(trimmed).count()
        assertTrue("expected 12 segments, got $segCount", segCount == 12)
        assertTrue(trimmed.contains("master_720_primary_20261220_${32777 + 14_399}.ts"))
        assertFalse(trimmed.contains("master_720_primary_20261220_32777.ts"))
    }

    @Test
    fun tracksDiscontinuitySequenceAndPreservesKeyAndMap() {
        val sb = StringBuilder()
        sb.append("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n")
        sb.append("#EXT-X-MEDIA-SEQUENCE:100\n#EXT-X-DISCONTINUITY-SEQUENCE:2\n")
        sb.append("#EXT-X-KEY:METHOD=AES-128,URI=\"key0.bin\"\n")
        sb.append("#EXT-X-MAP:URI=\"init0.mp4\"\n")
        // Make playlist > 32KB
        for (i in 0 until 800) {
            if (i == 50 || i == 200) {
                sb.append("#EXT-X-DISCONTINUITY\n")
                sb.append("#EXT-X-KEY:METHOD=AES-128,URI=\"key").append(i).append(".bin\"\n")
                sb.append("#EXT-X-MAP:URI=\"init").append(i).append(".mp4\"\n")
            }
            sb.append("#EXTINF:6.00000,\n")
            sb.append("very_long_segment_filename_prefix_for_testing_").append(i).append(".m4s\n")
        }
        val raw = sb.toString().toByteArray(Charsets.UTF_8)
        assertTrue(raw.size > LiveTailHlsPlaylistTrimmer.SIZE_THRESHOLD_BYTES)

        val trimmed = LiveTailHlsPlaylistTrimmer.trimIfHuge(raw).toString(Charsets.UTF_8)
        assertTrue(trimmed.contains("#EXT-X-MEDIA-SEQUENCE:${100 + 800 - 12}"))
        assertTrue(trimmed.contains("#EXT-X-DISCONTINUITY-SEQUENCE:4"))
        assertTrue(trimmed.contains("#EXT-X-KEY:METHOD=AES-128,URI=\"key200.bin\""))
        assertTrue(trimmed.contains("#EXT-X-MAP:URI=\"init200.mp4\""))
    }

    @Test
    fun leavesSmallVodAndMultivariantPlaylistsUntouched() {
        val small = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n".toByteArray()
        assertArrayEquals(small, LiveTailHlsPlaylistTrimmer.trimIfHuge(small))

        val vodBuilder = StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n")
        for (i in 0 until 800) {
            vodBuilder.append("#EXTINF:6.0,\nvery_long_vod_segment_name_padding_").append(i).append(".ts\n")
        }
        vodBuilder.append("#EXT-X-ENDLIST\n")
        val vod = vodBuilder.toString().toByteArray()
        assertTrue(vod.size > LiveTailHlsPlaylistTrimmer.SIZE_THRESHOLD_BYTES)
        assertArrayEquals(vod, LiveTailHlsPlaylistTrimmer.trimIfHuge(vod))

        val masterBuilder = StringBuilder("#EXTM3U\n")
        for (i in 0 until 800) {
            masterBuilder.append("#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720\nvariant_").append(i).append(".m3u8\n")
        }
        val master = masterBuilder.toString().toByteArray()
        assertTrue(master.size > LiveTailHlsPlaylistTrimmer.SIZE_THRESHOLD_BYTES)
        assertArrayEquals(master, LiveTailHlsPlaylistTrimmer.trimIfHuge(master))
    }
}
