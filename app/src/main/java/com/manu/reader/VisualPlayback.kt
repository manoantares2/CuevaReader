package com.manu.reader

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import android.widget.ImageButton
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.TooltipCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

internal enum class VisualPlaybackAction { WAIT, PAUSE, SETUP_VOICE, PLAY, LOAD }
internal const val EXTRA_VISUAL_SYNC_VOICE = "com.manu.reader.SYNC_VOICE_POSITION"

internal fun shouldSyncVisualFromVoice(state: ReaderService.State?, uri: Uri): Boolean =
    state?.bookUri == uri && state.book != null && state.failedBookUri != uri && !state.visualPositionUnmapped

internal data class EpubVisualLocation(val href: String, val progression: Double?, val visibleText: String?)
internal data class ReadingTextPosition(val paragraph: Int, val offset: Int = 0)
internal data class EpubVoiceLocation(val href: String, val progression: Double, val before: String?, val highlight: String)

internal class EpubNavigationSync(private val now: () -> Long = SystemClock::uptimeMillis) {
    private var navigationTime: Long? = null

    fun expectNavigation() { navigationTime = now() }

    fun shouldSync(previous: EpubVisualLocation?, current: EpubVisualLocation): Boolean {
        val started = navigationTime ?: return false
        if (now() - started !in 0..5000) {
            navigationTime = null
            return false
        }
        if (previous == current) return false
        navigationTime = null
        return true
    }
}

internal fun pdfPageForVoice(book: Book, position: Int): Int? =
    book.pdfPageStarts.entries.filter { it.value <= position }.maxByOrNull { it.value }?.key

internal fun shouldFollowSpokenPdfPage(visiblePages: PdfVisiblePages, spokenPage: Int): Boolean =
    spokenPage != visiblePages.left && spokenPage != visiblePages.right

internal fun shouldFollowSpokenEpubResource(currentHref: String?, spokenHref: String): Boolean =
    currentHref == null || epubResourceKey(currentHref) != epubResourceKey(spokenHref)

internal fun epubLocationForVoice(book: Book, position: ReadingTextPosition, readingOrder: List<String>): EpubVoiceLocation? {
    if (book.paragraphs.isEmpty() || position.paragraph < 0) return null
    val paragraphIndex = position.paragraph.coerceAtMost(book.paragraphs.lastIndex)
    val paragraph = book.paragraphs[paragraphIndex]
    val href = readingOrder.firstOrNull { candidate ->
        book.epubResources[epubResourceKey(candidate)]?.let { paragraphIndex in it.start until it.endExclusive } == true
    } ?: return null
    val resource = book.epubResources.getValue(epubResourceKey(href))
    val offset = if (position.paragraph > book.paragraphs.lastIndex) (paragraph.length - 1).coerceAtLeast(0)
        else position.offset.coerceIn(0, (paragraph.length - 1).coerceAtLeast(0))
    val total = book.charOffsets[resource.endExclusive] - book.charOffsets[resource.start]
    val progress = if (total > 0) {
        (book.charOffsets[paragraphIndex] - book.charOffsets[resource.start] + offset).toDouble() / total
    } else 0.0
    return EpubVoiceLocation(href, progress.coerceIn(0.0, 1.0),
        paragraph.substring(0, offset).takeLast(32).takeIf { it.isNotEmpty() }, paragraph.substring(offset).take(120))
}

private data class NormalizedText(val text: String, val offsets: IntArray)

private fun normalizeVisibleText(text: String): NormalizedText {
    val normalized = StringBuilder()
    val offsets = IntArray(text.length)
    var offsetCount = 0
    var pendingSpace = -1
    text.forEachIndexed { index, character ->
        if (character.isWhitespace() || character == '\u00a0') {
            if (normalized.isNotEmpty() && pendingSpace < 0) pendingSpace = index
        } else {
            if (pendingSpace >= 0) {
                normalized.append(' ')
                offsets[offsetCount++] = pendingSpace
                pendingSpace = -1
            }
            normalized.append(character)
            offsets[offsetCount++] = index
        }
    }
    return NormalizedText(normalized.toString(), offsets)
}

