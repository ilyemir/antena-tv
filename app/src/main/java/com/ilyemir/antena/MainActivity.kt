package com.ilyemir.antena

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ilyemir.antena.data.Channel
import com.ilyemir.antena.data.ChannelCatalog
import com.ilyemir.antena.data.Prefs
import com.ilyemir.antena.data.RemoteChannelSync
import com.ilyemir.antena.player.PlayerEngine
import com.ilyemir.antena.player.StreamResolver
import com.ilyemir.antena.ui.ChannelAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * ANTENA v2 — Ultra hafif, anında açılan klasik Android TV canlı yayın oynatıcısı.
 *
 * Kumanda:
 *  - ▲ / ▼ (CH+ / CH−): Kanal değiştir (aktif liste içinde: Ana Kanallar veya Tüm Kanallar).
 *  - OK / ◀: Büyük puntolu kanal çekmecesi. Çekmece açıkken ◀ / ▶ sekme değiştirir.
 *  - ▶: Önceki kanala geri dön.
 *  - Geri: Çekmece açıksa kapat; değilse çift basışta çıkış.
 */
class MainActivity : ComponentActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var prefs: Prefs
    private lateinit var engine: PlayerEngine
    private lateinit var adapter: ChannelAdapter

    private lateinit var playerView: PlayerView
    private lateinit var osdBar: View
    private lateinit var osdNumber: TextView
    private lateinit var osdName: TextView
    private lateinit var osdQuality: TextView
    private lateinit var osdStatus: TextView
    private lateinit var reconnectingPill: TextView
    private lateinit var exitHint: View
    private lateinit var drawer: View
    private lateinit var drawerCount: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var tabFavText: TextView
    private lateinit var tabFavBar: View
    private lateinit var tabAllText: TextView
    private lateinit var tabAllBar: View

    private var allChannels: List<Channel> = emptyList()
    private var favChannels: List<Channel> = emptyList()

    private var currentChannel: Channel? = null
    private var previousChannelNumber: Int = -1
    private var drawerShowingFav = true
    private var activeRingIsFav = true
    private var hasStoppedOnce = false

    private var lastPlaybackState = PlayerEngine.State.Idle
    private var lastQuality: String? = null
    private var lastZapEventMs = 0L
    private var exitArmed = false
    private var pendingTuneChannel: Channel? = null

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false

    private val hideOsdRunnable = Runnable {
        osdBar.animate().alpha(0f).setDuration(220L).withEndAction {
            osdBar.visibility = View.GONE
            osdBar.alpha = 1f
            maybeShowReconnectingPill()
        }.start()
    }

    private val showReconnectingRunnable = Runnable {
        if (!isDrawerOpen() && osdBar.visibility != View.VISIBLE &&
            (lastPlaybackState == PlayerEngine.State.Connecting ||
                lastPlaybackState == PlayerEngine.State.Reconnecting)
        ) {
            reconnectingPill.visibility = View.VISIBLE
        }
    }

    private val hideExitHintRunnable = Runnable {
        exitArmed = false
        exitHint.visibility = View.GONE
    }

    private val delayedTuneRunnable = Runnable {
        val ch = pendingTuneChannel ?: return@Runnable
        pendingTuneChannel = null
        commitTune(ch)
    }

    private var networkWasLost = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            networkWasLost = true
        }

        override fun onAvailable(network: Network) {
            if (!networkWasLost) return
            networkWasLost = false
            handler.post {
                if (::engine.isInitialized) engine.onNetworkAvailable()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        hideSystemBars()

        prefs = Prefs(this)
        bindViews()
        setupDrawer()

        allChannels = ChannelCatalog.load(this)
        favChannels = buildFavorites(allChannels)

        engine = PlayerEngine(this) { state, quality ->
            lastPlaybackState = state
            lastQuality = quality
            updatePlaybackUi()
        }
        playerView.player = engine.player

        // Son izlenen kanalı sıfır gecikmeyle başlat.
        val startNumber = prefs.lastChannelNumber
        val initial = allChannels.firstOrNull { it.number == startNumber }
            ?: favChannels.firstOrNull()
            ?: allChannels.firstOrNull()
        if (initial != null) {
            activeRingIsFav = initial.isFavorite
            drawerShowingFav = initial.isFavorite
            currentChannel = initial
            updateOsd(initial, showNow = true)
            engine.play(initial)
        }

        registerNetworkCallback()

        // Arka planda: DMAX/TLC gibi web:// kanallarını önceden çöz & 12 saatte bir iptv-org yedeklerini tazele.
        scope.launch {
            StreamResolver.preResolveAll(allChannels, initialDelayMs = 600L)
        }
        scope.launch {
            val refreshed = RemoteChannelSync.syncIfDue(this@MainActivity, allChannels)
            if (refreshed != null) {
                allChannels = refreshed
                favChannels = buildFavorites(refreshed)
                currentChannel?.let { cur ->
                    currentChannel = allChannels.firstOrNull { it.number == cur.number } ?: cur
                }
                if (isDrawerOpen()) refreshDrawerList(keepPosition = true)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (hasStoppedOnce) {
            hasStoppedOnce = false
            // Uzun uykudan veya başka uygulamadan dönüşte canlı kenardan taze bağlan.
            currentChannel?.let {
                updateOsd(it, showNow = true)
                engine.resumeLive()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        hasStoppedOnce = true
        handler.removeCallbacks(delayedTuneRunnable)
        handler.removeCallbacks(showReconnectingRunnable)
        engine.pauseForBackground()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        unregisterNetworkCallback()
        scope.cancel()
        engine.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (isDrawerOpen()) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        closeDrawer()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!drawerShowingFav) {
                            drawerShowingFav = true
                            refreshDrawerList(keepPosition = false)
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (drawerShowingFav) {
                            drawerShowingFav = false
                            refreshDrawerList(keepPosition = false)
                        }
                        return true
                    }
                }
            } else {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_CHANNEL_UP,
                    KeyEvent.KEYCODE_PAGE_UP,
                    -> {
                        zap(+1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_CHANNEL_DOWN,
                    KeyEvent.KEYCODE_PAGE_DOWN,
                    -> {
                        zap(-1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    -> {
                        openDrawer()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_LAST_CHANNEL,
                    -> {
                        recallPrevious()
                        return true
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        handleBackPressed()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun bindViews() {
        playerView = findViewById(R.id.player_view)
        osdBar = findViewById(R.id.osd_bar)
        osdNumber = findViewById(R.id.osd_number)
        osdName = findViewById(R.id.osd_name)
        osdQuality = findViewById(R.id.osd_quality)
        osdStatus = findViewById(R.id.osd_status)
        reconnectingPill = findViewById(R.id.reconnecting_pill)
        exitHint = findViewById(R.id.exit_hint)
        drawer = findViewById(R.id.channel_drawer)
        drawerCount = findViewById(R.id.drawer_count)
        recycler = findViewById(R.id.channel_recycler)
        tabFavText = findViewById(R.id.tab_favorites_text)
        tabFavBar = findViewById(R.id.tab_favorites_bar)
        tabAllText = findViewById(R.id.tab_all_text)
        tabAllBar = findViewById(R.id.tab_all_bar)
    }

    private fun setupDrawer() {
        adapter = ChannelAdapter { selected ->
            activeRingIsFav = drawerShowingFav && selected.isFavorite
            closeDrawer()
            tuneTo(selected, immediate = true)
        }
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.itemAnimator = null
        recycler.setHasFixedSize(true)
        recycler.adapter = adapter

        findViewById<View>(R.id.tab_favorites).setOnClickListener {
            drawerShowingFav = true
            refreshDrawerList(keepPosition = false)
        }
        findViewById<View>(R.id.tab_all).setOnClickListener {
            drawerShowingFav = false
            refreshDrawerList(keepPosition = false)
        }
    }

    private fun buildFavorites(channels: List<Channel>): List<Channel> =
        channels.filter { it.isFavorite }.sortedBy { it.favoriteOrder }

    private fun activeRing(): List<Channel> =
        if (activeRingIsFav && favChannels.isNotEmpty()) favChannels else allChannels

    private fun zap(delta: Int) {
        val ring = activeRing()
        if (ring.isEmpty()) return
        val curNumber = currentChannel?.number
        val idx = ring.indexOfFirst { it.number == curNumber }
        val next = when {
            idx < 0 && delta > 0 -> ring.first()
            idx < 0 -> ring.last()
            else -> ring[(idx + delta).mod(ring.size)]
        }
        val now = SystemClock.elapsedRealtime()
        val isRapid = (now - lastZapEventMs) <= RAPID_ZAP_WINDOW_MS
        lastZapEventMs = now
        tuneTo(next, immediate = !isRapid)
    }

    private fun recallPrevious() {
        if (previousChannelNumber <= 0) return
        val target = allChannels.firstOrNull { it.number == previousChannelNumber } ?: return
        if (target.number == currentChannel?.number) return
        activeRingIsFav = target.isFavorite
        tuneTo(target, immediate = true)
    }

    private fun tuneTo(channel: Channel, immediate: Boolean) {
        val current = currentChannel
        if (current != null && current.number != channel.number) {
            previousChannelNumber = current.number
        }
        currentChannel = channel
        updateOsd(channel, showNow = true)
        adapter.updateCurrentChannel(channel.number)

        handler.removeCallbacks(delayedTuneRunnable)
        if (immediate) {
            pendingTuneChannel = null
            commitTune(channel)
        } else {
            pendingTuneChannel = channel
            handler.postDelayed(delayedTuneRunnable, RAPID_ZAP_DEBOUNCE_MS)
        }
    }

    private fun commitTune(channel: Channel) {
        prefs.lastChannelNumber = channel.number
        reconnectingPill.visibility = View.GONE
        engine.play(channel)
    }

    private fun updateOsd(channel: Channel, showNow: Boolean) {
        osdNumber.text = String.format(Locale.US, "%02d", channel.number)
        osdName.text = channel.name
        updatePlaybackUi()

        if (showNow && !isDrawerOpen()) {
            handler.removeCallbacks(hideOsdRunnable)
            handler.removeCallbacks(showReconnectingRunnable)
            reconnectingPill.visibility = View.GONE
            osdBar.animate().cancel()
            osdBar.alpha = 1f
            osdBar.visibility = View.VISIBLE
            handler.postDelayed(hideOsdRunnable, OSD_DURATION_MS)
        }
    }

    private fun updatePlaybackUi() {
        val ch = currentChannel ?: return
        val accent = ContextCompat.getColor(this, R.color.antena_accent)
        val secondary = ContextCompat.getColor(this, R.color.antena_text_secondary)

        when (lastPlaybackState) {
            PlayerEngine.State.Playing -> {
                osdStatus.text = ch.group
                osdStatus.setTextColor(secondary)
                val q = lastQuality
                if (q != null) {
                    osdQuality.text = q
                    osdQuality.visibility = View.VISIBLE
                } else {
                    osdQuality.visibility = View.GONE
                }
                handler.removeCallbacks(showReconnectingRunnable)
                reconnectingPill.visibility = View.GONE
            }
            PlayerEngine.State.Connecting, PlayerEngine.State.Reconnecting -> {
                osdStatus.text = if (lastPlaybackState == PlayerEngine.State.Reconnecting) {
                    "Yeniden bağlanıyor..."
                } else {
                    "Bağlanıyor..."
                }
                osdStatus.setTextColor(accent)
                osdQuality.visibility = View.GONE
                maybeShowReconnectingPill()
            }
            PlayerEngine.State.Idle -> {
                osdStatus.text = ch.group
                osdStatus.setTextColor(secondary)
                osdQuality.visibility = View.GONE
            }
        }
    }

    private fun maybeShowReconnectingPill() {
        handler.removeCallbacks(showReconnectingRunnable)
        if (!isDrawerOpen() && osdBar.visibility != View.VISIBLE &&
            (lastPlaybackState == PlayerEngine.State.Connecting ||
                lastPlaybackState == PlayerEngine.State.Reconnecting)
        ) {
            handler.postDelayed(showReconnectingRunnable, RECONNECT_PILL_DELAY_MS)
        }
    }

    private fun openDrawer() {
        handler.removeCallbacks(hideOsdRunnable)
        handler.removeCallbacks(showReconnectingRunnable)
        osdBar.visibility = View.GONE
        reconnectingPill.visibility = View.GONE
        exitHint.visibility = View.GONE
        exitArmed = false

        drawerShowingFav = activeRingIsFav && favChannels.isNotEmpty()
        drawer.visibility = View.VISIBLE
        refreshDrawerList(keepPosition = false)
    }

    private fun closeDrawer() {
        drawer.visibility = View.GONE
        currentChannel?.let { updateOsd(it, showNow = true) }
    }

    private fun isDrawerOpen(): Boolean = drawer.visibility == View.VISIBLE

    private fun refreshDrawerList(keepPosition: Boolean) {
        val showFav = drawerShowingFav && favChannels.isNotEmpty()
        val list = if (showFav) favChannels else allChannels
        val curNumber = currentChannel?.number ?: -1

        val accent = ContextCompat.getColor(this, R.color.antena_accent)
        val secondary = ContextCompat.getColor(this, R.color.antena_text_secondary)

        tabFavText.setTextColor(if (showFav) accent else secondary)
        tabFavBar.setBackgroundColor(if (showFav) accent else 0)
        tabAllText.setTextColor(if (!showFav) accent else secondary)
        tabAllBar.setBackgroundColor(if (!showFav) accent else 0)
        drawerCount.text = list.size.toString()

        adapter.submit(list, curNumber, showGroups = !showFav)

        if (!keepPosition && list.isNotEmpty()) {
            val targetPos = adapter.indexOfChannel(curNumber).takeIf { it >= 0 } ?: 0
            val lm = recycler.layoutManager as LinearLayoutManager
            lm.scrollToPositionWithOffset(targetPos, recycler.height / 3)
            recycler.post {
                val vh = recycler.findViewHolderForAdapterPosition(targetPos)
                vh?.itemView?.requestFocus()
                    ?: recycler.getChildAt(0)?.requestFocus()
            }
        }
    }

    private fun handleBackPressed() {
        if (exitArmed) {
            handler.removeCallbacks(hideExitHintRunnable)
            finish()
        } else {
            exitArmed = true
            exitHint.visibility = View.VISIBLE
            handler.removeCallbacks(hideExitHintRunnable)
            handler.postDelayed(hideExitHintRunnable, EXIT_HINT_DURATION_MS)
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallback() {
        if (networkCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
    }

    private companion object {
        const val OSD_DURATION_MS = 3_000L
        const val RECONNECT_PILL_DELAY_MS = 3_500L
        const val EXIT_HINT_DURATION_MS = 2_500L
        const val RAPID_ZAP_WINDOW_MS = 350L
        const val RAPID_ZAP_DEBOUNCE_MS = 160L
    }
}
