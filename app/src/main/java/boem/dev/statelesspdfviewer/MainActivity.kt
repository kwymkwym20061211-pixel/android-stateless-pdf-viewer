package boem.dev.statelesspdfviewer

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import boem.dev.statelesspdfviewer.databinding.ActivityMainBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val viewModel: PdfViewModel by viewModels()
    private lateinit var pageAdapter: PdfPageAdapter
    private lateinit var selection: SelectionController
    private lateinit var linkPopup: LinkPopup
    private var passwordDialog: AlertDialog? = null

    // 選んだファイルの読み取り権限は永続化しない（ステートレス設計）
    private val filePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) openInDocumentTask(uri)
        }

    /** 検索欄かページ欄が開いている間だけ有効 */
    private val closeBarOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (binding.searchBar.visibility == View.VISIBLE) closeSearchBar()
            if (binding.pageBar.visibility == View.VISIBLE) closePageBar()
        }
    }

    private var searchJob: Job? = null
    private var searchResults: List<SearchHit> = emptyList()
    private var currentResultIndex = -1

    private var currentPage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)

        // 後から登録したものが優先されるので、テキスト選択の解除より先に登録する
        onBackPressedDispatcher.addCallback(this, closeBarOnBack)
        setupRecyclerView()
        setupSearchBar()
        setupPageBar()
        openPdfFromIntent()
    }

    private fun setupRecyclerView() {
        selection = createSelectionController()
        linkPopup = createLinkPopup()
        val detailRenderer = DetailRenderer(
            binding.pdfRecyclerView, lifecycleScope, viewModel.renderLock
        ) { viewModel.renderer }
        binding.pdfRecyclerView.onViewportSettled = detailRenderer::schedule
        ScrollAids(binding.pdfRecyclerView, binding.pageIndicator, binding.fastScrollBar)
        pageAdapter = PdfPageAdapter(
            lifecycleScope, viewModel.renderLock, selection, detailRenderer::schedule
        )
        binding.pdfRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = pageAdapter
            isNestedScrollingEnabled = false
            clipToPadding = false
            val bottomPad = resources.displayMetrics.heightPixels / 3
            setPadding(0, 0, 0, bottomPad)
        }
    }

    private fun createLinkPopup(): LinkPopup {
        // 選択解除などより後に登録して、表示中は「戻る」を最優先で受ける
        val dismissOnBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = linkPopup.dismiss()
        }
        onBackPressedDispatcher.addCallback(this, dismissOnBack)
        return LinkPopup(
            binding.pdfRecyclerView, binding.linkPopup, lifecycleScope, viewModel::pageLinks,
            ::scrollToPage
        ) { visible -> dismissOnBack.isEnabled = visible }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        linkPopup.onTouch(event)
        return super.dispatchTouchEvent(event)
    }

    private fun createSelectionController(): SelectionController {
        val recyclerView = binding.pdfRecyclerView
        val onPageTap = { page: Int, x: Float, y: Float, slopX: Float, slopY: Float ->
            linkPopup.onPageTap(page, x, y, slopX, slopY)
        }
        // Android 15 以前は、戻るキーがフローティングメニューに届いて選択が解除される
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) {
            return SelectionController(
                recyclerView, lifecycleScope, viewModel::pageText, {}, onPageTap
            )
        }
        // Android 16 以降（targetSdk 36 以上）は戻るキーが届かないので、選択中はここで受ける
        val clearOnBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = selection.clear()
        }
        onBackPressedDispatcher.addCallback(this, clearOnBack)
        return SelectionController(
            recyclerView, lifecycleScope, viewModel::pageText,
            { hasSelection -> clearOnBack.isEnabled = hasSelection }, onPageTap
        )
    }

    private fun setupSearchBar() {
        binding.searchInput.setOnEditorActionListener { _, actionId, event ->
            val triggered = actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event?.keyCode == KeyEvent.KEYCODE_ENTER
                            && event.action == KeyEvent.ACTION_DOWN)
            if (triggered) {
                startSearch(binding.searchInput.text?.toString().orEmpty())
                hideKeyboard()
                true
            } else {
                false
            }
        }

        binding.prevButton.setOnClickListener { navigateResult(-1) }
        binding.nextButton.setOnClickListener { navigateResult(+1) }
    }

    private fun setupPageBar() {
        binding.pageInput.setOnEditorActionListener { _, actionId, event ->
            val triggered = actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event?.keyCode == KeyEvent.KEYCODE_ENTER
                            && event.action == KeyEvent.ACTION_DOWN)
            if (triggered) {
                goToPage(binding.pageInput.text?.toString().orEmpty())
                hideKeyboard()
                true
            } else {
                false
            }
        }

        binding.prevPageButton.setOnClickListener { navigatePage(-1) }
        binding.nextPageButton.setOnClickListener { navigatePage(+1) }
    }

    private fun openPdfFromIntent() {
        val uri = intent.data
        if (uri == null) {
            showError(getString(R.string.error_no_pdf))
            showOpenFileButton()
            return
        }
        viewModel.open(uri)
        lifecycleScope.launch {
            viewModel.state.collect { render(it) }
        }
    }

    private fun showOpenFileButton() {
        binding.openFileButton.visibility = View.VISIBLE
        binding.openFileButton.setOnClickListener {
            try {
                filePicker.launch(arrayOf("application/pdf"))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.no_file_picker, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * ファイルマネージャーから開いた場合と同じく、PDFごとのタスクで開く。
     * この画面のままで開くと、同じPDFを外から開いたときにウィンドウが二重になる。
     */
    private fun openInDocumentTask(uri: Uri) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        // ファイル未指定の画面はタスク一覧に残さない
        finishAndRemoveTask()
    }

    private fun render(state: DocumentState) {
        passwordDialog?.dismiss()
        passwordDialog = null
        when (state) {
            DocumentState.Loading -> showError(getString(R.string.loading))
            is DocumentState.PasswordRequired -> {
                showError(getString(R.string.password_required))
                showPasswordDialog(state.wrongPassword)
            }
            is DocumentState.Ready -> showDocument(state.fileName)
            DocumentState.Failed -> showError(getString(R.string.error_open_failed))
        }
    }

    private fun showDocument(fileName: String) {
        val renderer = viewModel.renderer ?: return
        val pageCount = renderer.pageCount
        pageAdapter.setRenderer(renderer)

        supportActionBar?.title = fileName
        supportActionBar?.subtitle = getString(R.string.page_count_format, pageCount)

        binding.pdfRecyclerView.visibility = View.VISIBLE
        binding.errorText.visibility = View.GONE
    }

    private fun showPasswordDialog(wrongPassword: Boolean) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setHint(R.string.password_hint)
            // パスワードはどこにも残さない（状態保存と自動入力サービスの対象外にする）
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        val margin = (20 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply {
            setPadding(margin, 0, margin, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.password_required)
            .setMessage(if (wrongPassword) getString(R.string.password_wrong) else null)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                viewModel.submitPassword(input.text.toString())
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .create()
        input.setOnEditorActionListener { _, _, _ ->
            dialog.dismiss()
            viewModel.submitPassword(input.text.toString())
            true
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
        passwordDialog = dialog
    }

    // ──────── メニュー ────────

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != R.id.action_menu) return super.onOptionsItemSelected(item)

        val anchor = binding.toolbar.findViewById<View>(R.id.action_menu) ?: binding.toolbar
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.popup_menu, popup.menu)
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.menu_search -> { toggleSearchBar(); true }
                R.id.menu_page -> { togglePageBar(); true }
                else -> false
            }
        }
        popup.show()
        return true
    }

    // ──────── 検索バー ────────

    private fun toggleSearchBar() {
        if (binding.searchBar.visibility == View.VISIBLE) closeSearchBar() else openSearchBar()
    }

    private fun openSearchBar() {
        if (binding.pageBar.visibility == View.VISIBLE) closePageBar()
        binding.searchBar.visibility = View.VISIBLE
        closeBarOnBack.isEnabled = true
        binding.searchInput.requestFocus()
        showKeyboard(binding.searchInput)
    }

    private fun closeSearchBar() {
        searchJob?.cancel()
        binding.searchBar.visibility = View.GONE
        closeBarOnBack.isEnabled = false
        binding.searchInput.text?.clear()
        clearSearchState()
        hideKeyboard()
    }

    // ──────── ページナビゲーションバー ────────

    private fun togglePageBar() {
        if (binding.pageBar.visibility == View.VISIBLE) closePageBar() else openPageBar()
    }

    private fun openPageBar() {
        if (binding.searchBar.visibility == View.VISIBLE) closeSearchBar()
        binding.pageBar.visibility = View.VISIBLE
        closeBarOnBack.isEnabled = true
        val lm = binding.pdfRecyclerView.layoutManager as? LinearLayoutManager
        currentPage = lm?.findFirstVisibleItemPosition()?.coerceAtLeast(0) ?: 0
        refreshPageUI()
        binding.pageInput.requestFocus()
        binding.pageInput.selectAll()
        showKeyboard(binding.pageInput)
    }

    private fun closePageBar() {
        binding.pageBar.visibility = View.GONE
        closeBarOnBack.isEnabled = false
        binding.pageInput.text?.clear()
        hideKeyboard()
    }

    private fun navigatePage(direction: Int) {
        val pageCount = viewModel.renderer?.pageCount ?: return
        val lm = binding.pdfRecyclerView.layoutManager as? LinearLayoutManager ?: return
        currentPage = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
        currentPage = (currentPage + direction).coerceIn(0, pageCount - 1)
        scrollToPage(currentPage)
        refreshPageUI()
    }

    private fun goToPage(input: String) {
        val pageCount = viewModel.renderer?.pageCount ?: return
        val pageNumber = input.toIntOrNull() ?: return
        currentPage = (pageNumber - 1).coerceIn(0, pageCount - 1)
        scrollToPage(currentPage)
        refreshPageUI()
    }

    private fun refreshPageUI() {
        val pageCount = viewModel.renderer?.pageCount ?: 0
        binding.pageCountText.text = getString(R.string.page_of_total, pageCount)
        binding.pageInput.setText((currentPage + 1).toString())
        binding.pageInput.setSelection(binding.pageInput.text?.length ?: 0)
        binding.prevPageButton.isEnabled = currentPage > 0
        binding.nextPageButton.isEnabled = currentPage < pageCount - 1
    }

    // ──────── テキスト検索 ────────

    private fun startSearch(query: String) {
        searchJob?.cancel()
        clearSearchState()

        if (query.isBlank()) return

        binding.searchResultCount.text = getString(R.string.searching)
        binding.prevButton.isEnabled = false
        binding.nextButton.isEnabled = false

        searchJob = lifecycleScope.launch {
            val results = viewModel.search(query)

            searchResults = results
            currentResultIndex = if (results.isNotEmpty()) 0 else -1
            pageAdapter.showSearch(
                binding.pdfRecyclerView, results.associate { it.page to it.rects }
            )
            refreshSearchUI()

            if (results.isNotEmpty()) {
                scrollToHit(results[0])
            }
        }
    }

    private fun navigateResult(direction: Int) {
        if (searchResults.isEmpty()) return
        currentResultIndex = (currentResultIndex + direction).coerceIn(0, searchResults.size - 1)
        refreshSearchUI()
        scrollToHit(searchResults[currentResultIndex])
    }

    /** ページ内の最初の該当箇所が、画面の上から3分の1あたりに来るように移動する */
    private fun scrollToHit(hit: SearchHit) {
        val recyclerView = binding.pdfRecyclerView
        val first = hit.rects.firstOrNull() ?: return scrollToPage(hit.page)
        linkPopup.dismiss()
        val pageHeight = recyclerView.width * recyclerView.zoom * hit.aspect
        // ページの先頭より上は見せない
        val offset = minOf(0f, recyclerView.height / 3f - first.top * pageHeight)
        recyclerView.panToShow((first.left + first.right) / 2)
        (recyclerView.layoutManager as? LinearLayoutManager)
            ?.scrollToPositionWithOffset(hit.page, offset.toInt())
    }

    private fun scrollToPage(pageIndex: Int) {
        linkPopup.dismiss()
        (binding.pdfRecyclerView.layoutManager as? LinearLayoutManager)
            ?.scrollToPositionWithOffset(pageIndex, 0)
    }

    private fun clearSearchState() {
        pageAdapter.showSearch(binding.pdfRecyclerView, emptyMap())
        searchResults = emptyList()
        currentResultIndex = -1
        binding.searchResultCount.text = ""
        binding.prevButton.isEnabled = false
        binding.nextButton.isEnabled = false
    }

    private fun refreshSearchUI() {
        when {
            searchResults.isEmpty() -> {
                binding.searchResultCount.text = getString(R.string.no_results)
                binding.prevButton.isEnabled = false
                binding.nextButton.isEnabled = false
            }
            else -> {
                binding.searchResultCount.text = getString(
                    R.string.result_format, currentResultIndex + 1, searchResults.size
                )
                binding.prevButton.isEnabled = currentResultIndex > 0
                binding.nextButton.isEnabled = currentResultIndex < searchResults.size - 1
            }
        }
    }

    // ──────── エラー表示 ────────

    private fun showError(message: String) {
        binding.errorText.text = message
        binding.errorText.visibility = View.VISIBLE
        binding.pdfRecyclerView.visibility = View.GONE
    }

    // ──────── キーボード ────────

    private fun showKeyboard(view: View) {
        getSystemService(InputMethodManager::class.java)
            ?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    // ──────── ライフサイクル（ステートレス設計） ────────

    override fun onDestroy() {
        super.onDestroy()
        passwordDialog?.dismiss()
        passwordDialog = null
        searchJob?.cancel()
        selection.clear()
        // PDF 本体は PdfViewModel.onCleared() で閉じる（画面回転では閉じない）
        pageAdapter.release()
        purgeAllCaches()
    }

    private fun purgeAllCaches() {
        cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        externalCacheDir?.listFiles()?.forEach { it.deleteRecursively() }
    }
}
