package boem.dev.statelesspdfviewer

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.IOException

/** 1ページ分の文字と表示位置を取り出す */
fun extractPageText(document: PDDocument, pageIndex: Int): PageText {
    val page = document.getPage(pageIndex)
    val cropWidth = page.cropBox.width
    val cropHeight = page.cropBox.height
    val rotation = page.rotation
    val glyphs = mutableListOf<Glyph>()

    val stripper = object : PDFTextStripper() {
        override fun writeString(text: String, textPositions: List<TextPosition>) {
            for (position in textPositions) {
                val matrix = position.textMatrix
                val box = glyphBox(
                    matrix.translateX, matrix.translateY,
                    matrix.getValue(0, 0), matrix.getValue(0, 1),
                    // scalingFactorY は文字が180度回っていると負になる
                    position.widthDirAdj, kotlin.math.abs(matrix.scalingFactorY),
                    cropWidth, cropHeight, rotation
                )
                glyphs.add(Glyph(position.unicode, box))
            }
        }

        override fun writeWordSeparator() {
            glyphs.add(Glyph(" ", null))
        }

        override fun writeLineSeparator() {
            glyphs.add(Glyph("\n", null))
        }
    }
    stripper.startPage = pageIndex + 1
    stripper.endPage = pageIndex + 1
    stripper.getText(document)
    return PageText(joinVerticalRuns(glyphs))
}

/** PDF に埋め込まれたリンク（注釈）を取り出す。URL と文書内ジャンプに対応する。 */
fun extractAnnotationLinks(document: PDDocument, pageIndex: Int): List<PageLink> {
    val page = document.getPage(pageIndex)
    val crop = page.cropBox
    return page.annotations.filterIsInstance<PDAnnotationLink>().mapNotNull { annotation ->
        // 壊れたリンクがあっても他のリンクは使えるようにする
        val target = try {
            linkTarget(document, annotation)
        } catch (_: IOException) {
            null
        } ?: return@mapNotNull null
        val area = annotation.rectangle ?: return@mapNotNull null
        val corners = listOf(
            area.lowerLeftX - crop.lowerLeftX to area.lowerLeftY - crop.lowerLeftY,
            area.upperRightX - crop.lowerLeftX to area.upperRightY - crop.lowerLeftY
        )
        PageLink(target, listOf(displayRect(corners, crop.width, crop.height, page.rotation)))
    }
}

private fun linkTarget(document: PDDocument, annotation: PDAnnotationLink): LinkTarget? {
    val destination = when (val action = annotation.action) {
        is PDActionURI -> return action.uri?.trim()?.let { LinkTarget.Url(it) }
        is PDActionGoTo -> action.destination
        null -> annotation.destination
        else -> null
    }
    val pageDestination = when (destination) {
        is PDPageDestination -> destination
        is PDNamedDestination -> document.documentCatalog.findNamedDestinationPage(destination)
        else -> null
    } ?: return null
    val index = pageDestination.retrievePageNumber()
    return if (index in 0 until document.numberOfPages) LinkTarget.Page(index) else null
}
