package com.manu.reader

import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.preferences.Color as ReadiumColor
import org.readium.r2.navigator.preferences.Theme as ReadiumTheme
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.toAbsoluteUrl
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.security.MessageDigest

@OptIn(ExperimentalReadiumApi::class)
class VisualEpubActivity : AppCompatActivity() {
    private var publication: Publication? = null
    private var navigator: EpubNavigatorFragment? = null
    private var playback: VisualPlaybackController? = null
    private var visibleLocation: EpubVisualLocation? = null
    private var spokenState: ReaderService.State? = null
    private var highlightJob: Job? = null
    private val navigationSync = EpubNavigationSync()

    override fun onCreate(savedInstanceState: Bundle?) {
        supportFragmentManager.fragmentFactory = EpubNavigatorFragment.createDummyFactory()
        super.onCreate(savedInstanceState)
        supportFragmentManager.fragments.forEach { fragment ->
            supportFragmentManager.beginTransaction().remove(fragment).commitNow()
        }
        setContentView(R.layout.activity_visual_epub)
        findViewById<ImageButton>(R.id.visualPlayPause).isEnabled = false
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.visualEpubRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<MaterialToolbar>(R.id.visualEpubToolbar).apply {
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setNavigationContentDescription(R.string.close)
            setNavigationOnClickListener { finish() }
        }
        ThemeMode.bind(this, findViewById(R.id.visualNightMode))
        val previous = findViewById<ImageButton>(R.id.visualEpubPrevious)
        val next = findViewById<ImageButton>(R.id.visualEpubNext)
        val firstPage = findViewById<ImageButton>(R.id.visualEpubFirstPage)
        firstPage.isEnabled = false
        val chapters = findViewById<Button>(R.id.visualEpubChapters)
        firstPage.setOnClickListener {
            publication?.readingOrder?.firstOrNull()?.let { link ->
                navigationSync.expectNavigation()
                navigator?.go(link)
            }
        }
        previous.setOnClickListener { navigationSync.expectNavigation(); navigator?.goBackward() }
        next.setOnClickListener { navigationSync.expectNavigation(); navigator?.goForward() }
        chapters.setOnClickListener {
            val links = publication?.tableOfContents.orEmpty().flatMap(::flattenLinks).filter { !it.title.isNullOrBlank() }
            if (links.isNotEmpty()) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.chapters)
                    .setItems(links.map { it.title }.toTypedArray()) { _, index ->
                        navigationSync.expectNavigation()
                        navigator?.go(links[index])
                    }
                    .show()
            }
        }
        val uri = intent.data ?: run { showError(); return }
        val visibleTextScript = assets.open("visible_epub_text.js").bufferedReader().use { it.readText() }
        playback = VisualPlaybackController(this, uri, findViewById(R.id.visualPlayPause),
            currentPosition = { book -> visibleLocation?.let { epubVisualPosition(book, it) } },
            positionReady = { visibleLocation != null },
            initiallySynchronized = intent.getBooleanExtra(EXTRA_VISUAL_SYNC_VOICE, false),
            onSpokenRange = { state ->
                spokenState = state
                if (state?.playing == true && state.bookUri == uri && state.spokenRange != null) {
                    state.book?.let { textBook ->
                        epubLocatorForSpokenRange(publication ?: return@let, textBook, state.spokenRange)?.let { target ->
                            val currentHref = navigator?.currentLocator?.value?.href?.toString()
                            if (shouldFollowSpokenEpubResource(currentHref, target.href.toString())) {
                                navigator?.go(target)
                            }
                        }
                    }
                }
                updateVoiceHighlight()
            })
        val key = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val preferences = getSharedPreferences("visual_epub", MODE_PRIVATE)
        val savedLocator = preferences.getString(key, null)?.let { saved ->
            runCatching { Locator.fromJSON(JSONObject(saved)) }.getOrNull()
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val book = openVisualEpub(this@VisualEpubActivity, uri)
                    try {
                        val initialVoice = if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_VISUAL_SYNC_VOICE, false)) {
                            playback?.initialVoiceState()?.takeIf { it.bookUri == uri }
                        } else null
                        val voiceLocator = initialVoice?.book?.let { textBook ->
                            epubLocatorForVoice(book, textBook, ReadingTextPosition(initialVoice.position, initialVoice.positionOffset))
                        }
                        withContext(Dispatchers.Main) {
                            if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_VISUAL_SYNC_VOICE, false)) {
                                playback?.setInitialSynchronization(voiceLocator != null)
                            }
                            publication = book
                            lifecycle.withResumed {
                                supportFragmentManager.fragmentFactory = EpubNavigatorFactory(book).createFragmentFactory(
                                    initialLocator = voiceLocator ?: savedLocator,
                                    initialPreferences = visualEpubPreferences(this@VisualEpubActivity),
                                )
                                supportFragmentManager.beginTransaction()
                                    .add(R.id.visualEpubContainer, EpubNavigatorFragment::class.java, Bundle(), "visual_epub")
                                    .commitNow()
                                navigator = supportFragmentManager.findFragmentByTag("visual_epub") as EpubNavigatorFragment
                                updateVoiceHighlight()
                                findViewById<View>(R.id.visualEpubLoading).isVisible = false
                                previous.isEnabled = true
                                next.isEnabled = true
                                firstPage.isEnabled = book.readingOrder.isNotEmpty()
                                chapters.isEnabled = book.tableOfContents.isNotEmpty()
                            }
                            var previousLocation: EpubVisualLocation? = null
                            navigator?.currentLocator?.collectLatest { locator ->
                                preferences.edit().putString(key, locator.toJSON().toString()).apply()
                                visibleLocation = null
                                playback?.refresh()
                                val visibleText = try {
                                    val result = withTimeoutOrNull(1500) { navigator?.evaluateJavascript(visibleTextScript) }
                                    result?.let { JSONTokener(it).nextValue() as? String }
                                } catch (exception: CancellationException) {
                                    throw exception
                                } catch (exception: Exception) {
                                    null
                                }
                                val location = EpubVisualLocation(locator.href.toString(), locator.locations.progression, visibleText)
                                visibleLocation = location
                                if (navigationSync.shouldSync(previousLocation, location)) playback?.onVisiblePageChanged()
                                previousLocation = location
                                playback?.refresh()
                            }
                        }
                    } finally {
                        book.close()
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                showError()
            }
        }
    }

    private fun flattenLinks(link: Link): List<Link> = listOf(link) + link.children.flatMap(::flattenLinks)

    private fun updateVoiceHighlight() {
        val currentNavigator = navigator ?: return
        val currentPublication = publication ?: return
        val state = spokenState
        val textBook = state?.book
        val range = state?.spokenRange
        val locator = if (textBook != null && range != null) epubLocatorForSpokenRange(currentPublication, textBook, range) else null
        highlightJob?.cancel()
        highlightJob = lifecycleScope.launch {
            val decorations = locator?.let {
                listOf(Decoration("voice", it, Decoration.Style.Highlight(ContextCompat.getColor(this@VisualEpubActivity, R.color.brand_selection))))
            }.orEmpty()
            try {
                currentNavigator.applyDecorations(decorations, "voice")
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                android.util.Log.w("VisualEpub", "Unable to highlight the spoken text", exception)
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val bounds = Rect()
            val container = findViewById<View>(R.id.visualEpubContainer)
            if (container != null && container.getGlobalVisibleRect(bounds) && bounds.contains(event.rawX.toInt(), event.rawY.toInt())) {
                navigationSync.expectNavigation()
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in listOf(
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE,
            )) navigationSync.expectNavigation()
        return super.dispatchKeyEvent(event)
    }

    private fun showError() {
        findViewById<View>(R.id.visualEpubLoading).isVisible = false
        findViewById<TextView>(R.id.visualEpubError).apply {
            setText(R.string.visual_epub_error)
            isVisible = true
        }
    }

}

@OptIn(ExperimentalReadiumApi::class)
internal fun visualEpubPreferences(context: Context): EpubPreferences {
    val isDark = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    val background = ContextCompat.getColor(context, if (isDark) R.color.night_background else android.R.color.white)
    val text = ContextCompat.getColor(context, if (isDark) R.color.night_text else R.color.epub_light_text)
    return EpubPreferences(
        theme = if (isDark) ReadiumTheme.DARK else ReadiumTheme.LIGHT,
        backgroundColor = ReadiumColor(background),
        textColor = ReadiumColor(text),
    )
}

internal fun epubLocatorForVoice(publication: Publication, textBook: Book, position: ReadingTextPosition): Locator? {
    val location = epubLocationForVoice(textBook, position, publication.readingOrder.map { it.href.toString() }) ?: return null
    val link = publication.readingOrder.firstOrNull { it.href.toString() == location.href } ?: return null
    return publication.locatorFromLink(link)?.copy(
        locations = Locator.Locations(progression = location.progression),
        text = Locator.Text(before = location.before, highlight = location.highlight),
    )
}

internal fun epubLocatorForSpokenRange(publication: Publication, book: Book, range: SpokenRange): Locator? {
    val paragraph = book.paragraphs.getOrNull(range.paragraph) ?: return null
    val start = range.start.coerceIn(0, paragraph.length)
    val end = range.end.coerceIn(start, paragraph.length)
    if (start == end) return null
    return epubLocatorForVoice(publication, book, ReadingTextPosition(range.paragraph, start))?.copy(
        text = Locator.Text(
            before = paragraph.substring(0, start).takeLast(32).takeIf { it.isNotEmpty() },
            highlight = paragraph.substring(start, end),
            after = paragraph.substring(end).take(32).takeIf { it.isNotEmpty() },
        ),
    )
}

internal suspend fun openVisualEpub(context: Context, uri: Uri): Publication {
    val httpClient = DefaultHttpClient()
    val retriever = AssetRetriever(context.contentResolver, httpClient)
    val opener = PublicationOpener(DefaultPublicationParser(context, httpClient, retriever, pdfFactory = null))
    val asset = retriever.retrieve(requireNotNull(uri.toAbsoluteUrl())).getOrElse { error(it.toString()) }
    val book = opener.open(asset, allowUserInteraction = false).getOrElse { error(it.toString()) }
    if (book.isRestricted || !book.conformsTo(Publication.Profile.EPUB) || book.readingOrder.isEmpty()) {
        book.close()
        error("Unsupported EPUB")
    }
    return book
}