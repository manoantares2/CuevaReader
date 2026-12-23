package com.manu.reader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.min
import kotlin.math.sqrt

internal data class PdfVisiblePages(val left: Int, val right: Int?)
private data class PdfRenderRequest(val pageIndex: Int, val zoom: Int, val twoPages: Boolean)

internal fun pdfVisiblePages(pageIndex: Int, pageCount: Int, twoPages: Boolean): PdfVisiblePages {
    require(pageIndex in 0 until pageCount)
    val left = if (twoPages) pageIndex - pageIndex % 2 else pageIndex
    return PdfVisiblePages(left, (left + 1).takeIf { twoPages && it < pageCount })
}

internal fun adjacentPdfPage(pageIndex: Int, pageCount: Int, twoPages: Boolean, direction: Int): Int? {
    require(direction == -1 || direction == 1)
    val left = pdfVisiblePages(pageIndex, pageCount, twoPages).left
    return (left + direction * if (twoPages) 2 else 1).takeIf { it in 0 until pageCount }
}

class VisualPdfActivity : AppCompatActivity() {
    private val requests = Channel<PdfRenderRequest>(Channel.CONFLATED)
    private var pageIndex = 0
    private var pageCount = 0
    private var zoom = 1
    private var twoPages = false
    private lateinit var image: ImageView
    private lateinit var secondImage: ImageView
    private lateinit var firstFrame: View
    private lateinit var secondFrame: View
    private lateinit var firstHighlight: PdfHighlightView
    private lateinit var secondHighlight: PdfHighlightView
    private lateinit var loading: View
    private lateinit var error: TextView
    private lateinit var pageNumber: TextView
    private lateinit var pageScroll: PdfPageScrollView
    private lateinit var verticalScroll: ScrollView
    private lateinit var zoomOut: ImageButton
    private lateinit var zoomIn: ImageButton
    private lateinit var twoPagesButton: MaterialButton
    private var playback: VisualPlaybackController? = null
    private var spokenState: ReaderService.State? = null
    private var pdfFile: File? = null
    private var geometryJob: Job? = null
    private var highlightJob: Job? = null
    private var geometryPage: Int? = null
    private val geometryCache = object : LinkedHashMap<Int, PdfTextPage?>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PdfTextPage?>?): Boolean = size > 3
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_visual_pdf)
        findViewById<ImageButton>(R.id.visualPlayPause).isEnabled = false
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.visualPdfRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<MaterialToolbar>(R.id.visualPdfToolbar).apply {
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setNavigationContentDescription(R.string.close)
            setNavigationOnClickListener { finish() }
        }
        ThemeMode.bind(this, findViewById(R.id.visualNightMode))
        image = findViewById(R.id.visualPdfPage)
        secondImage = findViewById(R.id.visualPdfSecondPage)
        firstFrame = findViewById(R.id.visualPdfPageFrame)
        secondFrame = findViewById(R.id.visualPdfSecondPageFrame)
        firstHighlight = findViewById(R.id.visualPdfHighlight)
        secondHighlight = findViewById(R.id.visualPdfSecondHighlight)
        loading = findViewById(R.id.visualPdfLoading)
        error = findViewById(R.id.visualPdfError)
        pageNumber = findViewById(R.id.visualPdfPageNumber)
        pageScroll = findViewById(R.id.visualPdfScroll)
        verticalScroll = findViewById(R.id.visualPdfVerticalScroll)
        zoomOut = findViewById(R.id.visualPdfZoomOut)
        zoomIn = findViewById(R.id.visualPdfZoomIn)
        twoPagesButton = findViewById(R.id.visualPdfTwoPages)
        zoom = (savedInstanceState?.getInt("zoom") ?: 1).coerceIn(1, 3)
        twoPages = savedInstanceState?.getBoolean("two_pages") ?: false
        twoPagesButton.isEnabled = true
        twoPagesButton.isChecked = twoPages
        twoPagesButton.isEnabled = false
        twoPagesButton.addOnCheckedChangeListener { _, checked ->
            twoPages = checked
            pageScroll.scrollTo(0, 0)
            verticalScroll.scrollTo(0, 0)
            requestPage()
        }
        pageScroll.onPageSwipe = ::turnPage
        findViewById<ImageButton>(R.id.visualPdfFirstPage).setOnClickListener { goToPage(0) }
        ViewCompat.addAccessibilityAction(pageScroll, getString(R.string.visual_pdf_previous)) { _, _ -> turnPage(-1) }
        ViewCompat.addAccessibilityAction(pageScroll, getString(R.string.visual_pdf_next)) { _, _ -> turnPage(1) }
        zoomOut.setOnClickListener { zoom--; requestPage() }
        zoomIn.setOnClickListener { zoom++; requestPage() }

        val uri = intent.data
        if (uri == null) {
            showError()
            return
        }
        playback = VisualPlaybackController(this, uri, findViewById(R.id.visualPlayPause),
            currentPosition = { book -> book.pdfPageStarts[pageIndex]?.let { ReadingTextPosition(it) } },
            positionReady = { pageCount > 0 && !error.isVisible },
            initiallySynchronized = intent.getBooleanExtra(EXTRA_VISUAL_SYNC_VOICE, false),
            onSpokenRange = { state ->
                spokenState = state
                if (state?.playing == true && state.bookUri == uri && state.spokenRange != null && pageCount > 0) {
                    val target = state.book?.let { pdfPageForVoice(it, state.spokenRange.paragraph) }
                    if (target != null && shouldFollowSpokenPdfPage(pdfVisiblePages(pageIndex, pageCount, twoPages), target)) {
                        pageIndex = target
                        preferencesForPdf(uri).edit().putInt(uri.toString(), pageIndex).apply()
                        pageScroll.scrollTo(0, 0)
                        verticalScroll.scrollTo(0, 0)
                        requestPage()
                    }
                }
                updateVoiceHighlight()
            })
        val preferences = preferencesForPdf(uri)
        val pageKey = uri.toString()
        pageIndex = savedInstanceState?.getInt("page") ?: preferences.getInt(pageKey, 0)
        val screenWidth = resources.displayMetrics.widthPixels
        lifecycleScope.launch {
            try {
                val initialVoice = if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_VISUAL_SYNC_VOICE, false)) {
                    playback?.initialVoiceState()?.takeIf { it.bookUri == uri }
                } else null
                withContext(Dispatchers.IO) {
                    val file = File.createTempFile("visual-pdf-", ".pdf", cacheDir)
                    try {
                        val input = contentResolver.openInputStream(uri) ?: error("Cannot open PDF")
                        input.use { source ->
                            file.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                var total = 0L
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(total <= 100L * 1024 * 1024)
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        val renderer = try { PdfRenderer(descriptor) } catch (exception: Exception) {
                            descriptor.close()
                            throw exception
                        }
                        renderer.use {
                            require(it.pageCount > 0)
                            withContext(Dispatchers.Main) {
                                pdfFile = file
                                pageCount = it.pageCount
                                if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_VISUAL_SYNC_VOICE, false)) {
                                    val page = initialVoice?.book?.let { book -> pdfPageForVoice(book, initialVoice.position) }
                                    if (page != null) pageIndex = page
                                    playback?.setInitialSynchronization(page != null)
                                }
                                pageIndex = pageIndex.coerceIn(0, pageCount - 1)
                                playback?.refresh()
                                requestPage()
                            }
                            for (request in requests) {
                                val pages = pdfVisiblePages(request.pageIndex, it.pageCount, request.twoPages)
                                fun renderPage(index: Int): Bitmap = it.openPage(index).use { page ->
                                    val targetWidth = screenWidth.toDouble() * request.zoom / if (request.twoPages) 2 else 1
                                    val maxPixels = if (request.twoPages) 8_000_000.0 else 16_000_000.0
                                    val factor = min(targetWidth / page.width, sqrt(maxPixels / (page.width.toDouble() * page.height)))
                                    val width = (page.width * factor).toInt().coerceAtLeast(1)
                                    val height = (page.height * factor).toInt().coerceAtLeast(1)
                                    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                                        try {
                                            bitmap.density = Bitmap.DENSITY_NONE
                                            bitmap.eraseColor(Color.WHITE)
                                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        } catch (exception: Exception) {
                                            bitmap.recycle()
                                            throw exception
                                        }
                                    }
                                }
                                val firstBitmap = renderPage(pages.left)
                                var secondBitmap: Bitmap? = null
                                var displayed = false
                                try {
                                    secondBitmap = pages.right?.let(::renderPage)
                                    withContext(Dispatchers.Main) {
                                        if (request == PdfRenderRequest(pageIndex, zoom, twoPages)) {
                                            image.setImageBitmap(firstBitmap)
                                            firstFrame.layoutParams = firstFrame.layoutParams.apply { width = firstBitmap.width; height = firstBitmap.height }
                                            image.contentDescription = getString(R.string.converted_page, pages.left + 1)
                                            secondImage.setImageBitmap(secondBitmap)
                                            secondFrame.layoutParams = secondFrame.layoutParams.apply {
                                                width = secondBitmap?.width ?: firstBitmap.width
                                                height = secondBitmap?.height ?: firstBitmap.height
                                            }
                                            secondFrame.visibility = when {
                                                secondBitmap != null -> View.VISIBLE
                                                request.twoPages -> View.INVISIBLE
                                                else -> View.GONE
                                            }
                                            pages.right?.let { right -> secondImage.contentDescription = getString(R.string.converted_page, right + 1) }
                                            preferences.edit().putInt(pageKey, request.pageIndex).apply()
                                            loading.isVisible = false
                                            updateControls()
                                            updateVoiceHighlight()
                                            displayed = true
                                        }
                                    }
                                } finally {
                                    if (!displayed) {
                                        firstBitmap.recycle()
                                        secondBitmap?.recycle()
                                    }
                                }
                            }
                        }
                    } finally {
                        file.delete()
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                showError()
            }
        }
    }

    private fun requestPage() {
        if (pageCount == 0) return
        pageIndex = pageIndex.coerceIn(0, pageCount - 1)
        zoom = zoom.coerceIn(1, 3)
        loading.isVisible = true
        firstHighlight.show(null)
        secondHighlight.show(null)
        updateControls()
        requests.trySend(PdfRenderRequest(pageIndex, zoom, twoPages))
    }

    private fun preferencesForPdf(uri: android.net.Uri) = getSharedPreferences("visual_pdf", MODE_PRIVATE)

    private fun updateVoiceHighlight() {
        highlightJob?.cancel()
        firstHighlight.show(null)
        secondHighlight.show(null)
        val state = spokenState ?: run {
            geometryJob?.cancel()
            geometryPage = null
            return
        }
        val book = state.book ?: return
        val range = state.spokenRange ?: return
        val paragraph = book.paragraphs.getOrNull(range.paragraph) ?: return
        val page = pdfPageForVoice(book, range.paragraph) ?: return
        if (pageCount == 0) return
        val visible = pdfVisiblePages(pageIndex, pageCount, twoPages)
        if (page != visible.left && page != visible.right) return
        val file = pdfFile ?: return
        val start = range.start.coerceIn(0, paragraph.length)
        val end = range.end.coerceIn(start, paragraph.length)
        if (start == end) return
        if (!geometryCache.containsKey(page)) {
            if (geometryPage == page && geometryJob?.isActive == true) return
            geometryJob?.cancel()
            geometryPage = page
            geometryJob = lifecycleScope.launch {
                val geometry = withContext(Dispatchers.IO) { runCatching { readPdfTextGeometry(this@VisualPdfActivity, file, page) }.getOrNull() }
                geometryCache[page] = geometry
                geometryPage = null
                updateVoiceHighlight()
            }
            return
        }
        val geometry = geometryCache[page] ?: return
        val firstParagraph = book.pdfPageStarts[page] ?: return
        val nextParagraph = book.pdfPageStarts.values.filter { it > firstParagraph }.minOrNull() ?: book.paragraphs.size
        val pageStart = book.charOffsets[firstParagraph]
        val pageLength = book.charOffsets[nextParagraph] - pageStart
        val progression = if (pageLength > 0) (book.charOffsets[range.paragraph] - pageStart + start).toDouble() / pageLength else 0.0
        val sentence = paragraph.substring(start, end)
        highlightJob = lifecycleScope.launch {
            val bounds = withContext(Dispatchers.Default) { pdfSentenceBounds(geometry, sentence, progression) }
            if (spokenState?.spokenRange != range || pageCount == 0) return@launch
            val current = pdfVisiblePages(pageIndex, pageCount, twoPages)
            if (page == current.left) firstHighlight.show(geometry, bounds)
            else if (page == current.right) secondHighlight.show(geometry, bounds)
        }
    }

    private fun turnPage(direction: Int): Boolean {
        if (pageCount == 0 || error.isVisible) return false
        val target = adjacentPdfPage(pageIndex, pageCount, twoPages, direction) ?: return false
        return goToPage(target)
    }

    private fun goToPage(target: Int): Boolean {
        if (pageCount == 0 || error.isVisible || target !in 0 until pageCount) return false
        pageIndex = target
        intent.data?.let { uri ->
            getSharedPreferences("visual_pdf", MODE_PRIVATE).edit().putInt(uri.toString(), pageIndex).apply()
        }
        playback?.onVisiblePageChanged()
        pageScroll.scrollTo(0, 0)
        verticalScroll.scrollTo(0, 0)
        requestPage()
        return true
    }

    private fun updateControls() {
        val pages = pdfVisiblePages(pageIndex, pageCount, twoPages)
        pageNumber.text = pages.right?.let { getString(R.string.visual_pdf_page_range, pages.left + 1, it + 1, pageCount) }
            ?: getString(R.string.visual_pdf_page_number, pages.left + 1, pageCount)
        zoomOut.isEnabled = zoom > 1
        zoomIn.isEnabled = zoom < 3
        twoPagesButton.isEnabled = true
        findViewById<ImageButton>(R.id.visualPdfFirstPage).isEnabled = true
    }

    private fun showError() {
        loading.isVisible = false
        error.setText(R.string.visual_pdf_error)
        error.isVisible = true
        playback?.refresh()
        zoomOut.isEnabled = false
        zoomIn.isEnabled = false
        twoPagesButton.isEnabled = false
        findViewById<ImageButton>(R.id.visualPdfFirstPage).isEnabled = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", pageIndex)
        outState.putInt("zoom", zoom)
        outState.putBoolean("two_pages", twoPages)
        super.onSaveInstanceState(outState)
    }
}