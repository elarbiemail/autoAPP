package com.elarbi.omniiptv.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.elarbi.omniiptv.R
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.model.Channel

/** Vignette du mur du direct : numéro, logo, nom, programme en cours et sa progression. */
class LiveTileAdapter(private val ctx: Context, var items: List<Channel>) : BaseAdapter() {
    override fun getCount() = items.size
    override fun getItem(position: Int): Any = items[position]
    override fun getItemId(position: Int) = position.toLong()

    private class Holder(val num: TextView, val logo: ImageView, val name: TextView, val now: TextView, val bar: ProgressBar)

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val v = convertView ?: create()
        val h = v.tag as Holder
        val ch = items[position]
        h.num.text = (position + 1).toString()
        h.name.text = (if (Repo.isFavorite(ch.key)) "★ " else "") + ch.name
        val now = if (ch.isVod) null else Repo.nowNext(ch).first
        if (now != null) {
            h.now.text = now.title
            val t = System.currentTimeMillis()
            h.bar.progress = (((t - now.start) * 100) / (now.end - now.start).coerceAtLeast(1)).toInt()
            h.bar.visibility = View.VISIBLE
        } else {
            h.now.text = ch.group
            h.bar.visibility = View.INVISIBLE
        }
        if (ch.logo.isNotBlank()) Glide.with(ctx).load(ch.logo).placeholder(R.drawable.ic_tv).error(R.drawable.ic_tv).into(h.logo)
        else { Glide.with(ctx).clear(h.logo); h.logo.setImageResource(R.drawable.ic_tv) }
        return v
    }

    private fun create(): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_wall)
            setPadding(dp(10), dp(8), dp(12), dp(8))
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(68))
        }
        val num = TextView(ctx).apply {
            textSize = 13f; setTextColor(ThemeManager.accent); setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
        }
        root.addView(num, LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT))
        val logo = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        root.addView(logo, LinearLayout.LayoutParams(dp(58), dp(38)).apply { marginEnd = dp(10) })
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val name = TextView(ctx).apply {
            textSize = 15f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        val now = TextView(ctx).apply { textSize = 13f; setTextColor(0xB3FFFFFF.toInt()); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = android.content.res.ColorStateList.valueOf(ThemeManager.accent)
        }
        texts.addView(name); texts.addView(now)
        texts.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply { topMargin = dp(4) })
        root.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.tag = Holder(num, logo, name, now, bar)
        return root
    }

    private fun dp(v: Int) = Ui.dp(ctx, v)
}
