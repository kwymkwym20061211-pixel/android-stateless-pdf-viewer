package boem.dev.statelesspdfviewer

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.view.children
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ピンチとダブルタップで拡大できる、縦スクロールのページ一覧。
 *
 * ページのビュー自体を幅広くして横にずらすので、子ビューの座標系はそのまま使える。
 * 横に動かせるのは拡大中だけ。
 */
class ZoomRecyclerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : RecyclerView(context, attrs) {

    var zoom = 1f
        private set
    private var panX = 0f

    /** 表示位置か拡大率が変わり、指も離れたときに呼ぶ */
    var onViewportSettled: () -> Unit = {}

    /** 1回のタップ（ダブルタップの1回目も含む） */
    var onTapAt: (x: Float, y: Float) -> Unit = { _, _ -> }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var lastX = 0f
    private var panning = false
    private var pinched = false

    /** 子（テキスト選択のドラッグ）が指を使っている */
    private var childOwnsTouch = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomTo(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        }
    ).apply { isQuickScaleEnabled = false }

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            onTapAt(e.x, e.y)
            return false
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomTo(if (zoom > 1f) 1f else DOUBLE_TAP_ZOOM, e.x, e.y)
            onViewportSettled()
            return true
        }
    })

    init {
        itemAnimator = null
        addOnChildAttachStateChangeListener(object : OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                // 計測の前に呼ばれるので、値を書き換えるだけでよい
                view.layoutParams.width = pageWidth()
                view.translationX = panX
            }

            override fun onChildViewDetachedFromWindow(view: View) = Unit
        })
        addOnScrollListener(object : OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = onViewportSettled()
        })
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // ページ指定の移動はスクロール通知が来ないことがあるので、配置のたびに知らせる
        if (zoom > 1f) onViewportSettled()
    }

    private fun pageWidth(): Int =
        if (zoom == 1f) ViewGroup.LayoutParams.MATCH_PARENT else (width * zoom).roundToInt()

    /** (focusX, focusY) に見えている箇所を動かさずに拡大率を変える */
    fun zoomTo(target: Float, focusX: Float, focusY: Float) {
        val newZoom = target.coerceIn(1f, MAX_ZOOM)
        if (newZoom == zoom) return
        val ratio = newZoom / zoom
        val anchor = findChildViewUnder(focusX, focusY) ?: getChildAt(0)
        zoom = newZoom
        panX = clampPan(scaledAround(focusX, panX, ratio), width, zoom)
        children.forEach { child ->
            child.layoutParams = child.layoutParams.apply { width = pageWidth() }
            child.translationX = panX
        }
        if (anchor != null) {
            (layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(
                getChildAdapterPosition(anchor),
                scaledAround(focusY, anchor.top.toFloat(), ratio).roundToInt()
            )
        }
    }

    /** 拡大中の横位置を、ページ内の x（0..1）が画面中央に来るように合わせる */
    fun panToShow(x: Float) {
        panX = clampPan(width / 2f - x * width * zoom, width, zoom)
        children.forEach { it.translationX = panX }
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept) childOwnsTouch = true
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.x
            lastX = event.x
            panning = false
            pinched = false
            childOwnsTouch = false
        }
        if (!childOwnsTouch) {
            scaleDetector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !pinched) {
                // 2本指になったらズーム専用にして、スクロールや長押しは取り消す
                pinched = true
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
        }
        val finished = event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
        if (pinched) {
            if (finished) onViewportSettled()
            return true
        }

        if (!childOwnsTouch) {
            tapDetector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_MOVE) pan(event.x)
        }
        val handled = super.dispatchTouchEvent(event)
        if (finished && panning) onViewportSettled()
        return handled
    }

    private fun pan(x: Float) {
        if (zoom <= 1f) return
        if (!panning && abs(x - downX) > touchSlop) {
            panning = true
            lastX = x
        }
        if (!panning) return
        panX = clampPan(panX + x - lastX, width, zoom)
        lastX = x
        children.forEach { it.translationX = panX }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        val vertical = super.onInterceptTouchEvent(e)
        // 横に動かしている間は子のタップ・長押しを取り消す
        // （子はページと一緒に動くので、子からは指が静止して見える）
        return vertical || panning
    }

    private companion object {
        const val MAX_ZOOM = 5f
        const val DOUBLE_TAP_ZOOM = 2.5f
    }
}
