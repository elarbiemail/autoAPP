package com.elarbi.omniiptv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import com.elarbi.omniiptv.data.Prefs
import java.io.File

/**
 * Habillages des menus posés sur l'image (barre superposée, bandeau, bande des chaînes) :
 * formes libres dessinées (vague, arc, verre) ou silhouette d'une image PNG à transparence.
 */
object Skins {
    val list = listOf(
        "round" to "Arrondi (par défaut)",
        "wave" to "Vague",
        "arc" to "Arc",
        "glass" to "Verre",
        "custom" to "Mon image PNG (forme de l'image)"
    )

    fun label(id: String = Prefs.skin) = list.firstOrNull { it.first == id }?.second ?: list[0].second

    fun customFile(ctx: Context) = File(ctx.filesDir, "skin.png")

    /** Fond d'un menu selon l'habillage choisi ; null = garder le fond habituel. */
    fun panel(ctx: Context, color: Int, edge: Int): Drawable? = when (Prefs.skin) {
        "wave", "arc", "glass" -> ShapeSkin(Prefs.skin, color, edge, Ui.dp(ctx, 1).toFloat())
        "custom" -> customFile(ctx).takeIf { it.exists() }?.let { f ->
            try { BitmapFactory.decodeFile(f.path)?.let { PngSkin(it) } } catch (e: Throwable) { null }
        }
        else -> null
    }

    /** Trait de couleur seul, à la forme de l'habillage (sous les onglets de l'accueil) ; null pour « Arrondi ». */
    fun line(ctx: Context, color: Int): Drawable? = when (Prefs.skin) {
        "wave", "arc", "glass" -> LineSkin(Prefs.skin, color, Ui.dp(ctx, 1).toFloat())
        else -> null
    }

    private class LineSkin(val kind: String, val lineColor: Int, val px: Float) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * px; color = lineColor }
        private val path = Path()
        override fun draw(c: Canvas) {
            val b = bounds
            val y = b.bottom - 4f * px
            path.reset()
            when (kind) {
                "wave" -> {
                    path.moveTo(b.left.toFloat(), y)
                    val w = b.width() / 2f
                    path.quadTo(b.left + w / 2, y - 4f * px, b.left + w, y)
                    path.quadTo(b.left + w * 1.5f, y + 4f * px, b.right.toFloat(), y)
                }
                "arc" -> { path.moveTo(b.left.toFloat(), y); path.quadTo(b.exactCenterX(), y - 8f * px, b.right.toFloat(), y) }
                else -> { path.moveTo(b.left.toFloat(), y); path.lineTo(b.right.toFloat(), y); p.alpha = 90 }
            }
            c.drawPath(path, p)
        }
        override fun setAlpha(alpha: Int) { p.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { p.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Forme dessinée : bord supérieur en vague ou en arc, ou verre à reflet. */
    private class ShapeSkin(val kind: String, val fillColor: Int, val edgeColor: Int, val px: Float) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * px; color = edgeColor }
        private val path = Path()
        private var alphaV = 255

        override fun draw(c: Canvas) {
            val b = bounds
            val w = b.width().toFloat(); val h = b.height().toFloat()
            val top = b.top.toFloat(); val left = b.left.toFloat()
            path.reset()
            when (kind) {
                "wave" -> {
                    // Vague douce : faible amplitude, deux ondulations seulement.
                    val amp = 5f * px
                    path.moveTo(left, top + amp)
                    val n = 2
                    for (i in 0 until n) {
                        val x0 = left + w * i / n
                        val x1 = left + w * (i + 0.5f) / n
                        val x2 = left + w * (i + 1) / n
                        path.quadTo((x0 + x1) / 2, top - amp * 0.2f, x1, top + amp)
                        path.quadTo((x1 + x2) / 2, top + amp * 2.2f, x2, top + amp)
                    }
                    path.lineTo(left + w, top + h); path.lineTo(left, top + h); path.close()
                }
                "arc" -> {
                    val rise = 12f * px
                    path.moveTo(left, top + rise)
                    path.quadTo(left + w / 2, top - rise * 0.9f, left + w, top + rise)
                    path.lineTo(left + w, top + h); path.lineTo(left, top + h); path.close()
                }
                else -> {
                    val r = 26f * px
                    path.addRoundRect(RectF(left, top, left + w, top + h), r, r, Path.Direction.CW)
                    fill.shader = LinearGradient(0f, top, 0f, top + h,
                        intArrayOf(lighten(fillColor), fillColor), null, Shader.TileMode.CLAMP)
                }
            }
            fill.alpha = (android.graphics.Color.alpha(fillColor) * alphaV) / 255
            c.drawPath(path, fill)
            line.alpha = (android.graphics.Color.alpha(edgeColor) * alphaV) / 255
            c.drawPath(path, line)
        }

        private fun lighten(c: Int): Int {
            val a = android.graphics.Color.alpha(c)
            fun l(v: Int) = (v + (255 - v) * 0.18f).toInt().coerceAtMost(255)
            return android.graphics.Color.argb(a, l(android.graphics.Color.red(c)), l(android.graphics.Color.green(c)), l(android.graphics.Color.blue(c)))
        }

        override fun setAlpha(alpha: Int) { alphaV = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { fill.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Image PNG étirée au menu : ses zones transparentes laissent voir l'image du direct. */
    private class PngSkin(val bmp: Bitmap) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val src = Rect(0, 0, bmp.width, bmp.height)
        override fun draw(c: Canvas) { c.drawBitmap(bmp, src, bounds, paint) }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
