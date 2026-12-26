package boem.dev.statelesspdfviewer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.hypot

/** 選択の見た目。座標はページの表示サイズを 1×1 としたもの。 */
data class PageHighlight(
    val rects: List<NormRect>,
    /** 選択の始点・終点が縦書きの列にある */
    val verticalStart: Boolean,
    val verticalEnd: Boolean
)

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
        fun onTap(page: Int, x: Float, y: Float, slopX: Float, slopY: Float)
    }

    var pageIndex = -1
    var listener: SelectionListener? = null

    var highlight: PageHighlight? = null
        set(value) {
            field = value
            invalidate()
        }

    /** テキスト検索に当たった箇所 */
    var searchRects: List<NormRect> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    private var detail: Bitmap? = null
    private var detailRect: NormRect? = null

    /** 拡大時に重ねる、一部分だけの高解像度画像 */
    fun setDetail(bitmap: Bitmap?, rect: NormRect?) {
        detail = bitmap
        detailRect = rect
        invalidate()
    }

    private val density = resources.displayMetrics.density
    private val handleRadius = 10 * density
    private val handleTouchRadius = 24 * density
    private val touchSlop = 8 * density

    private val highlightPaint = Paint().apply { color = 0x553F51B5 }
    private val searchPaint = Paint().apply { color = 0x66FFC107 }
    private val detailPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3F51B5.toInt() }

    private var dragging = false

    // ハンドルは行の外にあるので、指の位置から指している文字までの差を覚えておく
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f

    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val area = imageArea() ?: return true
            listener?.onTap(
                pageIndex,
                (e.x - area.left) / area.width(), (e.y - area.top) / area.height(),
                touchSlop / area.width(), touchSlop / area.height()
            )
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

    /** ハンドルの中心と、そのハンドルが指す行内の点（いずれもビュー座標） */
    private class Handle(val x: Float, val y: Float, val anchorX: Float, val anchorY: Float)

    /** ビューからはみ出すと触れないので内側に収める */
    private fun handle(x: Float, y: Float, anchorX: Float, anchorY: Float) = Handle(
        x.coerceIn(handleRadius, maxOf(handleRadius, width - handleRadius)),
        y.coerceIn(handleRadius, maxOf(handleRadius, height - handleRadius)),
        anchorX, anchorY
    )

    /**
     * 始点と終点のハンドル。
     * 横書きは行の下側の左端と右端、縦書きは始点が列の右上、終点が列の左下。
     */
    private fun handles(shown: PageHighlight, area: RectF): Pair<Handle, Handle> {
        val first = toView(shown.rects.first(), area)
        val last = toView(shown.rects.last(), area)
        val start = if (shown.verticalStart) {
            handle(first.right + handleRadius, first.top, first.centerX(), first.top + 1)
        } else {
            handle(first.left, first.bottom + handleRadius, first.left + 1, first.centerY())
        }
        val end = if (shown.verticalEnd) {
            handle(last.left - handleRadius, last.bottom, last.centerX(), last.bottom - 1)
        } else {
            handle(last.right, last.bottom + handleRadius, last.right - 1, last.centerY())
        }
        return start to end
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val area = imageArea() ?: return
        val bitmap = detail
        val rect = detailRect
        if (bitmap != null && rect != null) {
            canvas.drawBitmap(bitmap, null, toView(rect, area), detailPaint)
        }
        searchRects.forEach { canvas.drawRect(toView(it, area), searchPaint) }
        val shown = highlight?.takeIf { it.rects.isNotEmpty() } ?: return
        shown.rects.forEach { canvas.drawRect(toView(it, area), highlightPaint) }

        val (start, end) = handles(shown, area)
        for (h in listOf(start, end)) {
            canvas.drawCircle(h.x, h.y, handleRadius, handlePaint)
        }
    }

    private fun startDrag(offsetX: Float, offsetY: Float) {
        dragging = true
        dragOffsetX = offsetX
        dragOffsetY = offsetY
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun grabHandle(x: Float, y: Float): Boolean {
        val shown = highlight?.takeIf { it.rects.isNotEmpty() } ?: return false
        val area = imageArea() ?: return false
        val (start, end) = handles(shown, area)
        val toStart = hypot(x - start.x, y - start.y)
        val toEnd = hypot(x - end.x, y - end.y)
        if (minOf(toStart, toEnd) > handleTouchRadius) return false

        val isStart = toStart < toEnd
        val grabbed = if (isStart) start else end
        startDrag(grabbed.anchorX - x, grabbed.anchorY - y)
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
