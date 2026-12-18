package com.shiyam.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.LinearGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Animated home-screen background: an original blue holographic armor suit is assembled from
 * 20 pieces that fly in along glowing guide beams and lock together, then powers up
 * (scan line, glowing core and eyes, shock ring). Everything is drawn in code and the matching
 * sound comes from [SuitSound]. Tap to replay, long-press to mute or unmute.
 */
class HoloSuitView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** One armor piece in "design space" (100 wide, 180 tall), plus where it flies in from. */
    private class Part(
        val pts: FloatArray,
        val cx: Float, val cy: Float,
        val sx: Float, val sy: Float,
        val rot: Float
    )

    private val parts: List<Part> = buildParts()
    private val path = Path()
    private val inner = Path()
    private val oval = RectF()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val misc = Paint(Paint.ANTI_ALIAS_FLAG)
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        letterSpacing = 0.1f
    }

    private val rnd = Random(5)
    private val particleX = FloatArray(36) { rnd.nextFloat() }
    private val particleSpeed = FloatArray(36) { 0.03f + 0.07f * rnd.nextFloat() }
    private val particlePhase = FloatArray(36) { rnd.nextFloat() }
    private val particleSize = FloatArray(36) { 1.5f + 2.5f * rnd.nextFloat() }

    @Volatile private var t0 = 0L
    private var background: RadialGradient? = null
    private var beam: LinearGradient? = null
    private var scale = 1f
    private var ox = 0f
    private var oy = 0f
    private var feetY = 0f
    private var u = 1f   // one screen pixel expressed in design units

    init {
        contentDescription = "SHIYAM'S JARVIS hologram. Tap to replay, long-press to mute."
        setOnClickListener { startShow(true) }
        setOnLongClickListener {
            muted = !muted
            if (muted) SuitSound.stop()
            true
        }
    }

    /** Restarts the assembly. The clock starts only once the sound is ready so both stay in sync. */
    fun startShow(withSound: Boolean) {
        SuitSound.stop()
        if (withSound && !muted) {
            t0 = 0L
            thread(name = "jarvis-suit-sound") {
                SuitSound.warm()
                post {
                    if (isAttachedToWindow) {
                        SuitSound.play()
                        t0 = System.nanoTime()
                        invalidate()
                    }
                }
            }
        } else {
            t0 = System.nanoTime()
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startShow(true)
    }

    override fun onDetachedFromWindow() {
        SuitSound.stop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) invalidate() else SuitSound.stop()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val fw = w.toFloat()
        val fh = h.toFloat()
        scale = min(fw * 0.78f / 100f, fh * 0.47f / 180f)
        ox = (fw - 100f * scale) / 2f
        oy = fh * 0.17f
        feetY = oy + 176f * scale
        background = RadialGradient(
            fw / 2f, fh * 0.38f, max(fw, fh) * 0.7f,
            Color.argb(0x44, 0x26, 0xB5, 0xFF), Color.argb(0, 5, 11, 24), Shader.TileMode.CLAMP
        )
        beam = LinearGradient(
            0f, feetY, 0f, oy,
            Color.argb(90, 60, 200, 255), Color.argb(0, 60, 200, 255), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val start = t0
        val t = if (start == 0L) 0f else (System.nanoTime() - start) / 1e9f
        val power = ((t - SuitTimeline.POWER_START) / SuitTimeline.POWER_DUR).coerceIn(0f, 1f)
        val pulse = 0.5f + 0.5f * sin(t * 2.4f)

        canvas.drawColor(Color.rgb(5, 11, 24))
        background?.let {
            misc.shader = it
            canvas.drawRect(0f, 0f, w, h, misc)
            misc.shader = null
        }
        drawGrid(canvas, w, h, t)

        val bm = beam
        if (bm != null && power > 0f) {
            misc.shader = bm
            misc.alpha = alpha(255f * power * (0.65f + 0.35f * pulse))
            canvas.drawRect(w * 0.22f, 0f, w * 0.78f, feetY, misc)
            misc.shader = null
            misc.alpha = 255
        }

        drawParticles(canvas, w, h, t)
        drawTitle(canvas, w, h, t)

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)
        u = 1f / scale
        drawPlatform(canvas, t, power)
        for (i in parts.indices) drawPart(canvas, parts[i], i, t, power, pulse)
        drawCoreAndEyes(canvas, power, pulse)
        drawScan(canvas, t, power)
        drawShockRing(canvas, t)
        canvas.restore()

        val flashT = t - SuitTimeline.TOTAL
        if (flashT in 0f..0.35f) {
            canvas.drawColor(Color.argb(alpha(70f * (1f - flashT / 0.35f)), 120, 220, 255))
        }
        postInvalidateOnAnimation()
    }

    // ---- background ------------------------------------------------------------------------

    private fun drawGrid(c: Canvas, w: Float, h: Float, t: Float) {
        val gap = w / 12f
        val shift = (t * 18f) % gap
        misc.style = Paint.Style.STROKE
        misc.strokeWidth = 1.5f
        misc.color = Color.argb(16, 85, 232, 255)
        var x = 0f
        while (x <= w) { c.drawLine(x, 0f, x, h, misc); x += gap }
        var y = -gap + shift
        while (y <= h) { c.drawLine(0f, y, w, y, misc); y += gap }
        misc.style = Paint.Style.FILL
    }

    private fun drawParticles(c: Canvas, w: Float, h: Float, t: Float) {
        misc.style = Paint.Style.FILL
        for (i in particleX.indices) {
            val y = h * (1f - ((t * particleSpeed[i] + particlePhase[i]) % 1f))
            val x = w * particleX[i] + sin(t + particlePhase[i] * 6f) * 12f
            misc.color = Color.argb(40 + (60f * particlePhase[i]).toInt(), 120, 225, 255)
            c.drawCircle(x, y, particleSize[i], misc)
        }
    }

    private fun drawTitle(c: Canvas, w: Float, h: Float, t: Float) {
        val flicker = if (sin(t * 37f) > 0.97f) 60f else 0f
        drawGlowText(c, "SHIYAM'S", w / 2f, h * 0.075f, w * 0.06f, w, flicker)
        drawGlowText(c, "JARVIS", w / 2f, h * 0.075f + w * 0.17f, w * 0.19f, w, flicker)
    }

    private fun drawGlowText(c: Canvas, s: String, x: Float, y: Float, size: Float, w: Float, flicker: Float) {
        title.textSize = size
        title.style = Paint.Style.STROKE
        title.strokeWidth = w * 0.012f
        title.color = Color.argb(40, 60, 200, 255)
        c.drawText(s, x, y, title)
        title.strokeWidth = w * 0.005f
        title.color = Color.argb(90, 90, 220, 255)
        c.drawText(s, x, y, title)
        title.style = Paint.Style.FILL
        title.color = Color.argb(alpha(235f - flicker), 139, 234, 255)
        c.drawText(s, x, y, title)
    }

    // ---- suit (all drawn in design units) ---------------------------------------------------

    private fun drawPlatform(c: Canvas, t: Float, power: Float) {
        val cx = 50f
        val cy = 176f
        oval.set(cx - 46f, cy - 7.4f, cx + 46f, cy + 7.4f)
        fill.color = Color.argb(alpha(28f + 40f * power), 40, 190, 255)
        c.drawOval(oval, fill)
        for (i in 0..2) {
            val rx = 46f - i * 10f
            val ry = rx * 0.16f
            oval.set(cx - rx, cy - ry, cx + rx, cy + ry)
            edge.strokeWidth = 1.4f * u
            edge.color = Color.argb(alpha(60f + 90f * power), 85, 232, 255)
            c.drawOval(oval, edge)
        }
        oval.set(cx - 46f, cy - 7.4f, cx + 46f, cy + 7.4f)
        edge.strokeWidth = 2.6f * u
        edge.color = Color.argb(210, 139, 234, 255)
        for (k in 0..2) c.drawArc(oval, t * 80f + k * 120f, 50f, false, edge)
    }

    private fun drawPart(c: Canvas, part: Part, i: Int, t: Float, power: Float, pulse: Float) {
        val delay = i * SuitTimeline.STEP
        val p = ((t - delay) / SuitTimeline.FLIGHT).coerceIn(0f, 1f)

        if (p <= 0f) {
            // Faint blueprint outline of where this piece will go.
            buildPath(part.pts)
            edge.strokeWidth = 0.8f * u
            edge.color = Color.argb(34, 85, 232, 255)
            c.drawPath(path, edge)
            return
        }

        if (p < 1f) {
            for (g in 5 downTo 1) {                       // motion-trail ghosts
                val pg = p - g * 0.04f
                if (pg <= 0f) continue
                drawAt(c, part, ease(pg), 0f, 70f * (1f - g / 6f), 0f)
            }
            val e = ease(p)
            val x = part.sx + (part.cx - part.sx) * e
            val y = part.sy + (part.cy - part.sy) * e
            edge.strokeWidth = 1.2f * u                    // guide beam toward the target spot
            edge.color = Color.argb(alpha(110f * (1f - e) + 20f), 120, 225, 255)
            c.drawLine(x, y, part.cx, part.cy, edge)
            drawAt(c, part, e, 22f, 255f, 0.6f)
            return
        }

        val lt = t - (delay + SuitTimeline.FLIGHT)         // seconds since it locked on
        val flash = (1f - lt / 0.45f).coerceIn(0f, 1f)
        val fillA = 46f + 60f * power + 30f * pulse * power + 150f * flash
        drawAt(c, part, 1f, fillA, 200f + 55f * flash, flash)

        // Inner panel line for a layered, hologram look.
        inner.reset()
        for (k in part.pts.indices step 2) {
            val x = part.cx + (part.pts[k] - part.cx) * 0.62f
            val y = part.cy + (part.pts[k + 1] - part.cy) * 0.62f
            if (k == 0) inner.moveTo(x, y) else inner.lineTo(x, y)
        }
        inner.close()
        edge.strokeWidth = 0.8f * u
        edge.color = Color.argb(alpha(70f + 60f * power), 140, 235, 255)
        c.drawPath(inner, edge)

        if (lt < 0.5f) {                                   // little ring where it snapped in
            edge.strokeWidth = 1.6f * u
            edge.color = Color.argb(alpha(200f * (1f - lt / 0.5f)), 160, 235, 255)
            c.drawCircle(part.cx, part.cy, 2f + lt * 34f, edge)
        }
    }

    private fun drawAt(c: Canvas, part: Part, e: Float, fillA: Float, edgeA: Float, flash: Float) {
        val x = part.sx + (part.cx - part.sx) * e
        val y = part.sy + (part.cy - part.sy) * e
        c.save()
        c.translate(x, y)
        c.rotate(part.rot * (1f - e))
        val sc = 0.55f + 0.45f * e
        c.scale(sc, sc)
        c.translate(-part.cx, -part.cy)
        buildPath(part.pts)
        if (fillA > 0f) {
            fill.color = Color.argb(alpha(fillA), 40, 190, 255)
            c.drawPath(path, fill)
        }
        edge.strokeWidth = 5.5f * u
        edge.color = Color.argb(alpha(edgeA * 0.18f), 60, 200, 255)
        c.drawPath(path, edge)
        edge.strokeWidth = 2.8f * u
        edge.color = Color.argb(alpha(edgeA * 0.45f), 60, 200, 255)
        c.drawPath(path, edge)
        edge.strokeWidth = 1.2f * u
        edge.color = Color.argb(alpha(edgeA), alpha(140f + 115f * flash), alpha(232f + 23f * flash), 255)
        c.drawPath(path, edge)
        c.restore()
    }

    private fun drawCoreAndEyes(c: Canvas, power: Float, pulse: Float) {
        if (power <= 0f) return
        fill.style = Paint.Style.FILL
        for (i in 4 downTo 1) {
            fill.color = Color.argb(alpha(power * 70f / i), 90, 220, 255)
            c.drawCircle(50f, 58f, 4f + i * 3f * (0.8f + 0.2f * pulse), fill)
        }
        fill.color = Color.argb(alpha(power * 255f), 225, 250, 255)
        c.drawCircle(50f, 58f, 3.2f, fill)

        edge.strokeWidth = 4f * u
        edge.color = Color.argb(alpha(power * 70f), 120, 230, 255)
        c.drawLine(44f, 23.5f, 48.5f, 25.2f, edge)
        c.drawLine(56f, 23.5f, 51.5f, 25.2f, edge)
        edge.strokeWidth = 1.8f * u
        edge.color = Color.argb(alpha(power * 255f), 235, 252, 255)
        c.drawLine(44f, 23.5f, 48.5f, 25.2f, edge)
        c.drawLine(56f, 23.5f, 51.5f, 25.2f, edge)
    }

    private fun drawScan(c: Canvas, t: Float, power: Float) {
        val y = when {
            power in 0.001f..0.999f -> 176f - 176f * power                      // power-up sweep
            t > SuitTimeline.TOTAL -> 176f - 176f * (((t - SuitTimeline.TOTAL) / 4f) % 1f)  // idle sweeps
            else -> return
        }
        edge.strokeWidth = 5f * u
        edge.color = Color.argb(50, 90, 225, 255)
        c.drawLine(6f, y, 94f, y, edge)
        edge.strokeWidth = 1.6f * u
        edge.color = Color.argb(210, 200, 245, 255)
        c.drawLine(6f, y, 94f, y, edge)
    }

    private fun drawShockRing(c: Canvas, t: Float) {
        val lt = t - SuitTimeline.TOTAL
        if (lt !in 0f..0.9f) return
        edge.strokeWidth = (3f * (1f - lt / 0.9f) + 0.5f) * u
        edge.color = Color.argb(alpha(200f * (1f - lt / 0.9f)), 140, 235, 255)
        c.drawCircle(50f, 58f, lt * 110f, edge)
    }

    // ---- helpers ---------------------------------------------------------------------------

    private fun buildPath(pts: FloatArray) {
        path.reset()
        path.moveTo(pts[0], pts[1])
        for (k in 2 until pts.size step 2) path.lineTo(pts[k], pts[k + 1])
        path.close()
    }

    private fun ease(p: Float): Float {
        val q = 1f - p
        return 1f - q * q * q
    }

    private fun alpha(v: Float): Int = v.toInt().coerceIn(0, 255)

    private fun buildParts(): List<Part> {
        val r = Random(7)
        fun mirror(a: FloatArray) = FloatArray(a.size) { i -> if (i % 2 == 0) 100f - a[i] else a[i] }
        fun make(pts: FloatArray): Part {
            var sx = 0f
            var sy = 0f
            for (i in pts.indices step 2) { sx += pts[i]; sy += pts[i + 1] }
            val n = pts.size / 2
            val cx = sx / n
            val cy = sy / n
            val ang = r.nextFloat() * 2f * PI.toFloat()
            val dist = 90f + r.nextFloat() * 60f
            return Part(
                pts, cx, cy,
                cx + cos(ang) * dist, cy + sin(ang) * dist * 0.8f,
                (r.nextFloat() * 2f - 1f) * 200f
            )
        }

        val boot = floatArrayOf(30f, 166f, 46f, 166f, 48f, 174f, 28f, 174f)
        val shin = floatArrayOf(34f, 138f, 47f, 138f, 46f, 166f, 33f, 166f)
        val thigh = floatArrayOf(33f, 104f, 49f, 104f, 47f, 136f, 35f, 136f)
        val pelvis = floatArrayOf(36f, 92f, 64f, 92f, 68f, 104f, 32f, 104f)
        val abdomen = floatArrayOf(38f, 74f, 62f, 74f, 60f, 92f, 40f, 92f)
        val chest = floatArrayOf(34f, 43f, 66f, 43f, 70f, 55f, 62f, 74f, 38f, 74f, 30f, 55f)
        val reactor = FloatArray(24) { i ->
            val a = (i / 2) * (2f * PI.toFloat() / 12f)
            if (i % 2 == 0) 50f + 6.5f * cos(a) else 58f + 6.5f * sin(a)
        }
        val shoulder = floatArrayOf(22f, 44f, 34f, 43f, 33f, 56f, 19f, 56f, 16f, 50f)
        val upperArm = floatArrayOf(18f, 58f, 30f, 58f, 28f, 80f, 17f, 80f)
        val foreArm = floatArrayOf(16f, 82f, 28f, 82f, 26f, 108f, 18f, 108f, 15f, 100f)
        val hand = floatArrayOf(16f, 110f, 26f, 110f, 25f, 121f, 17f, 121f)
        val helmet = floatArrayOf(40f, 6f, 60f, 6f, 65f, 20f, 63f, 34f, 57f, 42f, 43f, 42f, 37f, 34f, 35f, 20f)
        val face = floatArrayOf(43f, 18f, 57f, 18f, 55f, 31f, 50f, 36f, 45f, 31f)

        // Assembly order: feet first, helmet last (20 pieces).
        return listOf(
            make(boot), make(mirror(boot)),
            make(shin), make(mirror(shin)),
            make(thigh), make(mirror(thigh)),
            make(pelvis), make(abdomen), make(chest), make(reactor),
            make(shoulder), make(mirror(shoulder)),
            make(upperArm), make(mirror(upperArm)),
            make(foreArm), make(mirror(foreArm)),
            make(hand), make(mirror(hand)),
            make(helmet), make(face)
        )
    }

    private companion object {
        @Volatile var muted = false
    }
}
