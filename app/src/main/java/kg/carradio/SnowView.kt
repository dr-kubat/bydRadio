package kg.carradio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

/** Новогодний снегопад поверх экрана. Не перехватывает нажатия. */
class SnowView(context: Context) : View(context) {

    private class Flake(
        var x: Float, var y: Float, val r: Float, val speed: Float,
        val drift: Float, val phase: Float, val alpha: Int,
        val spin: Float, var angle: Float
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val flakes = ArrayList<Flake>()
    private var last = 0L
    private val d = resources.displayMetrics.density

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        flakes.clear()
        if (w <= 0 || h <= 0) return
        val count = ((w.toFloat() * h) / (d * d * 9000f)).toInt().coerceIn(35, 90)
        repeat(count) { flakes += newFlake(w, h, true) }
    }

    private fun newFlake(w: Int, h: Int, anywhere: Boolean): Flake {
        val size = 1.5f + Random.nextFloat() * 3.5f // dp: чем крупнее, тем «ближе» и быстрее
        return Flake(
            x = Random.nextFloat() * w,
            y = if (anywhere) Random.nextFloat() * h else -size * d * 3,
            r = size * d,
            speed = (22f + size * 9f + Random.nextFloat() * 10f) * d,
            drift = (6f + Random.nextFloat() * 14f) * d,
            phase = Random.nextFloat() * 6.28f,
            alpha = (120 + size * 25).toInt().coerceAtMost(235),
            spin = (Random.nextFloat() - 0.5f) * 60f,
            angle = Random.nextFloat() * 60f
        )
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        val t = now / 1000f
        val w = width
        val h = height
        for (i in flakes.indices) {
            val f = flakes[i]
            f.y += f.speed * dt
            f.x += sin(t * 0.9f + f.phase) * f.drift * dt
            if (f.y - f.r > h) {
                flakes[i] = newFlake(w, h, false)
                continue
            }
            if (f.x < -f.r) f.x = w + f.r else if (f.x > w + f.r) f.x = -f.r
            glow.alpha = f.alpha / 4
            f.angle += f.spin * dt
            if (f.r < 2.6f * d) {
                // совсем мелкие — просто искорки, чтобы не рябило
                paint.style = Paint.Style.FILL
                paint.alpha = f.alpha
                canvas.drawCircle(f.x, f.y, f.r * 0.7f, paint)
                paint.style = Paint.Style.STROKE
            } else {
                drawSnowflake(canvas, f)
            }
        }
        postInvalidateOnAnimation()
    }

    /** Шестилучевая снежинка с «веточками» на каждом луче. */
    private fun drawSnowflake(canvas: Canvas, f: Flake) {
        paint.alpha = f.alpha
        paint.strokeWidth = (f.r * 0.22f).coerceAtLeast(1f * d)
        canvas.save()
        canvas.translate(f.x, f.y)
        canvas.rotate(f.angle)
        val r = f.r * 1.6f
        for (i in 0 until 6) {
            canvas.drawLine(0f, 0f, 0f, -r, paint)
            canvas.drawLine(0f, -r * 0.55f, -r * 0.3f, -r * 0.8f, paint)
            canvas.drawLine(0f, -r * 0.55f, r * 0.3f, -r * 0.8f, paint)
            canvas.rotate(60f)
        }
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        last = 0L
        super.onDetachedFromWindow()
    }
}
