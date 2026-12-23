package com.manu.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

class PdfHighlightView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.brand_selection) }
    private var page: PdfTextPage? = null
    private var bounds: List<RectF> = emptyList()

    internal fun show(page: PdfTextPage?, bounds: List<RectF> = emptyList()) {
        this.page = page
        this.bounds = bounds
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val geometry = page ?: return
        if (geometry.width <= 0f || geometry.height <= 0f) return
        val scaleX = width / geometry.width
        val scaleY = height / geometry.height
        bounds.forEach { rect ->
            canvas.drawRect(rect.left * scaleX, rect.top * scaleY, rect.right * scaleX, rect.bottom * scaleY, paint)
        }
    }
}