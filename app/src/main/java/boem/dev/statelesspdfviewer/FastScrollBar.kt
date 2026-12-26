package boem.dev.statelesspdfviewer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * 右端のつまみ。誤操作で遠くへ飛ばないよう2段階にする。
 * 普段は隠れていて触れない。[reveal] で数秒だけ現れ、その間につまみを引くと動かせる。
 */
class FastScrollBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    /** つまみが引かれた。0..1 */
    var onDragTo: (fraction: Float) -> Unit = {}

    /** 現在の表示位置。0..1 */
    var currentFraction: () -> Float = { 0f }

    private val density = resources.displayMetrics.density
    private val thumbWidth = 8 * density
    private val thumbHeight = 56 * density
    private val margin = 4 * density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC3F51B5.toInt() }

    private var fraction = 0f
    private var downY = 0f
    private var downFraction = 0f
    private var dragging = false

    private val hide = Runnable { visibility = INVISIBLE }

    private val travel: Float get() = height - thumbHeight

    fun reveal() {
        fraction = currentFraction()
        visibility = VISIBLE
        invalidate()
        restartTimer()
    }

    /** 本文側がスクロールされたら、出ている間はつまみも追従する */
    fun follow() {
        if (visibility != VISIBLE || dragging) return
        fraction = currentFraction()
        invalidate()
    }

    private fun restartTimer() {
        removeCallbacks(hide)
        postDelayed(hide, VISIBLE_MILLIS)
    }

    override fun onDraw(canvas: Canvas) {
        val top = travel * fraction
        val right = width - margin
        canvas.drawRoundRect(
            right - thumbWidth, top, right, top + thumbHeight,
            thumbWidth / 2, thumbWidth / 2, paint
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val top = travel * fraction
                // つまみ以外への操作は下の本文に渡す
                if (event.y < top || event.y > top + thumbHeight) return false
                removeCallbacks(hide)
                parent.requestDisallowInterceptTouchEvent(true)
                downY = event.y
                downFraction = fraction
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(event.y - downY) > touchSlop) dragging = true
                if (dragging && travel > 0) {
                    fraction = (downFraction + (event.y - downY) / travel).coerceIn(0f, 1f)
                    invalidate()
                    onDragTo(fraction)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                restartTimer()
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hide)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val VISIBLE_MILLIS = 3000L
    }
}
