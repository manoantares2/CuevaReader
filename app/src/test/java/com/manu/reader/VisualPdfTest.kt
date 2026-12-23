package com.manu.reader

import android.app.Application
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.widget.ImageViewCompat
import com.google.android.material.button.MaterialButton
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class VisualPdfTest {
    @Test fun pdfHighlightScalesWithTheRenderedPageAndClears() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val view = PdfHighlightView(context)
        view.layout(0, 0, 400, 600)
        val geometry = PdfTextPage(200f, 300f, emptyList())
        view.show(geometry, listOf(RectF(10f, 20f, 50f, 30f)))
        val canvas = Canvas()
        view.draw(canvas)
        val drawn = shadowOf(canvas).lastDrawnRect
        assertEquals(20f, drawn.left)
        assertEquals(40f, drawn.top)
        assertEquals(100f, drawn.right)
        assertEquals(60f, drawn.bottom)
        view.show(null)
        val cleared = Canvas()
        view.draw(cleared)
        assertEquals(0, shadowOf(cleared).rectPaintHistoryCount)
    }

    @Test fun spreadsPairOddPagesWithTheFollowingEvenPage() {
        assertEquals(PdfVisiblePages(0, 1), pdfVisiblePages(0, 5, true))
        assertEquals(PdfVisiblePages(0, 1), pdfVisiblePages(1, 5, true))
        assertEquals(PdfVisiblePages(2, 3), pdfVisiblePages(2, 5, true))
        assertEquals(PdfVisiblePages(2, 3), pdfVisiblePages(3, 5, true))
        assertEquals(PdfVisiblePages(4, null), pdfVisiblePages(4, 5, true))
        assertEquals(PdfVisiblePages(1, null), pdfVisiblePages(1, 5, false))
    }

    @Test fun spreadNavigationSkipsTheCurrentPairAndRespectsEnds() {
        assertNull(adjacentPdfPage(0, 5, true, -1))
        assertNull(adjacentPdfPage(1, 5, true, -1))
        assertEquals(2, adjacentPdfPage(1, 5, true, 1))
        assertEquals(0, adjacentPdfPage(3, 5, true, -1))
        assertEquals(4, adjacentPdfPage(3, 5, true, 1))
        assertNull(adjacentPdfPage(4, 5, true, 1))
        assertEquals(2, adjacentPdfPage(1, 5, false, 1))
    }

    @Test fun visualAccessAndFailureAreOutsideVoiceSetup() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val root = LayoutInflater.from(context).inflate(R.layout.activity_main, null)
        val openButton = root.findViewById<View>(R.id.openBook)
        val failedButton = root.findViewById<View>(R.id.openFailedPdf)
        val error = root.findViewById<View>(R.id.errorText)
        assertSame(openButton.parent, failedButton.parent)
        assertSame(openButton.parent, error.parent)
        assertSame(openButton.parent, root.findViewById<View>(R.id.loading).parent)
        assertNotSame(root.findViewById<ViewGroup>(R.id.readerSection), openButton.parent)
        assertEquals(View.VISIBLE, openButton.visibility)
        assertEquals(View.GONE, failedButton.visibility)
    }

    @Test fun lightAndDarkThemeActionsAreAvailableInBothVisualReaders() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val epub = LayoutInflater.from(context).inflate(R.layout.activity_visual_epub, null)
        val pdf = LayoutInflater.from(context).inflate(R.layout.activity_visual_pdf, null)
        listOf(epub.findViewById<ImageButton>(R.id.visualNightMode), pdf.findViewById<ImageButton>(R.id.visualNightMode)).forEach { button ->
            ThemeMode.bind(Robolectric.buildActivity(VisualPdfActivity::class.java).get(), button)
            assertTrue(button.isClickable)
            assertTrue(button.contentDescription == context.getString(R.string.dark_mode) ||
                button.contentDescription == context.getString(R.string.light_mode))
        }
    }

    @Test @Config(qualifiers = "notnight")
    fun firstPageIconUsesTheProvidedLightColorsWithoutTint() {
        assertFirstPageIconColor(Color.rgb(65, 100, 113))
    }

    @Test @Config(qualifiers = "night")
    fun firstPageIconUsesTheProvidedDarkColorsWithoutTint() {
        assertFirstPageIconColor(Color.rgb(218, 165, 32))
    }

    private fun assertFirstPageIconColor(expectedColor: Int) {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        listOf(
            R.layout.activity_main to R.id.firstPage,
            R.layout.activity_visual_epub to R.id.visualEpubFirstPage,
            R.layout.activity_visual_pdf to R.id.visualPdfFirstPage,
        ).forEach { (layout, id) ->
            val button = LayoutInflater.from(context).inflate(layout, null).findViewById<ImageButton>(id)
            assertNull(ImageViewCompat.getImageTintList(button))
            val bitmap = context.resources.openRawResource(R.drawable.ic_first_page).use(ImageIO::read)
            assertTrue((0 until bitmap.width).any { x ->
                (0 until bitmap.height).any { y ->
                    val actual = bitmap.getRGB(x, y)
                    Color.alpha(actual) == 255 &&
                        kotlin.math.abs(Color.red(actual) - Color.red(expectedColor)) <= 35 &&
                        kotlin.math.abs(Color.green(actual) - Color.green(expectedColor)) <= 35 &&
                        kotlin.math.abs(Color.blue(actual) - Color.blue(expectedColor)) <= 35
                }
            })
            assertTrue((0 until bitmap.width).any { x ->
                (0 until bitmap.height).any { y -> bitmap.getRGB(x, y) == Color.WHITE }
            })
        }
    }

    @Test fun voiceControlsFitOnA320DpScreen() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val root = LayoutInflater.from(context).inflate(R.layout.activity_main, null)
        val controls = root.findViewById<ViewGroup>(R.id.controls)
        controls.visibility = View.VISIBLE
        val density = context.resources.displayMetrics.density
        controls.measure(
            View.MeasureSpec.makeMeasureSpec((288 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((100 * density).toInt(), View.MeasureSpec.AT_MOST),
        )
        assertEquals(6, controls.childCount)
        for (index in 0 until controls.childCount) {
            assertTrue(controls.getChildAt(index).measuredWidth >= (48 * density).toInt())
        }
    }

    @Test fun missingDocumentShowsErrorAndDisablesControls() {
        val activity = Robolectric.buildActivity(VisualPdfActivity::class.java).setup().get()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.visualPdfError).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.visualPdfLoading).visibility)
        listOf(R.id.visualPdfZoomIn, R.id.visualPdfZoomOut).forEach {
            assertFalse(activity.findViewById<ImageButton>(it).isEnabled)
        }
        assertFalse(activity.findViewById<MaterialButton>(R.id.visualPdfTwoPages).isEnabled)
        assertFalse(activity.findViewById<ImageButton>(R.id.visualPlayPause).isEnabled)
        assertFalse(activity.findViewById<ImageButton>(R.id.visualPdfFirstPage).isEnabled)
    }

    @Test fun visualControlsSharePrimaryColorAndTwoPageButtonHasNoOutline() {
        val activity = Robolectric.buildActivity(VisualPdfActivity::class.java).setup().get()
        val mode = activity.findViewById<MaterialButton>(R.id.visualPdfTwoPages)
        val zoomIn = activity.findViewById<ImageButton>(R.id.visualPdfZoomIn)
        val zoomOut = activity.findViewById<ImageButton>(R.id.visualPdfZoomOut)
        assertEquals(0, mode.strokeWidth)
        val primary = requireNotNull(ImageViewCompat.getImageTintList(zoomIn)).defaultColor
        assertEquals(primary, requireNotNull(ImageViewCompat.getImageTintList(zoomOut)).defaultColor)
        assertEquals(primary, requireNotNull(mode.iconTint).defaultColor)
        val icon = requireNotNull(mode.icon)
        assertTrue(icon.isStateful)
        mode.isEnabled = true
        val inactive = icon.current
        mode.isChecked = true
        assertNotSame(inactive, icon.current)
    }

    @Test fun switchingToSpreadsKeepsTheCurrentPageAndSwipeMovesByPairs() {
        val activity = Robolectric.buildActivity(VisualPdfActivity::class.java).setup().get()
        ReflectionHelpers.setField(activity, "pageCount", 5)
        ReflectionHelpers.setField(activity, "pageIndex", 1)
        activity.findViewById<View>(R.id.visualPdfError).visibility = View.GONE
        val toggle = activity.findViewById<MaterialButton>(R.id.visualPdfTwoPages)
        val counter = activity.findViewById<TextView>(R.id.visualPdfPageNumber)
        val scroll = activity.findViewById<PdfPageScrollView>(R.id.visualPdfScroll)
        toggle.isEnabled = true
        toggle.performClick()
        assertTrue(toggle.isChecked)
        assertEquals(1, ReflectionHelpers.getField<Int>(activity, "pageIndex"))
        assertEquals(activity.getString(R.string.visual_pdf_page_range, 1, 2, 5), counter.text.toString())
        assertTrue(scroll.onPageSwipe!!.invoke(1))
        assertEquals(2, ReflectionHelpers.getField<Int>(activity, "pageIndex"))
        assertEquals(activity.getString(R.string.visual_pdf_page_range, 3, 4, 5), counter.text.toString())
        assertTrue(scroll.onPageSwipe!!.invoke(1))
        assertEquals(activity.getString(R.string.visual_pdf_page_number, 5, 5), counter.text.toString())
        assertFalse(scroll.onPageSwipe!!.invoke(1))
        val firstPage = activity.findViewById<ImageButton>(R.id.visualPdfFirstPage)
        assertTrue(firstPage.isEnabled)
        firstPage.performClick()
        assertEquals(0, ReflectionHelpers.getField<Int>(activity, "pageIndex"))
        assertEquals(activity.getString(R.string.visual_pdf_page_range, 1, 2, 5), counter.text.toString())
        toggle.performClick()
        assertEquals(activity.getString(R.string.visual_pdf_page_number, 1, 5), counter.text.toString())
    }

    @Test fun twoPageModeSurvivesActivityRecreation() {
        val controller = Robolectric.buildActivity(VisualPdfActivity::class.java).setup()
        val activity = controller.get()
        val toggle = activity.findViewById<MaterialButton>(R.id.visualPdfTwoPages)
        toggle.isEnabled = true
        toggle.performClick()
        val savedState = Bundle()
        controller.saveInstanceState(savedState).pause().stop().destroy()
        val restored = Robolectric.buildActivity(VisualPdfActivity::class.java).create(savedState).start().resume().get()
        assertTrue(restored.findViewById<MaterialButton>(R.id.visualPdfTwoPages).isChecked)
    }

    @Test fun horizontalSwipeTurnsPagesButVerticalAndShortGesturesDoNot() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val view = PdfPageScrollView(context)
        val directions = mutableListOf<Int>()
        view.onPageSwipe = { direction -> directions += direction; true }
        val distance = 100 * context.resources.displayMetrics.density
        fun swipe(startX: Float, startY: Float, endX: Float, endY: Float) {
            listOf(
                MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, startX, startY, 0),
                MotionEvent.obtain(0, 50, MotionEvent.ACTION_MOVE, (startX + endX) / 2, (startY + endY) / 2, 0),
                MotionEvent.obtain(0, 100, MotionEvent.ACTION_UP, endX, endY, 0),
            ).forEach { event -> view.dispatchTouchEvent(event); event.recycle() }
        }
        swipe(distance, 0f, 0f, 0f)
        swipe(0f, 0f, distance, 0f)
        swipe(0f, 0f, distance, distance)
        swipe(0f, 0f, distance / 4, 0f)
        assertEquals(listOf(1, -1), directions)
    }

    @Test fun keyboardPageKeysUseTheSameNavigation() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val view = PdfPageScrollView(context)
        val directions = mutableListOf<Int>()
        view.onPageSwipe = { direction -> directions += direction; true }
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)))
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_UP)))
        assertEquals(listOf(1, -1), directions)
    }

    @Test fun zoomedPageMustReachTheRelevantEdgeBeforeTurning() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ManuReader)
        val view = PdfPageScrollView(context)
        view.addView(View(context).apply { minimumWidth = 900 }, ViewGroup.LayoutParams(900, 200))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 300, 200)
        val directions = mutableListOf<Int>()
        view.onPageSwipe = { direction -> directions += direction; true }
        val distance = 100 * context.resources.displayMetrics.density
        fun swipe(startX: Float, endX: Float) {
            listOf(
                MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, startX, 0f, 0),
                MotionEvent.obtain(0, 100, MotionEvent.ACTION_UP, endX, 0f, 0),
            ).forEach { event -> view.dispatchTouchEvent(event); event.recycle() }
        }
        assertTrue(view.canScrollHorizontally(1))
        swipe(distance, 0f)
        assertTrue(directions.isEmpty())
        view.scrollTo(600, 0)
        assertFalse(view.canScrollHorizontally(1))
        swipe(distance, 0f)
        assertEquals(listOf(1), directions)
        swipe(0f, distance)
        assertEquals(listOf(1), directions)
        view.scrollTo(0, 0)
        swipe(0f, distance)
        assertEquals(listOf(1, -1), directions)
    }
}