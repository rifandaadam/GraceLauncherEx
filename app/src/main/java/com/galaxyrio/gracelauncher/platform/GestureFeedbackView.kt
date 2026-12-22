package com.galaxyrio.gracelauncher.platform

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.provider.Settings
import android.util.Log
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Flat water feedback for edge gestures (see docs/tetesan-air.html).
 *
 * The bottom edge is a flat water surface; dragging pulls a column with a wide base, a thin
 * neck and a round head. Holding detaches the head into a drop that flies up, shrinks and
 * evaporates into small vapour particles. Back borrows the same language sideways from the
 * left/right edge, without ever detaching.
 */
internal class GestureFeedbackView(context: Context) : View(context) {
    companion object {
        const val FINISH_CANCEL = 0
        const val FINISH_HOME = 1
        const val FINISH_RECENTS = 2
        const val FINISH_SWITCH = 3
        private const val TAG = "GraceGesture"
        private const val VAPOR_COUNT = 7
    }

    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(215, 244, 244, 244)
    }
    private val path = Path()

    private var animator: ValueAnimator? = null
    private var animT = 0f

    // back (left/right edge)
    private var backActive = false
    private var backFromLeft = true
    private var backY = 0f
    private var backInward = 0f
    private var backTriggered = false

    // bottom
    private var bottomActive = false
    private var bottomUp = 0f
    private var bottomDx = 0f
    private var bottomDownX = 0f
    private var bottomHolding = false
    private var bottomFinishing = false
    private var bottomFinishKind = FINISH_CANCEL
    private var finishUp = 0f
    private var finishDx = 0f
    private var finishDownX = 0f

    init {
        setBackgroundColor(Color.TRANSPARENT)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    private fun dp(value: Float) = value * density

    private fun clamp01(value: Float) = value.coerceIn(0f, 1f)

    private fun smoothstep(value: Float): Float {
        val x = clamp01(value)
        return x * x * (3f - 2f * x)
    }

    private fun reducedMotion(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    private fun cancelAnimator() {
        animator?.cancel()
        animator = null
    }

    private fun startFinish(duration: Long, onEnd: () -> Unit) {
        cancelAnimator()
        if (reducedMotion()) {
            onEnd()
            if (!backActive && !bottomActive) visibility = INVISIBLE
            invalidate()
            return
        }
        animT = 0f
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            addUpdateListener { animation ->
                animT = animation.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    if (animator === animation) animator = null
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    animT = 0f
                    onEnd()
                    if (!backActive && !bottomActive) visibility = INVISIBLE
                    invalidate()
                }
            })
        }
        animator = anim
        anim.start()
    }

    // ---- back ----

    fun showBack(fromLeft: Boolean, y: Float, inwardPx: Float) {
        cancelAnimator()
        backActive = true
        backFromLeft = fromLeft
        backY = y
        backInward = inwardPx.coerceAtLeast(0f)
        backTriggered = false
        if (visibility != VISIBLE) visibility = VISIBLE
        invalidate()
    }

    fun finishBack(triggered: Boolean) {
        if (!backActive) return
        backTriggered = true
        startFinish(if (triggered) 150L else 130L) { backActive = false }
    }

    // ---- bottom ----

    fun showBottom(upPx: Float, dx: Float, downX: Float, holding: Boolean) {
        cancelAnimator()
        bottomActive = true
        bottomFinishing = false
        bottomUp = upPx.coerceAtLeast(0f)
        bottomDx = dx
        bottomDownX = downX
        bottomHolding = holding
        if (visibility != VISIBLE) visibility = VISIBLE
        invalidate()
    }

    fun finishBottom(kind: Int, direction: Float = 0f) {
        if (!bottomActive) return
        cancelAnimator()
        bottomFinishing = true
        bottomFinishKind = kind
        finishUp = bottomUp
        finishDx = if (kind == FINISH_SWITCH) direction else bottomDx
        finishDownX = bottomDownX
        val duration = when (kind) {
            FINISH_RECENTS -> 420L
            FINISH_SWITCH -> 220L
            FINISH_HOME -> 220L
            else -> 160L
        }
        startFinish(duration) {
            bottomActive = false
            bottomFinishing = false
            bottomHolding = false
            bottomUp = 0f
            bottomDx = 0f
        }
    }

    override fun onDraw(canvas: Canvas) {
        try {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val u = min(w / 600f, density)
            if (bottomActive) drawBottom(canvas, w, h, u)
            if (backActive) drawBack(canvas, w, h, u)
        } catch (error: Throwable) {
            Log.w(TAG, "feedback draw failed", error)
        }
    }

    private fun drawBottom(canvas: Canvas, w: Float, h: Float, u: Float) {
        val surfaceY = h + 10f * u
        val upPx = if (bottomFinishing) finishUp else bottomUp
        val dx = if (bottomFinishing) finishDx else bottomDx
        val downX = if (bottomFinishing) finishDownX else bottomDownX
        val cx = (downX + dx * 0.18f).coerceIn(dp(80f), (w - dp(80f)).coerceAtLeast(dp(80f)))
        val horizontal = bottomFinishKind == FINISH_SWITCH ||
            (abs(dx) >= dp(20f) && abs(dx) > upPx * 1.5f)
        if (horizontal) {
            drawBottomCone(canvas, w, surfaceY, u, dx, cx)
        } else if (bottomFinishing && bottomFinishKind == FINISH_RECENTS) {
            drawBottomRecents(canvas, surfaceY, u, cx)
        } else {
            drawBottomColumn(canvas, surfaceY, u, upPx, cx)
        }
    }

    private fun drawBottomColumn(canvas: Canvas, surfaceY: Float, u: Float, upPx: Float, cx: Float) {
        var rise = smoothstep(upPx / dp(96f))
        if (bottomFinishing) {
            val c = clamp01(animT / 0.85f)
            val turun = 1f - (1f - c) * (1f - c) * (1f - c)
            rise *= 1f - turun
        }
        val height = 150f * u * rise
        val base = 210f * u * min(1f, rise * 1.6f)
        val neck = (30f - 19f * rise) * u
        drawColumn(canvas, surfaceY, u, cx, height, base, neck, head = true)
    }

    private fun drawColumn(
        canvas: Canvas,
        surfaceY: Float,
        u: Float,
        cx: Float,
        height: Float,
        base: Float,
        neck: Float,
        head: Boolean,
    ) {
        if (height <= 0.5f || base <= 0.5f) return
        val topY = surfaceY - height
        val midY = surfaceY - height * 0.35f
        val back = surfaceY + 20f * u
        path.reset()
        path.moveTo(cx - base, back)
        path.lineTo(cx - base, surfaceY)
        path.cubicTo(cx - base * 0.3f, surfaceY - 4f * u, cx - neck, midY, cx - neck, topY)
        path.lineTo(cx + neck, topY)
        path.cubicTo(cx + neck, midY, cx + base * 0.3f, surfaceY - 4f * u, cx + base, surfaceY)
        path.lineTo(cx + base, back)
        path.close()
        fillPaint.alpha = 215
        canvas.drawPath(path, fillPaint)
        if (head) {
            val r = 28f * u * min(1f, height / (70f * u))
            if (r > 0.3f) canvas.drawCircle(cx, topY, r, fillPaint)
        }
    }

    private fun drawBottomRecents(canvas: Canvas, surfaceY: Float, u: Float, cx: Float) {
        val t = animT.coerceIn(0f, 1f)
        val rise0 = smoothstep(finishUp / dp(96f))
        if (rise0 <= 0.01f) return
        val height0 = 150f * u * rise0
        val base0 = 210f * u * min(1f, rise0 * 1.6f)
        val neck0 = (30f - 19f * rise0) * u
        val startY = surfaceY - height0

        // The column collapses quickly; the head circle becomes the detached drop.
        val c = clamp01(t / 0.26f)
        val turun = 1f - (1f - c) * (1f - c) * (1f - c)
        val remain = 1f - turun
        if (remain > 0.002f) {
            drawColumn(canvas, surfaceY, u, cx, height0 * remain, base0 * remain, neck0 * remain, head = false)
        }

        // Detached drop: flies up, shrinks, then evaporates in the air.
        val s = clamp01(t / 0.9f)
        val dropY = startY - 240f * u * rise0 * (1f - (1f - s) * (1f - s))
        val dropR = 26f * u * (1f - smoothstep((t - 0.15f) / 0.17f))
        if (dropR > 0.3f) {
            fillPaint.alpha = 215
            canvas.drawCircle(cx, dropY, dropR, fillPaint)
        }

        // Vapour: small particles spreading upward and fading fast.
        val phase = clamp01((t - 0.17f) / 0.13f)
        if (phase > 0f && phase < 1f) {
            val spawnY = surfaceY - 225f * u * rise0
            fillPaint.alpha = ((1f - phase) * 215f).toInt().coerceIn(0, 255)
            for (i in 0 until VAPOR_COUNT) {
                val arah = (i - 3) / 3f
                val px = cx + arah * 48f * u * phase + 6f * u * sin(phase * 8f + i)
                val py = spawnY - (50f + (i % 3) * 28f) * u * phase
                val r = (10f - (i % 3) * 2f) * u * (1f - phase)
                if (r > 0.3f) canvas.drawCircle(px, py, r, fillPaint)
            }
        }
        fillPaint.alpha = 215
    }

    private fun drawBottomCone(canvas: Canvas, w: Float, surfaceY: Float, u: Float, dx: Float, cx: Float) {
        val dir = if (dx >= 0f) 1f else -1f
        val mag = abs(dx)
        val hMag = smoothstep(mag / dp(120f))
        var coneH = dp(6f) + dp(46f) * hMag
        var baseHalf = dp(90f) + min(mag, dp(160f)) * 0.25f
        var shift = 0f
        var alpha = 180f + 35f * hMag
        if (bottomFinishing) {
            val t = animT.coerceIn(0f, 1f)
            val shrink = 1f - t
            coneH *= shrink
            baseHalf *= 0.6f + 0.4f * shrink
            shift = dir * dp(80f) * t
            alpha *= shrink
            if (coneH <= 0.5f) return
        }
        val baseX = (cx + shift).coerceIn(dp(90f) + baseHalf, (w - dp(90f) - baseHalf).coerceAtLeast(dp(90f) + baseHalf))
        // The apex leans into the swipe direction. Sides flare out near the surface and
        // narrow steeply toward the apex, like a cone whose water surface curves.
        val lean = dx * 0.42f
        val apexX = (baseX + lean).coerceIn(baseX - baseHalf * 0.7f, baseX + baseHalf * 0.7f)
        val apexY = surfaceY - coneH
        val tipHalf = coneH * 0.10f
        val skirt = coneH * 0.42f
        path.reset()
        path.moveTo(baseX - baseHalf, surfaceY + 2f * u)
        path.lineTo(baseX - baseHalf, surfaceY)
        path.cubicTo(
            baseX - baseHalf * 0.42f, surfaceY - skirt * 0.25f,
            apexX - tipHalf * 2.2f, apexY + skirt,
            apexX, apexY,
        )
        path.cubicTo(
            apexX + tipHalf * 2.2f, apexY + skirt,
            baseX + baseHalf * 0.42f, surfaceY - skirt * 0.25f,
            baseX + baseHalf, surfaceY,
        )
        path.lineTo(baseX + baseHalf, surfaceY + 2f * u)
        path.close()
        fillPaint.alpha = alpha.toInt().coerceIn(0, 255)
        canvas.drawPath(path, fillPaint)
        fillPaint.alpha = 215
    }

    private fun drawBack(canvas: Canvas, w: Float, h: Float, u: Float) {
        val cy = backY.coerceIn(dp(56f), (h - dp(88f)).coerceAtLeast(dp(56f)))
        var length = backInward.coerceAtMost(150f * u)
        if (backTriggered) {
            val c = clamp01(animT / 0.85f)
            val turun = 1f - (1f - c) * (1f - c) * (1f - c)
            length *= 1f - turun
        }
        if (length <= 0.5f) return
        val rise = smoothstep(length / (150f * u))
        val baseHalf = 210f * u * min(1f, rise * 1.6f)
        val neckHalf = (30f - 19f * rise) * u
        val surfaceX = -10f * u
        val backX = -30f * u
        val midX = surfaceX + length * 0.35f
        val gx: (Float) -> Float = { s -> if (backFromLeft) s else w - s }
        path.reset()
        path.moveTo(gx(backX), cy - baseHalf)
        path.lineTo(gx(surfaceX), cy - baseHalf)
        path.cubicTo(
            gx(surfaceX + 4f * u), cy - baseHalf * 0.3f,
            gx(midX), cy - neckHalf,
            gx(length), cy - neckHalf,
        )
        path.lineTo(gx(length), cy + neckHalf)
        path.cubicTo(
            gx(midX), cy + neckHalf,
            gx(surfaceX + 4f * u), cy + baseHalf * 0.3f,
            gx(surfaceX), cy + baseHalf,
        )
        path.lineTo(gx(backX), cy + baseHalf)
        path.close()
        fillPaint.alpha = 215
        canvas.drawPath(path, fillPaint)
        val headR = 28f * u * min(1f, length / (70f * u))
        if (headR > 0.3f) canvas.drawCircle(gx(length), cy, headR, fillPaint)
    }
}
