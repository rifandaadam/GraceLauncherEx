package com.galaxyrio.gracelauncher.platform

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import com.galaxyrio.gracelauncher.data.GestureNavigationSettings
import com.galaxyrio.gracelauncher.data.GestureNavigationStore
import com.galaxyrio.gracelauncher.data.LauncherDatabase
import com.galaxyrio.gracelauncher.data.launcherThemeSeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

private const val TAG = "GraceGesture"

class GestureNavigationService : AccessibilityService() {
    private var controller: GestureNavigationController? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        GestureDiag.log(applicationContext, "service connected")
        runCatching {
            serviceInfo = serviceInfo.apply { eventTypes = 0 }
            val next = GestureNavigationController(this)
            controller = next
            next.start()
        }.onFailure { GestureDiag.log(applicationContext, "service start failed", it) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        GestureDiag.log(applicationContext, "configuration changed rotation=${newConfig.orientation}")
        controller?.refresh()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        GestureDiag.log(applicationContext, "service unbind")
        runCatching { controller?.stop() }
        controller = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        GestureDiag.log(applicationContext, "service destroy")
        runCatching { controller?.stop() }
        controller = null
        super.onDestroy()
    }

    companion object {
        internal fun isEnabled(context: Context): Boolean {
            val accessEnabled = Settings.Secure.getInt(
                context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0,
            ) == 1
            if (!accessEnabled) return false
            val expected = ComponentName(context, GestureNavigationService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return enabled.split(':')
                .mapNotNull(ComponentName::unflattenFromString)
                .any { it == expected }
        }

        internal fun openAccessibilitySettings(context: Context) {
            val component = ComponentName(context, GestureNavigationService::class.java)
            val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                .putExtra("android.intent.extra.COMPONENT_NAME", component)
            if (start(context, details)) return
            start(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        internal fun openNavigationModeSettings(context: Context) {
            if (start(context, Intent("com.android.settings.NAVIGATION_MODE_SETTINGS"))) return
            start(context, Intent(Settings.ACTION_SETTINGS))
        }

        internal fun isGestureNavigation(context: Context): Boolean =
            Settings.Secure.getString(context.contentResolver, "navigation_mode") == "2"

        internal fun isGesturePillHidden(context: Context): Boolean =
            Settings.Global.getInt(context.contentResolver, "hide_gesture_line", 0) == 1

        internal fun canHideGesturePill(context: Context): Boolean = runCatching {
            context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        internal fun setGesturePillHidden(context: Context, hidden: Boolean): Boolean = runCatching {
            Settings.Global.putInt(context.contentResolver, "hide_gesture_line", if (hidden) 1 else 0)
            true
        }.onFailure {
            GestureDiag.log(context, "hide_gesture_line write failed", it)
        }.getOrDefault(false)

        internal fun openGestureNavigationSettings(context: Context) {
            if (start(context, Intent("com.android.settings.GESTURE_NAVIGATION_SETTINGS"))) return
            openNavigationModeSettings(context)
        }

        internal fun hasUsageAccess(context: Context): Boolean {
            val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
            val mode = runCatching {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    context.packageName,
                )
            }.getOrDefault(AppOpsManager.MODE_ERRORED)
            return mode == AppOpsManager.MODE_ALLOWED
        }

        internal fun openUsageAccessSettings(context: Context) {
            start(context, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        private fun start(context: Context, intent: Intent): Boolean = runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}

private class GestureNavigationController(private val service: AccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val switchExecutor = Executors.newSingleThreadExecutor()
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val overlayViews = ArrayList<View>()
    private val navModeObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            scheduleRebuild()
        }
    }
    private val prefsListener: SharedPreferences.OnSharedPreferenceChangeListener
    private val rebuildRunnable = Runnable { if (active) rebuild() }
    private val lifecycleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_CONFIGURATION_CHANGED, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    GestureDiag.log(service, "broadcast ${intent.action}")
                    scheduleRebuild()
                }
            }
        }
    }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            if (active && !removingOverlays && v in overlayViews) {
                GestureDiag.log(service, "overlay detached unexpectedly")
                scheduleRebuild()
            }
        }
    }
    private val imeCheckRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!active) return
            refreshImeFromMetrics()
            if (imeChecksLeft > 0) {
                imeChecksLeft--
                handler.postDelayed(this, if (imeHeight > 0) 220L else 160L)
            }
        }
    }
    private val imeWatchRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!active || imeHeight <= 0) {
                imeWatchActive = false
                return
            }
            refreshImeFromMetrics()
            if (imeHeight > 0) handler.postDelayed(this, IME_WATCH_MS) else imeWatchActive = false
        }
    }

    private var settings = GestureNavigationSettings()
    private var active = false
    private var receiverRegistered = false
    private var removingOverlays = false
    private var imeChecksLeft = 0
    private var imeWatchActive = false
    private var replayingTap = false
    private var imeHeight = 0
    private var screenHeight = 0
    private var sideTop = 0
    private var sideNormalHeight = 0
    private var bottomStrip: View? = null
    private var bottomListener: BottomTouchListener? = null
    private var leftStrip: View? = null
    private var rightStrip: View? = null
    private var watcher: View? = null
    private var feedback: GestureFeedbackView? = null
    private var accentColor = 0xFF6750A4.toInt()

    init {
        prefsListener = GestureNavigationStore.registerListener(service) {
            handler.post {
                try {
                    settings = GestureNavigationStore.load(service)
                    if (active) rebuild()
                } catch (error: Throwable) {
                    GestureDiag.log(service, "prefs update failed", error)
                }
            }
        }
    }

    fun start() {
        active = true
        settings = GestureNavigationStore.load(service)
        observeAccentColor()
        GestureDiag.log(service, "start enabled=${settings.enabled} back=${settings.backEdges} bottom=${settings.bottomEdge}")
        service.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor("navigation_mode"), false, navModeObserver,
        )
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        receiverRegistered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                service.registerReceiver(lifecycleReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                service.registerReceiver(lifecycleReceiver, filter)
            }
            true
        }.getOrDefault(false)
        rebuild()
    }

    fun stop() {
        GestureDiag.log(service, "stop")
        active = false
        handler.removeCallbacksAndMessages(null)
        service.contentResolver.unregisterContentObserver(navModeObserver)
        if (receiverRegistered) runCatching { service.unregisterReceiver(lifecycleReceiver) }
        receiverRegistered = false
        GestureNavigationStore.unregisterListener(service, prefsListener)
        settingsScope.cancel()
        removeOverlays()
        switchExecutor.shutdownNow()
    }

    private fun observeAccentColor() {
        settingsScope.launch {
            try {
                LauncherDatabase.getInstance(service).settingsDao().observeSettings().collect { entity ->
                    val seed = launcherThemeSeed(
                        service.resources,
                        entity?.useDynamicColors ?: true,
                        entity?.themeColor ?: accentColor,
                    )
                    accentColor = seed
                    feedback?.setAccentColor(seed)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                GestureDiag.log(service, "accent color observe failed", error)
            }
        }
    }

    fun refresh() {
        scheduleRebuild()
    }

    private fun scheduleRebuild() {
        handler.removeCallbacks(rebuildRunnable)
        handler.postDelayed(rebuildRunnable, REBUILD_DEBOUNCE_MS)
    }

    private fun rebuild() {
        try {
            removeOverlays()
            if (!settings.enabled) {
                GestureDiag.log(service, "rebuild skipped: disabled")
                return
            }
            val size = screenSize()
            val screenWidth = size.x
            val screenHeight = size.y
            this.screenHeight = screenHeight
            val gestureMode = Settings.Secure.getString(service.contentResolver, "navigation_mode") == "2"
            val navHeight = if (gestureMode) 0 else navigationBarHeight()
            val bottomHeight = dp(20)
            val statusBar = resourceDimension("status_bar_height")
            sideTop = statusBar
            GestureDiag.log(service, "rebuild screen=${screenWidth}x$screenHeight nav=$navHeight mode=${if (gestureMode) 2 else Settings.Secure.getString(service.contentResolver, "navigation_mode")}")
            if (settings.backEdges || settings.bottomEdge) {
                val feedbackView = GestureFeedbackView(service, accentColor)
                feedback = feedbackView
                addOverlay(feedbackView, 0, 0, screenWidth, screenHeight, touchable = false)
            }
            if (settings.backEdges) {
                val edgeWidth = dp(18)
                val bottomLimit = screenHeight - navHeight - if (settings.bottomEdge) bottomHeight else 0
                val height = (bottomLimit - statusBar).coerceAtLeast(0)
                sideNormalHeight = height
                if (height > 0) {
                    val left = stripView(EdgeBackTouchListener(fromLeft = true))
                    val right = stripView(EdgeBackTouchListener(fromLeft = false))
                    leftStrip = left
                    rightStrip = right
                    addOverlay(left, 0, statusBar, edgeWidth, height)
                    addOverlay(right, screenWidth - edgeWidth, statusBar, edgeWidth, height)
                }
                installKeyboardWatcher()
                refreshImeFromMetrics()
            }
            if (settings.bottomEdge) {
                val top = (screenHeight - bottomHeight - navHeight).coerceAtLeast(0)
                val listener = BottomTouchListener()
                val strip = stripView(listener)
                bottomStrip = strip
                bottomListener = listener
                addOverlay(strip, 0, top, screenWidth, bottomHeight)
            }
            GestureDiag.log(service, "rebuild overlays=${overlayViews.size}")
        } catch (error: Throwable) {
            GestureDiag.log(service, "rebuild failed", error)
        }
    }

    private fun removeOverlays() {
        handler.removeCallbacks(imeCheckRunnable)
        stopImeWatch()
        imeChecksLeft = 0
        imeHeight = 0
        sideNormalHeight = 0
        replayingTap = false
        bottomListener?.cancel()
        bottomListener = null
        bottomStrip = null
        leftStrip = null
        rightStrip = null
        watcher = null
        feedback = null
        removingOverlays = true
        try {
            overlayViews.forEach { view -> runCatching { windowManager.removeViewImmediate(view) } }
            overlayViews.clear()
        } finally {
            removingOverlays = false
        }
    }

    private fun stripView(listener: View.OnTouchListener): View = View(service).apply {
        setBackgroundColor(Color.TRANSPARENT)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setOnTouchListener(listener)
    }

    private fun addOverlay(view: View, x: Int, y: Int, width: Int, height: Int, touchable: Boolean = true) {
        val flags = if (touchable) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        val params = WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            title = "GraceGesture"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        runCatching { windowManager.addView(view, params) }.onSuccess {
            overlayViews.add(view)
            view.addOnAttachStateChangeListener(attachListener)
        }.onFailure {
            GestureDiag.log(service, "addOverlay failed ${width}x$height at $x,$y", it)
        }
    }

    private fun installKeyboardWatcher() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val probe = object : View(service) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    refreshImeFromMetrics()
                    scheduleImeChecks()
                }
                return false
            }
        }
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 0f
        }
        if (runCatching { windowManager.addView(probe, params) }.isSuccess) {
            watcher = probe
            overlayViews.add(probe)
            probe.addOnAttachStateChangeListener(attachListener)
        }
    }

    private fun scheduleImeChecks() {
        handler.removeCallbacks(imeCheckRunnable)
        imeChecksLeft = if (imeHeight > 0) 2 else 4
        handler.postDelayed(imeCheckRunnable, 90L)
    }

    private fun refreshImeFromMetrics() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val height = runCatching {
            val insets = windowManager.currentWindowMetrics.windowInsets
            if (insets.isVisible(WindowInsets.Type.ime())) insets.getInsets(WindowInsets.Type.ime()).bottom else 0
        }.getOrDefault(0)
        applyImeHeight(height)
    }

    private fun applyImeHeight(height: Int) {
        if (height != imeHeight) {
            imeHeight = height
            val target = if (height > 0) {
                (screenHeight - height - sideTop).coerceAtLeast(1)
            } else {
                sideNormalHeight
            }
            for (strip in listOfNotNull(leftStrip, rightStrip)) {
                val params = strip.layoutParams as? WindowManager.LayoutParams ?: continue
                if (params.height == target) continue
                params.height = target
                runCatching { windowManager.updateViewLayout(strip, params) }
            }
        }
        if (height > 0) ensureImeWatch() else stopImeWatch()
    }

    private fun ensureImeWatch() {
        if (imeWatchActive) return
        imeWatchActive = true
        handler.removeCallbacks(imeWatchRunnable)
        handler.postDelayed(imeWatchRunnable, IME_WATCH_MS)
    }

    private fun stopImeWatch() {
        imeWatchActive = false
        handler.removeCallbacks(imeWatchRunnable)
    }

    private fun setStripsTouchable(touchable: Boolean) {
        for (strip in listOfNotNull(leftStrip, rightStrip, bottomStrip)) {
            val params = strip.layoutParams as? WindowManager.LayoutParams ?: continue
            val flags = if (touchable) {
                params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            if (flags == params.flags) continue
            params.flags = flags
            runCatching { windowManager.updateViewLayout(strip, params) }
        }
    }

    private fun replayTap(x: Float, y: Float) {
        if (replayingTap) return
        replayingTap = true
        GestureDiag.log(service, "replayTap $x,$y")
        setStripsTouchable(false)
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 0.5f, y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 12L))
            .build()
        var finished = false
        fun finish() {
            if (finished) return
            finished = true
            handler.post {
                replayingTap = false
                if (active) setStripsTouchable(true)
            }
        }
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) = finish()
            override fun onCancelled(gestureDescription: GestureDescription) {
                GestureDiag.log(service, "replayTap cancelled $x,$y")
                finish()
            }
        }
        val dispatched = runCatching {
            service.dispatchGesture(gesture, callback, handler)
        }.getOrElse {
            GestureDiag.log(service, "tap replay failed", it)
            false
        }
        if (!dispatched) {
            GestureDiag.log(service, "tap replay not dispatched")
            finish()
        } else handler.postDelayed({ finish() }, 160L)
    }

    private fun screenSize(): Point {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            return Point(bounds.width(), bounds.height())
        }
        @Suppress("DEPRECATION")
        val point = Point()
        windowManager.defaultDisplay.getRealSize(point)
        return point
    }

    private fun navigationBarHeight(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return runCatching {
                windowManager.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            }.getOrDefault(resourceDimension("navigation_bar_height"))
        }
        return resourceDimension("navigation_bar_height")
    }

    private fun resourceDimension(name: String): Int {
        val id = service.resources.getIdentifier(name, "dimen", "android")
        return if (id != 0) service.resources.getDimensionPixelSize(id) else 0
    }

    private fun dp(value: Int): Int =
        (value * service.resources.displayMetrics.density + 0.5f).toInt()

    private fun haptic(view: View) {
        if (settings.haptics) runCatching { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    }

    private fun perform(action: Int): Boolean {
        val result = runCatching { service.performGlobalAction(action) }.getOrDefault(false)
        GestureDiag.log(service, "performGlobalAction $action -> $result")
        if (settings.backEdges) scheduleImeChecks()
        return result
    }

    private fun switchToPreviousApp() {
        if (!GestureNavigationService.hasUsageAccess(service)) {
            GestureDiag.log(service, "app switch skipped: no usage access")
            return
        }
        switchExecutor.execute {
            val intent = GestureAppSwitcher.previousLaunchIntent(service) ?: return@execute
            handler.post {
                if (active) runCatching { service.startActivity(intent) }
                    .onFailure { GestureDiag.log(service, "app switch start failed", it) }
            }
        }
    }

    private inner class EdgeBackTouchListener(private val fromLeft: Boolean) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var triggered = false
        private var feedbackShown = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        triggered = false
                        feedbackShown = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val inward = if (fromLeft) event.rawX - downX else downX - event.rawX
                        val vertical = abs(event.rawY - downY)
                        if (!feedbackShown && inward > dp(4) && inward >= vertical * 0.5f) {
                            feedbackShown = true
                        }
                        if (feedbackShown) {
                            feedback?.showBack(fromLeft, event.rawY, inward.coerceAtLeast(0f))
                        }
                        if (!triggered && inward >= dp(36) && inward > vertical) {
                            triggered = true
                            haptic(view)
                            perform(AccessibilityService.GLOBAL_ACTION_BACK)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (feedbackShown) feedback?.finishBack(triggered)
                        if (!triggered) {
                            val dx = abs(event.rawX - downX)
                            val dy = abs(event.rawY - downY)
                            if (dx <= dp(8) && dy <= dp(8)) replayTap(event.rawX, event.rawY)
                        }
                        feedbackShown = false
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (feedbackShown) feedback?.finishBack(triggered)
                        feedbackShown = false
                        return true
                    }
                }
            } catch (error: Throwable) {
                GestureDiag.log(service, "edge touch failed", error)
                return true
            }
            return false
        }
    }

    private inner class BottomTouchListener : View.OnTouchListener {
        private val touchHandler = Handler(Looper.getMainLooper())
        private var downX = 0f
        private var downY = 0f
        private var holdAnchor = 0f
        private var holding = false
        private var consumed = false
        private var activeView: View? = null

        private val recentsRunnable = Runnable {
            try {
                val view = activeView ?: return@Runnable
                if (consumed) return@Runnable
                consumed = true
                holding = false
                haptic(view)
                feedback?.finishBottom(GestureFeedbackView.FINISH_RECENTS)
                perform(AccessibilityService.GLOBAL_ACTION_RECENTS)
            } catch (error: Throwable) {
                GestureDiag.log(service, "recents trigger failed", error)
            }
        }

        fun cancel() {
            touchHandler.removeCallbacks(recentsRunnable)
            holding = false
            activeView = null
        }

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        activeView = view
                        downX = event.rawX
                        downY = event.rawY
                        holdAnchor = 0f
                        holding = false
                        consumed = false
                        touchHandler.removeCallbacks(recentsRunnable)
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (consumed) return true
                        val dx = event.rawX - downX
                        val up = downY - event.rawY
                        val progress = (up / dp(120)).coerceIn(0f, 1f)
                        if (settings.appSwitching && abs(dx) >= dp(64) && abs(dx) > abs(up) * 1.5f) {
                            consumed = true
                            holding = false
                            touchHandler.removeCallbacks(recentsRunnable)
                            feedback?.finishBottom(GestureFeedbackView.FINISH_SWITCH, dx)
                            haptic(view)
                            switchToPreviousApp()
                            return true
                        }
                        if (up >= dp(48)) {
                            if (!holding || abs(up - holdAnchor) > dp(20)) {
                                holding = true
                                holdAnchor = up
                                touchHandler.removeCallbacks(recentsRunnable)
                                touchHandler.postDelayed(recentsRunnable, RECENTS_HOLD_MS)
                            }
                        } else if (holding) {
                            holding = false
                            touchHandler.removeCallbacks(recentsRunnable)
                        }
                        if (up > dp(4) || abs(dx) > dp(8)) {
                            feedback?.showBottom(progress)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        touchHandler.removeCallbacks(recentsRunnable)
                        if (!consumed) {
                            val dx = event.rawX - downX
                            val up = downY - event.rawY
                            if (up >= dp(48) && abs(up) > abs(dx)) {
                                haptic(view)
                                feedback?.finishBottom(GestureFeedbackView.FINISH_HOME)
                                perform(AccessibilityService.GLOBAL_ACTION_HOME)
                            } else if (settings.appSwitching && abs(dx) >= dp(64) && abs(dx) > abs(up) * 1.5f) {
                                haptic(view)
                                feedback?.finishBottom(GestureFeedbackView.FINISH_SWITCH, dx)
                                switchToPreviousApp()
                            } else if (abs(dx) <= dp(8) && abs(up) <= dp(8)) {
                                replayTap(event.rawX, event.rawY)
                            } else {
                                feedback?.finishBottom(GestureFeedbackView.FINISH_CANCEL)
                            }
                        }
                        holding = false
                        activeView = null
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        touchHandler.removeCallbacks(recentsRunnable)
                        feedback?.finishBottom(GestureFeedbackView.FINISH_CANCEL)
                        holding = false
                        activeView = null
                        return true
                    }
                }
            } catch (error: Throwable) {
                GestureDiag.log(service, "bottom touch failed", error)
                return true
            }
            return false
        }
    }

    private companion object {
        const val RECENTS_HOLD_MS = 80L
        const val REBUILD_DEBOUNCE_MS = 80L
        const val IME_WATCH_MS = 160L
    }
}

