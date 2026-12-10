package com.copiloto.app.widget

import com.copiloto.app.R

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Floating "ride mode" widget drawn over Maps / Waze: a draggable pill (song + play/next + temp)
 * that expands into a card (big controls + hourly weather). Plain views, no dependencies.
 */
class WidgetService : Service() {
    companion object {
        const val ACTION_STOP = "stop"
        const val EXTRA_AUTO = "auto"
        /** Widget showing right now (the listener must not start it twice). */
        @Volatile var running = false
            private set
        /** Opened by the navigation detector, so it also closes when navigation ends. */
        @Volatile var startedByNavigation = false
            private set
        private const val CHANNEL = "ride"
    }

    private val gold = Color.rgb(212, 175, 55)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var root: FrameLayout? = null
    private lateinit var params: WindowManager.LayoutParams

    private lateinit var pill: View
    private lateinit var card: View
    private val arts = mutableListOf<ImageView>()
    private val titles = mutableListOf<TextView>()
    private val subtitles = mutableListOf<TextView>()
    private val playButtons = mutableListOf<ImageView>()
    private lateinit var pillTemp: TextView
    private lateinit var cardTemp: TextView
    private lateinit var cardSky: TextView
    private lateinit var hoursRow: LinearLayout
    private lateinit var pillProgress: ProgressLine
    private lateinit var cardProgress: ProgressLine
    private lateinit var cardProgressBox: LinearLayout
    private lateinit var cardElapsed: TextView
    private lateinit var cardTotal: TextView
    private var lastArt: Bitmap? = null
    private var guessPlaying = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        startInForeground()
        if (!running) startedByNavigation = intent?.getBooleanExtra(EXTRA_AUTO, false) == true
        running = true
        if (root == null) show()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopMusicWatch()
        ui.removeCallbacksAndMessages(null)
        root?.let { runCatching { wm.removeView(it) } }
        root = null
        running = false
        startedByNavigation = false
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Widget", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, WidgetService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_music)
            .setContentTitle("Copiloto activo")
            .setContentText("Widget de música y clima sobre el mapa")
            .addAction(Notification.Action.Builder(null, "Cerrar", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
    }

    // ── Window ──────────────────────────────────────────────────────────────

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun show() {
        wm = getSystemService(WindowManager::class.java)
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val saved = com.copiloto.app.Prefs(this@WidgetService).widgetPosition
            x = saved?.first ?: dp(12)
            y = saved?.second ?: (resources.displayMetrics.heightPixels * 0.42).toInt()
        }
        homeY = params.y
        pill = buildPill()
        card = buildCard().apply { visibility = View.GONE }
        root = FrameLayout(this).apply {
            setPadding(dp(6), dp(6), dp(6), dp(10))   // room for the shadow
            addView(pill); addView(card)
        }
        wm.addView(root, params)
        relayout()
        startMusicWatch()
        loadWeather()
    }

    private fun setExpanded(expanded: Boolean) {
        pill.visibility = if (expanded) View.GONE else View.VISIBLE
        card.visibility = if (expanded) View.VISIBLE else View.GONE
        relayout()
    }

    /** Overlay windows don't always grow with WRAP_CONTENT content changes: re-measure explicitly. */
    /** Remembered top of the widget; the expanded card may sit higher to fit, then it comes back. */
    private var homeY = 0

    private fun relayout() {
        val r = root ?: return
        r.post {
            runCatching {
                r.requestLayout(); wm.updateViewLayout(r, params)
                r.post { fitOnScreen() }
            }
        }
    }

    /** Keep the whole widget visible (e.g. the tall card opened near the bottom, or a smaller screen). */
    private fun fitOnScreen() {
        val r = root ?: return
        // Overlay y is measured from below the status bar; usable height excludes both system bars.
        val metrics = wm.currentWindowMetrics
        val bars = metrics.windowInsets.getInsets(android.view.WindowInsets.Type.systemBars())
        val usableH = metrics.bounds.height() - bars.top - bars.bottom
        val maxY = usableH - r.height - dp(8)
        val y = homeY.coerceAtMost(maxY).coerceAtLeast(0)
        val x = params.x.coerceIn(0, (metrics.bounds.width() - r.width).coerceAtLeast(0))
        if (y != params.y || x != params.x) {
            params.y = y; params.x = x
            runCatching { wm.updateViewLayout(r, params) }
        }
    }

