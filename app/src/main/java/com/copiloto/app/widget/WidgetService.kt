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
        private const val SIDE_MARGIN_DP = 12
        /** Hold the cover this long to open the music app (long enough not to happen by accident). */
        private const val LONG_PRESS_MS = 2000L
        /** Hold the rest of the widget this long to open Copiloto. */
        private const val OPEN_APP_HOLD_MS = 3000L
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

    // Flat palette: graphite surface, gold only for play + progress, blue only for likely rain.
    private val gold = Color.parseColor("#E3B341")
    private val surface = Color.parseColor("#1C1D21")
    private val raised = Color.parseColor("#2A2B31")
    private val ink = Color.parseColor("#F2F2F4")
    private val dim = Color.parseColor("#9A9BA3")
    private val rainBlue = Color.parseColor("#6BB0FF")
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var root: FrameLayout? = null
    private lateinit var params: WindowManager.LayoutParams

    private lateinit var pill: View
    private lateinit var details: LinearLayout
    private lateinit var box: LinearLayout
    private lateinit var stepBox: LinearLayout
    private lateinit var stepIcon: ImageView
    private lateinit var stepDistance: TextView
    private lateinit var stepText: TextView
    private lateinit var stepEta: TextView
    private lateinit var divider: View
    private lateinit var foot: View
    private lateinit var tab: View
    private val expanded get() = details.visibility == View.VISIBLE
    private val arts = mutableListOf<ImageView>()
    private val titles = mutableListOf<TextView>()
    private val subtitles = mutableListOf<TextView>()
    private val playButtons = mutableListOf<ImageView>()
    private lateinit var pillTemp: TextView
    private lateinit var nowLine: LinearLayout
    private lateinit var wxIcon: ImageView
    private lateinit var wxDesc: TextView
    private lateinit var rainIcon: ImageView
    private lateinit var rainText: TextView
    private lateinit var hoursRow: LinearLayout
    private lateinit var pillProgress: ProgressLine
    private var lastArt: Bitmap? = null
    private var guessPlaying = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { closeByUser(); return START_NOT_STICKY }
        startInForeground()
        if (!running) startedByNavigation = intent?.getBooleanExtra(EXTRA_AUTO, false) == true
        running = true
        if (root == null) show()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        NavSteps.listener = null
        closeTarget?.let { runCatching { wm.removeView(it) } }
        closeTarget = null
        getSharedPreferences(com.copiloto.app.Prefs.FILE, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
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
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, WidgetService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_music)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .addAction(Notification.Action.Builder(null, getString(R.string.notif_close), stop).build())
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

    /**
     * The system animates a window's position change (the docked tab slid in from the middle of
     * the screen). Turn that off with the private PRIVATE_FLAG_NO_MOVE_ANIMATION; if the platform
     * hides it, nothing changes.
     */
    private fun noMoveAnimation(lp: WindowManager.LayoutParams) {
        runCatching {
            val flag = runCatching {
                WindowManager.LayoutParams::class.java.getField("PRIVATE_FLAG_NO_MOVE_ANIMATION").getInt(null)
            }.getOrDefault(0x40)
            val f = WindowManager.LayoutParams::class.java.getField("privateFlags")
            f.setInt(lp, f.getInt(lp) or flag)
            android.util.Log.i("Copiloto", "no-move-animation flag set: $flag")
        }.onFailure { android.util.Log.w("Copiloto", "no-move-animation unavailable: $it") }
    }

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
            format = PixelFormat.TRANSLUCENT   // areas the pill slides away from must clear, not keep old pixels
            noMoveAnimation(this)
            val saved = com.copiloto.app.Prefs(this@WidgetService).widgetPosition
            x = saved?.first ?: 0   // horizontal position is always re-centered on show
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
        NavSteps.listener = { step -> ui.post { renderStep(step) } }
        renderStep(NavSteps.current)
        // The directions switch must apply right away, not at the navigator's next update
        // (standing still, Maps may not post a new step for minutes).
        getSharedPreferences(com.copiloto.app.Prefs.FILE, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)
    }

    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == com.copiloto.app.Prefs.KEY_NAV_STEPS) ui.post { renderStep(NavSteps.current) }
    }

    /** The window itself is transparent; the pill and the tab draw their own rounded surface. */
    private fun applyGlass(@Suppress("UNUSED_PARAMETER") radius: Int) {
        dialog?.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
    }

    private fun setExpanded(expand: Boolean) {
        details.visibility = if (expand) View.VISIBLE else View.GONE
        relayout()
    }

    private fun arrange() {
        details.removeAllViews()
        (divider.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(12)
        listOf(divider, nowLine, hoursRow, foot).forEach { details.addView(it) }
        details.setPadding(0, dp(12), 0, 0)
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
    private fun relayout(onPlaced: (() -> Unit)? = null) {
        val r = root ?: return
        r.post {
            runCatching {
                r.requestLayout(); push()
                r.post { fitOnScreen(); onPlaced?.let { r.post(it) } }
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
            else -> 0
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
    // ── Close: any manual close keeps the widget off for the rest of the trip ──────
    private fun closeByUser() {
        if (NavListener.navigating) NavListener.dismissedThisTrip = true
        stopSelf()
    }

    /** "X" at the bottom center, shown only while dragging: drop the widget on it to close. */
    private var closeTarget: FrameLayout? = null
    private var closeCircle: View? = null
    private var overTarget = false

    private fun showCloseTarget() {
        val t = closeTarget ?: FrameLayout(this).also { f ->
            val circle = ImageView(this).apply {
                setImageResource(R.drawable.ic_close); setColorFilter(ink)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(raised); setStroke(dp(1), Color.argb(40, 255, 255, 255)) }
                layoutParams = FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER)
            }
            f.addView(circle)
            f.setPadding(dp(12), dp(12), dp(12), dp(12))   // room to grow when hovered
            closeCircle = circle
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = dp(40) }
            noMoveAnimation(lp)
            wm.addView(f, lp)
            closeTarget = f
        }
        overTarget = false
        closeCircle?.apply { scaleX = 1f; scaleY = 1f }
        t.visibility = View.VISIBLE
        t.alpha = 0f; t.translationY = dp(24).toFloat()
        t.animate().alpha(1f).translationY(0f).setDuration(180).start()
    }

    private fun hideCloseTarget() {
        setOverTarget(false)
        closeTarget?.animate()?.alpha(0f)?.translationY(dp(24).toFloat())?.setDuration(150)
            ?.withEndAction { closeTarget?.visibility = View.GONE }?.start()
    }

    private fun isOverTarget(x: Float, y: Float): Boolean {
        val c = closeCircle ?: return false
        if (c.width == 0) return false
        val loc = IntArray(2); c.getLocationOnScreen(loc)
        val cx = loc[0] + c.width / 2f; val cy = loc[1] + c.height / 2f
        return Math.hypot((x - cx).toDouble(), (y - cy).toDouble()) < dp(80)
    }

    private fun setOverTarget(over: Boolean) {
        if (over == overTarget) return
        overTarget = over
        closeCircle?.let { c ->
            c.animate().scaleX(if (over) 1.25f else 1f).scaleY(if (over) 1.25f else 1f).setDuration(120).start()
            (c.background as? GradientDrawable)?.setColor(if (over) Color.parseColor("#FF6961") else raised)
            if (over) c.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        }
        root?.alpha = if (over) 0.55f else 1f
    }

    private fun draggable(
        v: View, isTab: Boolean = false, onLongPress: (() -> Unit)? = null, longPressMs: Long = LONG_PRESS_MS,
        onTap: () -> Unit,
    ) {
        var sx = 0f; var sy = 0f; var py = 0; var moved = false; var longFired = false
        var vt: android.view.VelocityTracker? = null
        val longPress = Runnable {
            longFired = true
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onLongPress?.invoke()
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; py = params.y; moved = false; longFired = false
                    if (onLongPress != null) ui.postDelayed(longPress, longPressMs)
                    if (!isTab) box.animate().cancel()
                    vt?.recycle(); vt = android.view.VelocityTracker.obtain()
                    vt?.addMovement(e)
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!moved && !longFired && (abs(dx) > dp(8) || abs(dy) > dp(8))) {
                        moved = true
                        ui.removeCallbacks(longPress)
                        showCloseTarget()
                    }
                    if (moved) {
                        setOverTarget(isOverTarget(e.rawX, e.rawY))
                        if (!isTab) box.translationX = dx
                        val ny = (py + dy.toInt()).coerceIn(0, maxY())
                        if (ny != params.y) { params.y = ny; push() }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    vt?.recycle(); vt = null
                    ui.removeCallbacks(longPress)
                    val dropOnX = moved && overTarget
                    if (moved) hideCloseTarget()
                    when {
                        dropOnX -> { box.translationX = 0f; closeByUser() }
                        longFired -> {}
                        // A hold that didn't reach its action is not a tap either.
                        !moved -> if (e.actionMasked == MotionEvent.ACTION_UP &&
                            e.eventTime - e.downTime < android.view.ViewConfiguration.getLongPressTimeout()) onTap()
                        isTab -> remember()
                        else -> {
                            val w = box.width
                            val left = box.left + box.translationX
                            val hiddenLeft = -left
                            val hiddenRight = left + w - screenWidth()
                            val fling = dp(1200)   // px/s: a quick flick toward an edge also tucks it
                            when {
                                hiddenLeft > w * 0.3 || (vx < -fling && box.translationX < 0) -> tuckTo(-1)
                                hiddenRight > w * 0.3 || (vx > fling && box.translationX > 0) -> tuckTo(1)
                                else -> { snapToEdge(); remember() }
                            }
                        }
                    }
                }
            }
            true
        }
    }

    /**
     * Switch between the centered pill and the tab tucked at an edge. The window changes size and
     * position in the same step, so the content stays invisible until the window is in its new
     * place, then slides in; otherwise the pill/tab flashes in the middle for a frame.
     */
    private fun setDock(side: Int) {
        val r = root ?: return
        val from = dock
        val switching = side != from
        if (switching) { r.alpha = 0f; box.animate().cancel(); tab.animate().cancel() }
        dock = side
        if (side != 0) details.visibility = View.GONE
        box.visibility = if (side == 0) View.VISIBLE else View.GONE
        tab.visibility = if (side == 0) View.GONE else View.VISIBLE
        box.translationX = 0f
        params.width = if (side == 0) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        params.x = when (side) { 0 -> 0; -1 -> -dp(14); else -> screenWidth() }   // fitOnScreen finishes the right edge
        relayout {
            if (!switching) return@relayout
            val ease = android.view.animation.DecelerateInterpolator(2f)
            if (side == 0) {
                if (from != 0) box.translationX = from * screenWidth().toFloat()   // slide in from that edge
                r.alpha = 1f
                box.animate().translationX(0f).setDuration(260).setInterpolator(ease).start()
            } else {
                tab.translationX = side * dp(64).toFloat()
                r.alpha = 1f
                tab.animate().translationX(0f).setDuration(220).setInterpolator(ease).start()
            }
        }
    }

    private fun remember() {
        homeY = params.y
        val p = com.copiloto.app.Prefs(this)
        p.widgetPosition = params.x to homeY
        p.widgetDock = dock
    }

    /** Same margin on both sides; capped so it doesn't stretch on tablets / landscape. */
    private fun pillWidth() = minOf(screenWidth() - 2 * dp(SIDE_MARGIN_DP), dp(420))

    /** Back to the middle with a short ease-out. */
    private fun snapToEdge() {
        box.animate().translationX(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
    }

    /** Slide the pill off the edge, then leave the small tab there. */
    private fun tuckTo(side: Int) {
        box.animate().translationX(side * screenWidth().toFloat()).setDuration(180)
            .setInterpolator(android.view.animation.AccelerateInterpolator(1.5f))
            .withEndAction { setDock(side); remember() }
            .start()
    }

    /** The hidden state: just the cover art on a small tab; tap to bring the widget back. */
    private fun buildTab(): View {
        val t = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = bg(surface, 16)
            layoutParams = FrameLayout.LayoutParams(-2, -2)
        }
        t.addView(art(44, 12))
        draggable(t, isTab = true) { setDock(0); remember() }
        return t
    }

    // ── Views ───────────────────────────────────────────────────────────────

    private fun bg(color: Int, radius: Int, stroke: Boolean = false) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke) setStroke(dp(1), Color.argb(40, 255, 255, 255))
    }

    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"   // digits of equal width: temperatures don't jiggle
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
        background = bg(raised, radius)
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        arts += this
    }

    private fun buildPill(): View {
        // Song row (art, title, play/next, progress, weather summary) is the same collapsed or
        // expanded; expanding adds the weather detail underneath. Tap toggles, drag moves.
        val width = pillWidth()
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(12), dp(10))
            background = bg(surface, 24)
            layoutParams = FrameLayout.LayoutParams(width, -2, Gravity.CENTER_HORIZONTAL)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val coverView = art(68, 14)
        row.addView(coverView.also { cover ->
            // Tap behaves like the rest of the widget; a long press opens the player.
            draggable(cover, onLongPress = { openMusicApp() }) { setExpanded(details.visibility != View.VISIBLE) }
        })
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
        col.addView(text(15f, ink, bold = true).apply {
            isSingleLine = true; ellipsize = TextUtils.TruncateAt.MARQUEE; marqueeRepeatLimit = -1; isSelected = true
        }.also { titles += it })
        col.addView(text(13f, dim).also { subtitles += it })
        top.addView(col)
        top.addView(icon(R.drawable.ic_play, 40, 10, surface, bg(gold, 12)) { playPause() }.also { playButtons += it })
        top.addView(icon(R.drawable.ic_next, 40, 9, ink) { next() }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(2)
        })
        right.addView(top)
        pillProgress = ProgressLine(this, 3f).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(8); bottomMargin = dp(8) }
        }
        right.addView(pillProgress)
        // Weather summary: glyph, temperature, sky; rain chance pushed to the right.
        val wx = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        wxIcon = ImageView(this).apply { layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)); setImageResource(R.drawable.wx_cloud) }
        wx.addView(wxIcon)
        pillTemp = text(14f, ink, bold = true).apply { text = "—"; setPadding(dp(6), 0, dp(6), 0) }
        wx.addView(pillTemp)
        wxDesc = text(13f, dim).apply { text = getString(R.string.loading_weather); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        wx.addView(wxDesc)
        rainIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_drop); setColorFilter(dim)
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(3) }
            visibility = View.GONE
        }
        wx.addView(rainIcon)
        rainText = text(13f, dim)
        wx.addView(rainText)
        right.addView(wx)
        row.addView(right)
        // The cover is exactly as tall as the text column (square), so the widget's top and
        // bottom padding around it are equal whatever the font and text sizes.
        right.addOnLayoutChangeListener { _, _, top0, _, bottom0, _, _, _, _ ->
            val h = bottom0 - top0
            val lp = coverView.layoutParams
            if (h > 0 && lp.height != h) { lp.width = h; lp.height = h; coverView.post { coverView.requestLayout(); relayout() } }
        }
        box.addView(buildStep())
        box.addView(row)
        details = buildDetails().apply { visibility = View.GONE }
        box.addView(details)
        arrange()
        // Hold the widget itself (not the cover or a button) for 3 s to open Copiloto.
        draggable(box, onLongPress = { openCopiloto() }, longPressMs = OPEN_APP_HOLD_MS) { setExpanded(details.visibility != View.VISIBLE) }
        return box
    }

    /** Next maneuver (arrow, distance, instruction, arrival); only while navigating with Maps. */
    private fun buildStep(): View {
        stepBox = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(12), dp(10))
            background = bg(raised, 14)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            visibility = View.GONE
        }
        stepIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
        }
        stepBox.addView(stepIcon)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        stepDistance = text(20f, ink, bold = true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        top.addView(stepDistance)
        stepEta = text(12.5f, dim)
        top.addView(stepEta)
        col.addView(top)
        stepText = text(14f, ink).apply { maxLines = 2 }
        col.addView(stepText)
        stepBox.addView(col)
        return stepBox
    }

    private fun renderStep(step: NavStep?) {
        if (!::stepBox.isInitialized) return
        val show = step != null && com.copiloto.app.Prefs(this).navSteps
        val was = stepBox.visibility == View.VISIBLE
        stepBox.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            step!!
            stepIcon.setImageDrawable(step.icon?.mutate())
            stepIcon.setColorFilter(ink, android.graphics.PorterDuff.Mode.SRC_IN)   // Maps draws it black
            stepIcon.visibility = if (step.icon != null) View.VISIBLE else View.GONE
            stepDistance.text = step.distance ?: step.instruction
            // No distance (e.g. "Head towards …" at the start): the instruction itself, smaller, two lines.
            stepDistance.textSize = if (step.distance != null) 20f else 15f
            stepDistance.maxLines = if (step.distance != null) 1 else 2
            stepText.text = if (step.distance != null) step.instruction else ""
            stepText.visibility = if (step.distance != null) View.VISIBLE else View.GONE
            stepEta.text = step.eta.orEmpty()
        }
        if (show != was) relayout()
    }

    private fun stat(label: String): Pair<View, TextView> {
        // Centered in its quarter, like the hour columns below.
        val v = text(14f, ink, bold = true).apply { text = "—"; gravity = Gravity.CENTER }
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(text(11.5f, dim).apply { text = label; gravity = Gravity.CENTER })
            addView(v)
        }
        return c to v
    }

    private val statValues = mutableListOf<TextView>()

    /** Weather detail: four quick facts, then the next hours as plain columns. */
    private fun buildDetails(): LinearLayout {
        val d = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        divider = View(this).apply {
            setBackgroundColor(raised)
            layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        }
        nowLine = LinearLayout(this).apply { setPadding(0, dp(2), 0, 0) }
        for (label in listOf(getString(R.string.feels_like), getString(R.string.wind), getString(R.string.today), getString(R.string.rain))) {
            val (c, v) = stat(label); nowLine.addView(c); statValues += v
        }
        hoursRow = LinearLayout(this).apply { setPadding(0, dp(14), 0, dp(6)) }
        val foot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        this.foot = foot
        foot.addView(TextView(this).apply {
            text = getString(R.string.refresh); textSize = 12.5f; setTextColor(dim)
            setPadding(dp(2), dp(8), dp(12), dp(2))
            setOnClickListener { wxDesc.text = getString(R.string.refreshing); loadWeather() }
        })
        foot.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        foot.addView(TextView(this).apply {
            text = getString(R.string.close_widget); textSize = 12.5f; setTextColor(dim)
            setPadding(dp(12), dp(8), dp(2), dp(2))
            setOnClickListener { closeByUser() }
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

    private fun openCopiloto() {
        runCatching {
            startActivity(Intent(this, com.copiloto.app.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    /** Open the app that is playing, on its player screen when it offers one. */
    private fun openMusicApp() {
        val c = controller() ?: return
        val opts = if (Build.VERSION.SDK_INT >= 34) android.app.ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .toBundle() else null
        val viaSession = runCatching {
            c.sessionActivity?.let { it.send(this, 0, null, null, null, null, opts); true } ?: false
        }.getOrDefault(false)
        if (!viaSession) packageManager.getLaunchIntentForPackage(c.packageName)?.let {
            runCatching { startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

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
        titles.forEach { it.text = title ?: getString(R.string.music) }
        subtitles.forEach { it.text = artist ?: appName ?: getString(R.string.no_song) }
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
                pillTemp.text = "—"
                wxDesc.text = getString(R.string.no_weather)
                rainIcon.visibility = View.GONE; rainText.text = ""
                return@load
            }
            wxIcon.setImageResource(Weather.iconRes(w.code))
            pillTemp.text = "${w.temp}°"
            wxDesc.text = Weather.describe(this, w.code)
            val nextRain = w.hours.firstOrNull()?.rain
            rainIcon.visibility = if (nextRain != null) View.VISIBLE else View.GONE
            val wet = (nextRain ?: 0) >= 50
            rainIcon.setColorFilter(if (wet) rainBlue else dim)
            rainText.setTextColor(if (wet) rainBlue else dim)
            rainText.text = nextRain?.let { "$it%" } ?: ""
            statValues[0].text = "${w.feels}°"
            statValues[1].text = "${w.wind} km/h"
            statValues[2].text = "${w.min}–${w.max}°"
            statValues[3].text = "${w.rainToday}%"
            hoursRow.removeAllViews()
            w.hours.forEach { h ->
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                cell.addView(text(11.5f, dim).apply { text = h.time; gravity = Gravity.CENTER })
                cell.addView(ImageView(this).apply {
                    setImageResource(Weather.iconRes(h.code))
                    layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { topMargin = dp(4); bottomMargin = dp(4) }
                })
                cell.addView(text(14f, ink, bold = true).apply { text = "${h.temp}°"; gravity = Gravity.CENTER })
                cell.addView(text(11.5f, if (h.rain >= 50) rainBlue else dim).apply { text = "${h.rain}%"; gravity = Gravity.CENTER })
                hoursRow.addView(cell)
            }
            relayout()
        }
    }
}
