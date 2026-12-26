package boem.dev.statelesspdfviewer

import com.tom_roush.pdfbox.pdmodel.PDDestinationNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.util.Matrix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** 実際に PDF を作り、pdfbox を通して抽出と復号を確かめる */
class PdfBoxTest {

    private fun font(document: PDDocument, vertical: Boolean): PDFont {
        val stream = javaClass.getResourceAsStream(
            "/com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf"
        )!!
        return if (vertical) PDType0Font.loadVertical(document, stream)
        else PDType0Font.load(document, stream)
    }

    private fun PDPageContentStream.show(x: Float, y: Float, text: String, angle: Int = 0) {
        val (a, b) = when (angle) {
            90 -> 0f to 1f
            180 -> -1f to 0f
            270 -> 0f to -1f
            else -> 1f to 0f
        }
        setTextMatrix(Matrix(a, b, -b, a, x, y))
        showText(text)
    }

    private fun createPdf(
        page: PDPage = PDPage(PDRectangle(100f, 100f)),
        vertical: Boolean = false,
        password: String? = null,
        keyBits: Int = 256,
        content: PDPageContentStream.() -> Unit
    ): ByteArray = PDDocument().use { document ->
        document.addPage(page)
        val font = font(document, vertical)
        PDPageContentStream(document, page).use {
            it.beginText()
            it.setFont(font, 10f)
            it.content()
            it.endText()
        }
        if (password != null) {
            val policy = StandardProtectionPolicy("owner", password, AccessPermission())
            policy.encryptionKeyLength = keyBits
            document.protect(policy)
        }
        ByteArrayOutputStream().also { document.save(it) }.toByteArray()
    }

    private fun extract(pdf: ByteArray): PageText =
        PDDocument.load(pdf).use { extractPageText(it, 0) }

    private fun PageText.allText() = textOf(allRange()!!)

    @Test
    fun extractsHorizontalLinesEvenWhenTightlyLeaded() {
        for (pitch in listOf(10f, 12f)) {
            val text = extract(createPdf {
                show(10f, 80f, "Hello world")
                show(10f, 80f - pitch, "second line")
            })
            assertEquals("Hello world\nsecond line", text.allText())
            assertFalse(text.glyphs.any { it.vertical })
        }
    }

    @Test
    fun joinsColumnsOfVerticalFont() {
        val text = extract(createPdf(vertical = true) {
            show(70f, 80f, "ABC")
            show(50f, 80f, "DEF")
        })
        assertEquals("ABC\nDEF", text.allText())
        assertEquals(2, text.rectsOf(text.allRange()!!).size)
    }

    @Test
    fun joinsColumnsOfGlyphsPlacedOneByOne() {
        val text = extract(createPdf {
            for ((x, column) in listOf(70f to "ABC", 50f to "DEF")) {
                column.forEachIndexed { i, c -> show(x, 80f - 10 * i, c.toString()) }
            }
        })
        assertEquals("ABC\nDEF", text.allText())
        assertEquals(2, text.rectsOf(text.allRange()!!).size)
    }

    @Test
    fun placesTextOnRotatedPages() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val page = PDPage(PDRectangle(200f, 400f))
            page.cropBox = PDRectangle(10f, 20f, 100f, 200f)
            page.rotation = rotation
            // 表示上は横書きになるように置き、始点が表示座標の (20, 30) に来るようにする
            val (x, y) = when (rotation) {
                90 -> 40f to 40f
                180 -> 90f to 50f
                270 -> 80f to 200f
                else -> 30f to 190f
            }
            val text = extract(createPdf(page) { show(x, y, "Hello", angle = rotation) })
            assertEquals("Hello", text.allText())

            val rect = text.rectsOf(text.allRange()!!).single()
            val sideways = rotation == 90 || rotation == 270
            val width = if (sideways) 200f else 100f
            val height = if (sideways) 100f else 200f
            assertEquals("rotation=$rotation", 20f, rect.left * width, 0.1f)
            assertEquals("rotation=$rotation", 30f - 8.5f, rect.top * height, 0.1f)
        }
    }

    @Test
    fun extractsUrlAnnotationsOnRotatedAndCroppedPages() {
        for (rotation in listOf(0, 90)) {
            val page = PDPage(PDRectangle(200f, 400f))
            page.cropBox = PDRectangle(10f, 20f, 100f, 200f)
            page.rotation = rotation
            val link = PDAnnotationLink()
            link.rectangle = PDRectangle(20f, 30f, 40f, 10f)
            link.action = PDActionURI().apply { uri = "https://example.com/" }
            page.annotations = listOf(link)

            val links = PDDocument.load(createPdf(page) {}).use { extractAnnotationLinks(it, 0) }

            assertEquals(LinkTarget.Url("https://example.com/"), links.single().target)
            // CropBox 基準で x: 10..50, y: 10..20
            val expected = if (rotation == 0) NormRect(0.1f, 0.9f, 0.5f, 0.95f)
            else NormRect(0.05f, 0.1f, 0.1f, 0.5f)
            val actual = links.single().rects.single()
            assertEquals(expected.left, actual.left, 1e-4f)
            assertEquals(expected.top, actual.top, 1e-4f)
            assertEquals(expected.right, actual.right, 1e-4f)
            assertEquals(expected.bottom, actual.bottom, 1e-4f)
        }
    }

    @Test
    fun resolvesJumpsWithinTheDocument() {
        val bytes = PDDocument().use { document ->
            val pages = List(3) { PDPage(PDRectangle(100f, 100f)).also(document::addPage) }
            fun destination(index: Int) = PDPageFitDestination().apply { page = pages[index] }
            fun link(setUp: PDAnnotationLink.() -> Unit) = PDAnnotationLink().apply {
                rectangle = PDRectangle(10f, 10f, 10f, 10f)
                setUp()
            }
            val names = PDDestinationNameTreeNode()
            names.names = mapOf("chapter" to destination(2))
            document.documentCatalog.names =
                PDDocumentNameDictionary(document.documentCatalog).apply { dests = names }
            pages[0].annotations = listOf(
                link { destination = destination(1) },
                link { action = PDActionGoTo().apply { destination = destination(2) } },
                link { action = PDActionGoTo().apply { destination = PDNamedDestination("chapter") } },
                link { action = PDActionGoTo().apply { destination = PDNamedDestination("missing") } }
            )
            ByteArrayOutputStream().also { document.save(it) }.toByteArray()
        }

        val targets = PDDocument.load(bytes).use { doc ->
            extractAnnotationLinks(doc, 0).map { it.target }
        }

        // 行き先の無いリンクは除く
        assertEquals(listOf(1, 2, 2).map { LinkTarget.Page(it) }, targets)
    }

    @Test
    fun decryptsOnlyWithCorrectPassword() {
        for (bits in listOf(40, 128, 256)) {
            val pdf = createPdf(password = "pw", keyBits = bits) { show(10f, 80f, "secret") }
            assertThrows(InvalidPasswordException::class.java) {
                decryptPdf(pdf.inputStream(), "wrong")
            }
            val decrypted = decryptPdf(pdf.inputStream(), "pw")
            PDDocument.load(decrypted).use { assertFalse(it.isEncrypted) }
            assertTrue(extract(decrypted).allText() == "secret")
        }
    }
}