private class GestureFeedbackView(context: Context, accentColor: Int) : View(context) {
    companion object {
        const val FINISH_CANCEL = 0
        const val FINISH_HOME = 1
        const val FINISH_RECENTS = 2
        const val FINISH_SWITCH = 3

        private const val TONGUE_MAX_H = 42f
        private const val TONGUE_NECK_HALF = 11f
        private const val TONGUE_DETACH_NARROW = 0.82f
        private const val ARCH_FLAT = 30f
        private const val TONGUE_RETRACT_MS = 224L
        private const val TONGUE_NECK_FALL_MS = 130L
        private const val DROP_RADIUS = 11f
        private const val DROP_RISE_UNITS = 70f
        private const val DROP_RISE_MS = 336L
        private const val DROP_SHRINK_DELAY_MS = 84L
        private const val DROP_SHRINK_MS = 196L
        private const val STEAM_RADIUS = 7f
        private const val STEAM_DELAY_MS = 140L
        private const val STEAM_MS = 364L
        private const val HOME_DROP_UP_UNITS = 36f
        private const val HOME_DROP_UP_MS = 196L
        private const val HOME_DROP_FALL_UNITS = 64f
        private const val HOME_DROP_FALL_MS = 364L

        // HyperOS 3 back gesture (MiuiHome GestureBackArrowView): the wave bitmap is
        // 77 x 787 px and the chevron 18 x 36 px, drawn at raw pixel size (no density
        // scaling). Width is driven by BackGestureUtils.convertOffset (friction curve).
        private const val BACK_BITMAP_W = 77f
        private const val BACK_BITMAP_H = 787f
        private const val BACK_ARROW_W = 18f
        private const val BACK_ARROW_H = 36f
        private const val BACK_ARROW_MAX_ALPHA = 230
        private const val BACK_READY_PX = 180f
        private const val BACK_ARROW_IN_MS = 100L
        private const val BACK_ARROW_OUT_MS = 50L
        private const val BACK_RETRACT_MS = 100L
        private const val BACK_WAVE_SEGMENTS = 40
        private const val DROP_SEGMENTS = 36
    }

