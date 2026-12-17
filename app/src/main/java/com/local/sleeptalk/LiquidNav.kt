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
// 页面容器：只做纯位移，由导航栏连续位置 1:1 驱动
// 不做缩放 / 透明度变换，避免每帧离屏图层和文字发虚
// 本身不拦截触摸，页面内上下滚动不受影响
// ============================================================
class PageHost(context: Context) : FrameLayout(context) {

    private var pos = 0f

    fun addPage(v: View) {
        v.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(v)
        applyPos()
    }

    // 导航栏连续位置（0..3）：按下、拖动、松手吸附全过程实时驱动页面
    fun setPosFromNav(p: Float) {
        val maxPos = (childCount - 1).coerceAtLeast(0).toFloat()
        val np = p.coerceIn(0f, maxPos)
        if (abs(np - pos) < 0.0001f) return
        pos = np
        applyPos()
    }

    // 立即切到某一页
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
// 液态玻璃底部导航栏（手指跟手版）
// · 按下药丸任意位置：胶囊 + 页面立刻来到手指所在位置（不再要求滑动距离）
// · 按住移动：胶囊、折射光、页面全程 1:1 跟手，并带按压波纹特效
// · 松手：按位置 + 速度用临界阻尼弹簧吸附到最近页，不抖不卡半路
// · 只有药丸本体（含 4dp 余量）接收触摸，其余区域透传给页面
// ============================================================
class LiquidGlassNavBar(context: Context) : View(context) {

    var accentColor: Int = Color.parseColor("#38BDF8")

    /** 连续位置 0..3：按下、拖动、吸附全过程回调，用于驱动页面 */
    var onProgress: ((Float) -> Unit)? = null

    /** 保留接口（旧版轻点回调，现由 onProgress 统一驱动） */
    var onTabTap: ((Int) -> Unit)? = null

