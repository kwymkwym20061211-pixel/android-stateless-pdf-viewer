package boem.dev.statelesspdfviewer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.hypot

/** 選択の見た目。座標はページの表示サイズを 1×1 としたもの。 */
data class PageHighlight(val rects: List<NormRect>)

/**
 * 1ページ分の画像。選択ハイライトとハンドルを描き、長押しとハンドル操作を通知する。
 * 選択の状態そのものは持たない。
 */
class PdfPageImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {

    interface SelectionListener {
        /** slopX / slopY は指の太さ分の許容量 */
        fun onLongPress(page: Int, x: Float, y: Float, slopX: Float, slopY: Float)
        fun onHandleDown(isStart: Boolean)
        fun onDrag(page: Int, x: Float, y: Float)
        fun onDragEnd()
        fun onTap()
    }

    var pageIndex = -1
    var listener: SelectionListener? = null

    var highlight: PageHighlight? = null
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val handleRadius = 10 * density
    private val handleTouchRadius = 24 * density
    private val touchSlop = 8 * density

    private val highlightPaint = Paint().apply { color = 0x553F51B5 }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3F51B5.toInt() }

    private var dragging = false

    // ハンドルは行の下にあるので、指の位置から行の中心までの差を覚えておく
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f

    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            listener?.onTap()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val area = imageArea() ?: return
            startDrag(0f, 0f)
            listener?.onLongPress(
                pageIndex,
                (e.x - area.left) / area.width(), (e.y - area.top) / area.height(),
                touchSlop / area.width(), touchSlop / area.height()
            )
        }
    })

    /** 画像が実際に描かれている領域（ビュー座標） */
    fun imageArea(): RectF? {
        val image = drawable ?: return null
        val area = RectF(0f, 0f, image.intrinsicWidth.toFloat(), image.intrinsicHeight.toFloat())
        imageMatrix.mapRect(area)
        area.offset(paddingLeft.toFloat(), paddingTop.toFloat())
        return if (area.width() > 0 && area.height() > 0) area else null
    }

    private fun toView(rect: NormRect, area: RectF) = RectF(
        area.left + rect.left * area.width(), area.top + rect.top * area.height(),
        area.left + rect.right * area.width(), area.top + rect.bottom * area.height()
    )

    /** ハンドルの中心。ビューからはみ出すと触れないので内側に収める。 */
    private fun handleCenter(x: Float, lineBottom: Float): Pair<Float, Float> =
        x.coerceIn(handleRadius, maxOf(handleRadius, width - handleRadius)) to
                (lineBottom + handleRadius).coerceAtMost(height - handleRadius)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rects = highlight?.rects?.takeIf { it.isNotEmpty() } ?: return
        val area = imageArea() ?: return
        rects.forEach { canvas.drawRect(toView(it, area), highlightPaint) }

        val first = toView(rects.first(), area)
        val last = toView(rects.last(), area)
        for ((x, y) in listOf(handleCenter(first.left, first.bottom), handleCenter(last.right, last.bottom))) {
            canvas.drawCircle(x, y, handleRadius, handlePaint)
        }
    }

    private fun startDrag(offsetX: Float, offsetY: Float) {
        dragging = true
        dragOffsetX = offsetX
        dragOffsetY = offsetY
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun grabHandle(x: Float, y: Float): Boolean {
        val rects = highlight?.rects?.takeIf { it.isNotEmpty() } ?: return false
        val area = imageArea() ?: return false
        val first = toView(rects.first(), area)
        val last = toView(rects.last(), area)
        val start = handleCenter(first.left, first.bottom)
        val end = handleCenter(last.right, last.bottom)
        val toStart = hypot(x - start.first, y - start.second)
        val toEnd = hypot(x - end.first, y - end.second)
        if (minOf(toStart, toEnd) > handleTouchRadius) return false

        val isStart = toStart < toEnd
        val line = if (isStart) first else last
        val anchorX = if (isStart) line.left + 1 else line.right - 1
        startDrag(anchorX - x, line.centerY() - y)
        listener?.onHandleDown(isStart)
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            dragging = false
            if (grabHandle(event.x, event.y)) return true
        }

        if (!dragging) {
            detector.onTouchEvent(event)
            // 長押しが成立した後の指の動きは、次のイベントからドラッグとして扱う
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> imageArea()?.let { area ->
                listener?.onDrag(
                    pageIndex,
                    (event.x + dragOffsetX - area.left) / area.width(),
                    (event.y + dragOffsetY - area.top) / area.height()
                )
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                // GestureDetector の長押し状態を解除する
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                detector.onTouchEvent(cancel)
                cancel.recycle()
                listener?.onDragEnd()
            }
        }
        return true
    }
}
