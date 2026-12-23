package com.manu.reader

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.HorizontalScrollView
import kotlin.math.abs

class PdfPageScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : HorizontalScrollView(context, attrs) {
    var onPageSwipe: ((Int) -> Boolean)? = null
    private var startX = 0f
    private var startY = 0f
    private var canScrollLeft = false
    private var canScrollRight = false
    private var singlePointer = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                canScrollLeft = canScrollHorizontally(-1)
                canScrollRight = canScrollHorizontally(1)
                singlePointer = true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> singlePointer = false
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP && singlePointer) {
            singlePointer = false
            val deltaX = event.x - startX
            val deltaY = event.y - startY
            val threshold = 64 * resources.displayMetrics.density
            if (abs(deltaX) >= threshold && abs(deltaX) > abs(deltaY) * 1.5f) {
                val direction = when {
                    deltaX < 0 && !canScrollRight -> 1
                    deltaX > 0 && !canScrollLeft -> -1
                    else -> 0
                }
                if (direction != 0 && onPageSwipe?.invoke(direction) == true) return true
            }
        }
        return handled
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val direction = when (event.keyCode) {
                KeyEvent.KEYCODE_PAGE_UP -> -1
                KeyEvent.KEYCODE_PAGE_DOWN -> 1
                else -> 0
            }
            if (direction != 0 && onPageSwipe?.invoke(direction) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }
}