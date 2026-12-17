package com.local.sleeptalk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sin

private fun navAlpha(color: Int, alpha: Int): Int {
    return (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}

private fun navMix(c1: Int, c2: Int, f: Float): Int {
    val t = f.coerceIn(0f, 1f)
    val a = (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * t).toInt()
    val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t).toInt()
    val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t).toInt()
    val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t).toInt()
    return Color.argb(a, r, g, b)
}

// ============================================================
// 页面容器：只做纯位移，由导航栏的连续位置 1:1 驱动
// 不做缩放 / 透明度变换，避免每帧离屏图层和文字发虚
// 本身不拦截触摸，页面内上下滚动不受任何影响
// ============================================================
class PageHost(context: Context) : FrameLayout(context) {

    private var pos = 0f

    fun addPage(v: View) {
        v.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(v)
        applyPos()
    }

    // 拖动 / 拖动松手的弹簧过程：连续跟手
    fun setPosFromNav(p: Float) {
        val maxPos = (childCount - 1).coerceAtLeast(0).toFloat()
        val np = p.coerceIn(0f, maxPos)
        if (abs(np - pos) < 0.0001f) return
        pos = np
        applyPos()
    }

    // 轻点导航按钮：立即切到目标页，不穿过中间页
    fun snapTo(idx: Int) {
        val maxPos = (childCount - 1).coerceAtLeast(0)
        val np = idx.coerceIn(0, maxPos).toFloat()
        if (np == pos) return
        pos = np
        applyPos()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyPos()
    }

    private fun applyPos() {
        val w = width.toFloat()
        if (w <= 0f) return
        for (i in 0 until childCount) {
            getChildAt(i).translationX = (i - pos) * w
        }
    }
}

// ============================================================
// 液态玻璃底部导航栏
// · 轻点：页面立即切换，胶囊平滑滑到目标（临界阻尼，不回弹抖动）
// · 拖动：胶囊与页面 1:1 跟手，松手按位置 + 速度吸附，最多到相邻页
// · 只有药丸本体（含 4dp 余量）接收触摸，其余透明区域触摸透传给页面
// ============================================================
class LiquidGlassNavBar(context: Context) : View(context) {

    var accentColor: Int = Color.parseColor("#38BDF8")

    /** 连续位置 0..3（拖动 / 拖动松手吸附过程中回调，用于驱动页面） */
    var onProgress: ((Float) -> Unit)? = null

    /** 轻点 tab：页面立即切换 */
    var onTabTap: ((Int) -> Unit)? = null