    /** 吸附落位后回调最终页下标 */
    var onSettle: ((Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private fun dp(v: Float) = v * density
    private fun sp(v: Float) = v * scaledDensity

    private val titles = arrayOf("监听", "录音", "设置", "外观")
    private val tabCount = 4

    // ---------- 交互状态 ----------
    private var pos = 0f              // 当前连续位置（tab 为单位，胶囊中心 = 该位置对应 tab 槽中心）
    private var vel = 0f              // tab / s
    private var pressing = false      // 手指是否按在药丸上
    private var touchX = 0f
    private var touchY = 0f
    private var press = 0f            // 按压程度 0..1（平滑）
    private var ripple = 1f           // 按压波纹进度 0..1，>=1 表示结束
    private var stretch = 0f          // 胶囊拉伸量 0..0.55
    private var animating = false
    private var animTarget = 0f
    private var animDrivesPages = false
    private var currentTab = 0
    private var lastFrameNs = 0L
    private var loopRunning = false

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
    private val barPath = Path()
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

        barPath.reset()
        barPath.addRoundRect(barRect, barRadius, barRadius, Path.Direction.CW)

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
        // 底板保持“磨砂不透字”：通透度滑块只做轻微调节，避免后面文字透出来
        val af = 0.55f + 0.45f * alphaFactor
        fun a(color: Int, alpha: Int): Int {
            val al = (alpha * af).toInt().coerceIn(0, 255)
            return (color and 0x00FFFFFF) or (al shl 24)
        }

        // 玻璃底板：顶部冷蓝磨砂 → 底部深墨，基本不透明但保留玻璃光泽
        bodyShader = LinearGradient(
            barRect.left, barRect.top, barRect.right, barRect.bottom,
            intArrayOf(
                a(Color.rgb(46, 70, 98), 252),
                a(Color.rgb(22, 40, 62), 253),
                a(Color.rgb(11, 23, 40), 255),
                a(Color.rgb(5, 11, 20), 255)
            ),
            floatArrayOf(0f, 0.30f, 0.70f, 1f),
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

        // 选中 / 手指位置的折射散射光（原点在 0,0，每帧用本地矩阵平移）
        glowShader = RadialGradient(
            0f, 0f, glowRadius,
            intArrayOf(a(accentColor, 125), a(accentColor, 45), a(accentColor, 0)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    // ================= 动画循环 =================
    private fun ensureLoop() {
        if (loopRunning) return
        loopRunning = true
        lastFrameNs = 0L
        choreographer.postFrameCallback(frameCallback)
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val dt = if (lastFrameNs == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastFrameNs) / 1000000000f).coerceIn(0.001f, 0.033f)
            }
            lastFrameNs = frameTimeNanos

            if (animating) {
                val acc = -springK * (pos - animTarget) - springC * vel
                vel += acc * dt
                pos += vel * dt

                val targetStretch = (abs(vel) / 16f).coerceIn(0f, 0.55f)
                stretch += (targetStretch - stretch) * (1f - exp(-dt * 16f))

                if (abs(pos - animTarget) < 0.002f && abs(vel) < 0.05f) {
                    pos = animTarget
                    vel = 0f
                    stretch = 0f
                    animating = false
                    if (animDrivesPages) onProgress?.invoke(pos.coerceIn(0f, 3f))
                    val idx = round(pos).toInt().coerceIn(0, tabCount - 1)
                    if (idx != currentTab) {
                        currentTab = idx
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    onSettle?.invoke(idx)
                } else if (animDrivesPages) {
                    onProgress?.invoke(pos.coerceIn(0f, 3f))
                }
            }

            // 按压程度：按下快速升起，松手柔和回落
            val pressTarget = if (pressing) 1f else 0f
            val pressRate = if (pressing) 28f else 14f
            press += (pressTarget - press) * (1f - exp(-dt * pressRate))
            if (!pressing && press < 0.01f) press = 0f

            // 按压波纹：0 → 1 约 0.45 秒
            if (ripple < 1f) {
                ripple = (ripple + dt / 0.45f).coerceAtMost(1f)
            }

            invalidate()

            if (animating || pressing || press > 0.001f || ripple < 1f) {
                choreographer.postFrameCallback(this)
            } else {
                loopRunning = false
                lastFrameNs = 0L
                stretch = 0f
                invalidate()
            }
        }
    }

    private fun startAnim(target: Float, drivePages: Boolean) {
        animTarget = target.coerceIn(0f, 3f)
        animDrivesPages = drivePages
        animating = true
        ensureLoop()
    }

    // ================= 触摸 =================
    /** 手指 x → 连续位置：让胶囊中心正好落在手指下方 */
    private fun posFromX(x: Float): Float {
        var p = (x - innerLeft) / tabW - 0.5f
        if (p < 0f) p *= 0.30f
        else if (p > 3f) p = 3f + (p - 3f) * 0.30f
        return p
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tabW <= 0f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 药丸外的透明区域：不接收，触摸交给下面的页面
                if (!touchRect.contains(event.x, event.y)) return false

                pressing = true
                touchX = event.x
                touchY = event.y
                ripple = 0f
                press = 0.35f
                animating = false
                vel = 0f
                stretch = 0f

                // 关键：按下即定位，胶囊和页面立刻来到手指处
                pos = posFromX(event.x)
                onProgress?.invoke(pos.coerceIn(0f, 3f))

                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                tracker?.addMovement(event)
                parent?.requestDisallowInterceptTouchEvent(true)
                ensureLoop()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!pressing) return true
                touchX = event.x
                touchY = event.y
                tracker?.addMovement(event)

                // 全程 1:1 跟手，不设滑动阈值
                pos = posFromX(event.x)
                tracker?.computeCurrentVelocity(1000)
                val vx = tracker?.xVelocity ?: 0f
                vel = vx / tabW
                stretch = (abs(vel) / 14f).coerceIn(0f, 0.6f)

                onProgress?.invoke(pos.coerceIn(0f, 3f))
                if (!loopRunning) ensureLoop()
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!pressing) return true
                pressing = false
                tracker?.addMovement(event)
                tracker?.computeCurrentVelocity(1000)
                val vx = tracker?.xVelocity ?: 0f
                tracker?.recycle()
                tracker = null
                val tabsVel = vx / tabW
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL

                val cur = pos.coerceIn(0f, 3f)
                // 位置 + 少量速度投影，只吸附到最近 / 相邻页
                val proj = if (cancelled) cur else cur + tabsVel.coerceIn(-4f, 4f) * 0.10f
                val target = round(proj).toInt().coerceIn(0, tabCount - 1)

                vel = if (cancelled) 0f else tabsVel.coerceIn(-6f, 6f)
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

        // 2. 选中 / 手指位置的主题色折射光（Shader 本地矩阵平移，无需裁剪）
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

        // 6.5 按压波纹（跟着手指：触点处扩散的玻璃涟漪）
        if (ripple < 1f) {
            val rp = ripple.coerceIn(0f, 1f)
            val cx = touchX.coerceIn(barRect.left + barRadius * 0.4f, barRect.right - barRadius * 0.4f)
            val cy = touchY.coerceIn(barRect.top + barRadius, barRect.bottom - barRadius)
            val fade = (1f - rp) * (1f - rp)
            canvas.save()
            canvas.clipPath(barPath)
            fillPaint.shader = null
            fillPaint.color = navAlpha(Color.WHITE, (46 * fade * alphaFactor).toInt())
            canvas.drawCircle(cx, cy, dp(6f) + dp(16f) * rp, fillPaint)
            strokePaint.shader = null
            strokePaint.color = navAlpha(accentColor, (150 * fade * alphaFactor).toInt())
            strokePaint.strokeWidth = dp(2.2f) * (1f - 0.45f * rp) + dp(0.6f)
            canvas.drawCircle(cx, cy, dp(8f) + dp(24f) * rp, strokePaint)
            canvas.restore()
        }

        // 7. 液态胶囊（按下微胀，拖动时拉长变薄）
        val mid = sin(((p - floor(p)) * Math.PI).toFloat()).coerceIn(0f, 1f)
        val sx = (1f + 0.11f * stretch + 0.03f * mid + 0.025f * press)
        val sy = (1f - 0.08f * stretch) * (1f + 0.015f * mid + 0.01f * press)
        val capW = (capBaseW * sx).coerceAtMost(tabW + dp(8f))
        val capH = (capBaseH * sy).coerceAtLeast(1f)
        val cy = centerY

        // 胶囊柔光
        fillPaint.shader = null
        val g1 = dp(4.5f) + 2.5f * stretch + 1.5f * press
        fillPaint.color = navAlpha(accentColor, ((28 + 14 * press) * alphaFactor).toInt())
        tmpRect.set(capCx - capW / 2f - g1, cy - capH / 2f - g1, capCx + capW / 2f + g1, cy + capH / 2f + g1)
        canvas.drawRoundRect(tmpRect, capH / 2f + g1, capH / 2f + g1, fillPaint)
        val g2 = dp(2f) + 1.2f * stretch
        fillPaint.color = navAlpha(accentColor, ((50 + 20 * press) * alphaFactor).toInt())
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
        strokePaint.color = Color.argb(((225 + 25 * press).toInt()).coerceIn(0, 255), 255, 255, 255)
        strokePaint.strokeWidth = dp(1.15f) + dp(0.5f) * press
        canvas.drawRoundRect(capRect, cRad, cRad, strokePaint)

        // 8. 图标与文字
        val iconY = barRect.top + barRect.height() * 0.37f
        val labelY = barRect.bottom - dp(11f)
        for (i in 0 until tabCount) {
            val focus = (1f - abs(p - i)).coerceIn(0f, 1f)
            val col = navMix(Color.argb(190, 208, 224, 242), Color.WHITE, focus)
            val cxx = tabCx[i]
            val scale = 1f + 0.06f * focus + 0.03f * press * focus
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
        loopRunning = false
        choreographer.removeFrameCallback(frameCallback)
        tracker?.recycle()
        tracker = null
        super.onDetachedFromWindow()
    }
}
