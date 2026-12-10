package com.kien.snaptranslate.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.kien.snaptranslate.ml.TranslatedBlock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight Custom Canvas View that renders the captured RAM screenshot
 * and Google Translate-style translated overlays using pre-computed StaticLayouts.
 */
class TranslatedImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class PreparedBlock(
        val patchRect: RectF,
        val textOffsetX: Float,
        val textOffsetY: Float,
        val backgroundColor: Int,
        val layout: StaticLayout
    )

    private var screenshotBitmap: Bitmap? = null
    private var rawBlocks: List<TranslatedBlock> = emptyList()
    private var preparedBlocks: List<PreparedBlock> = emptyList()
    private var showOverlay: Boolean = true

    private val destRect = RectF()
    private var scaleXFactor = 1f
    private var scaleYFactor = 1f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val cornerRadiusPx = dpToPx(4f)
    private val patchExpandHPx = dpToPx(3f)
    private val patchExpandVPx = dpToPx(2f)
    private val innerPadHPx = dpToPx(2f)
    private val innerPadVPx = dpToPx(1f)
    private val minTextSizePx = spToPx(7f)
    private val maxTextSizePx = spToPx(38f)

    fun setScreenshot(bitmap: Bitmap?) {
        screenshotBitmap = bitmap
        updateGeometryAndLayouts()
        invalidate()
    }

    fun setTranslatedBlocks(blocks: List<TranslatedBlock>) {
        rawBlocks = blocks
        rebuildPreparedBlocks()
        invalidate()
    }

    fun setShowOverlay(show: Boolean) {
        if (showOverlay != show) {
            showOverlay = show
            invalidate()
        }
    }

    fun clear() {
        screenshotBitmap = null
        rawBlocks = emptyList()
        preparedBlocks = emptyList()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometryAndLayouts()
    }

    private fun updateGeometryAndLayouts() {
        val bmp = screenshotBitmap
        if (bmp == null || bmp.isRecycled || width <= 0 || height <= 0) {
            preparedBlocks = emptyList()
            return
        }

        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val bmpW = bmp.width.toFloat()
        val bmpH = bmp.height.toFloat()

        // In Edge-to-Edge fullscreen mode the screenshot matches the display 1:1.
        // Fall back to aspect-fit if aspect ratios ever differ significantly.
        val viewRatio = viewW / viewH
        val bmpRatio = bmpW / bmpH
        if (abs(viewRatio - bmpRatio) < 0.03f) {
            destRect.set(0f, 0f, viewW, viewH)
        } else {
            val scale = min(viewW / bmpW, viewH / bmpH)
            val drawW = bmpW * scale
            val drawH = bmpH * scale
            val left = (viewW - drawW) / 2f
            val top = (viewH - drawH) / 2f
            destRect.set(left, top, left + drawW, top + drawH)
        }

        scaleXFactor = destRect.width() / bmpW
        scaleYFactor = destRect.height() / bmpH

        rebuildPreparedBlocks()
    }

    private fun rebuildPreparedBlocks() {
        val bmp = screenshotBitmap
        if (bmp == null || bmp.isRecycled || width <= 0 || height <= 0 || rawBlocks.isEmpty()) {
            preparedBlocks = emptyList()
            return
        }

        val result = ArrayList<PreparedBlock>(rawBlocks.size)
        for (block in rawBlocks) {
            val left = destRect.left + block.boundingBox.left * scaleXFactor
            val top = destRect.top + block.boundingBox.top * scaleYFactor
            val right = destRect.left + block.boundingBox.right * scaleXFactor
            val bottom = destRect.top + block.boundingBox.bottom * scaleYFactor

            val patchLeft = (left - patchExpandHPx).coerceAtLeast(destRect.left)
            val patchTop = (top - patchExpandVPx).coerceAtLeast(destRect.top)
            val patchRight = (right + patchExpandHPx).coerceAtMost(destRect.right)
            val patchBottom = (bottom + patchExpandVPx).coerceAtMost(destRect.bottom)

            val patchW = patchRight - patchLeft
            val patchH = patchBottom - patchTop
            if (patchW <= 2f || patchH <= 2f) continue

            val availableW = max(4, (patchW - innerPadHPx * 2f).toInt())
            val availableH = max(4f, patchH - innerPadVPx * 2f)

            val layout = buildAutoFitLayout(
                text = block.translatedText,
                textColor = block.textColor,
                maxWidth = availableW,
                maxHeight = availableH
            )

            val textOffsetX = patchLeft + innerPadHPx
            val textOffsetY = patchTop + max(0f, (patchH - layout.height) / 2f)

            result.add(
                PreparedBlock(
                    patchRect = RectF(patchLeft, patchTop, patchRight, patchBottom),
                    textOffsetX = textOffsetX,
                    textOffsetY = textOffsetY,
                    backgroundColor = block.backgroundColor,
                    layout = layout
                )
            )
        }
        preparedBlocks = result
    }

    /**
     * Binary-searches the largest font size whose StaticLayout fits neatly inside the boundingBox.
     */
    private fun buildAutoFitLayout(
        text: String,
        textColor: Int,
        maxWidth: Int,
        maxHeight: Float
    ): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        var low = minTextSizePx
        var high = min(maxTextSizePx, max(minTextSizePx, maxHeight * 0.92f))
        var bestSize = low

        // 10 iterations of binary search converge to < 0.05px precision
        repeat(10) {
            val mid = (low + high) / 2f
            paint.textSize = mid
            val candidate = createStaticLayout(text, paint, maxWidth)
            val fitsHeight = candidate.height <= maxHeight
            val fitsWidth = maxLineWidth(candidate) <= maxWidth + 1f
            if (fitsHeight && fitsWidth) {
                bestSize = mid
                low = mid
            } else {
                high = mid
            }
        }

        paint.textSize = bestSize
        return createStaticLayout(text, paint, maxWidth)
    }

    private fun createStaticLayout(
        text: String,
        paint: TextPaint,
        width: Int
    ): StaticLayout {
        return StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.05f)
            .setIncludePad(false)
            .build()
    }

    private fun maxLineWidth(layout: StaticLayout): Float {
        var maxW = 0f
        for (i in 0 until layout.lineCount) {
            val w = layout.getLineWidth(i)
            if (w > maxW) maxW = w
        }
        return maxW
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = screenshotBitmap
        if (bmp == null || bmp.isRecycled) return

        // 1. Draw the original screenshot
        canvas.drawBitmap(bmp, null, destRect, bitmapPaint)

        // 2. Draw Google Translate-style translated overlay blocks (hidden while eye button is held)
        if (!showOverlay || preparedBlocks.isEmpty()) return

        for (block in preparedBlocks) {
            bgPaint.color = block.backgroundColor
            canvas.drawRoundRect(block.patchRect, cornerRadiusPx, cornerRadiusPx, bgPaint)

            canvas.save()
            canvas.clipRect(block.patchRect)
            canvas.translate(block.textOffsetX, block.textOffsetY)
            block.layout.draw(canvas)
            canvas.restore()
        }
    }

    private fun dpToPx(dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)

    private fun spToPx(sp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
}
