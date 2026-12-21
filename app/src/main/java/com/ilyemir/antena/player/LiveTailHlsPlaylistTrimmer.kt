package com.ilyemir.antena.player

import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * TRT gibi 24 saatlik dev (14.400 satır, ~870 KB) canlı HLS medya listelerini
 * Media3 ayrıştırıcısına vermeden önce yalnızca son [KEEP_SEGMENTS] parçaya kırpar.
 *
 * Küçük listelere (<= 32 KB), master listelerine (`#EXT-X-STREAM-INF`) ve VOD
 * listelerine (`#EXT-X-ENDLIST`) hiç dokunmaz.
 */
object LiveTailHlsPlaylistTrimmer {

    const val SIZE_THRESHOLD_BYTES = 32_768
    const val KEEP_SEGMENTS = 12

    private class Segment(
        val lines: List<String>,
        val hasDiscontinuity: Boolean,
        val keyLine: String?,
        val mapLine: String?,
    )

    fun trimIfHuge(rawBytes: ByteArray): ByteArray {
        if (rawBytes.size <= SIZE_THRESHOLD_BYTES) return rawBytes
        val text = rawBytes.toString(Charsets.UTF_8)
        if (text.contains("#EXT-X-STREAM-INF") || text.contains("#EXT-X-ENDLIST")) {
            return rawBytes
        }

        val headers = ArrayList<String>(10)
        var mediaSequence = 0L
        var discontinuitySequence = 0L
        var sawFirstSegmentTag = false

        var pendingKey: String? = null
        var pendingMap: String? = null
        var activeKey: String? = null
        var activeMap: String? = null

        var currentLines = ArrayList<String>(4)
        var currentHasDiscontinuity = false
        val tail = ArrayDeque<Segment>(KEEP_SEGMENTS + 1)
        var droppedSegments = 0L
        var droppedDiscontinuities = 0L

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:") -> {
                    discontinuitySequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-START:") -> {
                    // Başlangıç konumunu Media3 canlı kenardan kendi hesaplasın.
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    pendingKey = line
                    if (!sawFirstSegmentTag) activeKey = line
                    currentLines.add(line)
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    pendingMap = line
                    if (!sawFirstSegmentTag) activeMap = line
                    currentLines.add(line)
                }
                line == "#EXT-X-DISCONTINUITY" -> {
                    sawFirstSegmentTag = true
                    currentHasDiscontinuity = true
                    currentLines.add(line)
                }
                line.startsWith("#EXT-X-PROGRAM-DATE-TIME:") ||
                    line.startsWith("#EXT-X-BYTERANGE:") ||
                    line.startsWith("#EXTINF:") -> {
                    sawFirstSegmentTag = true
                    currentLines.add(line)
                }
                line.startsWith("#") -> {
                    if (!sawFirstSegmentTag) {
                        headers.add(line)
                    } else {
                        currentLines.add(line)
                    }
                }
                else -> {
                    // Parça URI satırı — segmenti tamamla.
                    sawFirstSegmentTag = true
                    currentLines.add(line)
                    tail.addLast(
                        Segment(
                            lines = currentLines,
                            hasDiscontinuity = currentHasDiscontinuity,
                            keyLine = pendingKey,
                            mapLine = pendingMap,
                        ),
                    )
                    if (tail.size > KEEP_SEGMENTS) {
                        val evicted = tail.removeFirst()
                        droppedSegments++
                        if (evicted.hasDiscontinuity) droppedDiscontinuities++
                        if (evicted.keyLine != null) activeKey = evicted.keyLine
                        if (evicted.mapLine != null) activeMap = evicted.mapLine
                    }
                    currentLines = ArrayList(4)
                    currentHasDiscontinuity = false
                }
            }
        }

        if (droppedSegments == 0L || tail.isEmpty()) return rawBytes

        val sb = StringBuilder(2048)
        if (headers.none { it == "#EXTM3U" }) sb.append("#EXTM3U\n")
        for (h in headers) {
            sb.append(h).append('\n')
        }
        sb.append("#EXT-X-MEDIA-SEQUENCE:").append(mediaSequence + droppedSegments).append('\n')
        val newDiscSeq = discontinuitySequence + droppedDiscontinuities
        if (newDiscSeq > 0L) {
            sb.append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(newDiscSeq).append('\n')
        }
        val firstKept = tail.first()
        if (activeKey != null && firstKept.lines.none { it.startsWith("#EXT-X-KEY:") }) {
            sb.append(activeKey).append('\n')
        }
        if (activeMap != null && firstKept.lines.none { it.startsWith("#EXT-X-MAP:") }) {
            sb.append(activeMap).append('\n')
        }
        for (seg in tail) {
            for (l in seg.lines) {
                sb.append(l).append('\n')
            }
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}

@UnstableApi
class LiveTailHlsPlaylistParserFactory : HlsPlaylistParserFactory {

    private val delegate = DefaultHlsPlaylistParserFactory()

    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> =
        TrimmingParser(delegate.createPlaylistParser())

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> =
        TrimmingParser(delegate.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist))

    private class TrimmingParser(
        private val inner: ParsingLoadable.Parser<HlsPlaylist>,
    ) : ParsingLoadable.Parser<HlsPlaylist> {
        override fun parse(uri: Uri, inputStream: InputStream): HlsPlaylist {
            val raw = inputStream.readBytes()
            val trimmed = LiveTailHlsPlaylistTrimmer.trimIfHuge(raw)
            if (trimmed.size < raw.size) {
                Log.d(TAG, "Trimmed ${uri.lastPathSegment}: ${raw.size}B -> ${trimmed.size}B")
            }
            return inner.parse(uri, ByteArrayInputStream(trimmed))
        }
    }

    private companion object {
        const val TAG = "AntenaTrimmer"
    }
}
