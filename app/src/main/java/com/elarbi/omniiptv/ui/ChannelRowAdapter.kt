package com.elarbi.omniiptv.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import com.bumptech.glide.Glide
import com.elarbi.omniiptv.R
import com.elarbi.omniiptv.data.Library
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.model.Channel
import com.elarbi.omniiptv.model.isSeries

/** Ligne de chaîne avec numéro, logo, programme en cours et progression. */
class ChannelRowAdapter(private val ctx: Context, var items: List<Channel>) : BaseAdapter() {
    override fun getCount() = items.size
    override fun getItem(position: Int): Any = items[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val v = convertView ?: LayoutInflater.from(ctx).inflate(R.layout.item_channel_row, parent, false)
        val ch = items[position]
        v.findViewById<TextView>(R.id.row_num).text = (position + 1).toString()
        val star = if (Repo.isFavorite(ch.key)) "★ " else ""
        val seen = ch.isVod && !ch.isSeries && Library.isWatched(ch.key)
        val seenEps = if (ch.isSeries) Library.seriesWatched(ch) else 0
        v.findViewById<TextView>(R.id.row_name).text = star + (if (seen) "✓ " else "") + ch.name
        val now = if (ch.isVod) null else Repo.nowNext(ch).first
        val bar = v.findViewById<ProgressBar>(R.id.row_progress)
        val sub = v.findViewById<TextView>(R.id.row_now)
        if (now != null) {
            sub.text = "${Ui.hm(now.start)}  ${now.title}"
            val t = System.currentTimeMillis()
            bar.progress = (((t - now.start) * 100) / (now.end - now.start).coerceAtLeast(1)).toInt()
            bar.visibility = View.VISIBLE
        } else {
            val p = Library.progress(ch.key)
            sub.text = when {
                p != null -> (if (seen) "✓ Déjà vu · repris à " else "Vu à ") + "$p %"
                seen -> "✓ Déjà vu" + if (ch.group.isNotBlank()) " · ${ch.group}" else ""
                seenEps > 0 -> "✓ $seenEps épisode${if (seenEps > 1) "s" else ""} vu${if (seenEps > 1) "s" else ""}" + if (ch.group.isNotBlank()) " · ${ch.group}" else ""
                else -> ch.group
            }
            bar.progress = p ?: if (seen) 100 else 0
            bar.visibility = if (p != null || seen) View.VISIBLE else View.INVISIBLE
        }
        val logo = v.findViewById<ImageView>(R.id.row_logo)
        logo.alpha = if (seen) 0.5f else 1f
        if (ch.logo.isNotBlank()) Glide.with(ctx).load(ch.logo).placeholder(R.drawable.ic_tv).error(R.drawable.ic_tv).into(logo)
        else { Glide.with(ctx).clear(logo); logo.setImageResource(R.drawable.ic_tv) }
        return v
    }
}
