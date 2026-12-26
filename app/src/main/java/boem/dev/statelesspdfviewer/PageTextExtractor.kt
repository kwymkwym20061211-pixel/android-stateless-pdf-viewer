package boem.dev.statelesspdfviewer

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition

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