    /** Drag anywhere that isn't a button; a tap (no movement) runs [onTap]. */
    private fun draggable(v: View, onTap: () -> Unit) {
        var sx = 0f; var sy = 0f; var px = 0; var py = 0; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; px = params.x; py = params.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!moved && (abs(dx) > dp(8) || abs(dy) > dp(8))) moved = true
                    if (moved) { params.x = px + dx.toInt(); params.y = py + dy.toInt(); wm.updateViewLayout(root, params) }
                }
                MotionEvent.ACTION_UP -> if (!moved) onTap() else { snapToEdge(); remember() }
            }
            true
        }
    }

    private fun remember() {
        homeY = params.y
        com.copiloto.app.Prefs(this).widgetPosition = params.x to params.y
    }

    private fun snapToEdge() {
        val w = root?.width ?: return
        val screen = resources.displayMetrics.widthPixels
        params.x = if (params.x + w / 2 < screen / 2) dp(6) else screen - w - dp(6)
        wm.updateViewLayout(root, params)
    }

    // ── Views ───────────────────────────────────────────────────────────────

    private fun bg(color: Int, radius: Int, stroke: Boolean = false) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke) setStroke(dp(1), Color.argb(40, 255, 255, 255))
    }

    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun icon(res: Int, sizeDp: Int, padDp: Int, tint: Int, background: GradientDrawable? = null, onClick: () -> Unit) =
        ImageView(this).apply {
            setImageResource(res); setColorFilter(tint)
            setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
            this.background = background ?: bg(Color.TRANSPARENT, sizeDp / 2)
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            setOnClickListener { onClick() }
        }

    private fun art(sizeDp: Int, radius: Int) = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = bg(Color.rgb(44, 44, 46), radius)
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        arts += this
    }

    private fun buildPill(): View {
        // Two rows: song + controls on top, weather underneath; the title gets the full width
        // and scrolls (marquee) when it is still too long.
        val width = minOf(resources.displayMetrics.widthPixels - dp(36), dp(360))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = bg(Color.rgb(24, 24, 26), 24, stroke = true)
            elevation = dp(6).toFloat()
            layoutParams = FrameLayout.LayoutParams(width, -2)
        }
        row.addView(art(72, 16))
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        col.addView(text(15f, Color.WHITE, bold = true).apply {
            isSingleLine = true; ellipsize = TextUtils.TruncateAt.MARQUEE; marqueeRepeatLimit = -1; isSelected = true
        }.also { titles += it })
        col.addView(text(12.5f, Color.argb(150, 255, 255, 255)).also { subtitles += it })
        top.addView(col)
        top.addView(icon(R.drawable.ic_play, 40, 9, Color.BLACK, bg(gold, 20)) { playPause() }.also { playButtons += it })
        top.addView(icon(R.drawable.ic_next, 40, 8, Color.WHITE) { next() })
        right.addView(top)
        pillProgress = ProgressLine(this, 3f).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(7); bottomMargin = dp(6) }
        }
        right.addView(pillProgress)
        pillTemp = text(13.5f, Color.argb(220, 255, 255, 255)).apply { text = "Cargando clima…" }
        right.addView(pillTemp)
        row.addView(right)
        draggable(row) { setExpanded(true) }
        return row
    }

    private fun buildCard(): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
            background = bg(Color.rgb(24, 24, 26), 26, stroke = true)
            elevation = dp(8).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(300), -2)
        }
        // Header: art + song + collapse
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(art(60, 12))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        col.addView(text(16f, Color.WHITE, bold = true).also { titles += it })
        col.addView(text(13f, Color.argb(150, 255, 255, 255)).also { subtitles += it })
        head.addView(col)
        head.addView(icon(R.drawable.ic_collapse, 36, 6, Color.argb(180, 255, 255, 255), bg(Color.argb(30, 255, 255, 255), 18)) {
            setExpanded(false)
        }.apply { rotation = 180f })
        c.addView(head)

        // Progress: draggable line + elapsed / total
        cardProgressBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        cardProgress = ProgressLine(this, 4f).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(22))
            onSeek = { f -> seekTo(f) }
        }
        cardProgressBox.addView(cardProgress)
        val times = LinearLayout(this)
        cardElapsed = text(11.5f, Color.argb(140, 255, 255, 255)).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        cardTotal = text(11.5f, Color.argb(140, 255, 255, 255))
        times.addView(cardElapsed); times.addView(cardTotal)
        cardProgressBox.addView(times)
        c.addView(cardProgressBox)

        // Controls
        val ctl = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(14))
        }
        ctl.addView(icon(R.drawable.ic_prev, 52, 12, Color.WHITE) { prev() })
        ctl.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(20), 1) })
        ctl.addView(icon(R.drawable.ic_play, 64, 16, Color.BLACK, bg(gold, 32)) { playPause() }.also { playButtons += it })
        ctl.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(20), 1) })
        ctl.addView(icon(R.drawable.ic_next, 52, 12, Color.WHITE) { next() })
        c.addView(ctl)

        c.addView(View(this).apply {
            setBackgroundColor(Color.argb(30, 255, 255, 255))
            layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        })

        // Weather now + next hours
        val now = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(8)) }
        cardTemp = TextView(this).apply {
            textSize = 34f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); text = "—"
        }
        now.addView(cardTemp)
        cardSky = text(13f, Color.argb(170, 255, 255, 255)).apply {
            maxLines = 2; setPadding(dp(12), 0, 0, 0)
            setOnClickListener { loadWeather() }
        }
        now.addView(cardSky)
        c.addView(now)
        hoursRow = LinearLayout(this)
        c.addView(hoursRow)

        c.addView(TextView(this).apply {
            text = "Cerrar widget"; textSize = 13f; setTextColor(Color.rgb(255, 105, 97)); gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(4))
            setOnClickListener { stopSelf() }
        })
        draggable(c) {}
        return c
    }

    // ── Music ───────────────────────────────────────────────────────────────

    // Event-driven: Android tells us when players appear/disappear (sessions listener) and when
    // the song or play state changes (controller callbacks). No polling.
    private var sessions: List<MediaController> = emptyList()
    private var current: MediaController? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> watch(list.orEmpty()) }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = repick()
        override fun onPlaybackStateChanged(state: PlaybackState?) = repick()
    }

    private fun startMusicWatch() {
        val msm = getSystemService(MediaSessionManager::class.java)
        val listener = ComponentName(this, NavListener::class.java)
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, listener, ui)
            watch(msm.getActiveSessions(listener))
        } catch (e: SecurityException) {
            refreshMusic()   // no notification access: buttons still work, without song info
        }
    }

    private fun stopMusicWatch() {
        runCatching { getSystemService(MediaSessionManager::class.java).removeOnActiveSessionsChangedListener(sessionsListener) }
        sessions.forEach { runCatching { it.unregisterCallback(controllerCallback) } }
        sessions = emptyList(); current = null
    }

    private fun watch(list: List<MediaController>) {
        sessions.forEach { runCatching { it.unregisterCallback(controllerCallback) } }
        sessions = list
        list.forEach { it.registerCallback(controllerCallback, ui) }
        repick()
    }

    /** Whatever is playing wins; otherwise stay on the last player (paused); otherwise the newest. */
    private fun repick() {
        current = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull { it.sessionToken == current?.sessionToken }
            ?: sessions.firstOrNull()
        refreshMusic()
    }

    private fun controller(): MediaController? = current

    private fun key(code: Int) {
        val am = getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun playPause() {
        val c = controller()
        if (c != null) {
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
        } else { key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); guessPlaying = !guessPlaying; refreshMusic() }
    }

    private fun next() { controller()?.transportControls?.skipToNext() ?: key(KeyEvent.KEYCODE_MEDIA_NEXT) }
    private fun prev() { controller()?.transportControls?.skipToPrevious() ?: key(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }

    private fun refreshMusic() {
        val c = controller()
        val md = c?.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val appName = c?.let {
            runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(it.packageName, 0)).toString() }.getOrNull()
        }
        val playing = c?.playbackState?.state == PlaybackState.STATE_PLAYING || (c == null && guessPlaying)
        titles.forEach { it.text = title ?: "Música" }
        subtitles.forEach { it.text = artist ?: appName ?: "Sin canción" }
        playButtons.forEach { it.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play) }
        // The position only advances on screen: PlaybackState gives position + timestamp + speed,
        // so a 1 s display tick while playing is enough (no queries to the player).
        ui.removeCallbacks(progressTick)
        updateProgress()
        if (c?.playbackState?.state == PlaybackState.STATE_PLAYING) ui.postDelayed(progressTick, 1000)
        val bmp = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (bmp !== lastArt || arts.first().drawable == null) {
            lastArt = bmp
            arts.forEach {
                if (bmp != null) { it.setImageBitmap(bmp); it.clearColorFilter(); it.setPadding(0, 0, 0, 0) }
                else {
                    it.setImageResource(R.drawable.ic_music); it.setColorFilter(gold)
                    val p = it.layoutParams.width / 4; it.setPadding(p, p, p, p)
                }
            }
        }
    }

    private val progressTick = object : Runnable {
        override fun run() {
            updateProgress()
            if (current?.playbackState?.state == PlaybackState.STATE_PLAYING) ui.postDelayed(this, 1000)
        }
    }

    private fun positionMs(c: MediaController): Long? {
        val st = c.playbackState ?: return null
        if (st.position < 0) return null
        if (st.state != PlaybackState.STATE_PLAYING) return st.position
        val since = android.os.SystemClock.elapsedRealtime() - st.lastPositionUpdateTime
        return st.position + (since * st.playbackSpeed).toLong()
    }

    private fun updateProgress() {
        val c = current
        val dur = c?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val pos = c?.let { positionMs(it) }
        if (c == null || dur <= 0L || pos == null) {
            pillProgress.fraction = 0f
            cardProgressBox.visibility = View.GONE
            return
        }
        val p = pos.coerceIn(0L, dur)
        val f = p.toFloat() / dur
        pillProgress.fraction = f
        cardProgress.fraction = f
        cardProgress.onSeek = if (c.playbackState?.actions?.and(PlaybackState.ACTION_SEEK_TO) != 0L) { x -> seekTo(x) } else null
        cardElapsed.text = clock(p)
        cardTotal.text = clock(dur)
        if (cardProgressBox.visibility != View.VISIBLE) { cardProgressBox.visibility = View.VISIBLE; relayout() }
    }

    private fun seekTo(f: Float) {
        val c = current ?: return
        val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: return
        if (dur > 0) c.transportControls.seekTo((dur * f).toLong())
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    // ── Weather ─────────────────────────────────────────────────────────────

    private val weatherTick = Runnable { loadWeather() }

    private fun loadWeather() {
        ui.removeCallbacks(weatherTick)
        ui.postDelayed(weatherTick, 15 * 60_000L)
        Weather.load(this) { w ->
            if (w == null) { pillTemp.text = "Sin datos de clima"; cardSky.text = "Sin datos de clima\nTocá para reintentar"; return@load }
            val nextRain = w.hours.firstOrNull()?.rain
            pillTemp.text = "${Weather.icon(w.code)}  ${w.temp}°  ${Weather.describe(w.code)}" +
                (if (nextRain != null) "  ·  💧$nextRain%" else "")
            cardTemp.text = "${w.temp}°"
            cardSky.text = "${Weather.icon(w.code)} ${Weather.describe(w.code)}\nViento ${w.wind} km/h"
            hoursRow.removeAllViews()
            for (h in w.hours) {
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    setPadding(0, dp(8), 0, dp(8))
                    background = bg(Color.argb(18, 255, 255, 255), 12)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) }
                }
                cell.addView(text(12f, Color.argb(150, 255, 255, 255)).apply { text = h.time; gravity = Gravity.CENTER })
                cell.addView(text(18f, Color.WHITE).apply { text = Weather.icon(h.code); gravity = Gravity.CENTER })
                cell.addView(text(14f, Color.WHITE, bold = true).apply { text = "${h.temp}°"; gravity = Gravity.CENTER })
                cell.addView(text(11f, if (h.rain >= 50) Color.rgb(100, 170, 255) else Color.argb(120, 255, 255, 255)).apply {
                    text = "💧${h.rain}%"; gravity = Gravity.CENTER
                })
                hoursRow.addView(cell)
            }
            relayout()
        }
    }
}
