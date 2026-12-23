package com.manu.reader

import android.app.Application
import android.net.Uri
import android.view.View
import android.widget.ImageButton
import androidx.appcompat.view.ContextThemeWrapper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.util.getOrElse
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class VisualEpubTest {
    @Test @Config(qualifiers = "notnight")
    fun epubUsesTheLightAppColors() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val preferences = visualEpubPreferences(context)
        assertEquals(org.readium.r2.navigator.preferences.Theme.LIGHT, preferences.theme)
        assertEquals(android.graphics.Color.WHITE, preferences.backgroundColor?.int)
        assertEquals(context.getColor(R.color.epub_light_text), preferences.textColor?.int)
    }

    @Test @Config(qualifiers = "night")
    fun epubUsesTheAppNightColors() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val preferences = visualEpubPreferences(context)
        assertEquals(org.readium.r2.navigator.preferences.Theme.DARK, preferences.theme)
        assertEquals(context.getColor(R.color.night_background), preferences.backgroundColor?.int)
        assertEquals(context.getColor(R.color.night_text), preferences.textColor?.int)
    }

    @Test fun parserRetainsTheResourceBoundariesUsedByReadium() = runBlocking {
        val file = File.createTempFile("sections", ".epub")
        try {
            EpubWriter.write(file, "Book", "en", listOf(
                ConvertedSection("First", listOf("First text")),
                ConvertedSection("Second", listOf("Second text")),
            ))
            val context = RuntimeEnvironment.getApplication()
            val uri = Uri.fromFile(file)
            val textBook = EpubParser.parse(context, uri)
            val visualBook = openVisualEpub(context, uri)
            try {
                val resources = visualBook.readingOrder.map { link ->
                    textBook.epubResources[epubResourceKey(link.href.toString())]
                }
                assertEquals(listOf(EpubTextResource(0, 2), EpubTextResource(2, 4)), resources)
                assertEquals("Second text", textBook.paragraphs[resources[1]!!.endExclusive - 1])
                val location = EpubVisualLocation(visualBook.readingOrder[1].href.toString(), 0.2, "Second text")
                assertEquals(ReadingTextPosition(3), epubVisualPosition(textBook, location))
                val voiceLocator = epubLocatorForVoice(visualBook, textBook, ReadingTextPosition(3, 7))
                assertEquals(visualBook.readingOrder[1].href.toString(), voiceLocator?.href.toString())
                assertEquals("Second ", voiceLocator?.text?.before)
                assertEquals("text", voiceLocator?.text?.highlight)
                val spokenLocator = epubLocatorForSpokenRange(visualBook, textBook, SpokenRange(3, 0, 11, true))
                assertEquals("Second text", spokenLocator?.text?.highlight)
                assertEquals(visualBook.readingOrder[1].href.toString(), spokenLocator?.href.toString())
                assertNull(epubLocatorForSpokenRange(visualBook, textBook, SpokenRange(3, 4, 4, true)))
            } finally {
                visualBook.close()
            }
        } finally { file.delete() }
    }

    @Test fun imageOnlyEpubCanBeOpenedVisuallyWithoutExtractedText() = runBlocking {
        val original = File.createTempFile("text-book", ".epub")
        val imageOnly = File.createTempFile("image-book", ".epub")
        try {
            EpubWriter.write(original, "Images", "en", listOf(ConvertedSection("First", listOf("Text"))))
            ZipFile(original).use { input ->
                ZipOutputStream(imageOnly.outputStream()).use { output ->
                    input.entries().asSequence().forEach { entry ->
                        output.putNextEntry(ZipEntry(entry))
                        if (entry.name == "OEBPS/section0.xhtml") {
                            output.write("""<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Images</title></head><body><img src="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/aS8AAAAASUVORK5CYII="/></body></html>""".toByteArray())
                        } else {
                            input.getInputStream(entry).use { it.copyTo(output) }
                        }
                        output.closeEntry()
                    }
                }
            }
            val context = RuntimeEnvironment.getApplication()
            val uri = Uri.fromFile(imageOnly)
            val bytes = imageOnly.readBytes()
            assertTrue(runCatching { EpubParser.parse(context, uri) }.isFailure)
            val book = openVisualEpub(context, uri)
            try {
                assertEquals("Images", book.metadata.title)
                assertEquals(1, book.readingOrder.size)
                val resource = requireNotNull(book.get(book.readingOrder.single()))
                val html = try {
                    resource.read().getOrElse { error(it.toString()) }.toString(Charsets.UTF_8)
                } finally {
                    resource.close()
                }
                assertTrue(html.contains("<img"))
            } finally {
                book.close()
            }
            assertArrayEquals(bytes, imageOnly.readBytes())
        } finally {
            original.delete()
            imageOnly.delete()
        }
    }

    @Test fun missingDocumentShowsError() {
        val activity = Robolectric.buildActivity(VisualEpubActivity::class.java).setup().get()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.visualEpubError).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.visualEpubLoading).visibility)
        assertFalse(activity.findViewById<ImageButton>(R.id.visualPlayPause).isEnabled)
        assertFalse(activity.findViewById<ImageButton>(R.id.visualEpubFirstPage).isEnabled)
    }
}