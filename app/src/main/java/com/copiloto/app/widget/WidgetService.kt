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
    private lateinit var tab: View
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
        runCatching { dialog?.dismiss() }
        dialog = null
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

    /**
     * The widget lives in a Dialog's window (typed as an overlay) instead of a bare
     * WindowManager view: Android only applies real background blur through a Window
     * (Window.setBackgroundBlurRadius); FLAG_BLUR_BEHIND on a plain overlay view is ignored.
     */
    private var dialog: android.app.Dialog? = null

    private fun push() { runCatching { dialog?.window?.attributes = params } }

    private fun show() {
        wm = getSystemService(WindowManager::class.java)
        val d = android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar)
        val win = d.window!!
        win.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        win.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        win.setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        win.setGravity(Gravity.TOP or Gravity.START)
        win.setWindowAnimations(0)
        params = WindowManager.LayoutParams().apply {
            copyFrom(win.attributes)
            val saved = com.copiloto.app.Prefs(this@WidgetService).widgetPosition
            x = saved?.first ?: dp(12)
            y = saved?.second ?: (resources.displayMetrics.heightPixels * 0.42).toInt()
        }
        homeY = params.y
        pill = buildPill()
        tab = buildTab().apply { visibility = View.GONE }
        root = FrameLayout(this).apply {
            setPadding(0, 0, 0, 0)
            addView(pill); addView(tab)
        }
        d.setCancelable(false)
        d.setContentView(root!!)
        win.decorView.setPadding(0, 0, 0, 0)
        dialog = d
        applyGlass(24)
        push()
        d.show()
        setDock(com.copiloto.app.Prefs(this).widgetDock)
        startMusicWatch()
        loadWeather()
    }

    /** Blurred, tinted window background with the widget's rounded shape. */
    private fun applyGlass(radius: Int) {
        val win = dialog?.window ?: return
        val blur = Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled
        win.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setColor(Color.argb(if (blur) 120 else 208, 26, 26, 32))
        })
        if (Build.VERSION.SDK_INT >= 31) win.setBackgroundBlurRadius(if (blur) dp(26) else 0)
    }

    /** Expanding unfolds the weather below the song row; near the bottom the widget moves up to fit. */
    private fun setExpanded(expand: Boolean) {
        details.visibility = if (expand) View.VISIBLE else View.GONE
        relayout()
    }

    private fun arrange() {
        details.removeAllViews()
        (divider.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(10)
        listOf(divider, nowLine, hoursRow, foot).forEach { details.addView(it) }
        details.setPadding(dp(2), dp(10), dp(2), 0)
    }

    private fun usableHeight(): Int {
        val metrics = wm.currentWindowMetrics
        val bars = metrics.windowInsets.getInsets(android.view.WindowInsets.Type.systemBars())
        return metrics.bounds.height() - bars.top - bars.bottom
    }

    private fun screenWidth() = wm.currentWindowMetrics.bounds.width()

    /** Lowest top position at which the whole widget (as it is now) is still on screen. */
    private fun maxY() = (usableHeight() - (root?.height ?: 0) - dp(8)).coerceAtLeast(0)

    /** Remembered top of the widget; opening it near the bottom lifts it to fit, closing brings it back. */
    private var homeY = 0

    /** Hidden against a side as a small tab: -1 left, 1 right, 0 not hidden. */
    private var dock = 0

    /** Overlay windows don't always grow with WRAP_CONTENT content changes: re-measure explicitly. */
    private fun relayout() {
        val r = root ?: return
        r.post {
            runCatching {
                r.requestLayout(); push()
                r.post { fitOnScreen() }
            }
        }
    }

    /** Keep the widget on screen; a docked tab sticks out from its side. */
    private fun fitOnScreen() {
        val r = root ?: return
        val y = homeY.coerceIn(0, maxY())
        val w = screenWidth()
        val x = when (dock) {
            -1 -> -dp(14)                       // half tucked behind the left edge
            1 -> w - r.width + dp(14)
            else -> params.x.coerceIn(0, (w - r.width).coerceAtLeast(0))
        }
        if (y != params.y || x != params.x) {
            params.y = y; params.x = x
            push()
        }
    }

    /**
     * Drag anywhere that isn't a button; a tap (no movement) runs [onTap]. Vertical movement stops
     * where the widget would leave the screen; pushed far enough past a side, it hides as a tab.
     */
    private fun draggable(v: View, isTab: Boolean = false, onTap: () -> Unit) {
        var sx = 0f; var sy = 0f; var px = 0; var py = 0; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; px = params.x; py = params.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!moved && (abs(dx) > dp(8) || abs(dy) > dp(8))) moved = true
                    if (moved) {
                        if (!isTab) params.x = px + dx.toInt()
                        params.y = (py + dy.toInt()).coerceIn(0, maxY())
                        push()
                    }
                }
                MotionEvent.ACTION_UP -> when {
                    !moved -> onTap()
                    isTab -> remember()
                    else -> {
                        val w = root?.width ?: 0
                        val hiddenLeft = -params.x
                        val hiddenRight = params.x + w - screenWidth()
                        when {
                            hiddenLeft > w * 0.3 -> setDock(-1)
                            hiddenRight > w * 0.3 -> setDock(1)
                            else -> snapToEdge()
                        }
                        remember()
                    }
                }
            }
            true
        }
    }

    private fun setDock(side: Int) {
        val wasDocked = dock != 0
        dock = side
        if (side != 0) details.visibility = View.GONE
        box.visibility = if (side == 0) View.VISIBLE else View.GONE
        tab.visibility = if (side == 0) View.GONE else View.VISIBLE
        applyGlass(if (side == 0) 24 else 16)
        if (side == 0 && wasDocked) params.x = if (params.x < screenWidth() / 2) dp(6) else screenWidth()   // fit clamps to the edge
        relayout()
    }

    private fun remember() {
        homeY = params.y
        val p = com.copiloto.app.Prefs(this)
        p.widgetPosition = params.x to homeY
        p.widgetDock = dock
    }

    private fun snapToEdge() {
        val w = root?.width ?: return
        val screen = screenWidth()
        params.x = if (params.x + w / 2 < screen / 2) dp(6) else screen - w - dp(6)
        push()
    }

    /** The hidden state: just the cover art on a small tab; tap to bring the widget back. */
    private fun buildTab(): View {
        val t = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = glass(16)
            layoutParams = FrameLayout.LayoutParams(-2, -2)
        }
        t.addView(art(44, 12))
        draggable(t, isTab = true) { setDock(0); remember() }
        return t
    }

    // ── Views ───────────────────────────────────────────────────────────────

    /**
     * Glass highlights drawn on top of the blurred window background (see applyGlass):
     * a soft top sheen and a light rim.
     */
    private fun glass(radius: Int): android.graphics.drawable.Drawable {
        val r = dp(radius).toFloat()
        val sheen = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(40, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(0, 255, 255, 255))).apply { cornerRadius = r }
        val rim = GradientDrawable().apply {
            cornerRadius = r
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), Color.argb(70, 255, 255, 255))
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(sheen, rim))
    }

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
            background = glass(24)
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
        arrange()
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
