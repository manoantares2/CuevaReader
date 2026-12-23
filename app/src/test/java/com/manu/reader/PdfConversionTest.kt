package com.manu.reader

import android.app.Application
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PdfConversionTest {
    @Test fun extractsPdfTextIntoSections() {
        val application = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(application)
        val file = File.createTempFile("pdftext", ".pdf")
        try {
            PDDocument().use { document ->
                val page = PDPage()
                document.addPage(page)
                PDPageContentStream(document, page).use {
                    it.beginText()
                    it.setFont(PDType1Font.HELVETICA, 12f)
                    it.newLineAtOffset(50f, 700f)
                    it.showText("A readable PDF for CuevaReader.")
                    it.endText()
                }
                document.save(file)
            }
            val sections = ImportViewModel(application).readPdf(file)
            assertEquals(1, sections.size)
            assertTrue(sections.single().paragraphs.joinToString(" ").contains("A readable PDF for CuevaReader."))
            val before = file.readBytes()
            val cacheBefore = application.cacheDir.listFiles().orEmpty().map { it.name }.toSet()
            val uri = Uri.fromFile(file)
            assertTrue(PdfReader.isPdf(application, uri))
            val book = PdfReader.parse(application, uri)
            assertEquals(1, book.chapters.size)
            assertEquals(0, book.chapters.single().start)
            assertEquals("A readable PDF for CuevaReader.", book.paragraphs.single())
            assertArrayEquals(before, file.readBytes())
            assertEquals(cacheBefore, application.cacheDir.listFiles().orEmpty().map { it.name }.toSet())
            assertEquals(book.paragraphs, PdfReader.parse(application, uri).paragraphs)
        } finally { file.delete() }
    }

    @Test fun pdfWithoutTextDoesNotProduceInventedContent() {
        val application = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(application)
        val file = File.createTempFile("pdfblank", ".pdf")
        try {
            PDDocument().use {
                it.addPage(PDPage())
                it.save(file)
            }
            assertTrue(ImportViewModel(application).readPdf(file).isEmpty())
            try {
                PdfReader.parse(application, Uri.fromFile(file))
                fail("Image-only/blank PDF must report missing text")
            } catch (_: IllegalArgumentException) {
                assertTrue(file.exists())
            }
        } finally { file.delete() }
    }

    @Test fun tracksOriginalPageNumbersAcrossPagesWithoutText() {
        val application = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(application)
        val file = File.createTempFile("pdfpages", ".pdf")
        try {
            PDDocument().use { document ->
                repeat(3) { index ->
                    val page = PDPage()
                    document.addPage(page)
                    if (index != 1) {
                        PDPageContentStream(document, page).use {
                            it.beginText()
                            it.setFont(PDType1Font.HELVETICA, 12f)
                            it.newLineAtOffset(50f, 700f)
                            it.showText(if (index == 0) "First page" else "Third page")
                            it.endText()
                        }
                    }
                }
                document.save(file)
            }
            val book = PdfReader.parse(application, Uri.fromFile(file))
            assertEquals(mapOf(0 to 0, 2 to 1), book.pdfPageStarts)
            assertNull(book.pdfPageStarts[1])
            assertEquals("Third page", book.paragraphs[book.pdfPageStarts.getValue(2)])
        } finally { file.delete() }
    }

    @Test fun extractsBoundsForTheSpokenSentenceWithoutGuessingOtherText() {
        val application = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(application)
        val file = File.createTempFile("pdfgeometry", ".pdf")
        try {
            PDDocument().use { document ->
                val page = PDPage()
                document.addPage(page)
                PDPageContentStream(document, page).use {
                    it.beginText()
                    it.setFont(PDType1Font.HELVETICA, 12f)
                    it.newLineAtOffset(50f, 700f)
                    it.showText("First sentence. Second sentence.")
                    it.endText()
                }
                document.save(file)
            }
            val page = requireNotNull(readPdfTextGeometry(application, file, 0))
            val bounds = pdfSentenceBounds(page, "Second sentence.", 0.5)
            assertEquals("Extracted words: ${page.words}", 2, bounds.size)
            assertTrue(bounds.all { it.left >= 50f && it.top > 0f && it.right > it.left && it.bottom > it.top })
            assertTrue(pdfSentenceBounds(page, "Different text.", 0.0).isEmpty())
        } finally { file.delete() }
    }

    @Test fun repeatedPdfSentencesChooseTheOneNearestTheVoiceProgress() {
        val words = listOf("same", "sentence", "other", "same", "sentence").mapIndexed { index, text ->
            PdfTextWord(text, android.graphics.RectF(index.toFloat(), 0f, index + 1f, 1f))
        }
        val page = PdfTextPage(10f, 10f, words)
        assertEquals(0f, pdfSentenceBounds(page, "same sentence", 0.0).first().left)
        assertEquals(3f, pdfSentenceBounds(page, "same sentence", 0.9).first().left)
    }

    @Test fun locatesOneSentenceAcrossTwoPdfLines() {
        val application = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("pdflines", ".pdf")
        try {
            PDFBoxResourceLoader.init(application)
            PDDocument().use { document ->
                val page = PDPage()
                document.addPage(page)
                PDPageContentStream(document, page).use {
                    it.beginText()
                    it.setFont(PDType1Font.HELVETICA, 12f)
                    it.newLineAtOffset(50f, 700f)
                    it.showText("First line")
                    it.newLineAtOffset(0f, -24f)
                    it.showText("second line.")
                    it.endText()
                }
                document.save(file)
            }
            val page = requireNotNull(readPdfTextGeometry(application, file, 0))
            val bounds = pdfSentenceBounds(page, "First line second line.", 0.0)
            assertEquals(4, bounds.size)
            assertTrue(bounds[2].top > bounds[0].top)
        } finally { file.delete() }
    }

    @Test fun rotatedPdfPagesDoNotShowMisalignedHighlights() {
        val application = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("pdfrotated", ".pdf")
        try {
            PDDocument().use { document ->
                document.addPage(PDPage().apply { rotation = 90 })
                document.save(file)
            }
            assertNull(readPdfTextGeometry(application, file, 0))
        } finally { file.delete() }
    }
}