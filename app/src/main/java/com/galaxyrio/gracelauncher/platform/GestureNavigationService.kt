package com.galaxyrio.gracelauncher.platform

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import com.galaxyrio.gracelauncher.data.GestureNavigationSettings
import com.galaxyrio.gracelauncher.data.GestureNavigationStore
import java.util.concurrent.Executors
import kotlin.math.abs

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
        removeOverlays()
        switchExecutor.shutdownNow()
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
                val feedbackView = GestureFeedbackView(service)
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
                        if (!triggered) {
                            val inward = if (fromLeft) event.rawX - downX else downX - event.rawX
                            val vertical = abs(event.rawY - downY)
                            if (inward > dp(4) && inward >= vertical * 0.5f) {
                                feedbackShown = true
                                feedback?.showBack(fromLeft, event.rawY, (inward / dp(36)).coerceIn(0f, 1f))
                            }
                            if (inward >= dp(36) && inward > vertical) {
                                triggered = true
                                haptic(view)
                                feedback?.finishBack(true)
                                perform(AccessibilityService.GLOBAL_ACTION_BACK)
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!triggered) {
                            if (feedbackShown) feedback?.finishBack(false)
                            val dx = abs(event.rawX - downX)
                            val dy = abs(event.rawY - downY)
                            if (dx <= dp(8) && dy <= dp(8)) replayTap(event.rawX, event.rawY)
                        }
                        feedbackShown = false
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (!triggered && feedbackShown) feedback?.finishBack(false)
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
                            feedback?.showBottom(progress, dx, false)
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
                            feedback?.showBottom(progress, dx, holding)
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

private class GestureFeedbackView(context: Context) : View(context) {
    companion object {
        const val FINISH_CANCEL = 0
        const val FINISH_HOME = 1
        const val FINISH_RECENTS = 2
        const val FINISH_SWITCH = 3
    }

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(215, 244, 244, 244)
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(48, 0, 0, 0)
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(2.4f)
        color = Color.argb(255, 28, 28, 28)
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
        color = Color.argb(160, 244, 244, 244)
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(150, 255, 255, 255)
    }
    private val path = Path()
    private val rect = RectF()
    private val rippleRect = RectF()
    private val bodyPath = Path()

    private var animator: ValueAnimator? = null
    private var alphaFactor = 1f
    private var scale = 1f
    private var shiftX = 0f

    private var backActive = false
    private var backFromLeft = true
    private var backY = 0f
    private var backProgress = 0f

    private var bottomActive = false
    private var bottomProgress = 0f
    private var bottomDx = 0f
    private var bottomHolding = false
    private var bottomFinishing = false
    private var bottomFinishKind = FINISH_CANCEL
    private var bottomFinishDir = 1f
    private var bottomAnimT = 0f

    init {
        setBackgroundColor(Color.TRANSPARENT)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    private fun cancelAnimator() {
        animator?.cancel()
        animator = null
    }

    private fun animateOut(duration: Long, endScale: Float, endShiftX: Float, onEnd: () -> Unit) {
        cancelAnimator()
        val fromAlpha = alphaFactor
        val fromScale = scale
        val fromShift = shiftX
        var cancelled = false
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                val t = animation.animatedValue as Float
                alphaFactor = fromAlpha * (1f - t)
                scale = fromScale + (endScale - fromScale) * t
                shiftX = fromShift + (endShiftX - fromShift) * t
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    animator = null
                    alphaFactor = 1f
                    scale = 1f
                    shiftX = 0f
                    onEnd()
                    if (!backActive && !bottomActive) visibility = INVISIBLE
                    invalidate()
                }
            })
        }
        animator = anim
        anim.start()
    }

    fun showBack(fromLeft: Boolean, y: Float, progress: Float) {
        cancelAnimator()
        backActive = true
        backFromLeft = fromLeft
        backY = y
        backProgress = progress.coerceIn(0f, 1f)
        alphaFactor = 1f
        scale = 1f
        shiftX = 0f
        if (visibility != VISIBLE) visibility = VISIBLE
        invalidate()
    }

    fun finishBack(triggered: Boolean) {
        if (!backActive) return
        val shift = if (triggered) dp(16f) * if (backFromLeft) 1f else -1f else 0f
        animateOut(if (triggered) 170L else 120L, if (triggered) 1.22f else 0.85f, shift) {
            backActive = false
        }
    }

    fun showBottom(progress: Float, dx: Float, holding: Boolean) {
        cancelAnimator()
        bottomActive = true
        bottomFinishing = false
        bottomAnimT = 0f
        bottomProgress = progress.coerceIn(0f, 1f)
        bottomDx = dx
        bottomHolding = holding
        alphaFactor = 1f
        scale = 1f
        shiftX = 0f
        if (visibility != VISIBLE) visibility = VISIBLE
        invalidate()
    }

    fun finishBottom(kind: Int, direction: Float = 0f) {
        if (!bottomActive) return
        cancelAnimator()
        bottomFinishing = true
        bottomFinishKind = kind
        bottomFinishDir = if (direction >= 0f) 1f else -1f
        bottomAnimT = 0f
        val duration = when (kind) {
            FINISH_RECENTS -> 190L
            FINISH_SWITCH -> 150L
            FINISH_CANCEL -> 120L
            else -> 150L
        }
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                bottomAnimT = animation.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    animator = null
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    bottomActive = false
                    bottomFinishing = false
                    bottomAnimT = 0f
                    bottomHolding = false
                    if (!backActive) visibility = INVISIBLE
                    invalidate()
                }
            })
        }
        animator = anim
        anim.start()
    }

    override fun onDraw(canvas: Canvas) {
        try {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            if (backActive) drawBack(canvas, w, h)
            if (bottomActive) drawBottom(canvas, w, h)
        } catch (error: Throwable) {
            Log.w(TAG, "feedback draw failed", error)
        }
    }

    private fun drawBack(canvas: Canvas, w: Float, h: Float) {
        fillPaint.alpha = (215 * alphaFactor).toInt().coerceIn(0, 255)
        outlinePaint.alpha = (48 * alphaFactor).toInt().coerceIn(0, 255)
        arrowPaint.alpha = (255 * alphaFactor).toInt().coerceIn(0, 255)
        val margin = dp(20f)
        val travel = dp(44f)
        val baseX = if (backFromLeft) {
            margin + dp(8f) + backProgress * travel
        } else {
            w - margin - dp(8f) - backProgress * travel
        }
        val cx = baseX + shiftX
        val cy = backY.coerceIn(dp(56f), (h - dp(88f)).coerceAtLeast(dp(56f)))
        val radius = dp(21f) * scale
        canvas.drawCircle(cx, cy, radius, fillPaint)
        canvas.drawCircle(cx, cy, radius, outlinePaint)
        val arrowW = dp(9f) * scale
        val arrowH = dp(7.5f) * scale
        val dir = if (backFromLeft) 1f else -1f
        path.reset()
        path.moveTo(cx - dir * arrowW * 0.45f, cy - arrowH)
        path.lineTo(cx + dir * arrowW * 0.45f, cy)
        path.lineTo(cx - dir * arrowW * 0.45f, cy + arrowH)
        canvas.drawPath(path, arrowPaint)
    }

    private fun drawBottom(canvas: Canvas, w: Float, h: Float) {
        val cx = (w / 2f + bottomDx * 0.18f).coerceIn(dp(40f), (w - dp(40f)).coerceAtLeast(dp(40f)))
        val surfaceY = h - dp(4f)
        val progress = bottomProgress
        var dropScale = 1f
        var neckScale = 1f
        var extraLift = 0f
        var alpha = 1f
        var rippleT = -1f
        var rippleShift = 0f
        var rippleAlpha = 0f

        if (bottomFinishing) {
            val t = bottomAnimT.coerceIn(0f, 1f)
            when (bottomFinishKind) {
                FINISH_RECENTS -> {
                    extraLift = dp(42f) * t
                    dropScale = 1f + 0.24f * t
                    neckScale = (1f - t / 0.22f).coerceAtLeast(0f)
                    alpha = 1f - t
                    rippleT = t
                    rippleAlpha = (1f - t) * 0.85f
                }
                FINISH_SWITCH -> {
                    dropScale = (1f - t * 2.2f).coerceAtLeast(0f)
                    neckScale = (1f - t * 2.2f).coerceAtLeast(0f)
                    alpha = (1f - t * 1.5f).coerceAtLeast(0f)
                    rippleT = t
                    rippleShift = bottomFinishDir * dp(44f) * t
                    rippleAlpha = (1f - t) * 0.8f
                }
                FINISH_CANCEL -> {
                    dropScale = (1f - t).coerceAtLeast(0f)
                    neckScale = (1f - t).coerceAtLeast(0f)
                    alpha = 1f - t
                }
                else -> {
                    dropScale = (1f - t).coerceAtLeast(0f)
                    neckScale = (1f - t * 1.3f).coerceAtLeast(0f)
                    alpha = 1f - t * 0.9f
                    rippleT = t
                    rippleAlpha = (1f - t) * 0.6f
                }
            }
        }
        alpha *= alphaFactor
        if (alpha <= 0f) return

        val puddleRx = dp(24f) * (0.6f + 0.4f * progress)
        val puddleRy = dp(5f) * (0.75f + 0.25f * progress)
        val dropR = dp(10.5f) * (0.5f + 0.5f * progress) * dropScale
        val lift = dp(4f) + progress * dp(46f) + extraLift
        val wobble = kotlin.math.sin(progress * 7.5f + bottomDx * 0.05f) * dp(1.4f) * progress
        val dropCx = cx + wobble
        val dropCy = surfaceY - lift
        val neckHalfTop = (dropR * 0.52f * (1f - 0.6f * progress) *
            (if (bottomHolding && !bottomFinishing) 0.65f else 1f) * neckScale).coerceAtLeast(0f)
        val neckHalfBase = puddleRx * 0.34f

        if (rippleT >= 0f) {
            ripplePaint.alpha = (rippleAlpha * alphaFactor * 255f).toInt().coerceIn(0, 255)
            val rx = dp(24f) * (1f + 1.5f * rippleT)
            val ry = dp(5f) * (1f + 1.1f * rippleT)
            val rcx = cx + rippleShift
            rippleRect.set(rcx - rx, surfaceY - ry, rcx + rx, surfaceY + ry)
            canvas.drawOval(rippleRect, ripplePaint)
        }

        fillPaint.alpha = ((if (bottomHolding) 235 else 205) * alpha).toInt().coerceIn(0, 255)
        outlinePaint.alpha = (48 * alpha).toInt().coerceIn(0, 255)
        highlightPaint.alpha = (150 * alpha).toInt().coerceIn(0, 255)

        bodyPath.reset()
        rect.set(cx - puddleRx, surfaceY - puddleRy, cx + puddleRx, surfaceY + puddleRy)
        bodyPath.addOval(rect, Path.Direction.CW)
        if (dropR > 0.5f) {
            val topY = dropCy + dropR * 0.45f
            if (neckHalfTop > 0.01f) {
                path.reset()
                val midY = (topY + surfaceY) / 2f
                val waist = neckHalfBase * 0.55f
                path.moveTo(dropCx - neckHalfTop, topY)
                path.lineTo(dropCx + neckHalfTop, topY)
                path.quadTo(dropCx + waist, midY, cx + neckHalfBase, surfaceY)
                path.lineTo(cx - neckHalfBase, surfaceY)
                path.quadTo(dropCx - waist, midY, dropCx - neckHalfTop, topY)
                path.close()
                bodyPath.addPath(path)
            }
            rect.set(dropCx - dropR, dropCy - dropR, dropCx + dropR, dropCy + dropR)
            bodyPath.addOval(rect, Path.Direction.CW)
        }
        // Default winding fill unions overlapping sub-paths in one draw call; no stroke
        // so no internal seams appear where the neck joins the puddle or the drop.
        canvas.drawPath(bodyPath, fillPaint)

        if (dropR > dp(2f)) {
            val hlR = dropR * 0.34f
            val hlCx = dropCx - dropR * 0.28f
            val hlCy = dropCy - dropR * 0.32f
            rect.set(hlCx - hlR, hlCy - hlR * 0.7f, hlCx + hlR, hlCy + hlR * 0.7f)
            canvas.drawOval(rect, highlightPaint)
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
