package app.kerneltuner.sys

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon

/** Draws a short value (for example "37" or "4.2") into a small white-on-clear bitmap for the status bar. */
object StatusIcon {
    private const val SIZE = 96

    fun of(text: String): Icon {
        val bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = SIZE * 0.8f
        }
        // Shrink until the text fits the width; the bar gives a status icon very little room.
        val maxW = SIZE - 4f
        val w = p.measureText(text)
        if (w > maxW) p.textSize = p.textSize * maxW / w
        val y = SIZE / 2f - (p.descent() + p.ascent()) / 2f
        c.drawText(text, SIZE / 2f, y, p)
        return Icon.createWithBitmap(bmp)
    }
}
