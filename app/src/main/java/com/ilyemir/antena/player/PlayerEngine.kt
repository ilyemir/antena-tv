package com.ilyemir.antena.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.ilyemir.antena.data.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Tek örnekli, hızlı zap odaklı Media3 oynatıcı motoru.
 *
 *  - Donanım çözümleme öncelikli + 1080p üst sınır (TRT'nin ağır 1440p profilini önler).
 *  - `bufferForPlaybackMs = 600 ms` ve `setAllowChunklessPreparation(true)` ile anında başlangıç.
 *  - `LiveTailHlsPlaylistParserFactory` ile TRT tarzı 24 saatlik dev listeleri ~1 KB'a kırpar.
 *  - Çoklu URL yedekleme + oturum içi "kazanan adres" hafızası.
 *  - Wi-Fi dönüşünde ([onNetworkAvailable]) beklemeden yeniden bağlanır.
 */
@OptIn(UnstableApi::class)
class PlayerEngine(
    context: Context,
    private val onStateChanged: (State, String?) -> Unit,
) : Player.Listener {

    enum class State { Idle, Connecting, Playing, Reconnecting }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val player: ExoPlayer

    private var currentChannel: Channel? = null
    private var currentUrlIndex = 0
    private var triedHlsForce = false
    private var reconnectAttempts = 0
    private var currentState = State.Idle
    private var currentQuality: String? = null
    private var lastPlayStartMs = 0L
    private var resolvedUserAgent: String? = null

    /** Oturum boyunca her kanalda en son sorunsuz çalışan URL indeksini hatırlar. */
    private val preferredUrlIndex = HashMap<Int, Int>()

    private var fallbackJob: Job? = null
    private var reconnectJob: Job? = null
    private var resolveJob: Job? = null

    init {
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSize(1920, 1080)
                    .setExceedRendererCapabilitiesIfNecessary(true),
            )
        }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 10_000,
                /* maxBufferMs = */ 20_000,
                /* bufferForPlaybackMs = */ 600,
                /* bufferForPlaybackAfterRebufferMs = */ 1_500,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .build()
            .apply { addListener(this@PlayerEngine) }
    }

    fun play(channel: Channel) {
        cancelJobs()
        currentChannel = channel
        val preferred = preferredUrlIndex[channel.number] ?: 0
        currentUrlIndex = preferred.coerceIn(0, (channel.urls.size - 1).coerceAtLeast(0))
        triedHlsForce = false
        reconnectAttempts = 0
        resolvedUserAgent = null
        currentQuality = null
        lastPlayStartMs = SystemClock.elapsedRealtime()
        emit(State.Connecting)
        startCurrentUrl(forceRefresh = false, forceHls = false)
    }

    /** Arka plana geçerken veya kutu uyurken ağ ve donanım çözücüyü serbest bırakır. */
    fun pauseForBackground() {
        cancelJobs()
        player.stop()
        player.playWhenReady = false
    }

    /** Ön plana dönüşte canlı kenardan taze başlatır (eski tamponu oynatmaz). */
    fun resumeLive() {
        val ch = currentChannel ?: return
        play(ch)
    }

    /** Wi-Fi/ağ geri geldiğinde bekleme sayacını sıfırlayıp hemen yeniden bağlanır. */
    fun onNetworkAvailable() {
        val ch = currentChannel ?: return
        if (currentState == State.Reconnecting) {
            Log.i(TAG, "Network available, fast-retrying ${ch.name}")
            cancelJobs()
            reconnectAttempts = 0
            lastPlayStartMs = SystemClock.elapsedRealtime()
            startCurrentUrl(forceRefresh = false, forceHls = false)
        }
    }

    fun release() {
        cancelJobs()
        scope.cancel()
        player.release()
    }

    private fun startCurrentUrl(forceRefresh: Boolean, forceHls: Boolean) {
        val ch = currentChannel ?: return
        val rawUrl = ch.urls.getOrNull(currentUrlIndex) ?: return

        if (StreamResolver.needsResolution(rawUrl)) {
            emit(State.Connecting)
            resolveJob = scope.launch {
                val resolved = StreamResolver.resolve(rawUrl, forceRefresh = forceRefresh)
                if (currentChannel !== ch) return@launch
                resolvedUserAgent = resolved.userAgent
                prepareMedia(ch, resolved.url, forceHls)
                scheduleFallback(ch)
            }
        } else {
            resolvedUserAgent = null
            prepareMedia(ch, rawUrl, forceHls)
            scheduleFallback(ch)
        }
    }

    private fun prepareMedia(channel: Channel, url: String, forceHls: Boolean) {
        val source = buildMediaSource(channel, url, forceHls)
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
    }

    private fun scheduleFallback(channel: Channel) {
        if (channel.urls.size <= 1) return
        fallbackJob?.cancel()
        fallbackJob = scope.launch {
            delay(FALLBACK_TIMEOUT_MS)
            if (currentChannel === channel && currentState != State.Playing) {
                Log.w(TAG, "Timeout on ${channel.name} url[$currentUrlIndex], switching backup")
                advanceAndRetry(channel, forceRefresh = false)
            }
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_READY -> {
                fallbackJob?.cancel()
                reconnectJob?.cancel()
                reconnectAttempts = 0
                currentChannel?.let { ch ->
                    preferredUrlIndex[ch.number] = currentUrlIndex
                    val elapsed = SystemClock.elapsedRealtime() - lastPlayStartMs
                    Log.i(TAG, "READY ${ch.number} ${ch.name} url[$currentUrlIndex] in ${elapsed}ms")
                }
                emit(State.Playing)
            }
            Player.STATE_BUFFERING -> {
                if (currentState != State.Playing && currentState != State.Reconnecting) {
                    emit(State.Connecting)
                }
            }
            Player.STATE_ENDED -> {
                val ch = currentChannel ?: return
                scheduleReconnect(ch, invalidateCurrent = false)
            }
            else -> Unit
        }
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.height > 0) {
            currentQuality = formatQuality(videoSize)
            if (currentState == State.Playing) emit(State.Playing)
        }
    }

    override fun onTracksChanged(tracks: Tracks) {
        val size = player.videoSize
        if (size.height > 0 && tracks.groups.any { it.isSelected && it.type == C.TRACK_TYPE_VIDEO }) {
            currentQuality = formatQuality(size)
            if (currentState == State.Playing) emit(State.Playing)
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        val ch = currentChannel ?: return
        val rawUrl = ch.urls.getOrNull(currentUrlIndex) ?: return
        Log.w(TAG, "Error on ${ch.name} url[$currentUrlIndex]: ${error.errorCodeName}")

        // Uzantısız düz adreste bir kez HLS zorla.
        if (!triedHlsForce && !StreamResolver.needsResolution(rawUrl) && !isHlsUrl(rawUrl)) {
            triedHlsForce = true
            prepareMedia(ch, rawUrl, forceHls = true)
            return
        }

        if (StreamResolver.needsResolution(rawUrl)) {
            StreamResolver.invalidate(rawUrl)
        }
        currentQuality = null
        scheduleReconnect(ch, invalidateCurrent = true)
    }

    private fun scheduleReconnect(channel: Channel, invalidateCurrent: Boolean) {
        fallbackJob?.cancel()
        reconnectJob?.cancel()
        emit(State.Reconnecting)
        val waitMs = if (reconnectAttempts < FAST_RECONNECT_TRIES) FAST_RECONNECT_MS else SLOW_RECONNECT_MS
        reconnectAttempts++
        reconnectJob = scope.launch {
            delay(waitMs)
            if (currentChannel !== channel) return@launch
            advanceAndRetry(channel, forceRefresh = invalidateCurrent)
        }
    }

    private fun advanceAndRetry(channel: Channel, forceRefresh: Boolean) {
        triedHlsForce = false
        if (channel.urls.size > 1) {
            currentUrlIndex = (currentUrlIndex + 1) % channel.urls.size
        }
        lastPlayStartMs = SystemClock.elapsedRealtime()
        startCurrentUrl(forceRefresh = forceRefresh, forceHls = false)
    }

    private fun buildMediaSource(channel: Channel, url: String, forceHls: Boolean): MediaSource {
        val headers = buildMap {
            channel.referrer?.let { put("Referer", it) }
        }
        val factory = OkHttpDataSource.Factory(NetworkClient.http)
            .setUserAgent(channel.userAgent ?: resolvedUserAgent ?: NetworkClient.BROWSER_UA)
            .apply {
                if (headers.isNotEmpty()) setDefaultRequestProperties(headers)
            }

        val isHls = forceHls || isHlsUrl(url)
        val item = MediaItem.Builder()
            .setUri(url)
            .apply { if (isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()

        return if (isHls) {
            HlsMediaSource.Factory(factory)
                .setAllowChunklessPreparation(true)
                .setPlaylistParserFactory(LiveTailHlsPlaylistParserFactory())
                .createMediaSource(item)
        } else {
            DefaultMediaSourceFactory(factory).createMediaSource(item)
        }
    }

    private fun isHlsUrl(url: String): Boolean =
        url.substringBefore('?').contains(".m3u8", ignoreCase = true)

    private fun formatQuality(size: VideoSize): String {
        val ladder = intArrayOf(2160, 1440, 1080, 720, 576, 480, 360, 240)
        val line = ladder.minByOrNull { abs(it - size.height) } ?: return "${size.height}p"
        return "$line${if (size.height * 16 > size.width * 9) "i" else "p"}"
    }

    private fun emit(state: State) {
        currentState = state
        onStateChanged(state, if (state == State.Playing) currentQuality else null)
    }

    private fun cancelJobs() {
        fallbackJob?.cancel()
        reconnectJob?.cancel()
        resolveJob?.cancel()
    }

    private companion object {
        const val TAG = "AntenaPlayer"
        const val FALLBACK_TIMEOUT_MS = 4_500L
        const val FAST_RECONNECT_MS = 400L
        const val FAST_RECONNECT_TRIES = 4
        const val SLOW_RECONNECT_MS = 2_000L
    }
}
