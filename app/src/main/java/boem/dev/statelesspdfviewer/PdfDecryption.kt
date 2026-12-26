package boem.dev.statelesspdfviewer

import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 暗号化PDFをメモリ上で復号する。
 * パスワードが違う場合は InvalidPasswordException を投げる。
 */
fun decryptPdf(input: InputStream, password: String): ByteArray =
    PDDocument.load(input, password).use { document ->
        document.isAllSecurityToBeRemoved = true
        ByteArrayOutputStream().also { document.save(it) }.toByteArray()
    }