internal fun epubVisualPosition(book: Book, location: EpubVisualLocation): ReadingTextPosition? {
    val resource = book.epubResources[epubResourceKey(location.href)] ?: return null
    if (resource.start >= resource.endExclusive) return null
    val indices = resource.start until resource.endExclusive
    val firstOffset = book.charOffsets[resource.start]
    val total = book.charOffsets[resource.endExclusive] - firstOffset
    val progress = location.progression?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
    val targetOffset = firstOffset + (total * progress).toInt()
    val visible = normalizeVisibleText(location.visibleText.orEmpty()).text
    if (visible.isNotEmpty()) {
        val lengths = listOf(160, 80, 40, 20, 12).map { minOf(it, visible.length) }.distinct()
        var best: ReadingTextPosition? = null
        var bestLength = 0
        var bestDistance = Int.MAX_VALUE
        indices.forEach { index ->
            val paragraph = normalizeVisibleText(book.paragraphs[index])
            lengths.filter { it >= bestLength }.forEach { length ->
                val prefix = visible.take(length)
                var match = paragraph.text.indexOf(prefix)
                while (match >= 0) {
                    val position = ReadingTextPosition(index, paragraph.offsets[match])
                    val distance = abs(book.charOffsets[index] + position.offset - targetOffset)
                    if (length > bestLength || (length == bestLength && distance < bestDistance)) {
                        best = position
                        bestLength = length
                        bestDistance = distance
                    }
                    match = paragraph.text.indexOf(prefix, match + 1)
                }
            }
        }
        if (best != null) return best
    }
    val paragraph = indices.lastOrNull { book.charOffsets[it] <= targetOffset } ?: resource.start
    return ReadingTextPosition(paragraph, (targetOffset - book.charOffsets[paragraph]).coerceIn(0, (book.paragraphs[paragraph].length - 1).coerceAtLeast(0)))
}

internal fun visualPlaybackAction(state: ReaderService.State, uri: Uri, voiceAvailable: Boolean): VisualPlaybackAction = when {
    state.loading -> VisualPlaybackAction.WAIT
    state.bookUri == uri && state.book != null && (state.playing || state.preparingVoice) -> VisualPlaybackAction.PAUSE
    !voiceAvailable -> VisualPlaybackAction.SETUP_VOICE
    state.bookUri == uri && state.book != null -> VisualPlaybackAction.PLAY
    else -> VisualPlaybackAction.LOAD
}

