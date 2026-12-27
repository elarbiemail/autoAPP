package com.elarbi.omniiptv.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.elarbi.omniiptv.R
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.model.Channel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Barre superposée à la chaîne en cours (comme l'accueil des grands téléviseurs) :
 * l'image continue derrière, la barre propose les raccourcis, le programme et les chaînes récentes.
 * Retour la referme ; elle se referme seule après un moment sans touche.
 */
class PlayerDock(private val a: Activity, root: FrameLayout) {
    class Item(val icon: String, val label: String, val color: Int, val action: () -> Unit)

    private val handler = Handler(Looper.getMainLooper())
    private val hideRun = Runnable { hide() }
    val view = FrameLayout(a).apply { visibility = View.GONE; isClickable = false }
    private val clock = text(20f, Color.WHITE, true)
    private val logo = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val kicker = text(14f, 0xFFF5A524.toInt(), true)
    private val title = text(22f, Color.WHITE, true)
    private val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = android.content.res.ColorStateList.valueOf(ThemeManager.accent)
    }
    private val next = text(15f, 0xCCFFFFFF.toInt(), false)
    private val recentBox = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val recentHeader = text(12f, 0x99FFFFFF.toInt(), true).apply { text = "RÉCENTES" }
    private val tiles = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    var onRecent: (Channel) -> Unit = {}

    init {
        kicker.setTextColor(ThemeManager.accent)
        // Haut : rappel que la chaîne continue, et l'heure.
        val top = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(28), dp(18), dp(28), 0)
        }
        top.addView(text(15f, Color.WHITE, false).apply {
            text = "▶ La chaîne continue  •  Retour : revenir à l'image"
            background = pill(0x8C000000.toInt())
            setPadding(dp(16), dp(7), dp(16), dp(7))
        })
        top.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(clock)
        view.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Bas : programme en cours + récentes, puis la rangée de raccourcis.
        val panel = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            // Habillage choisi (vague, arc, verre, image PNG) ; sinon un fondu vers le noir.
            background = Skins.panel(a, 0xD90E1520.toInt(), ThemeManager.accent)?.apply { alpha = ThemeManager.glassAlpha() }
                ?: GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0xC8000000.toInt(), 0xF0000000.toInt()))
            setPadding(dp(28), dp(40), dp(28), dp(22))
        }
        // Chaînes récentes : une rangée à droite, au-dessus du programme (toute la largeur disponible).
        val rec = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or Gravity.END }
        rec.addView(recentHeader, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
        rec.addView(recentBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(rec, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pill(0xB3141B26.toInt(), dp(18).toFloat())
            setPadding(dp(14), dp(10), dp(18), dp(10))
        }
        card.addView(logo, LinearLayout.LayoutParams(dp(84), dp(50)).apply { marginEnd = dp(14) })
        val texts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(kicker)
        texts.addView(title)
        texts.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(5); bottomMargin = dp(4) })
        texts.addView(next)
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ThemeManager.glass(card)
        panel.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Marge autour des cases : la case choisie grossit sans être coupée.
        tiles.setPadding(dp(8), dp(8), dp(8), dp(8))
        val scroll = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; isFillViewport = false }
        scroll.addView(tiles)
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        view.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun isShown() = view.visibility == View.VISIBLE

    fun show(ch: Channel?, number: Int, items: List<Item>, recents: List<Channel>) {
        tiles.removeAllViews()
        for ((i, item) in items.withIndex()) tiles.addView(tile(item), LinearLayout.LayoutParams(dp(92), dp(80)).apply { if (i > 0) marginStart = dp(10) })
        recentBox.removeAllViews()
        val rs = recents.filter { !it.isVod && it.key != ch?.key }.take(5)
        recentHeader.visibility = if (rs.isEmpty()) View.GONE else View.VISIBLE
        for ((i, r) in rs.withIndex()) recentBox.addView(recentChip(r), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { if (i > 0) marginStart = dp(8) })
        update(ch, number)
        view.visibility = View.VISIBLE
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(160).start()
        tiles.getChildAt(0)?.requestFocus()
        touch()
    }

    /** Programme de la chaîne affichée (après un changement de chaîne avec la barre ouverte). */
    fun update(ch: Channel?, number: Int) {
        clock.text = SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date())
        if (ch == null) { title.text = ""; kicker.text = ""; next.text = ""; bar.visibility = View.INVISIBLE; return }
        val (now, nx) = if (ch.isVod) null to null else Repo.nowNext(ch)
        kicker.text = (if (ch.isVod) "En lecture" else "En cours") + (if (number > 0) "  ·  $number" else "") + "  ·  ${ch.name}"
        title.text = now?.title ?: if (ch.isVod) ch.name else ch.group.ifBlank { ch.name }
        if (now != null) {
            val t = System.currentTimeMillis()
            bar.progress = (((t - now.start) * 100) / (now.end - now.start).coerceAtLeast(1)).toInt()
            bar.visibility = View.VISIBLE
            next.text = "${Ui.hm(now.start)} – ${Ui.hm(now.end)}" + (nx?.let { "   •   Ensuite : ${Ui.hm(it.start)}  ${it.title}" } ?: "")
        } else {
            bar.visibility = View.INVISIBLE
            next.text = if (ch.isVod) "" else "Pas de guide TV pour cette chaîne"
        }
        LetterLogo.into(a, logo, ch)
    }

    fun hide() {
        handler.removeCallbacks(hideRun)
        if (view.visibility != View.VISIBLE) return
        view.visibility = View.GONE
    }

    /** Une touche a été pressée : la barre reste ouverte un moment de plus. */
    fun touch() {
        handler.removeCallbacks(hideRun)
        handler.postDelayed(hideRun, 20_000)
    }

    fun release() = handler.removeCallbacksAndMessages(null)

    private fun tile(item: Item): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isFocusable = true
        isClickable = true
        background = ContextCompat.getDrawable(a, R.drawable.bg_dock)
        ThemeManager.glass(this)
        val icon = TextView(a).apply {
            text = item.icon
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(item.color) }
        }
        addView(icon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { bottomMargin = dp(6) })
        addView(TextView(a).apply {
            text = item.label
            textSize = 12.5f
            setTextColor(0xFFF3F5F8.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(4); marginEnd = dp(4) })
        setOnClickListener { hide(); item.action() }
        setOnFocusChangeListener { v, f -> v.animate().scaleX(if (f) 1.08f else 1f).scaleY(if (f) 1.08f else 1f).setDuration(110).start() }
    }

    private fun recentChip(ch: Channel): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        background = ContextCompat.getDrawable(a, R.drawable.bg_dock)
        ThemeManager.glass(this)
        setPadding(dp(8), 0, dp(14), 0)
        val l = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        LetterLogo.into(a, l, ch)
        addView(l, LinearLayout.LayoutParams(dp(40), dp(28)).apply { marginEnd = dp(8) })
        addView(TextView(a).apply {
            text = ch.name
            textSize = 14f
            setTextColor(Color.WHITE)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(150)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setOnClickListener { hide(); onRecent(ch) }
    }

    private fun text(size: Float, color: Int, bold: Boolean) = TextView(a).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun pill(color: Int, radius: Float = dp(22).toFloat()) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

    private fun dp(v: Int) = Ui.dp(a, v)
}
