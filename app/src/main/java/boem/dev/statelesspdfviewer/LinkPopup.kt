package boem.dev.statelesspdfviewer

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * リンクをタップしたときの「Jump to …」表示。
 * 誤操作で外へ飛ばないように、この表示を押したときだけ開く。
 *
 * [popup] は [recyclerView] と同じ親に重ねて置くこと。
 */
class LinkPopup(
    private val recyclerView: RecyclerView,
    private val popup: TextView,
    private val scope: CoroutineScope,
    private val loadLinks: suspend (Int) -> List<PageLink>,
    private val jumpToPage: (Int) -> Unit,
    private val onVisibilityChanged: (visible: Boolean) -> Unit
) {

    private var loadJob: Job? = null
    private var target: LinkTarget? = null

    /** いまのタッチは、表示中のポップアップを閉じるために使われた */
    private var touchClosedPopup = false

    init {
        popup.setOnClickListener {
            val chosen = target
            dismiss()
            when (chosen) {
                is LinkTarget.Url -> open(chosen.url)
                is LinkTarget.Page -> jumpToPage(chosen.index)
                null -> Unit
            }
        }
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                // ページ描画に伴う再配置でも呼ばれるので、実際に動いたときだけ閉じる
                if (dx != 0 || dy != 0) dismiss()
            }
        })
    }

    /** ページ上がタップされた。そこにリンクがあれば表示する。 */
    fun onPageTap(page: Int, x: Float, y: Float, slopX: Float, slopY: Float) {
        // 閉じるためのタップでは、そこがリンクでも次を出さない
        if (touchClosedPopup) return
        dismiss()
        loadJob = scope.launch {
            val link = linkAt(loadLinks(page), x, y, slopX, slopY) ?: return@launch
            show(page, link)
        }
    }

    fun dismiss() {
        loadJob?.cancel()
        target = null
        popup.visibility = View.GONE
        onVisibilityChanged(false)
    }

    /** ポップアップの外に触れたら閉じる。画面内のすべてのタッチを渡すこと。 */
    fun onTouch(event: MotionEvent) {
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return
        touchClosedPopup = false
        if (popup.isVisible) {
            val location = IntArray(2).also { popup.getLocationOnScreen(it) }
            val x = event.rawX - location[0]
            val y = event.rawY - location[1]
            if (x >= 0 && y >= 0 && x < popup.width && y < popup.height) return
            touchClosedPopup = true
        }
        dismiss()
    }

    private fun show(page: Int, link: PageLink) {
        val pageView = recyclerView.children
            .mapNotNull { it.findViewById<PdfPageImageView>(R.id.pageImage) }
            .firstOrNull { it.pageIndex == page } ?: return
        val area = pageView.imageArea() ?: return
        val container = popup.parent as View

        target = link.target
        popup.text = popup.context.getString(
            R.string.jump_to,
            when (val t = link.target) {
                is LinkTarget.Url -> t.url
                is LinkTarget.Page -> popup.context.getString(R.string.jump_to_page, t.index + 1)
            }
        )
        popup.measure(
            View.MeasureSpec.makeMeasureSpec(container.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(container.height, View.MeasureSpec.AT_MOST)
        )

        val location = IntArray(2).also { pageView.getLocationInWindow(it) }
        val origin = IntArray(2).also { container.getLocationInWindow(it) }
        val left = location[0] - origin[0] + area.left
        val top = location[1] - origin[1] + area.top
        val linkTop = top + link.rects.minOf { it.top } * area.height()
        val linkBottom = top + link.rects.maxOf { it.bottom } * area.height()
        val centerX = left +
                (link.rects.minOf { it.left } + link.rects.maxOf { it.right }) / 2 * area.width()

        // リンクの上に出し、入らなければ下に出す
        val above = linkTop - popup.measuredHeight
        val y = if (above >= 0) above else linkBottom
        popup.translationX = (centerX - popup.measuredWidth / 2f)
            .coerceIn(0f, maxOf(0f, (container.width - popup.measuredWidth).toFloat()))
        popup.translationY =
            y.coerceIn(0f, maxOf(0f, (container.height - popup.measuredHeight).toFloat()))
        popup.visibility = View.VISIBLE
        onVisibilityChanged(true)
    }

    private fun open(url: String) {
        val context = popup.context
        val uri = Uri.parse(url).normalizeScheme()
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            // このPDFのタスクには積まず、開く側のアプリのタスクにする
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (uri.scheme == "http" || uri.scheme == "https") {
            // リンク先の専用アプリではなく、既定のブラウザで開く。
            // ホストを指定しない URL に対応できるアプリ（＝ブラウザ）に絞って解決させる。
            intent.selector = Intent(Intent.ACTION_VIEW, Uri.fromParts(uri.scheme, "", null))
                .addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.no_app_for_link, Toast.LENGTH_SHORT).show()
        }
    }
}