    /** 动画落位后回调最终页下标 */
    var onSettle: ((Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private fun dp(v: Float) = v * density
    private fun sp(v: Float) = v * scaledDensity

    private val titles = arrayOf("监听", "录音", "设置", "外观")
    private val tabCount = 4

    // ---------- 交互状态 ----------
    private var pos = 0f              // 当前连续位置（tab 为单位）
    private var vel = 0f              // tab / s
    private var dragging = false
    private var gestureCancelled = false
    private var downTab = 0
    private var downX = 0f
    private var downY = 0f
    private var anchorPos = 0f
    private var anchorX = 0f
    private var animating = false
    private var animTarget = 0f
    private var animDrivesPages = false
    private var interruptedDrive = false
    private var stretch = 0f          // 0..0.7 胶囊拉伸量
    private var press = 0f            // 0..1 按压量
    private var currentTab = 0
    private var lastFrameNs = 0L

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var tracker: VelocityTracker? = null
    private val choreographer = Choreographer.getInstance()

    // 临界阻尼弹簧：ω≈20.5 rad/s，约 0.25s 到位，无过冲
    private val springK = 420f
    private val springC = 41f

    // ---------- 复用的绘制对象 ----------
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val barRect = RectF()
    private val touchRect = RectF()
    private val tmpRect = RectF()
    private val glossRect = RectF()
    private val bottomRect = RectF()
    private val innerStrokeRect = RectF()
    private val capRect = RectF()
    private val capGlossRect = RectF()
    private val iconRect = RectF()
    private val starPath = Path()
    private val glowMatrix = Matrix()

    // ---------- 几何缓存 ----------
    private var geoW = 0
    private var geoH = 0
    private var barRadius = 0f
    private var innerLeft = 0f
    private var tabW = 0f
    private var centerY = 0f
    private var capBaseW = 0f
    private var capBaseH = 0f
    private val tabCx = FloatArray(4)

    // ---------- Shader 缓存（仅尺寸 / 主题色 / 通透度变化时重建） ----------
    private var alphaFactor = 1f
    private var bodyShader: Shader? = null
    private var glossShader: Shader? = null
    private var bottomShader: Shader? = null
    private var borderShader: Shader? = null
    private var capShader: Shader? = null
    private var capGlossShader: Shader? = null
    private var glowShader: Shader? = null
    private var glowRadius = 0f

    init {
        isClickable = true
        buildStarPath()
    }

    fun setGlassAlpha(pct: Int) {
        val f = (pct / 100f).coerceIn(0.35f, 1f)
        if (abs(f - alphaFactor) < 0.002f) return
        alphaFactor = f
        rebuildShaders()
        invalidate()
    }

    private fun buildStarPath() {
        starPath.reset()
        for (k in 0..7) {
            val ang = Math.toRadians((k * 45 - 90).toDouble())
            val rad = if (k % 2 == 0) 1f else 0.36f
            val px = (cos(ang) * rad).toFloat()
            val py = (sin(ang) * rad).toFloat()
            if (k == 0) starPath.moveTo(px, py) else starPath.lineTo(px, py)
        }
        starPath.close()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        geometry()
        rebuildShaders()
    }

    private fun geometry() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        geoW = width
        geoH = height

        // 药丸本体
        barRect.set(dp(8f), dp(8f), w - dp(8f), h - dp(16f))
        barRadius = barRect.height() / 2f

        // 触摸热区：本体外扩 4dp；其余区域触摸透传给页面
        touchRect.set(
            barRect.left - dp(4f),
            barRect.top - dp(4f),
            barRect.right + dp(4f),
            barRect.bottom + dp(4f)
        )

        val innerPad = dp(6f)
        innerLeft = barRect.left + innerPad
        tabW = ((barRect.right - innerPad) - innerLeft) / tabCount
        centerY = barRect.centerY()
        capBaseW = (tabW - dp(7f)).coerceAtLeast(1f)
        capBaseH = (barRect.height() - dp(11f)).coerceAtLeast(1f)
        glowRadius = (tabW * 0.98f).coerceAtLeast(1f)

        for (i in 0 until tabCount) {
            tabCx[i] = innerLeft + (i + 0.5f) * tabW
        }

        glossRect.set(
            barRect.left + dp(7f),
            barRect.top + dp(1.5f),
            barRect.right - dp(7f),
            barRect.top + barRect.height() * 0.50f
        )
        bottomRect.set(
            barRect.left + dp(12f),
            barRect.bottom - barRect.height() * 0.42f,
            barRect.right - dp(12f),
            barRect.bottom - dp(1.5f)
        )
        textPaint.textSize = sp(10.5f)
    }

    private fun rebuildShaders() {
        if (geoW <= 0 || geoH <= 0 || tabW <= 0f) return
        val af = alphaFactor
        fun a(color: Int, alpha: Int): Int {
            val al = (alpha * af).toInt().coerceIn(0, 255)
            return (color and 0x00FFFFFF) or (al shl 24)
        }

        // 玻璃底板：左上冷白 → 中部烟蓝 → 底部深墨
        bodyShader = LinearGradient(
            barRect.left, barRect.top, barRect.right, barRect.bottom,
            intArrayOf(
                a(Color.WHITE, 150),
                a(Color.rgb(140, 186, 226), 76),
                a(Color.rgb(24, 42, 62), 140),
                a(Color.rgb(6, 12, 20), 205)
            ),
            floatArrayOf(0f, 0.26f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )

        // 顶部镜面高光
        glossShader = LinearGradient(
            glossRect.left, glossRect.top, glossRect.left, glossRect.bottom,
            intArrayOf(a(Color.WHITE, 122), a(Color.WHITE, 32), a(Color.WHITE, 0)),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        // 底部环境反光（主题色渗透）
        bottomShader = LinearGradient(
            bottomRect.left, bottomRect.top, bottomRect.left, bottomRect.bottom,
            intArrayOf(a(Color.WHITE, 0), a(accentColor, 58)),
            null,
            Shader.TileMode.CLAMP
        )

        // 外描边
        borderShader = LinearGradient(
            barRect.left, barRect.top, barRect.right, barRect.bottom,
            intArrayOf(a(Color.WHITE, 238), a(Color.rgb(190, 225, 255), 122), a(Color.WHITE, 188)),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        // 胶囊主体渐变（局部坐标 0..capBaseH）
        capShader = LinearGradient(
            0f, 0f, 0f, capBaseH,
            intArrayOf(
                a(Color.WHITE, 205),
                a(accentColor, 170),
                a(accentColor, 112),
                a(accentColor, 68)
            ),
            floatArrayOf(0f, 0.24f, 0.60f, 1f),
            Shader.TileMode.CLAMP
        )

        // 胶囊顶部高光
        capGlossShader = LinearGradient(
            0f, 0f, 0f, capBaseH * 0.48f,
            intArrayOf(a(Color.WHITE, 140), a(Color.WHITE, 0)),
            null,
            Shader.TileMode.CLAMP
        )

        // 选中位置的折射散射光（原点在 0,0，每帧用本地矩阵平移）
        glowShader = RadialGradient(
            0f, 0f, glowRadius,
            intArrayOf(a(accentColor, 118), a(accentColor, 42), a(accentColor, 0)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    // ================= 动画 =================
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!animating) return
            val dt = if (lastFrameNs == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastFrameNs) / 1000000000f).coerceIn(0.001f, 0.033f)
            }
            lastFrameNs = frameTimeNanos

            val acc = -springK * (pos - animTarget) - springC * vel
            vel += acc * dt
            pos += vel * dt

            val decay = 1f - exp(-dt * 16f)
            val targetStretch = (abs(vel) / 16f).coerceIn(0f, 0.55f)
            stretch += (targetStretch - stretch) * decay
            press += (0f - press) * (1f - exp(-dt * 24f))

            if (abs(pos - animTarget) < 0.002f && abs(vel) < 0.05f) {
                pos = animTarget
                vel = 0f
                stretch = 0f
                press = 0f
                animating = false
                lastFrameNs = 0L
                if (animDrivesPages) onProgress?.invoke(pos.coerceIn(0f, 3f))
                val idx = round(pos).toInt().coerceIn(0, tabCount - 1)
                if (idx != currentTab) {
                    currentTab = idx
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                invalidate()
                onSettle?.invoke(idx)
                return
            }

            if (animDrivesPages) onProgress?.invoke(pos.coerceIn(0f, 3f))
            invalidate()
            choreographer.postFrameCallback(this)
        }
    }

    private fun startAnim(target: Float, drivePages: Boolean) {
        animTarget = target.coerceIn(0f, 3f)
        animDrivesPages = drivePages
        animating = true
        lastFrameNs = 0L
        choreographer.removeFrameCallback(frameCallback)
        choreographer.postFrameCallback(frameCallback)
    }

    // ================= 触摸 =================
    private fun tabAt(x: Float): Int {
        return ((x - innerLeft) / tabW).toInt().coerceIn(0, tabCount - 1)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tabW <= 0f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 药丸外的透明区域：不接收，触摸交给下面的页面
                if (!touchRect.contains(event.x, event.y)) return false
                if (animating) {
                    animating = false
                    interruptedDrive = animDrivesPages
                    choreographer.removeFrameCallback(frameCallback)
                } else {
                    interruptedDrive = false
                }
                dragging = false
                gestureCancelled = false
                downX = event.x
                downY = event.y
                downTab = tabAt(event.x)
                anchorPos = pos
                anchorX = event.x
                vel = 0f
                stretch = 0f
                press = 1f
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                tracker?.addMovement(event)
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val vt = tracker
                vt?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                if (!dragging && !gestureCancelled) {
                    if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        dragging = true
                        anchorPos = pos
                        anchorX = event.x
                        vel = 0f
                    } else if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        // 竖向手势：本次不切页
                        gestureCancelled = true
                        press = 0f
                        invalidate()
                    }
                }
                if (dragging) {
                    var p = anchorPos + (event.x - anchorX) / tabW
                    // 边界阻尼，不硬停
                    if (p < 0f) p *= 0.30f
                    else if (p > 3f) p = 3f + (p - 3f) * 0.30f
                    pos = p
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    vel = vx / tabW
                    stretch = (abs(vel) / 14f).coerceIn(0f, 0.7f)
                    onProgress?.invoke(pos.coerceIn(0f, 3f))
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vt = tracker
                vt?.addMovement(event)
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                vt?.recycle()
                tracker = null
                val tabsVel = vx / tabW
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL

                if (!dragging) {
                    if (gestureCancelled || cancelled) {
                        // 不是切页手势：把刚才被打断的动画补完，胶囊不会卡在半路
                        if (interruptedDrive) {
                            startAnim(round(pos).coerceIn(0f, 3f), true)
                        } else {
                            startAnim(currentTab.toFloat(), false)
                        }
                        interruptedDrive = false
                        return true
                    }
                    // 轻点：页面立即切页，胶囊自己滑过去
                    val target = downTab
                    vel = 0f
                    stretch = 0f
                    interruptedDrive = false
                    if (target != currentTab) {
                        currentTab = target
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    onTabTap?.invoke(target)
                    startAnim(target.toFloat(), false)
                    return true
                }

                // 拖动松手：按位置 + 速度选目标，只吸附到相邻页
                val cur = pos.coerceIn(0f, 3f)
                var target: Int = when {
                    cancelled -> round(cur).toInt()
                    abs(tabsVel) > 3.5f -> if (tabsVel > 0f) ceil(cur).toInt() else floor(cur).toInt()
                    else -> round(cur).toInt()
                }
                val lo = floor(cur).toInt().coerceIn(0, tabCount - 1)
                val hi = ceil(cur).toInt().coerceIn(0, tabCount - 1)
                if (target < lo) target = lo
                if (target > hi) target = hi
                target = target.coerceIn(0, tabCount - 1)

                dragging = false
                interruptedDrive = false
                vel = tabsVel.coerceIn(-6f, 6f)
                startAnim(target.toFloat(), true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    // ================= 绘制 =================
    private fun drawSoftShadow(canvas: Canvas) {
        fillPaint.shader = null
        for (i in 4 downTo 1) {
            val spread = dp(1.7f) * i
            val dy = dp(1.5f) + dp(0.8f) * i
            tmpRect.set(
                barRect.left - spread,
                barRect.top - spread + dy,
                barRect.right + spread,
                barRect.bottom + spread + dy
            )
            fillPaint.color = Color.argb(9 + 5 * (4 - i), 0, 0, 0)
            canvas.drawRoundRect(tmpRect, barRadius + spread, barRadius + spread, fillPaint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (geoW != width || geoH != height) {
            geometry()
            rebuildShaders()
        }
        if (tabW <= 0f || bodyShader == null) return

        val p = pos.coerceIn(0f, 3f)
        val capCx = (innerLeft + (p + 0.5f) * tabW)
            .coerceIn(innerLeft + tabW * 0.5f, innerLeft + tabW * 3.5f)

        drawSoftShadow(canvas)

        // 1. 玻璃底板
        fillPaint.shader = bodyShader
        canvas.drawRoundRect(barRect, barRadius, barRadius, fillPaint)
        fillPaint.shader = null

        // 2. 选中位置的主题色折射光（Shader 本地矩阵平移，无需裁剪）
        val gs = glowShader
        if (gs != null) {
            glowMatrix.setTranslate(capCx, centerY)
            gs.setLocalMatrix(glowMatrix)
            fillPaint.shader = gs
            canvas.drawRoundRect(barRect, barRadius, barRadius, fillPaint)
            fillPaint.shader = null
        }

        // 3. 顶部镜面高光弧
        fillPaint.shader = glossShader
        canvas.drawRoundRect(glossRect, glossRect.height() / 2f, glossRect.height() / 2f, fillPaint)
        fillPaint.shader = null

        // 4. 底部环境反光
        fillPaint.shader = bottomShader
        canvas.drawRoundRect(bottomRect, bottomRect.height() / 2f, bottomRect.height() / 2f, fillPaint)
        fillPaint.shader = null

        // 5. 玻璃外描边
        strokePaint.shader = borderShader
        strokePaint.strokeWidth = dp(1.4f)
        canvas.drawRoundRect(barRect, barRadius, barRadius, strokePaint)
        strokePaint.shader = null

        // 6. 内高光白描边
        val ip = dp(2.2f)
        innerStrokeRect.set(barRect.left + ip, barRect.top + ip, barRect.right - ip, barRect.bottom - ip)
        strokePaint.strokeWidth = dp(0.9f)
        strokePaint.color = Color.argb((72 * alphaFactor).toInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawRoundRect(innerStrokeRect, barRadius - ip, barRadius - ip, strokePaint)

        // 7. 液态胶囊（拖动/飞行时轻微拉长变薄）
        val mid = sin(((p - floor(p)) * Math.PI).toFloat()).coerceIn(0f, 1f)
        val sx = (1f + 0.11f * stretch + 0.03f * mid) * (1f - 0.03f * press)
        val sy = (1f - 0.08f * stretch) * (1f + 0.015f * mid) * (1f - 0.03f * press)
        val capW = (capBaseW * sx).coerceAtMost(tabW + dp(8f))
        val capH = (capBaseH * sy).coerceAtLeast(1f)
        val cy = centerY

        // 胶囊柔光
        fillPaint.shader = null
        val g1 = dp(4.5f) + 2.5f * stretch
        fillPaint.color = navAlpha(accentColor, (28 * alphaFactor).toInt())
        tmpRect.set(capCx - capW / 2f - g1, cy - capH / 2f - g1, capCx + capW / 2f + g1, cy + capH / 2f + g1)
        canvas.drawRoundRect(tmpRect, capH / 2f + g1, capH / 2f + g1, fillPaint)
        val g2 = dp(2f) + 1.2f * stretch
        fillPaint.color = navAlpha(accentColor, (50 * alphaFactor).toInt())
        tmpRect.set(capCx - capW / 2f - g2, cy - capH / 2f - g2, capCx + capW / 2f + g2, cy + capH / 2f + g2)
        canvas.drawRoundRect(tmpRect, capH / 2f + g2, capH / 2f + g2, fillPaint)

        // 胶囊主体
        capRect.set(capCx - capW / 2f, cy - capH / 2f, capCx + capW / 2f, cy + capH / 2f)
        val cRad = capH / 2f
        canvas.save()
        canvas.translate(capRect.left, capRect.top)
        fillPaint.shader = capShader
        canvas.drawRoundRect(0f, 0f, capW, capH, cRad, cRad, fillPaint)
        fillPaint.shader = capGlossShader
        capGlossRect.set(dp(4f), dp(1.5f), capW - dp(4f), capH * 0.48f)
        canvas.drawRoundRect(capGlossRect, capGlossRect.height() / 2f, capGlossRect.height() / 2f, fillPaint)
        fillPaint.shader = null
        canvas.restore()

        // 胶囊高光描边
        strokePaint.color = Color.argb((225 * alphaFactor).toInt().coerceIn(0, 255), 255, 255, 255)
        strokePaint.strokeWidth = dp(1.15f)
        canvas.drawRoundRect(capRect, cRad, cRad, strokePaint)

        // 8. 图标与文字
        val iconY = barRect.top + barRect.height() * 0.37f
        val labelY = barRect.bottom - dp(11f)
        for (i in 0 until tabCount) {
            val focus = (1f - abs(p - i)).coerceIn(0f, 1f)
            val col = navMix(Color.argb(190, 208, 224, 242), Color.WHITE, focus)
            val cxx = tabCx[i]
            val scale = 1f + 0.06f * focus
            drawIcon(canvas, i, cxx, iconY - dp(1.2f) * focus, col, scale)
            textPaint.color = col
            canvas.drawText(titles[i], cxx, labelY, textPaint)
        }
    }

    private fun drawIcon(c: Canvas, idx: Int, cx: Float, cy: Float, color: Int, s: Float) {
        iconPaint.color = color
        when (idx) {
            0 -> {
                // 麦克风
                iconPaint.style = Paint.Style.STROKE
                iconPaint.strokeWidth = dp(1.65f) * s
                val hw = dp(2.8f) * s
                iconRect.set(cx - hw, cy - dp(6.6f) * s, cx + hw, cy + dp(1.6f) * s)
                c.drawRoundRect(iconRect, hw, hw, iconPaint)
                c.drawArc(
                    cx - dp(5.3f) * s, cy - dp(2.6f) * s,
                    cx + dp(5.3f) * s, cy + dp(3.4f) * s,
                    0f, 180f, false, iconPaint
                )
                c.drawLine(cx, cy + dp(3.4f) * s, cx, cy + dp(5.8f) * s, iconPaint)
            }
            1 -> {
                // 声波
                iconPaint.style = Paint.Style.FILL
                val gap = dp(2.9f) * s
                val bw = dp(1.25f) * s
                for (k in -2..2) {
                    val base = when (abs(k)) {
                        0 -> dp(11.0f)
                        1 -> dp(7.6f)
                        else -> dp(4.4f)
                    }
                    val hh = base * s
                    val x = cx + k * gap
                    iconRect.set(x - bw, cy - hh / 2f, x + bw, cy + hh / 2f)
                    c.drawRoundRect(iconRect, bw, bw, iconPaint)
                }
            }
            2 -> {
                // 滑杆
                val half = dp(5.6f) * s
                val step = dp(4.4f) * s
                val knobR = dp(1.85f) * s
                iconPaint.strokeWidth = dp(1.55f) * s
                iconPaint.style = Paint.Style.STROKE
                c.drawLine(cx - half, cy - step, cx + half, cy - step, iconPaint)
                c.drawLine(cx - half, cy, cx + half, cy, iconPaint)
                c.drawLine(cx - half, cy + step, cx + half, cy + step, iconPaint)
                iconPaint.style = Paint.Style.FILL
                c.drawCircle(cx - dp(1.8f) * s, cy - step, knobR, iconPaint)
                c.drawCircle(cx + dp(2.1f) * s, cy, knobR, iconPaint)
                c.drawCircle(cx - dp(0.6f) * s, cy + step, knobR, iconPaint)
            }
            3 -> {
                // 四角星
                iconPaint.style = Paint.Style.FILL
                c.save()
                c.translate(cx, cy)
                c.scale(dp(6.8f) * s, dp(6.8f) * s)
                c.drawPath(starPath, iconPaint)
                c.restore()
            }
        }
    }

    override fun onDetachedFromWindow() {
        animating = false
        choreographer.removeFrameCallback(frameCallback)
        tracker?.recycle()
        tracker = null
        super.onDetachedFromWindow()
    }
}