    private val waterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF000000.toInt() or (accentColor and 0x00FFFFFF)
    }

    fun setAccentColor(argb: Int) {
        val color = 0xFF000000.toInt() or (argb and 0x00FFFFFF)
        if (waterPaint.color == color) return
        waterPaint.color = color
        if (visibility == VISIBLE) invalidate()
    }
    private val backArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 5.6f
        color = Color.WHITE
        alpha = 0
    }
    private val path = Path()
    private val interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val backEase = DecelerateInterpolator(1.5f)
    private val backFinishEase = DecelerateInterpolator()
    private val steamDx = floatArrayOf(-42f, -14f, 16f, 44f)
    private val steamDy = floatArrayOf(-40f, -70f, -52f, -64f)

    private var ticking = false
    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!advance()) {
                ticking = false
                return
            }
            postOnAnimation(this)
        }
    }

    private var backActive = false
    private var backFromLeft = true
    private var backCenterY = 0f
    private var backOffsetPx = 0f
    private var backRetractStart = -1L
    private var backRetractFrom = 0f
    private var backArrowAlpha = 0f
    private var backArrowAnimStart = -1L
    private var backArrowAnimFrom = 0f
    private var backArrowAnimTo = 0f
    private var backArrowAnimDuration = BACK_ARROW_IN_MS
    private var backArrowWant = false
    private var backArrowNeedDraw = false

    private var bottomActive = false
    private var bottomProgress = 0f
    private var bottomFinishKind = FINISH_CANCEL
    private var bottomFinishStart = -1L
    private var bottomStartH = 0f

    init {
        setBackgroundColor(Color.TRANSPARENT)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    private fun fosi(f: Float): Float = interpolator.getInterpolation(f.coerceIn(0f, 1f))

    private fun ensureTick() {
        if (ticking) return
        ticking = true
        postOnAnimation(frameRunnable)
    }

    private fun reveal() {
        if (visibility != VISIBLE) visibility = VISIBLE
        invalidate()
    }

    private fun hideImmediate() {
        backActive = false
        bottomActive = false
        backRetractStart = -1L
        bottomFinishStart = -1L
        backArrowAnimStart = -1L
        backArrowAlpha = 0f
        backArrowWant = false
        backArrowNeedDraw = false
        removeCallbacks(frameRunnable)
        ticking = false
        if (visibility != INVISIBLE) visibility = INVISIBLE
        invalidate()
    }

    private fun advance(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (backActive && backRetractStart >= 0 && now - backRetractStart >= BACK_RETRACT_MS) {
            backActive = false
            backRetractStart = -1L
        }
        if (backArrowAnimStart >= 0) {
            val f = (now - backArrowAnimStart).toFloat() / backArrowAnimDuration
            if (f >= 1f) {
                backArrowAlpha = backArrowAnimTo
                backArrowAnimStart = -1L
                if (backArrowAnimTo == 0f) backArrowNeedDraw = false
            } else {
                backArrowAlpha = backArrowAnimFrom +
                    (backArrowAnimTo - backArrowAnimFrom) * backEase.getInterpolation(f)
            }
        }
        if (bottomActive && bottomFinishStart >= 0) {
            if (now - bottomFinishStart >= finishDuration(bottomFinishKind)) {
                bottomActive = false
                bottomFinishStart = -1L
            }
        }
        val animating = (backActive && backRetractStart >= 0) ||
            (bottomActive && bottomFinishStart >= 0) || backArrowAnimStart >= 0
        if (!animating) {
            if (!backActive && !bottomActive && visibility != INVISIBLE) {
                visibility = INVISIBLE
            }
            invalidate()
            return false
        }
        invalidate()
        return true
    }

    private fun finishDuration(kind: Int): Long = when (kind) {
        FINISH_CANCEL -> TONGUE_RETRACT_MS
        FINISH_HOME -> HOME_DROP_UP_MS + HOME_DROP_FALL_MS
        else -> STEAM_DELAY_MS + STEAM_MS
    }

    private fun tongueHeight(progress: Float): Float = TONGUE_MAX_H * progress

    // BackGestureUtils.afterFrictionValue / laterFriction / convertOffset (MiuiHome).
    private fun afterFriction(value: Float, range: Float): Float {
        if (value <= 0f) return 0f
        val x = (value / range).coerceAtMost(1f)
        val x2 = x * x
        return (((x2 * x) / 3f - x2) + x) * range
    }

    private fun friction(offsetPx: Float): Float {
        if (offsetPx <= 0f) return 0f
        val f = offsetPx / 360f
        val threshold = 0.8f
        return if (f < threshold) f else threshold + afterFriction(f - threshold, 2f) * 0.5f
    }

    private fun backWaveScale(now: Long): Float {
        if (!backActive) return 0f
        if (backRetractStart >= 0) {
            val f = ((now - backRetractStart).toFloat() / BACK_RETRACT_MS).coerceIn(0f, 1f)
            return backRetractFrom * (1f - backFinishEase.getInterpolation(f))
        }
        return friction(backOffsetPx)
    }

    private fun animateBackArrow(want: Boolean) {
        if (want == backArrowWant) return
        backArrowWant = want
        if (want) backArrowNeedDraw = true
        backArrowAnimStart = SystemClock.uptimeMillis()
        backArrowAnimFrom = backArrowAlpha
        backArrowAnimTo = if (want) BACK_ARROW_MAX_ALPHA.toFloat() else 0f
        backArrowAnimDuration = if (want) BACK_ARROW_IN_MS else BACK_ARROW_OUT_MS
        ensureTick()
    }

    fun showBack(fromLeft: Boolean, y: Float, offsetPx: Float) {
        backActive = true
        backFromLeft = fromLeft
        // HyperOS GestureBackArrowView.setStartLocation: startY = touchY - 20 px.
        backCenterY = y - 20f
        backOffsetPx = offsetPx.coerceAtLeast(0f)
        if (backRetractStart >= 0) {
            // Re-touching during the finish animation cancels it (HyperOS cancelFinishAnim).
            backRetractStart = -1L
        }
        animateBackArrow(backOffsetPx > BACK_READY_PX)
        reveal()
    }

    fun finishBack(triggered: Boolean) {
        if (!backActive) return
        val now = SystemClock.uptimeMillis()
        if (backRetractStart < 0) {
            backRetractFrom = friction(backOffsetPx)
            backRetractStart = now
        }
        // HyperOS drops the chevron the moment the swipe ends.
        backArrowWant = false
        backArrowNeedDraw = false
        backArrowAlpha = 0f
        backArrowAnimStart = -1L
        ensureTick()
    }

    fun showBottom(progress: Float) {
        if (!bottomActive || bottomFinishStart >= 0) {
            bottomActive = true
            bottomFinishStart = -1L
            bottomFinishKind = FINISH_CANCEL
        }
        bottomProgress = progress.coerceIn(0f, 1f)
        reveal()
    }

    fun finishBottom(kind: Int, direction: Float = 0f) {
        if (kind == FINISH_SWITCH) {
            hideImmediate()
            return
        }
        if (!bottomActive || bottomFinishStart >= 0) return
        bottomFinishKind = kind
        bottomFinishStart = SystemClock.uptimeMillis()
        bottomStartH = tongueHeight(bottomProgress)
        ensureTick()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(frameRunnable)
        ticking = false
    }

    override fun onDraw(canvas: Canvas) {
        try {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val s = kotlin.math.min(w, h) / 300f
            val now = SystemClock.uptimeMillis()
            if (backActive) drawBack(canvas, w, now)
            if (bottomActive) drawBottom(canvas, w, h, s, now)
        } catch (error: Throwable) {
            Log.w(TAG, "feedback draw failed", error)
        }
    }

    private fun drawBack(canvas: Canvas, w: Float, now: Long) {
        val scale = backWaveScale(now)
        val waveW = BACK_BITMAP_W * scale
        val waveH = BACK_BITMAP_H
        if (waveW > 0.5f) {
            val dir = if (backFromLeft) 1f else -1f
            val edgeX = if (backFromLeft) 0f else w
            val topY = backCenterY - waveH / 2f
            path.reset()
            path.moveTo(edgeX, topY)
            for (i in 0..BACK_WAVE_SEGMENTS) {
                val t = i.toFloat() / BACK_WAVE_SEGMENTS
                val profile = sin(Math.PI * t).toFloat().pow(3.5f).coerceAtLeast(0f)
                path.lineTo(edgeX + dir * waveW * profile, topY + waveH * t)
            }
            path.lineTo(edgeX, topY + waveH)
            path.close()
            canvas.drawPath(path, waterPaint)
        }
        if (backArrowNeedDraw && backRetractStart < 0 && scale > 0.1f) {
            val dir = if (backFromLeft) 1f else -1f
            val cx = (if (backFromLeft) 0f else w) + dir * waveW / 2f
            val cy = backCenterY
            val left = cx - BACK_ARROW_W / 2f
            val top = cy - BACK_ARROW_H / 2f
            val outerX = if (backFromLeft) left + BACK_ARROW_W * 0.80f else left + BACK_ARROW_W * 0.20f
            val tipX = if (backFromLeft) left + BACK_ARROW_W * 0.19f else left + BACK_ARROW_W * 0.81f
            backArrowPaint.alpha = backArrowAlpha.toInt().coerceIn(0, 255)
            path.reset()
            path.moveTo(outerX, top + BACK_ARROW_H * 0.04f)
            path.lineTo(tipX, cy)
            path.lineTo(outerX, top + BACK_ARROW_H * 0.96f)
            canvas.drawPath(path, backArrowPaint)
        }
    }

    private fun drawBottom(canvas: Canvas, w: Float, h: Float, s: Float, now: Long) {
        val ty = h - 600f * s
        val left = (w - 300f * s) / 2f
        canvas.save()
        canvas.translate(left, ty)
        canvas.scale(s, s)
        if (bottomActive) {
            val finishing = bottomFinishStart >= 0
            val elapsed = if (finishing) now - bottomFinishStart else 0L
            val startH = if (finishing) bottomStartH else tongueHeight(bottomProgress)
            val detached = finishing && bottomFinishKind != FINISH_CANCEL &&
                bottomFinishKind != FINISH_SWITCH
            val bodyF = if (finishing) {
                (elapsed.toFloat() / TONGUE_RETRACT_MS).coerceIn(0f, 1f)
            } else {
                0f
            }
            val neckF = if (detached) {
                (elapsed.toFloat() / TONGUE_NECK_FALL_MS).coerceIn(0f, 1f)
            } else {
                0f
            }
            val bodyH = startH * (1f - fosi(bodyF))
            val neckH = if (detached) startH * (1f - fosi(neckF)) else bodyH
            val morph = if (detached) smoothstep(neckF) else 0f
            drawTongue(canvas, bodyH, neckH, morph)
            when {
                finishing && bottomFinishKind == FINISH_RECENTS -> drawDropAndSteam(canvas, startH, elapsed)
                finishing && bottomFinishKind == FINISH_HOME -> drawDropFall(canvas, startH, elapsed)
            }
        }
        canvas.restore()
    }

    private fun smoothstep(x: Float): Float {
        val c = x.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    private fun drawTongue(canvas: Canvas, bodyH: Float, neckH: Float, morph: Float) {
        if (bodyH <= 0.05f) return
        // One continuous outline for connected and detached states. `morph` runs
        // 0 -> 1 only after the drop detaches, blending the crest height, the neck
        // width and the control points so nothing pops at the detach instant:
        //   q=0: connected tongue (w = 11, cap = 0.348*h, vertical neck shoulder)
        //   q=1: smooth hump (w = 0, horizontal apex tangent at the body height)
        val q = morph.coerceIn(0f, 1f)
        val topH = bodyH * q + neckH * (1f - q)
        if (topH <= 0.05f) return
        val top = 600f - topH
        val w = TONGUE_NECK_HALF * (1f - q)
        val shoulderDrop = 0.70f * bodyH * (1f - q)
        val c2y = top + shoulderDrop
        val c2Shift = ARCH_FLAT * q
        val c1y = 600f - 0.05f * bodyH
        val capH = 0.348f * topH * (1f - q) + 1.333f * w * q
        val jl = 150f - w
        val jr = 150f + w
        path.reset()
        path.moveTo(40f, 610f)
        path.lineTo(40f, 600f)
        path.cubicTo(111.5f, c1y, jl - c2Shift, c2y, jl, top)
        path.cubicTo(jl, top - capH, jr, top - capH, jr, top)
        path.cubicTo(jr + c2Shift, c2y, 188.5f, c1y, 260f, 600f)
        path.lineTo(260f, 610f)
        path.close()
        canvas.drawPath(path, waterPaint)
    }

    private fun drawDropFall(canvas: Canvas, startH: Float, elapsed: Long) {
        val dropY = 600f - startH
        val rising = elapsed < HOME_DROP_UP_MS
        val upF = (elapsed.toFloat() / HOME_DROP_UP_MS).coerceIn(0f, 1f)
        // decelerate_quad: Interpolator(1) -> (1 - f)^2 maps 0..1 progress
        val a = if (rising) 1f - upF else 0f
        val b = if (rising) 0f else ((elapsed - HOME_DROP_UP_MS).toFloat() / HOME_DROP_FALL_MS).coerceIn(0f, 1f)
        val offset = -HOME_DROP_UP_UNITS * (1f - a * a) +
            (HOME_DROP_UP_UNITS + HOME_DROP_FALL_UNITS) * b * b
        // Reference TetesanJatuh.kt timeline in 2.8 s cycle units.
        val d = if (rising) upF * 0.07f else 0.07f + b * 0.17f
        val ekor = if (rising) 1.5f * a else 0.4f + 1.1f * b
        drawTornDrop(canvas, 150f, dropY + offset, d, rising, ekor)
    }

    private fun drawTornDrop(canvas: Canvas, cx: Float, cy: Float, d: Float, rising: Boolean, ekor: Float) {
        val r = DROP_RADIUS
        val arah = if (rising) 1f else -1f
        val wobble = sin(d * 120f)
        path.reset()
        for (i in 0 until DROP_SEGMENTS) {
            val s = i / DROP_SEGMENTS.toFloat() * 6.2831855f
            val goyang = 0.10f * wobble * cos(2f * s) +
                0.05f * sin(d * 180f + 1f) * cos(3f * s + d * 40f)
            val tarik = 0.45f * ekor * max(0f, arah * sin(s)).pow(6)
            val x = cx + (r * (1f + goyang) * cos(s)).coerceIn(-r, r) + tarik * 0.8f * wobble
            val y = cy + r * (1f + goyang + tarik) * sin(s)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        canvas.drawPath(path, waterPaint)
        // One small fragment sheds off the tail.
        val t = (d - 0.02f) / 0.07f
        if (t > 0f && t < 1f) {
            canvas.drawCircle(cx - 4f * t, cy + arah * (r + 4f + 8f * t), 2.5f * (1f - t), waterPaint)
        }
    }

    private fun drawDropAndSteam(canvas: Canvas, startH: Float, elapsed: Long) {
        val dropY = 600f - startH
        val rise = fosi((elapsed.toFloat() / DROP_RISE_MS).coerceIn(0f, 1f)) * DROP_RISE_UNITS
        val shrinkT = ((elapsed - DROP_SHRINK_DELAY_MS).toFloat() / DROP_SHRINK_MS).coerceIn(0f, 1f)
        val dropScale = 1f - fosi(shrinkT)
        if (dropScale > 0.004f) {
            canvas.drawCircle(150f, dropY - rise, DROP_RADIUS * dropScale, waterPaint)
        }
        if (elapsed >= STEAM_DELAY_MS) {
            val u = fosi(((elapsed - STEAM_DELAY_MS).toFloat() / STEAM_MS).coerceIn(0f, 1f))
            val alpha = (1f - u).coerceIn(0f, 1f)
            if (alpha > 0.004f) {
                waterPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
                val r = STEAM_RADIUS * (1f - 0.8f * u)
                val baseY = dropY - DROP_RISE_UNITS
                for (i in 0 until 4) {
                    canvas.drawCircle(150f + steamDx[i] * u, baseY + steamDy[i] * u, r, waterPaint)
                }
                waterPaint.alpha = 255
            }
        }
    }
}

private object GestureAppSwitcher {
    private const val WINDOW_MS = 6 * 60 * 60 * 1000L

    fun previousLaunchIntent(context: Context): Intent? {
        if (!GestureNavigationService.hasUsageAccess(context)) return null
        val usage = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val events = runCatching { usage.queryEvents(now - WINDOW_MS, now) }.getOrNull() ?: return null
        val event = UsageEvents.Event()
        val resumed = ArrayList<String>()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != UsageEvents.Event.ACTIVITY_RESUMED) continue
            val pkg = event.packageName ?: continue
            if (pkg != last) {
                last = pkg
                resumed.add(pkg)
            }
        }
        val current = last ?: return null
        val packageManager = context.packageManager
        for (index in resumed.size - 2 downTo 0) {
            val pkg = resumed[index]
            if (pkg == current || pkg == context.packageName) continue
            val launch = packageManager.getLaunchIntentForPackage(pkg) ?: continue
            return launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        return null
    }
}
