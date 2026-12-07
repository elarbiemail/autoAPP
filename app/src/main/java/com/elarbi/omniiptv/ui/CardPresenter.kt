package com.elarbi.omniiptv.ui

import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.leanback.widget.ImageCardView
import androidx.leanback.widget.Presenter
import com.bumptech.glide.Glide
import com.elarbi.omniiptv.R
import com.elarbi.omniiptv.data.Library
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.model.ActionItem
import com.elarbi.omniiptv.model.Channel
import com.elarbi.omniiptv.model.isSeries

class CardPresenter(private val onLong: (Any) -> Unit) : Presenter() {

    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val ctx = parent.context
        val card = ImageCardView(ctx)
        card.isFocusable = true
        card.isFocusableInTouchMode = true
        card.setMainImageDimensions(Ui.dp(ctx, 200), Ui.dp(ctx, 112))
        card.setMainImageScaleType(ImageView.ScaleType.FIT_CENTER)
        card.setBackgroundColor(ThemeManager.brand)
        ThemeManager.round(card, ThemeManager.cardRadius(card.context))
        return ViewHolder(card)
    }

    override fun onBindViewHolder(viewHolder: ViewHolder, item: Any?) {
        val card = viewHolder.view as ImageCardView
        val ctx = card.context
        card.setOnLongClickListener { if (item != null) onLong(item); true }
        when (item) {
            is Channel -> {
                card.titleText = item.name
                val pct = if (item.isVod) Library.progress(item.key) else null
                val now = if (item.isVod) null else Repo.nowNext(item).first
                val seen = item.isVod && !item.isSeries && Library.isWatched(item.key)
                val seenEps = if (item.isSeries) Library.seriesWatched(item) else 0
                card.contentText = when {
                    pct != null -> (if (seen) "✓ déjà vu · repris à " else "▶ vu à ") + "$pct %"
                    seen -> "✓ Déjà vu"
                    item.isSeries && seenEps > 0 -> "Série · ✓ $seenEps ép. vu${if (seenEps > 1) "s" else ""}"
                    item.isSeries -> "Série · ${item.group.removePrefix("Séries · ")}"
                    now != null -> "${Ui.hm(now.start)} ${now.title}"
                    else -> item.group
                }
                card.badgeImage = if (Repo.isFavorite(item.key)) ContextCompat.getDrawable(ctx, R.drawable.ic_star) else null
                card.mainImageView.alpha = if (seen) 0.5f else 1f
                if (item.logo.isNotBlank()) {
                    Glide.with(ctx).load(item.logo).placeholder(R.drawable.ic_tv).error(R.drawable.ic_tv).into(card.mainImageView)
                } else {
                    card.mainImage = ContextCompat.getDrawable(ctx, R.drawable.ic_tv)
                }
            }
            is ActionItem -> {
                card.titleText = item.title
                card.contentText = item.subtitle
                card.badgeImage = null
                card.mainImage = ContextCompat.getDrawable(ctx, item.icon)
            }
        }
    }

    override fun onUnbindViewHolder(viewHolder: ViewHolder) {
        val card = viewHolder.view as ImageCardView
        try { Glide.with(card.context).clear(card.mainImageView) } catch (_: Exception) {}
        card.badgeImage = null
        card.mainImage = null
    }
}