internal class VisualPlaybackController(
    private val activity: AppCompatActivity,
    private val uri: Uri,
    private val button: ImageButton,
    private val currentPosition: (Book) -> ReadingTextPosition?,
    private val positionReady: () -> Boolean = { true },
    initiallySynchronized: Boolean = false,
    private val onSpokenRange: (ReaderService.State?) -> Unit = {},
) : DefaultLifecycleObserver {
    private var service: ReaderService? = null
    private var stateJob: Job? = null
    private var bound = false
    private var pendingStart = false
    private var awaitingVoice = false
    private var positionSynchronized = initiallySynchronized
    private val initialConnection = CompletableDeferred<ReaderService?>()
    private var lastSpoken: Pair<Book, SpokenRange>? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val reader = (binder as ReaderService.LocalBinder).service
            service = reader
            initialConnection.complete(reader)
            stateJob = activity.lifecycleScope.launch { reader.state.collect { render(reader, it) } }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            stateJob?.cancel()
            service = null
            pendingStart = false
            awaitingVoice = false
            button.isEnabled = false
            updateSpokenRange(null)
        }
    }

    init {
        button.isEnabled = false
        button.setOnClickListener { onClick() }
        activity.lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        bound = activity.bindService(Intent(activity, ReaderService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) initialConnection.complete(null)
    }

    override fun onStop(owner: LifecycleOwner) {
        stateJob?.cancel()
        if (bound) activity.unbindService(connection)
        bound = false
        service = null
        pendingStart = false
        awaitingVoice = false
        button.isEnabled = false
        updateSpokenRange(null)
    }

    private fun onClick() {
        val reader = service ?: return
        when (visualPlaybackAction(reader.state.value, uri, TtsEngines.canStartReading(activity))) {
            VisualPlaybackAction.WAIT -> Unit
            VisualPlaybackAction.PAUSE -> {
                awaitingVoice = false
                reader.pause()
            }
            VisualPlaybackAction.SETUP_VOICE -> Toast.makeText(activity, R.string.visual_voice_unavailable, Toast.LENGTH_LONG).show()
            VisualPlaybackAction.PLAY -> start(reader)
            VisualPlaybackAction.LOAD -> {
                positionSynchronized = false
                pendingStart = true
                reader.loadBook(uri)
            }
        }
    }

    private fun start(reader: ReaderService) {
        val book = reader.state.value.book ?: return
        val position = currentPosition(book)
        if (position == null) {
            Toast.makeText(activity, R.string.visual_voice_page_no_text, Toast.LENGTH_LONG).show()
            return
        }
        if (!positionSynchronized) reader.seekTo(position.paragraph, position.offset)
        positionSynchronized = true
        awaitingVoice = true
        reader.play()
    }

    fun onVisiblePageChanged() {
        val reader = service ?: return
        val state = reader.state.value
        val book = state.book ?: return
        if (state.bookUri != uri) return
        val position = currentPosition(book)
        if (position == null) {
            positionSynchronized = false
            if (state.playing || state.preparingVoice) {
                awaitingVoice = false
                reader.pause()
                Toast.makeText(activity, R.string.visual_voice_page_no_text, Toast.LENGTH_LONG).show()
            }
            reader.markVisualPositionUnmapped()
        } else {
            reader.seekTo(position.paragraph, position.offset)
            positionSynchronized = true
        }
    }

    fun refresh() {
        service?.let { render(it, it.state.value) }
    }

    fun setInitialSynchronization(synchronized: Boolean) {
        positionSynchronized = synchronized
    }

    suspend fun initialVoiceState(): ReaderService.State? =
        withTimeoutOrNull(3000) { initialConnection.await()?.state?.value }

    private fun render(reader: ReaderService, state: ReaderService.State) {
        updateSpokenRange(state.takeIf { it.bookUri == uri && it.playing && it.book != null && it.spokenRange != null })
        if (pendingStart && !state.loading) {
            when {
                state.failedBookUri == uri -> {
                    pendingStart = false
                    Toast.makeText(activity, state.error ?: activity.getString(R.string.visual_voice_no_text), Toast.LENGTH_LONG).show()
                }
                state.bookUri == uri && state.book != null -> {
                    pendingStart = false
                    start(reader)
                    render(reader, reader.state.value)
                    return
                }
            }
        }
        if (awaitingVoice) {
            if (state.bookUri == uri && state.error != null) {
                awaitingVoice = false
                Toast.makeText(activity, state.error, Toast.LENGTH_LONG).show()
            } else if (state.bookUri == uri && state.playing) {
                awaitingVoice = false
            }
        }
        val playing = state.bookUri == uri && (state.playing || state.preparingVoice)
        val description = activity.getString(if (playing) R.string.pause else R.string.visual_voice_play)
        button.isEnabled = !state.loading && !pendingStart && (playing || positionReady())
        button.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        button.contentDescription = description
        TooltipCompat.setTooltipText(button, description)
    }

    private fun updateSpokenRange(state: ReaderService.State?) {
        val key = state?.book?.let { book -> state.spokenRange?.let { book to it } }
        if (key == lastSpoken) return
        lastSpoken = key
        onSpokenRange(state)
    }
}