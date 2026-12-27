package com.elarbi.omniiptv.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.elarbi.omniiptv.data.FavLists
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.data.Wallpapers
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Écran de veille d'Omni : fonds d'écran (générés par IA ou dégradés) en fondu enchaîné avec un lent zoom,
 * l'heure, la date et ce que diffusent vos chaînes favorites.
 */
class ScreensaverView(ctx: Context) : FrameLayout(ctx) {
    private val handler = Handler(Looper.getMainLooper())
    private val a = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val b = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
    private var front = a
    private val clock = TextView(ctx).apply {
        textSize = 76f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        setShadowLayer(12f, 0f, 2f, 0xAA000000.toInt())
    }
    private val date = TextView(ctx).apply { textSize = 22f; setTextColor(0xE6FFFFFF.toInt()); setShadowLayer(10f, 0f, 2f, 0xAA000000.toInt()) }
    private val tv = TextView(ctx).apply { textSize = 17f; setTextColor(0xE6FFFFFF.toInt()); setShadowLayer(10f, 0f, 2f, 0xAA000000.toInt()); setLineSpacing(0f, 1.25f) }
    private val hint = TextView(ctx).apply { textSize = 14f; setTextColor(0x99FFFFFF.toInt()) }
    private var files = Wallpapers.list(ctx)
    private var idx = 0
    private var gradientStep = 0

    private val gradients = listOf(
        intArrayOf(0xFF0B2E4F.toInt(), 0xFF3A1C71.toInt(), 0xFFD76D77.toInt()),
        intArrayOf(0xFF134E5E.toInt(), 0xFF2C7744.toInt(), 0xFF71B280.toInt()),
        intArrayOf(0xFF1F1C2C.toInt(), 0xFF5C258D.toInt(), 0xFF4389A2.toInt()),
        intArrayOf(0xFF42275A.toInt(), 0xFF734B6D.toInt(), 0xFFE96443.toInt()),
        intArrayOf(0xFF000428.toInt(), 0xFF004E92.toInt(), 0xFF2BC0E4.toInt())
    )

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            clock.text = SimpleDateFormat("HH:mm", Locale.FRANCE).format(now)
            date.text = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(now).replaceFirstChar { it.uppercase() }
            tv.text = programmes()
            handler.postDelayed(this, 20_000)
        }
    }
    private val slide = object : Runnable {
        override fun run() { next(); handler.postDelayed(this, 30_000) }
    }

    init {
        setBackgroundColor(Color.BLACK)
        addView(a, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(b, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Voile en bas : le texte reste lisible sur toutes les images.
        addView(View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0x00000000, 0xB0000000.toInt()))
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(56), 0, dp(56), dp(44))
        }
        box.addView(clock)
        box.addView(date)
        box.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        addView(box, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        hint.text = if (files.isEmpty()) "Omni IPTV  •  Réglages › Thème › Fonds d'écran (IA) pour vos propres images" else "Omni IPTV"
        addView(hint, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(28); rightMargin = dp(40)
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        files = Wallpapers.list(context).shuffled()
        show(front)
        handler.post(tick)
        handler.postDelayed(slide, 30_000)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        a.animate().cancel(); b.animate().cancel()
        a.setImageDrawable(null); b.setImageDrawable(null)
        super.onDetachedFromWindow()
    }

    private fun next() {
        val back = if (front === a) b else a
        show(back)
        back.animate().alpha(1f).setDuration(2500).start()
        front.animate().alpha(0f).setDuration(2500).start()
        front = back
    }

    /** Image suivante sur [v], avec un lent zoom (effet « Ken Burns »). */
    private fun show(v: ImageView) {
        val f = files.getOrNull(idx % files.size.coerceAtLeast(1))
        idx++
        val bmp = f?.let { Wallpapers.load(it) }
        if (bmp != null) v.setImageBitmap(bmp)
        else v.setImageDrawable(GradientDrawable(GradientDrawable.Orientation.TL_BR, gradients[gradientStep++ % gradients.size]))
        v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f
        v.animate().scaleX(1.12f).scaleY(1.12f).translationX(if (idx % 2 == 0) dp(30).toFloat() else -dp(30).toFloat())
            .setDuration(32_000).start()
        if (v === front) v.alpha = 1f
    }

    /** Programme en cours sur les premières chaînes favorites (direct seulement). */
    private fun programmes(): String = try {
        FavLists.items(FavLists.DEFAULT).filter { !it.isVod }.take(12).mapNotNull { ch ->
            Repo.nowNext(ch).first?.let { "📺  ${ch.name}   ·   ${it.title}" }
        }.take(3).joinToString("\n")
    } catch (e: Throwable) { "" }

    private fun dp(v: Int) = Ui.dp(context, v)
}
