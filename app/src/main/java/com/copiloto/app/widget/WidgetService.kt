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
 * that unfolds the weather detail underneath when tapped. Plain views, no dependencies.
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
    private lateinit var details: LinearLayout
    private lateinit var box: LinearLayout
    private lateinit var divider: View
    private lateinit var foot: View
    /** Expanded with the weather above the song row (the widget sits low on the screen). */
    private var expandUp = false
    private val expanded get() = details.visibility == View.VISIBLE
    private val arts = mutableListOf<ImageView>()
    private val titles = mutableListOf<TextView>()
    private val subtitles = mutableListOf<TextView>()
    private val playButtons = mutableListOf<ImageView>()
    private lateinit var pillTemp: TextView
    private lateinit var nowLine: TextView
    private lateinit var hoursRow: LinearLayout
    private lateinit var pillProgress: ProgressLine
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
        root = FrameLayout(this).apply {
            setPadding(dp(6), dp(6), dp(6), dp(10))   // room for the shadow
            addView(pill)
        }
        wm.addView(root, params)
        relayout()
        startMusicWatch()
        loadWeather()
    }

    /** Expanding only unfolds the weather detail below; the song row stays exactly in place. */
    private fun setExpanded(expand: Boolean) {
        if (expand) {
            // Unfold downward if it fits under the song row, otherwise upward; the song row stays put.
            val r = root ?: return
            details.measure(
                View.MeasureSpec.makeMeasureSpec(box.width - box.paddingLeft - box.paddingRight, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val spaceBelow = usableHeight() - (homeY + collapsedHeight()) - dp(8)
            arrange(up = details.measuredHeight > spaceBelow)
        }
        details.visibility = if (expand) View.VISIBLE else View.GONE
        relayout()
    }

    /** Order the detail pieces so the divider always touches the song row. */
    private fun arrange(up: Boolean) {
        expandUp = up
        details.removeAllViews()
        (divider.layoutParams as LinearLayout.LayoutParams).apply {
            topMargin = if (up) dp(10) else 0; bottomMargin = if (up) 0 else dp(10)
        }
        val order = if (up) listOf(foot, nowLine, hoursRow, divider) else listOf(divider, nowLine, hoursRow, foot)
        order.forEach { details.addView(it) }
        details.setPadding(dp(2), if (up) 0 else dp(10), dp(2), if (up) dp(10) else 0)
        box.removeView(details)
        if (up) box.addView(details, 0) else box.addView(details)
    }

    /** Height of the window without the weather detail (song row + shadow padding). */
    private fun collapsedHeight(): Int = (root?.height ?: 0) - (if (expanded) details.height else 0)

    private fun usableHeight(): Int {
        val metrics = wm.currentWindowMetrics
        val bars = metrics.windowInsets.getInsets(android.view.WindowInsets.Type.systemBars())
        return metrics.bounds.height() - bars.top - bars.bottom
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
        val maxY = usableHeight() - r.height - dp(8)
        val target = if (expanded && expandUp) homeY - details.height else homeY
        val y = target.coerceAtMost(maxY).coerceAtLeast(0)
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
        // homeY is where the song row's box starts, even when the weather is unfolded above it.
        val rowTop = if (expanded && expandUp) params.y + details.height else params.y
        homeY = rowTop.coerceIn(0, (usableHeight() - collapsedHeight() - dp(8)).coerceAtLeast(0))
        com.copiloto.app.Prefs(this).widgetPosition = params.x to homeY
        // Dropped while open: unfold again toward wherever there is room now.
        if (expanded) setExpanded(true)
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
        // Song row (art, title, play/next, progress, weather summary) is the same collapsed or
        // expanded; expanding adds the weather detail underneath. Tap toggles, drag moves.
        val width = minOf(resources.displayMetrics.widthPixels - dp(36), dp(360))
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = bg(Color.rgb(24, 24, 26), 24, stroke = true)
            elevation = dp(6).toFloat()
            layoutParams = FrameLayout.LayoutParams(width, -2)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
        box.addView(row)
        details = buildDetails().apply { visibility = View.GONE }
        box.addView(details)
        arrange(up = false)
        draggable(box) { setExpanded(details.visibility != View.VISIBLE) }
        return box
    }

    /** Weather detail: feels-like, wind, today's range, then the next hours. */
    private fun buildDetails(): LinearLayout {
        val d = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        divider = View(this).apply {
            setBackgroundColor(Color.argb(30, 255, 255, 255))
            layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        }
        nowLine = text(12.5f, Color.argb(170, 255, 255, 255)).apply { maxLines = 2; ellipsize = null }
        hoursRow = LinearLayout(this).apply { setPadding(0, dp(8), 0, dp(8)) }
        val foot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        this.foot = foot
        foot.addView(TextView(this).apply {
            text = "Actualizar"; textSize = 12f; setTextColor(Color.argb(150, 255, 255, 255))
            setPadding(dp(4), dp(6), dp(12), dp(6))
            setOnClickListener { pillTemp.text = "Actualizando…"; loadWeather() }
        })
        foot.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        foot.addView(TextView(this).apply {
            text = "Cerrar widget"; textSize = 12f; setTextColor(Color.rgb(255, 105, 97))
            setPadding(dp(12), dp(6), dp(4), dp(6))
            setOnClickListener { stopSelf() }
        })
        return d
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
        pillProgress.fraction = if (c == null || dur <= 0L || pos == null) 0f else pos.coerceIn(0L, dur).toFloat() / dur
    }

    // ── Weather ─────────────────────────────────────────────────────────────

    private val weatherTick = Runnable { loadWeather() }

    private fun loadWeather() {
        ui.removeCallbacks(weatherTick)
        ui.postDelayed(weatherTick, 15 * 60_000L)
        Weather.load(this) { w ->
            if (w == null) {
                pillTemp.text = "Sin datos de clima"
                nowLine.text = "Sin conexión o sin ubicación. Tocá Actualizar para reintentar."
                return@load
            }
            val nextRain = w.hours.firstOrNull()?.rain
            pillTemp.text = "${Weather.icon(w.code)}  ${w.temp}°  ${Weather.describe(w.code)}" +
                (if (nextRain != null) "  ·  💧$nextRain%" else "")
            nowLine.text = "Sensación ${w.feels}°  ·  Viento ${w.wind} km/h\nHoy ${w.min}° / ${w.max}°  ·  Lluvia ${w.rainToday}%"
            hoursRow.removeAllViews()
            w.hours.forEachIndexed { i, h ->
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, dp(6))
                    background = bg(Color.argb(18, 255, 255, 255), 10)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { if (i < w.hours.lastIndex) marginEnd = dp(5) }
                }
                cell.addView(text(11f, Color.argb(150, 255, 255, 255)).apply { text = h.time; gravity = Gravity.CENTER })
                cell.addView(text(15f, Color.WHITE).apply { text = Weather.icon(h.code); gravity = Gravity.CENTER })
                cell.addView(text(13f, Color.WHITE, bold = true).apply { text = "${h.temp}°"; gravity = Gravity.CENTER })
                cell.addView(text(10.5f, if (h.rain >= 50) Color.rgb(100, 170, 255) else Color.argb(120, 255, 255, 255)).apply {
                    text = "💧${h.rain}%"; gravity = Gravity.CENTER
                })
                hoursRow.addView(cell)
            }
            relayout()
        }
    }
}
