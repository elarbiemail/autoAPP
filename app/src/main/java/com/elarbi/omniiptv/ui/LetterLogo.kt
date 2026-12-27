package com.elarbi.omniiptv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import com.bumptech.glide.Glide
import com.elarbi.omniiptv.model.Channel

/**
 * Logo de secours quand la chaîne n'en a pas (TNT, listes sans logos) : initiales sur une pastille
 * de couleur propre à la chaîne, plus lisible qu'une icône de téléviseur.
 */
object LetterLogo {
    private val cache = android.util.LruCache<String, Bitmap>(120)
    private val colors = intArrayOf(
        0xFF1F6FB2.toInt(), 0xFF2F9E77.toInt(), 0xFFB2453B.toInt(), 0xFF7C5CFF.toInt(), 0xFFC77D1A.toInt(),
        0xFF1F7A8C.toInt(), 0xFF9C3D7A.toInt(), 0xFF4E6B2E.toInt(), 0xFF5B6B85.toInt(), 0xFFAD3E5C.toInt()
    )
    private val noise = Regex("(?i)^(\\[[^\\]]*\\]|\\([^)]*\\)|[a-z]{2,3}\\s*[:|\\-]\\s*)|\\b(hd|fhd|uhd|sd|4k|hevc|h265|tv|live|\\+1)\\b")

    /** Initiales : « 2M » → 2M, « Al Aoula » → AA, « Medi1 TV » → M1. */
    fun initials(name: String): String {
        // Numéro de chaîne en tête (« 800  Aflam HD ») : ce n'est pas le nom.
        val clean = name.replace(Regex("^\\s*\\d{1,5}[\\s.:-]+"), "").replace(noise, " ").replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim()
        val words = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return name.take(2).uppercase()
        val one = words[0]
        if (words.size == 1) return (if (one.length <= 3) one else one.take(2)).uppercase()
        val digits = words.joinToString("").filter { it.isDigit() }
        return (words[0].take(1) + (digits.take(1).ifEmpty { words[1].take(1) })).uppercase()
    }

    fun drawable(ctx: Context, name: String): Drawable {
        val key = name.trim().lowercase()
        val bmp = cache.get(key) ?: render(name).also { cache.put(key, it) }
        return BitmapDrawable(ctx.resources, bmp)
    }

    private fun render(name: String): Bitmap {
        val w = 240; val h = 150
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = colors[(name.lowercase().hashCode() and 0x7fffffff) % colors.size]
        c.drawRoundRect(RectF(6f, 6f, w - 6f, h - 6f), 30f, 30f, p)
        val t = initials(name)
        p.color = Color.WHITE
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        p.textSize = if (t.length >= 3) 62f else 76f
        val y = h / 2f - (p.descent() + p.ascent()) / 2f
        c.drawText(t, w / 2f, y, p)
        return b
    }

    /** Logo de la chaîne, ou ses initiales si elle n'en a pas (ou si l'image ne se charge pas). */
    fun into(ctx: Context, v: ImageView, ch: Channel) {
        val fallback = drawable(ctx, ch.name)
        if (ch.logo.isBlank()) {
            try { Glide.with(ctx).clear(v) } catch (_: Exception) {}
            v.setImageDrawable(fallback)
        } else try {
            Glide.with(ctx).load(ch.logo).placeholder(fallback).error(fallback).into(v)
        } catch (_: Exception) { v.setImageDrawable(fallback) }
    }
}
