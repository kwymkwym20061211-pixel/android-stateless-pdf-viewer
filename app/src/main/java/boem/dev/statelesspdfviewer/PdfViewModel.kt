package boem.dev.statelesspdfviewer

import android.app.Application
import android.content.ContentResolver
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.concurrent.thread

/** 検索に当たったページ。aspect は表示上の 高さ÷幅。 */
data class SearchHit(val page: Int, val rects: List<NormRect>, val aspect: Float)

sealed interface DocumentState {
    data object Loading : DocumentState
    data class PasswordRequired(val wrongPassword: Boolean) : DocumentState
    data class Ready(val fileName: String) : DocumentState
    data object Failed : DocumentState
}

/**
 * 開いている PDF を保持する。画面回転で Activity が作り直されても、
 * パスワードを再入力せずに済むようにメモリ上にだけ持つ（保存はしない）。
 */
class PdfViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow<DocumentState>(DocumentState.Loading)
    val state: StateFlow<DocumentState> = _state

    /** PdfRenderer はスレッドセーフでないため、利用と close はこのロックで排他する */
    val renderLock = Any()

    @Volatile
    var renderer: PdfRenderer? = null
        private set

    // PDFBox の文書もスレッドセーフでないため、以下はすべて textLock で排他する
    private val textLock = Any()
    private var textDocument: PDDocument? = null
    private val pageTexts = HashMap<Int, PageText>()

    /** テキスト抽出用にPDFを読み直す入力。暗号化PDFではメモリ上の復号結果を指す。 */
    private var textSource: (() -> InputStream?)? = null

    @Volatile
    private var closed = false

    private var uri: Uri? = null

    init {
        PDFBoxResourceLoader.init(application)
    }

    fun open(uri: Uri) {
        if (this.uri != null) return
        this.uri = uri
        viewModelScope.launch {
            _state.value = withContext(Dispatchers.IO) { openPlain(uri) }
        }
    }

    fun submitPassword(password: String) {
        val uri = uri ?: return
        if (_state.value !is DocumentState.PasswordRequired) return
        _state.value = DocumentState.Loading
        viewModelScope.launch {
            _state.value = withContext(Dispatchers.IO) { openEncrypted(uri, password) }
        }
    }

    private fun openPlain(uri: Uri): DocumentState {
        val resolver = getApplication<Application>().contentResolver
        return try {
            val descriptor = resolver.openFileDescriptor(uri, "r")
                ?: return DocumentState.Failed
            attach(descriptor) { resolver.openInputStream(uri) }
            DocumentState.Ready(resolveFileName(uri))
        } catch (_: SecurityException) {
            // PdfRenderer はパスワードが必要な PDF で SecurityException を投げる。
            // URI の権限が無い場合も同じ例外なので、読めるかどうかで区別する。
            if (canRead(uri)) DocumentState.PasswordRequired(false) else DocumentState.Failed
        } catch (_: Exception) {
            DocumentState.Failed
        }
    }

    private fun openEncrypted(uri: Uri, password: String): DocumentState {
        val application = getApplication<Application>()
        return try {
            val decrypted = application.contentResolver.openInputStream(uri)
                ?.use { decryptPdf(it, password) }
                ?: return DocumentState.Failed
            val descriptor = openInMemoryFileDescriptor(application, decrypted)
            attach(descriptor) { ByteArrayInputStream(decrypted) }
            DocumentState.Ready(resolveFileName(uri))
        } catch (_: InvalidPasswordException) {
            DocumentState.PasswordRequired(true)
        } catch (_: Exception) {
            DocumentState.Failed
        } catch (_: OutOfMemoryError) {
            DocumentState.Failed
        }
    }

    private fun canRead(uri: Uri): Boolean = try {
        getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.read() } != null
    } catch (_: Exception) {
        false
    }

    /** descriptor の所有権を引き取る。失敗した場合も閉じる。 */
    private fun attach(descriptor: ParcelFileDescriptor, source: () -> InputStream?) {
        val newRenderer = try {
            PdfRenderer(descriptor)
        } catch (e: Exception) {
            descriptor.close()
            throw e
        }
        synchronized(renderLock) {
            if (closed) {
                newRenderer.close()
                return
            }
            renderer = newRenderer
        }
        synchronized(textLock) { textSource = source }
    }

    private fun resolveFileName(uri: Uri): String {
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            getApplication<Application>().contentResolver
                .query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) return cursor.getString(index)
                    }
                }
        }
        return uri.lastPathSegment ?: "PDF"
    }

    // ──────── テキスト ────────

    /** textLock を取得した状態で呼ぶこと */
    private fun documentLocked(): PDDocument? {
        if (closed) return null
        textDocument?.let { return it }
        return textSource?.invoke()?.use { PDDocument.load(it) }?.also { textDocument = it }
    }

    /** 抽出できない場合は null */
    suspend fun pageText(pageIndex: Int): PageText? = withContext(Dispatchers.IO) {
        try {
            synchronized(textLock) {
                pageTexts[pageIndex] ?: documentLocked()
                    ?.let { extractPageText(it, pageIndex) }
                    ?.also { pageTexts[pageIndex] = it }
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** 開けるリンクの一覧。埋め込みリンクを本文中の URL より先に並べる。 */
    suspend fun pageLinks(pageIndex: Int): List<PageLink> {
        val textLinks = pageText(pageIndex)?.let { findTextLinks(it) }.orEmpty()
        val annotationLinks = withContext(Dispatchers.IO) {
            try {
                synchronized(textLock) {
                    documentLocked()?.let { extractAnnotationLinks(it, pageIndex) }.orEmpty()
                }
            } catch (_: Exception) {
                emptyList()
            } catch (_: OutOfMemoryError) {
                emptyList()
            }
        }
        return (annotationLinks + textLinks).filter {
            it.target !is LinkTarget.Url || isOpenableUrl(it.target.url)
        }
    }

    /** query を含むページと、その中の該当箇所 */
    suspend fun search(query: String): List<SearchHit> = withContext(Dispatchers.IO) {
        try {
            val pageCount = synchronized(textLock) { documentLocked()?.numberOfPages } ?: 0
            (0 until pageCount).mapNotNull { pageIndex ->
                ensureActive()
                // 検索中でも選択操作が割り込めるよう、ロックはページ単位で取る
                synchronized(textLock) { searchPageLocked(pageIndex, query) }
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        } catch (_: OutOfMemoryError) {
            emptyList()
        }
    }

    private fun searchPageLocked(pageIndex: Int, query: String): SearchHit? {
        val document = documentLocked() ?: return null
        // 全ページ分を抱え込まないよう、ここでは抽出結果をキャッシュしない
        val text = pageTexts[pageIndex] ?: extractPageText(document, pageIndex)
        val matches = text.matches(query)
        if (matches.isEmpty()) return null
        val page = document.getPage(pageIndex)
        val crop = page.cropBox
        val sideways = page.rotation == 90 || page.rotation == 270
        val aspect = if (sideways) crop.width / crop.height else crop.height / crop.width
        return SearchHit(pageIndex, matches.flatMap { text.rectsOf(it) }, aspect)
    }

    override fun onCleared() {
        closed = true
        // 描画・抽出の完了を待つ必要があるので、メインスレッドの外で閉じる
        thread {
            synchronized(renderLock) {
                renderer?.close()
                renderer = null
            }
            synchronized(textLock) {
                textDocument?.close()
                textDocument = null
                textSource = null
                pageTexts.clear()
            }
        }
    }
}
