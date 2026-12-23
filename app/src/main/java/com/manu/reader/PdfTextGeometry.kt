package com.manu.reader

import android.content.Context
import android.graphics.RectF
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.util.Locale
import kotlin.math.abs

internal data class PdfTextWord(val text: String, val bounds: RectF)
internal data class PdfTextPage(val width: Float, val height: Float, val words: List<PdfTextWord>)

private fun normalizedPdfWord(word: String): String =
    word.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

internal fun pdfSentenceBounds(page: PdfTextPage, sentence: String, progression: Double): List<RectF> {
    val target = sentence.split(Regex("\\s+")).map(::normalizedPdfWord).filter(String::isNotEmpty)
    if (target.isEmpty()) return emptyList()
    val words = page.words.map { normalizedPdfWord(it.text) }
    if (target.size > words.size) return emptyList()
    val matches = (0..words.size - target.size).filter { start ->
        target.indices.all { offset -> words[start + offset] == target[offset] }
    }
    val expected = (words.size * progression.coerceIn(0.0, 1.0)).toInt()
    val start = matches.minByOrNull { abs(it - expected) } ?: return emptyList()
    return page.words.subList(start, start + target.size).map { it.bounds }
}

internal fun readPdfTextGeometry(context: Context, file: File, pageIndex: Int): PdfTextPage? {
    PDFBoxResourceLoader.init(context)
    return PDDocument.load(file).use { document ->
        if (!document.currentAccessPermission.canExtractContent() || pageIndex !in 0 until document.numberOfPages) return null
        val page = document.getPage(pageIndex)
        if (page.rotation % 360 != 0) return null
        val crop = page.cropBox
        val words = mutableListOf<PdfTextWord>()
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, positions: List<TextPosition>) {
                if (normalizedPdfWord(text).isEmpty() || positions.isEmpty()) return
                if (positions.any { it.dir != 0f }) return
                if (positions.joinToString("") { it.unicode.orEmpty() } != text) return
                val word = StringBuilder()
                var bounds: RectF? = null
                fun flushWord() {
                    val rect = bounds
                    if (rect != null && rect.width() > 0 && rect.height() > 0 && normalizedPdfWord(word.toString()).isNotEmpty()) {
                        words += PdfTextWord(word.toString(), rect)
                    }
                    word.clear()
                    bounds = null
                }
                positions.forEach { position ->
                    val rect = RectF(position.x, position.y - position.height, position.x + position.width, position.y)
                    position.unicode.orEmpty().forEach { character ->
                        if (character.isWhitespace()) flushWord() else {
                            word.append(character)
                            if (bounds == null) bounds = RectF(rect) else bounds?.union(rect)
                        }
                    }
                }
                flushWord()
            }
        }.apply {
            sortByPosition = true
            startPage = pageIndex + 1
            endPage = pageIndex + 1
        }
        stripper.getText(document)
        PdfTextPage(crop.width, crop.height, words)
    }
}