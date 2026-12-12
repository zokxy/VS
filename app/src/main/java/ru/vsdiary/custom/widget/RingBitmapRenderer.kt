package ru.vsdiary.custom.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

object RingBitmapRenderer {

    fun createProgressRing(
        minutesText: String,
        progress: Float,
        accentColor: Int,
        trackColor: Int = 0xFF2B2B2E.toInt(),
        textColor: Int = 0xFFFFFFFF.toInt(),
        sizePx: Int = 132
    ): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val stroke = sizePx * 0.11f
        val pad = stroke * 0.7f
        val rect = RectF(pad, pad, sizePx - pad, sizePx - pad)

        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            color = trackColor
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)

        val sweep = (progress.coerceIn(0.06f, 1f)) * 360f
        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            color = accentColor
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawArc(rect, -90f, sweep, false, arcPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textAlign = Paint.Align.CENTER
            textSize = sizePx * 0.34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val fm = textPaint.fontMetrics
        val cy = sizePx / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(minutesText, sizePx / 2f, cy, textPaint)

        return bmp
    }
}
