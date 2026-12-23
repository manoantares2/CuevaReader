package com.manu.reader

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.widget.ImageButton
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class VisualPlaybackTest {
    private val currentUri = Uri.parse("content://books/current")
    private val otherUri = Uri.parse("content://books/other")
    private val book = Book("Book", listOf(Chapter("Chapter", 0)), listOf("Text"))

    @Test fun sentenceRangeTracksVoiceOffsetAndHandlesBounds() {
        val paragraph = "First sentence. Second sentence! Third sentence?"
        assertEquals(SpokenRange(2, 0, 16, true), spokenSentence(paragraph, 2, 3))
        val second = requireNotNull(spokenSentence(paragraph, 2, paragraph.indexOf("Second")))
        assertEquals("Second sentence! ", paragraph.substring(second.start, second.end))
        assertEquals(SpokenRange(2, second.start, second.end, true), spokenSentence(paragraph, 2, paragraph.indexOf("sentence!")))
        assertNull(spokenSentence("", 0, 0))
    }

    @Test fun voiceRangeFallbackNarrowsToSentenceAndClearsOnPause() {
        val controller = Robolectric.buildService(ReaderService::class.java).create()
        val service = controller.get()
        val text = "First sentence. Second sentence."
        val textBook = Book("Book", listOf(Chapter("Chapter", 0)), listOf(text))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = textBook, bookUri = currentUri, playing = true)
        ReflectionHelpers.callInstanceMethod<Void>(service, "onUtteranceStart",
            ReflectionHelpers.ClassParameter.from(String::class.java, "0:0"))
        assertEquals(SpokenRange(0, 0, text.length, false), state.value.spokenRange)
        ReflectionHelpers.callInstanceMethod<Void>(service, "onUtteranceRangeStart",
            ReflectionHelpers.ClassParameter.from(String::class.java, "0:0"),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, text.indexOf("Second")))
        val range = requireNotNull(state.value.spokenRange)
        assertTrue(range.isSentence)
        assertEquals("Second sentence.", text.substring(range.start, range.end))
        service.pause()
        assertNull(state.value.spokenRange)
        controller.destroy()
    }

    @Test fun voiceViewDoesNotHighlightTheReportedSentence() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        val activity = controller.get()
        val text = "First sentence. Second sentence."
        val textBook = Book("Book", listOf(Chapter("Chapter", 0)), listOf(text))
        val state = ReaderService.State(book = textBook, bookUri = currentUri, playing = true,
            spokenRange = spokenSentence(text, 0, text.indexOf("Second")))
        ReflectionHelpers.callInstanceMethod<Void>(activity, "render",
            ReflectionHelpers.ClassParameter.from(ReaderService.State::class.java, state))
        val rendered = activity.findViewById<android.widget.TextView>(R.id.paragraphText).text
        assertEquals(text, rendered.toString())
        assertTrue((rendered as? Spanned)?.getSpans(0, rendered.length, BackgroundColorSpan::class.java).isNullOrEmpty())
        controller.destroy()
    }

    @Test fun visualOpeningUsesVoiceOnlyForTheSameMappedBook() {
        val state = ReaderService.State(book = book, bookUri = currentUri, position = 0, positionOffset = 2)
        assertTrue(shouldSyncVisualFromVoice(state, currentUri))
        assertFalse(shouldSyncVisualFromVoice(state, otherUri))
        assertFalse(shouldSyncVisualFromVoice(state.copy(failedBookUri = currentUri), currentUri))
        assertFalse(shouldSyncVisualFromVoice(state.copy(visualPositionUnmapped = true), currentUri))
        assertFalse(shouldSyncVisualFromVoice(null, currentUri))
    }

    @Test fun switchingToVisualKeepsTheSameBooksVoicePlaying() {
        val activityController = Robolectric.buildActivity(MainActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val uri = Uri.fromFile(File("/tmp/current-book.epub"))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = book, bookUri = uri, playing = true)
        ReflectionHelpers.setField(activity, "service", service)
        ReflectionHelpers.callInstanceMethod<Void>(activity, "showVisualBook", ReflectionHelpers.ClassParameter.from(Uri::class.java, uri))
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(VisualEpubActivity::class.java.name, intent.component?.className)
        assertTrue(intent.getBooleanExtra(EXTRA_VISUAL_SYNC_VOICE, false))
        assertTrue(state.value.playing)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun voiceFirstPageButtonSeeksToTheBeginning() {
        val activityController = Robolectric.buildActivity(MainActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val textBook = Book("Book", listOf(Chapter("Chapter", 0)), listOf("First", "Second"))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = textBook, bookUri = currentUri, position = 1, positionOffset = 2)
        ReflectionHelpers.setField(activity, "service", service)
        activity.findViewById<ImageButton>(R.id.firstPage).performClick()
        assertEquals(0, state.value.position)
        assertEquals(0, state.value.positionOffset)
        assertFalse(state.value.playing)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun pdfFirstPageButtonUpdatesPausedVoicePosition() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val textBook = Book("Book", listOf(Chapter("First", 0)), listOf("First", "Last"), mapOf(0 to 0, 4 to 1))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = textBook, bookUri = currentUri, position = 1)
        val visualControl = VisualPlaybackController(activity, currentUri, activity.findViewById(R.id.visualPlayPause),
            currentPosition = { it.pdfPageStarts[ReflectionHelpers.getField<Int>(activity, "pageIndex")]?.let(::ReadingTextPosition) })
        val connection = ReflectionHelpers.getField<ServiceConnection>(visualControl, "connection")
        connection.onServiceConnected(ComponentName(activity, ReaderService::class.java), service.onBind(Intent())!!)
        ReflectionHelpers.setField(activity, "playback", visualControl)
        ReflectionHelpers.setField(activity, "pageCount", 5)
        ReflectionHelpers.setField(activity, "pageIndex", 4)
        activity.findViewById<android.view.View>(R.id.visualPdfError).visibility = android.view.View.GONE
        activity.findViewById<ImageButton>(R.id.visualPdfFirstPage).apply { isEnabled = true; performClick() }
        assertEquals(0, ReflectionHelpers.getField<Int>(activity, "pageIndex"))
        assertEquals(0, state.value.position)
        assertFalse(state.value.playing)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun unmappedVisualPageIsPersistedUntilVoicePositionChanges() {
        val controller = Robolectric.buildService(ReaderService::class.java).create()
        val service = controller.get()
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = book, bookUri = currentUri)
        ReflectionHelpers.setField(service, "currentUri", currentUri)
        service.markVisualPositionUnmapped()
        assertTrue(state.value.visualPositionUnmapped)
        assertTrue(service.getSharedPreferences("reader", 0).getBoolean("visual_unmapped_$currentUri", false))
        service.seekTo(0)
        assertFalse(state.value.visualPositionUnmapped)
        assertFalse(service.getSharedPreferences("reader", 0).getBoolean("visual_unmapped_$currentUri", true))
        controller.destroy()
    }

    @Test fun voicePositionMapsBackToTheOriginalPdfPage() {
        val pdf = Book("Book", listOf(Chapter("First", 0)), listOf("one", "two", "three", "four"),
            pdfPageStarts = mapOf(0 to 0, 2 to 2))
        assertEquals(0, pdfPageForVoice(pdf, 1))
        assertEquals(2, pdfPageForVoice(pdf, 2))
        assertEquals(2, pdfPageForVoice(pdf, 3))
        assertNull(pdfPageForVoice(book, 0))
    }

    @Test fun visualReadersFollowSpokenSectionAndPageButNotEveryUpdate() {
        assertTrue(shouldFollowSpokenEpubResource("Text/chapter-1.xhtml", "Text/chapter-2.xhtml#part"))
        assertFalse(shouldFollowSpokenEpubResource("Text/chapter-2.xhtml", "Text/chapter-2.xhtml#part"))
        assertTrue(shouldFollowSpokenEpubResource(null, "Text/chapter-2.xhtml"))
        assertFalse(shouldFollowSpokenPdfPage(PdfVisiblePages(4, 5), 5))
        assertTrue(shouldFollowSpokenPdfPage(PdfVisiblePages(4, 5), 6))
    }

    @Test fun voicePositionMapsToTheCorrectEpubResourceAndText() {
        val epub = Book("Book", listOf(Chapter("First", 0)), listOf("First", "Start of second page"),
            epubResources = mapOf("first.xhtml" to EpubTextResource(0, 1), "chapter one.xhtml" to EpubTextResource(1, 2)))
        val location = epubLocationForVoice(epub, ReadingTextPosition(1, 9), listOf("first.xhtml", "chapter%20one.xhtml"))
        assertEquals("chapter%20one.xhtml", location?.href)
        assertEquals("Start of ", location?.before)
        assertEquals("second page", location?.highlight)
        assertTrue(location!!.progression > 0.0)
        assertNull(epubLocationForVoice(epub, ReadingTextPosition(1), listOf("first.xhtml")))
        val atEnd = epubLocationForVoice(epub, ReadingTextPosition(2), listOf("first.xhtml", "chapter%20one.xhtml"))
        assertEquals("e", atEnd?.highlight)
    }

    @Test fun openingAnEpubDoesNotOverwriteVoiceProgressWithoutUserNavigation() {
        var time = 0L
        val sync = EpubNavigationSync { time }
        val initial = EpubVisualLocation("chapter.xhtml", 0.3, "Page text")
        val settled = EpubVisualLocation("chapter.xhtml", 0.31, "Page text")
        assertFalse(sync.shouldSync(null, initial))
        assertFalse(sync.shouldSync(initial, settled))
        sync.expectNavigation()
        assertFalse(sync.shouldSync(settled, settled))
        val next = EpubVisualLocation("chapter.xhtml", 0.4, "Next page")
        assertTrue(sync.shouldSync(settled, next))
        assertFalse(sync.shouldSync(next, EpubVisualLocation("chapter.xhtml", 0.41, "Next page")))
        sync.expectNavigation()
        time = 5001
        assertFalse(sync.shouldSync(next, EpubVisualLocation("chapter.xhtml", 0.5, "Later update")))
    }

    @Test fun epubVisibleTextCanBeginInsideTheSameParagraphOnTheNextPage() {
        val paragraph = "First page text. Second page starts here and continues here."
        val epub = Book("Book", listOf(Chapter("Chapter", 0)), listOf(paragraph),
            epubResources = mapOf("chapter.xhtml" to EpubTextResource(0, 1)))
        val first = epubVisualPosition(epub, EpubVisualLocation("chapter.xhtml", 0.0, "First page text."))
        val second = epubVisualPosition(epub, EpubVisualLocation("chapter.xhtml", 0.5, "Second page starts here and continues here."))
        assertEquals(ReadingTextPosition(0, 0), first)
        assertEquals(ReadingTextPosition(0, paragraph.indexOf("Second page")), second)
        assertEquals("Second page starts here and continues here.", speechTextFrom(paragraph, second!!.offset))
    }

    @Test fun epubVisibleTextHandlesWhitespaceAndPassageAcrossChunkBoundaries() {
        val epub = Book("Book", listOf(Chapter("Chapter", 0)),
            listOf("First page. Second\u00a0  page starts here", " and continues in the next chunk."),
            epubResources = mapOf("chapter.xhtml" to EpubTextResource(0, 2)))
        val location = EpubVisualLocation("chapter.xhtml", 0.3, "Second page starts here and continues in the next chunk.")
        val position = epubVisualPosition(epub, location)
        assertEquals(ReadingTextPosition(0, "First page. ".length), position)
    }

    @Test fun epubFallbackUsesPositionWithinLongParagraph() {
        val text = "a".repeat(200) + "b".repeat(200)
        val epub = Book("Book", listOf(Chapter("Chapter", 0)), listOf(text),
            epubResources = mapOf("chapter.xhtml" to EpubTextResource(0, 1)))
        assertEquals(ReadingTextPosition(0, 200), epubVisualPosition(epub, EpubVisualLocation("chapter.xhtml", 0.5, null)))
    }

    @Test fun repeatedVisibleTextUsesTheMatchNearestThePageProgress() {
        val text = "Repeated phrase " + "middle ".repeat(30) + "Repeated phrase ends here."
        val epub = Book("Book", listOf(Chapter("Chapter", 0)), listOf(text),
            epubResources = mapOf("chapter.xhtml" to EpubTextResource(0, 1)))
        val position = epubVisualPosition(epub, EpubVisualLocation("chapter.xhtml", 0.9, "Repeated phrase"))
        assertEquals(ReadingTextPosition(0, text.lastIndexOf("Repeated phrase")), position)
    }

    @Test fun voiceKeepsOffsetOnCurrentParagraphAndClearsItForTheNext() {
        val controller = Robolectric.buildService(ReaderService::class.java).create()
        val service = controller.get()
        val multiParagraphBook = Book("Book", listOf(Chapter("Chapter", 0)), listOf("First page. Second page.", "Next paragraph."))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = multiParagraphBook, bookUri = currentUri, position = 0, positionOffset = 12, playing = true)
        ReflectionHelpers.callInstanceMethod<Void>(service, "onUtteranceStart", ReflectionHelpers.ClassParameter.from(String::class.java, "0:0"))
        assertEquals(12, state.value.positionOffset)
        ReflectionHelpers.callInstanceMethod<Void>(service, "onUtteranceStart", ReflectionHelpers.ClassParameter.from(String::class.java, "0:1"))
        assertEquals(1, state.value.position)
        assertEquals(0, state.value.positionOffset)
        controller.destroy()
    }

    @Test fun voiceEngineReceivesTextBeginningAtTheVisiblePage() {
        val controller = Robolectric.buildService(ReaderService::class.java).create()
        val service = controller.get()
        val paragraph = "First page text. Second page starts here."
        val epub = Book("Book", listOf(Chapter("Chapter", 0)), listOf(paragraph),
            epubResources = mapOf("chapter.xhtml" to EpubTextResource(0, 1)))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = epub, bookUri = currentUri, preparingVoice = true)
        val tts = TextToSpeech(service, null)
        ReflectionHelpers.setField(service, "tts", tts)
        val position = requireNotNull(epubVisualPosition(epub, EpubVisualLocation("chapter.xhtml", 0.5, "Second page starts here.")))
        service.seekTo(position.paragraph, position.offset)
        ReflectionHelpers.callInstanceMethod<Void>(service, "enqueue",
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, position.paragraph),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, TextToSpeech.QUEUE_FLUSH),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, state.value.positionOffset))
        assertEquals(listOf("Second page starts here."), shadowOf(tts).spokenTextList)
        controller.destroy()
    }

    @Test fun voiceRangeUpdatesAndPersistsTheAbsoluteParagraphOffset() {
        val controller = Robolectric.buildService(ReaderService::class.java).create()
        val service = controller.get()
        val text = "First page text. Second page starts here."
        val readingBook = Book("Book", listOf(Chapter("Chapter", 0)), listOf(text))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = readingBook, bookUri = currentUri, position = 0, positionOffset = 17, playing = true)
        ReflectionHelpers.setField(service, "currentUri", currentUri)
        val offsets = ReflectionHelpers.getField<MutableMap<Int, Int>>(service, "utteranceOffsets")
        offsets[0] = 17
        ReflectionHelpers.callInstanceMethod<Void>(service, "onUtteranceRangeStart",
            ReflectionHelpers.ClassParameter.from(String::class.java, "0:0"),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 7))
        assertEquals(24, state.value.positionOffset)
        ReflectionHelpers.callInstanceMethod<Void>(service, "onUtteranceRangeStart",
            ReflectionHelpers.ClassParameter.from(String::class.java, "1:0"),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 1))
        assertEquals(24, state.value.positionOffset)
        service.pause()
        assertEquals(24, service.getSharedPreferences("reader", 0).getInt("pos_offset_$currentUri", -1))
        controller.destroy()
    }

    @Test fun epubPositionUsesTheVisibleTextWithinTheCorrectResource() {
        val epub = Book("Book", listOf(Chapter("First", 0)),
            listOf("Shared text", "First ending", "Shared text", "Second ending"),
            epubResources = mapOf("OEBPS/chapter one.xhtml" to EpubTextResource(2, 4)))
        assertEquals(ReadingTextPosition(2), epubVisualPosition(epub, EpubVisualLocation("OEBPS/chapter%20one.xhtml#section", 0.0, "Shared text")))
        assertEquals(ReadingTextPosition(3), epubVisualPosition(epub, EpubVisualLocation("OEBPS/chapter%20one.xhtml", 0.1, "Second ending")))
        assertEquals(3, epubVisualPosition(epub, EpubVisualLocation("OEBPS/chapter%20one.xhtml", 1.0, null))?.paragraph)
        assertNull(epubVisualPosition(epub, EpubVisualLocation("missing.xhtml", 0.5, "Shared text")))
        val imageOnly = Book("Book", listOf(Chapter("First", 0)), listOf("Text"),
            epubResources = mapOf("image.xhtml" to EpubTextResource(1, 1)))
        assertNull(epubVisualPosition(imageOnly, EpubVisualLocation("image.xhtml", 0.0, null)))
    }

    @Test fun onlyPausesOrResumesTheDisplayedBook() {
        val state = ReaderService.State(book = book, bookUri = currentUri, playing = true)
        assertEquals(VisualPlaybackAction.PAUSE, visualPlaybackAction(state, currentUri, true))
        assertEquals(VisualPlaybackAction.PAUSE, visualPlaybackAction(state, currentUri, false))
        assertEquals(VisualPlaybackAction.LOAD, visualPlaybackAction(state, otherUri, true))
        assertEquals(VisualPlaybackAction.PLAY, visualPlaybackAction(state.copy(playing = false), currentUri, true))
        assertEquals(VisualPlaybackAction.PAUSE, visualPlaybackAction(state.copy(playing = false, preparingVoice = true), currentUri, true))
    }

    @Test fun waitsForLoadingAndRequiresAnAvailableVoice() {
        assertEquals(VisualPlaybackAction.WAIT, visualPlaybackAction(ReaderService.State(loading = true), currentUri, true))
        assertEquals(VisualPlaybackAction.SETUP_VOICE, visualPlaybackAction(ReaderService.State(), currentUri, false))
        assertEquals(VisualPlaybackAction.LOAD, visualPlaybackAction(ReaderService.State(failedBookUri = currentUri), currentUri, true))
    }

    @Test fun pauseCancelsVoicePreparationBeforePlaybackStarts() {
        val controller = Robolectric.buildService(ReaderService::class.java).create()
        val service = controller.get()
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = book, bookUri = currentUri, preparingVoice = true)
        ReflectionHelpers.setField(service, "playWhenReady", true)
        service.togglePlayPause()
        assertFalse(state.value.preparingVoice)
        assertFalse(state.value.playing)
        assertFalse(ReflectionHelpers.getField<Boolean>(service, "playWhenReady"))
        controller.destroy()
    }

    @Test fun missingEngineDoesNotLeaveVoicePreparationActive() {
        val controller = Robolectric.buildService(ReaderService::class.java).create()
        val service = controller.get()
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = book, bookUri = currentUri, visualPositionUnmapped = true)
        assertNull(ReflectionHelpers.getField<Any?>(service, "tts"))
        service.play()
        assertFalse(state.value.preparingVoice)
        assertFalse(state.value.playing)
        assertTrue(state.value.visualPositionUnmapped)
        assertEquals(service.getString(R.string.visual_voice_unavailable), state.value.error)
        controller.destroy()
    }

    @Test fun visualControlTracksAndPausesTheActualService() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = book, bookUri = currentUri, preparingVoice = true)
        ReflectionHelpers.setField(service, "playWhenReady", true)
        val button = activity.findViewById<ImageButton>(R.id.visualPlayPause)
        val visualControl = VisualPlaybackController(activity, currentUri, button, currentPosition = { ReadingTextPosition(0) })
        val connection = ReflectionHelpers.getField<ServiceConnection>(visualControl, "connection")
        connection.onServiceConnected(ComponentName(activity, ReaderService::class.java), service.onBind(Intent())!!)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(button.isEnabled)
        assertEquals(activity.getString(R.string.pause), button.contentDescription.toString())
        button.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(state.value.preparingVoice)
        assertEquals(activity.getString(R.string.visual_voice_play), button.contentDescription.toString())
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun visualHighlightUpdatesOnlyForNewSentencesAndClearsOnPause() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val textBook = Book("Book", listOf(Chapter("Chapter", 0)), listOf("First sentence. Second sentence."))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        val first = SpokenRange(0, 0, 16, true)
        val second = SpokenRange(0, 16, 32, true)
        state.value = ReaderService.State(book = textBook, bookUri = currentUri, playing = true, spokenRange = first)
        val highlights = mutableListOf<SpokenRange?>()
        val visualControl = VisualPlaybackController(activity, currentUri, activity.findViewById(R.id.visualPlayPause),
            currentPosition = { ReadingTextPosition(0) }, onSpokenRange = { highlights += it?.spokenRange })
        val connection = ReflectionHelpers.getField<ServiceConnection>(visualControl, "connection")
        connection.onServiceConnected(ComponentName(activity, ReaderService::class.java), service.onBind(Intent())!!)
        shadowOf(Looper.getMainLooper()).idle()
        state.value = state.value.copy(positionOffset = 5)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(first), highlights)
        state.value = state.value.copy(positionOffset = 17, spokenRange = second)
        shadowOf(Looper.getMainLooper()).idle()
        state.value = state.value.copy(playing = false, spokenRange = null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(first, second, null), highlights)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun extractionFailureIsReportedWithoutStartingAnotherBook() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = book, bookUri = otherUri, failedBookUri = currentUri, error = "No text")
        val visualControl = VisualPlaybackController(activity, currentUri, activity.findViewById(R.id.visualPlayPause), currentPosition = { ReadingTextPosition(0) })
        ReflectionHelpers.setField(visualControl, "pendingStart", true)
        val connection = ReflectionHelpers.getField<ServiceConnection>(visualControl, "connection")
        connection.onServiceConnected(ComponentName(activity, ReaderService::class.java), service.onBind(Intent())!!)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("No text", ShadowToast.getTextOfLatestToast())
        assertFalse(ReflectionHelpers.getField<Boolean>(visualControl, "pendingStart"))
        assertEquals(otherUri, state.value.bookUri)
        assertFalse(state.value.playing)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun pageChangeSeeksActiveVoiceAndPausesWhenPageHasNoText() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val bookWithPages = Book("Book", listOf(Chapter("First", 0)), listOf("First", "Third"), mapOf(0 to 0, 2 to 1))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = bookWithPages, bookUri = currentUri, preparingVoice = true)
        ReflectionHelpers.setField(service, "playWhenReady", true)
        var page = 2
        val visualControl = VisualPlaybackController(activity, currentUri, activity.findViewById(R.id.visualPlayPause),
            currentPosition = { it.pdfPageStarts[page]?.let(::ReadingTextPosition) })
        val connection = ReflectionHelpers.getField<ServiceConnection>(visualControl, "connection")
        connection.onServiceConnected(ComponentName(activity, ReaderService::class.java), service.onBind(Intent())!!)
        shadowOf(Looper.getMainLooper()).idle()
        visualControl.onVisiblePageChanged()
        assertEquals(1, state.value.position)
        assertTrue(state.value.preparingVoice)
        page = 1
        visualControl.onVisiblePageChanged()
        assertFalse(state.value.preparingVoice)
        assertTrue(state.value.visualPositionUnmapped)
        assertEquals(activity.getString(R.string.visual_voice_page_no_text), ShadowToast.getTextOfLatestToast())
        page = 2
        visualControl.onVisiblePageChanged()
        assertFalse(state.value.visualPositionUnmapped)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun pausedVoiceMovesWithoutStartingWhenTheVisiblePageChanges() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val bookWithPages = Book("Book", listOf(Chapter("First", 0)), listOf("First", "Third"), mapOf(0 to 0, 2 to 1))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = bookWithPages, bookUri = currentUri)
        val visualControl = VisualPlaybackController(activity, currentUri, activity.findViewById(R.id.visualPlayPause),
            currentPosition = { it.pdfPageStarts[2]?.let(::ReadingTextPosition) })
        val connection = ReflectionHelpers.getField<ServiceConnection>(visualControl, "connection")
        connection.onServiceConnected(ComponentName(activity, ReaderService::class.java), service.onBind(Intent())!!)
        shadowOf(Looper.getMainLooper()).idle()
        visualControl.onVisiblePageChanged()
        assertEquals(1, state.value.position)
        assertFalse(state.value.playing)
        assertFalse(state.value.preparingVoice)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun startingVoiceSeeksToVisiblePageRatherThanSavedPosition() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val bookWithPages = Book("Book", listOf(Chapter("First", 0)), listOf("First", "Third"), mapOf(0 to 0, 2 to 1))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = bookWithPages, bookUri = currentUri)
        val visualControl = VisualPlaybackController(activity, currentUri, activity.findViewById(R.id.visualPlayPause),
            currentPosition = { it.pdfPageStarts[2]?.let(::ReadingTextPosition) })
        ReflectionHelpers.callInstanceMethod<Void>(visualControl, "start", ReflectionHelpers.ClassParameter.from(ReaderService::class.java, service))
        assertEquals(1, state.value.position)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun resumingTheSamePageKeepsTheCurrentVoiceOffset() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val textBook = Book("Book", listOf(Chapter("Chapter", 0)), listOf("First page text, then further voice progress."))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = textBook, bookUri = currentUri, positionOffset = 16)
        val visualControl = VisualPlaybackController(activity, currentUri, activity.findViewById(R.id.visualPlayPause),
            currentPosition = { ReadingTextPosition(0, 0) }, initiallySynchronized = true)
        ReflectionHelpers.callInstanceMethod<Void>(visualControl, "start", ReflectionHelpers.ClassParameter.from(ReaderService::class.java, service))
        assertEquals(16, state.value.positionOffset)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun failedInitialMappingStartsFromTheVisualPosition() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val textBook = Book("Book", listOf(Chapter("Chapter", 0)), listOf("First page", "Second page"))
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = textBook, bookUri = currentUri, position = 0)
        val visualControl = VisualPlaybackController(activity, currentUri, activity.findViewById(R.id.visualPlayPause),
            currentPosition = { ReadingTextPosition(1) }, initiallySynchronized = true)
        visualControl.setInitialSynchronization(false)
        ReflectionHelpers.callInstanceMethod<Void>(visualControl, "start", ReflectionHelpers.ClassParameter.from(ReaderService::class.java, service))
        assertEquals(1, state.value.position)
        activityController.destroy()
        serviceController.destroy()
    }

    @Test fun failedPageLookupAfterLoadingLeavesPlayButtonUsable() {
        val activityController = Robolectric.buildActivity(VisualPdfActivity::class.java).create()
        val activity = activityController.get()
        val serviceController = Robolectric.buildService(ReaderService::class.java).create()
        val service = serviceController.get()
        val state = ReflectionHelpers.getField<MutableStateFlow<ReaderService.State>>(service, "_state")
        state.value = ReaderService.State(book = book, bookUri = currentUri)
        val button = activity.findViewById<ImageButton>(R.id.visualPlayPause)
        val visualControl = VisualPlaybackController(activity, currentUri, button, currentPosition = { null })
        ReflectionHelpers.setField(visualControl, "pendingStart", true)
        val connection = ReflectionHelpers.getField<ServiceConnection>(visualControl, "connection")
        connection.onServiceConnected(ComponentName(activity, ReaderService::class.java), service.onBind(Intent())!!)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(button.isEnabled)
        assertFalse(state.value.playing)
        assertEquals(activity.getString(R.string.visual_voice_page_no_text), ShadowToast.getTextOfLatestToast())
        activityController.destroy()
        serviceController.destroy()
    }
}