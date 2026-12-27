package dev.micowireless.micowireless_mobile

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/**
 * Hardware-style 20-segment LED VU meter with dB scale (-48 .. 0 dB).
 * Zero allocations in onDraw and only invalidates when lit segment count changes.
 */
class LedVuMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val segmentCount = 20
    private val segmentGapPx = 3f * density
    private val segmentCornerPx = 2.5f * density
    private val ledHeightPx = 14f * density
    private val scaleGapPx = 6f * density

    private val ledOffColor = ContextCompat.getColor(context, R.color.led_off)
    private val ledGreenColor = ContextCompat.getColor(context, R.color.led_green)
    private val ledAmberColor = ContextCompat.getColor(context, R.color.led_amber)
    private val ledRedColor = ContextCompat.getColor(context, R.color.led_red)
    private val scaleTextColor = ContextCompat.getColor(context, R.color.text_secondary)

    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = scaleTextColor
        textSize = 10f * density
        typeface = Typeface.MONOSPACE
    }
    private val segRect = RectF()
    private val scaleLabels = arrayOf("-48", "-24", "-12", "-6", "0 dB")

    private var litCount = 0
    private var mutedState = false

    fun setLevel(level: Float, muted: Boolean) {
        val nextLit = if (muted) 0 else (level.coerceIn(0f, 1f) * segmentCount).roundToInt()
        if (nextLit != litCount || muted != mutedState) {
            litCount = nextLit
            mutedState = muted
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (paddingTop + paddingBottom + ledHeightPx + scaleGapPx + textPaint.textSize + 4f * density).roundToInt()
        val width = resolveSize(suggestedMinimumWidth, widthMeasureSpec)
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val availWidth = (right - left).coerceAtLeast(1f)
        val totalGaps = segmentGapPx * (segmentCount - 1)
        val segWidth = ((availWidth - totalGaps) / segmentCount).coerceAtLeast(2f)
        val top = paddingTop.toFloat()
        val bottom = top + ledHeightPx

        for (i in 0 until segmentCount) {
            val segLeft = left + i * (segWidth + segmentGapPx)
            segRect.set(segLeft, top, segLeft + segWidth, bottom)
            segPaint.color = if (i < litCount) {
                when {
                    i < 13 -> ledGreenColor
                    i < 17 -> ledAmberColor
                    else -> ledRedColor
                }
            } else {
                ledOffColor
            }
            canvas.drawRoundRect(segRect, segmentCornerPx, segmentCornerPx, segPaint)
        }

        val baseline = bottom + scaleGapPx + textPaint.textSize
        val lastIdx = scaleLabels.lastIndex
        for (i in scaleLabels.indices) {
            val label = scaleLabels[i]
            val fraction = i.toFloat() / lastIdx.toFloat()
            val labelWidth = textPaint.measureText(label)
            val x = when (i) {
                0 -> left
                lastIdx -> right - labelWidth
                else -> (left + availWidth * fraction - labelWidth / 2f).coerceIn(left, right - labelWidth)
            }
            canvas.drawText(label, x, baseline, textPaint)
        }
    }
}
