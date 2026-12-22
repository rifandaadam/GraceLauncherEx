// Ganti package sesuai proyekmu
package com.example.gesture

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** Tetesan setelah detach. Koordinat mengikuti kanvas desain 300 x 600. */
class TetesanJatuh {
    private val path = Path()
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1769AA.toInt() }

    /** d = waktu sejak lepas, dalam satuan siklus 2,8 detik (0 sampai sekitar 0,24). */
    fun gambar(canvas: Canvas, d: Float) {
        if (d < 0f) return
        // naik melambat, lalu jatuh makin cepat
        val a = 1 - (d / 0.07f).coerceIn(0f, 1f)
        val b = ((d - 0.07f) / 0.17f).coerceIn(0f, 1f)
        val cy = 558f - 36f * (1 - a * a) + 100f * b * b
        val jatuh = d > 0.07f
        val arah = if (jatuh) -1f else 1f          // ekor di atas saat jatuh
        val ekor = if (jatuh) 0.4f + 1.1f * b else 1.5f * a
        val r = 11f

        path.rewind()
        for (i in 0 until 36) {
            val s = i / 36f * 6.2831855f
            val goyang = 0.10f * sin(d * 120) * cos(2 * s) +
                0.05f * sin(d * 180 + 1) * cos(3 * s + d * 40)
            val tarik = 0.45f * ekor * max(0f, arah * sin(s)).pow(6)
            val x = 150f + (r * (1 + goyang) * cos(s)).coerceIn(-r, r) + tarik * 0.8f * sin(d * 120)
            val y = cy + r * (1 + goyang + tarik) * sin(s)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        canvas.drawPath(path, cat)

        // satu serpihan kecil yang terlepas dari ekor
        val t = (d - 0.02f) / 0.07f
        if (t > 0f && t < 1f) {
            canvas.drawCircle(150f - 4 * t, cy + arah * (r + 4 + 8 * t), 2.5f * (1 - t), cat)
        }
    }
}
