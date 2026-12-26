package boem.dev.statelesspdfviewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import androidx.core.view.children
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 拡大中は、画面に見えている部分だけを表示解像度で描き直して重ねる。
 * ページ全体を拡大解像度で持つとメモリが足りないため。
 */
class DetailRenderer(
    private val recyclerView: ZoomRecyclerView,
    private val scope: CoroutineScope,
    private val renderLock: Any,
    private val renderer: () -> PdfRenderer?
) {
    private var job: Job? = null

    /** 動きが止まってから描き直す */
    fun schedule() {
        job?.cancel()
        job = scope.launch {
            delay(SETTLE_MILLIS)
            val views = recyclerView.children
                .mapNotNull { it.findViewById<PdfPageImageView>(R.id.pageImage) }
                .toList()
            for (view in views) render(view)
        }
    }

    private suspend fun render(view: PdfPageImageView) {
        val area = view.imageArea()
        if (recyclerView.zoom <= 1f || area == null) {
            view.setDetail(null, null)
            return
        }
        // 画像のうち画面内にある範囲（ビュー座標）
        val item = view.parent as android.view.View
        val visible = RectF(0f, 0f, recyclerView.width.toFloat(), recyclerView.height.toFloat())
        visible.offset(-(item.left + item.translationX), -item.top.toFloat())
        if (!visible.intersect(area)) return

        val width = visible.width().roundToInt()
        val height = visible.height().roundToInt()
        if (width <= 0 || height <= 0) return
        val page = view.pageIndex

        val bitmap = withContext(Dispatchers.Default) {
            try {
                synchronized(renderLock) {
                    renderer()?.openPage(page)?.use {
                        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        val scale = area.width() / it.width
                        val matrix = Matrix().apply {
                            setScale(scale, scale)
                            postTranslate(area.left - visible.left, area.top - visible.top)
                        }
                        it.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
        // 描いている間にビューが別のページに使い回されたら捨てる
        if (bitmap == null || view.pageIndex != page) return
        view.setDetail(
            bitmap,
            NormRect(
                (visible.left - area.left) / area.width(), (visible.top - area.top) / area.height(),
                (visible.right - area.left) / area.width(), (visible.bottom - area.top) / area.height()
            )
        )
    }

    private companion object {
        const val SETTLE_MILLIS = 150L
    }
}
