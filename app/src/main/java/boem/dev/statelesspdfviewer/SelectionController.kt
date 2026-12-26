package boem.dev.statelesspdfviewer

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.core.view.children
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * テキスト選択の状態と、コピー等のフローティングメニュー。
 * 選択は1ページ内に限る。
 */
class SelectionController(
    private val recyclerView: RecyclerView,
    private val scope: CoroutineScope,
    private val loadPageText: suspend (Int) -> PageText?,
    /** 選択の有無が変わりうるときに呼ぶ */
    private val onSelectionChanged: (hasSelection: Boolean) -> Unit,
    /** 選択が無いときのタップ */
    private val onPageTap: (page: Int, x: Float, y: Float, slopX: Float, slopY: Float) -> Unit
) : PdfPageImageView.SelectionListener {

    private class Selection(val page: Int, val text: PageText, var range: IntRange)

    private var selection: Selection? = null
    private var loadJob: Job? = null
    private var actionMode: ActionMode? = null
    private var touching = false

    /** ドラッグ中に動かさない側の範囲 */
    private var fixed: IntRange? = null

    init {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                actionMode?.invalidateContentRect()
            }
        })
    }

    fun highlightFor(page: Int): PageHighlight? {
        val s = selection?.takeIf { it.page == page } ?: return null
        return PageHighlight(
            s.text.rectsOf(s.range),
            verticalStart = s.text.glyphs[s.range.first].vertical,
            verticalEnd = s.text.glyphs[s.range.last].vertical
        )
    }

    fun clear() {
        loadJob?.cancel()
        selection = null
        fixed = null
        actionMode?.finish()
        refreshViews()
    }

    override fun onLongPress(page: Int, x: Float, y: Float, slopX: Float, slopY: Float) {
        clear()
        touching = true
        loadJob = scope.launch {
            val text = loadPageText(page)
            if (text == null || text.isEmpty) {
                toast(R.string.no_text_on_page)
                return@launch
            }
            val index = text.glyphAt(x, y, slopX, slopY) ?: return@launch
            val word = text.wordRange(index)
            selection = Selection(page, text, word)
            fixed = word
            refreshViews()
            if (!touching) showMenu()
        }
    }

    override fun onHandleDown(isStart: Boolean) {
        val s = selection ?: return
        touching = true
        fixed = if (isStart) s.range.last..s.range.last else s.range.first..s.range.first
        actionMode?.finishKeepingSelection()
    }

    override fun onDrag(page: Int, x: Float, y: Float) {
        val s = selection?.takeIf { it.page == page } ?: return
        val anchor = fixed ?: return
        val index = s.text.nearest(x, y) ?: return
        val range = minOf(anchor.first, index)..maxOf(anchor.last, index)
        if (range != s.range) {
            s.range = range
            refreshViews()
        }
    }

    override fun onDragEnd() {
        touching = false
        if (selection != null) showMenu()
    }

    override fun onTap(page: Int, x: Float, y: Float, slopX: Float, slopY: Float) {
        // 選択中のタップは選択解除だけにする
        if (selection != null) clear() else onPageTap(page, x, y, slopX, slopY)
    }

    private fun refreshViews() {
        onSelectionChanged(selection != null)
        recyclerView.children.forEach { child ->
            val view = child.findViewById<PdfPageImageView>(R.id.pageImage) ?: return@forEach
            view.highlight = highlightFor(view.pageIndex)
        }
    }

    // ──────── フローティングメニュー ────────

    private var keepSelection = false

    private fun ActionMode.finishKeepingSelection() {
        keepSelection = true
        finish()
        keepSelection = false
    }

    private fun showMenu() {
        if (actionMode != null) {
            actionMode?.invalidateContentRect()
            return
        }
        actionMode = recyclerView.startActionMode(menuCallback, ActionMode.TYPE_FLOATING)
    }

    private val menuCallback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.add(Menu.NONE, android.R.id.copy, 0, android.R.string.copy)
            menu.add(Menu.NONE, android.R.id.selectAll, 1, android.R.string.selectAll)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val s = selection ?: return false
            return when (item.itemId) {
                android.R.id.copy -> {
                    copy(s.text.textOf(s.range))
                    clear()
                    true
                }
                android.R.id.selectAll -> {
                    s.text.allRange()?.let { s.range = it }
                    refreshViews()
                    mode.invalidateContentRect()
                    true
                }
                else -> false
            }
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            // 戻る操作などでメニューが閉じられたら選択も解除する
            if (!keepSelection && selection != null) {
                selection = null
                refreshViews()
            }
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            val s = selection
            val pageView = recyclerView.children
                .mapNotNull { it.findViewById<PdfPageImageView>(R.id.pageImage) }
                .firstOrNull { it.pageIndex == s?.page }
            val area = pageView?.imageArea()
            if (s == null || pageView == null || area == null) {
                super.onGetContentRect(mode, view, outRect)
                return
            }
            val rects = s.text.rectsOf(s.range)
            val location = IntArray(2).also { pageView.getLocationInWindow(it) }
            val origin = IntArray(2).also { view.getLocationInWindow(it) }
            val left = location[0] - origin[0] + area.left
            val top = location[1] - origin[1] + area.top
            outRect.set(
                (left + rects.minOf { it.left } * area.width()).toInt(),
                (top + rects.minOf { it.top } * area.height()).toInt().coerceIn(0, view.height),
                (left + rects.maxOf { it.right } * area.width()).toInt(),
                (top + rects.maxOf { it.bottom } * area.height()).toInt().coerceIn(0, view.height)
            )
        }
    }

    private fun copy(text: String) {
        recyclerView.context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("PDF", text))
    }

    private fun toast(message: Int) {
        Toast.makeText(recyclerView.context, message, Toast.LENGTH_SHORT).show()
    }
}
