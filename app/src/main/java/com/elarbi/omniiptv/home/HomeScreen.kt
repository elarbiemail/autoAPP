package com.elarbi.omniiptv.home

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.BaseColumns
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import com.elarbi.omniiptv.R
import com.elarbi.omniiptv.data.Edits
import com.elarbi.omniiptv.data.Library
import com.elarbi.omniiptv.data.Prefs
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.model.Channel
import com.elarbi.omniiptv.model.isSeries
import com.elarbi.omniiptv.ui.Ui
import androidx.tvprovider.media.tv.Channel as TvChannel

/**
 * Rangées sur l'écran d'accueil Android TV / Google TV :
 *  - « Mes chaînes » : favoris (ou récents) avec le programme en cours ;
 *  - « En ce moment » : programmes en cours sur les chaînes suivies ;
 *  - « Continuer à regarder » (Watch Next) : dernière chaîne regardée.
 */
object HomeScreen {
    const val SLOT_FAV = "fav"
    const val SLOT_LIVE = "live"
    const val NAME_FAV = "Omni IPTV"
    const val NAME_LIVE = "Omni IPTV · En ce moment"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("home", Context.MODE_PRIVATE)

    /** Rangées d'accueil et « Continuer à regarder » : Android 8.0 et plus seulement (sinon rien n'est publié). */
    val supported: Boolean get() = android.os.Build.VERSION.SDK_INT >= 26

    private fun deepLink(ch: Channel): Uri = Uri.parse("omniiptv://play?key=" + Uri.encode(ch.key))

    /**
     * Google TV (lanceur « launcherx ») : rangée publiée comme le fait CloudStream, dont la rangée s'affiche
     * sur ces téléviseurs — rangée rattachée à l'écran principal (identifiant d'entrée), icône d'application,
     * cartes de type « film » et images en ligne uniquement (pas de vignettes générées par l'application).
     */
    fun isGoogleTv(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo("com.google.android.apps.tv.launcherx", 0); true
    } catch (e: Exception) { false }

    private fun inputId(ctx: Context): String =
        TvContractCompat.buildInputId(android.content.ComponentName(ctx, com.elarbi.omniiptv.ui.MainActivity::class.java))

    /**
     * Les rangées créées avant la 1.9.2 n'avaient pas d'identifiant d'entrée : Google TV les ignorait.
     * Une seule fois, elles sont supprimées puis recréées à la manière de CloudStream.
     */
    private fun migrate(ctx: Context) {
        val pr = prefs(ctx)
        if (pr.getBoolean("cs1", false)) return
        val cr = ctx.contentResolver
        for ((_, v) in pr.all) if (v is Long && v > 0) try { cr.delete(TvContractCompat.buildChannelUri(v), null, null) } catch (_: Exception) {}
        try { cr.delete(TvContractCompat.Channels.CONTENT_URI, null, null) } catch (_: Exception) {}
        val keep = pr.all.filterValues { it !is Long }
        val e = pr.edit().clear()
        keep.forEach { (k, v) ->
            when (v) { is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v); is String -> e.putString(k, v) }
        }
        e.putBoolean("cs1", true).apply()
    }

    private fun poster(ctx: Context, ch: Channel): Uri =
        if (ch.logo.startsWith("http")) Uri.parse(ch.logo)
        else Uri.parse("android.resource://${ctx.packageName}/${R.drawable.poster}")

    private fun channelExists(ctx: Context, id: Long): Boolean = try {
        ctx.contentResolver.query(TvContractCompat.buildChannelUri(id), arrayOf(BaseColumns._ID), null, null, null)
            ?.use { it.count > 0 } ?: false
    } catch (e: Exception) {
        false
    }

    /** Crée (si besoin) une rangée d'accueil et renvoie son identifiant. */
    fun ensureChannel(ctx: Context, slot: String, name: String, makeDefault: Boolean): Long? {
        if (!supported) return null
        return try {
            val pr = prefs(ctx)
            val saved = pr.getLong(slot, -1L)
            if (saved > 0 && channelExists(ctx, saved)) {
                // Nom changé dans les réglages : la rangée est renommée sur l'accueil.
                if (pr.getString("name_$slot", name) != name) try {
                    val cv = android.content.ContentValues().apply { put(TvContractCompat.Channels.COLUMN_DISPLAY_NAME, name) }
                    ctx.contentResolver.update(TvContractCompat.buildChannelUri(saved), cv, null, null)
                    pr.edit().putString("name_$slot", name).apply()
                } catch (_: Exception) {}
                return saved
            }
            val ch = TvChannel.Builder()
                .setType(TvContractCompat.Channels.TYPE_PREVIEW)
                .setDisplayName(name)
                .setAppLinkIntent(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("omniiptv://home")))
                .setAppLinkIconUri(Uri.parse("android.resource://${ctx.packageName}/mipmap/ic_launcher"))
                .setInputId(inputId(ctx))
                .setInternalProviderId(slot)
                .build()
            val uri = ctx.contentResolver.insert(TvContractCompat.Channels.CONTENT_URI, ch.toContentValues()) ?: return null
            val id = ContentUris.parseId(uri)
            try {
                val logo = ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher)
                if (logo != null) ChannelLogoUtils.storeChannelLogo(ctx, id, logo.toBitmap(192, 192))
            } catch (_: Exception) {
            }
            if (makeDefault) try { TvContractCompat.requestChannelBrowsable(ctx, id) } catch (_: Exception) {}
            pr.edit().putLong(slot, id).putString("name_$slot", name).apply()
            id
        } catch (e: Exception) {
            null
        }
    }

    /** Supprime une rangée de l'écran d'accueil. */
    fun deleteChannel(ctx: Context, slot: String) {
        if (!supported) return
        val pr = prefs(ctx)
        val id = pr.getLong(slot, -1L)
        if (id > 0) try { ctx.contentResolver.delete(TvContractCompat.buildChannelUri(id), null, null) } catch (_: Exception) {}
        pr.edit().remove(slot).remove("name_$slot").apply()
    }

    /** Demande au téléviseur d'afficher la rangée sur l'accueil (le téléviseur peut demander confirmation). */
    fun requestShow(ctx: Context, slot: String, name: String): Boolean {
        if (!supported) return false
        val id = ensureChannel(ctx, slot, name, false) ?: return false
        return try { TvContractCompat.requestChannelBrowsable(ctx, id); true } catch (_: Exception) { false }
    }

    private fun program(ctx: Context, channelId: Long, ch: Channel, weight: Int, style: String = "program", gtv: Boolean = false): PreviewProgram {
        val b = PreviewProgram.Builder()
            .setChannelId(channelId)
            .setIntentUri(deepLink(ch))
            .setInternalProviderId(ch.key)
            .setContentId(ch.key)
            .setWeight(weight)
        if (gtv) {
            // Cartes « à la CloudStream » : type film, image en ligne, titre et description simples.
            val p = if (ch.isVod) Library.progress(ch.key) else null
            val now = if (ch.isVod) null else Repo.nowNext(ch).first
            val episode = ch.isVod && (ch.isSeries || ch.key.contains("|E"))
            b.setType(if (episode) TvContractCompat.PreviewPrograms.TYPE_TV_EPISODE else TvContractCompat.PreviewPrograms.TYPE_MOVIE)
                .setTitle(ch.name)
                .setDescription(listOfNotNull(
                    if (ch.isVod && Library.isWatched(ch.key)) "✓ Déjà vu" else null,
                    p?.let { "Reprendre à $it %" },
                    now?.let { "${Ui.hm(it.start)} ${it.title}" },
                    ch.group.ifBlank { null }
                ).joinToString(" · "))
                .setPosterArtUri(poster(ctx, ch))
                .setPosterArtAspectRatio(if (ch.isVod) TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3 else TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
            return b.build()
        }
        if (ch.isVod) {
            val p = Library.progress(ch.key)
            b.setType(if (ch.isSeries || ch.key.contains("|E")) TvContractCompat.PreviewPrograms.TYPE_TV_EPISODE else TvContractCompat.PreviewPrograms.TYPE_MOVIE)
                .setTitle(ch.name)
                .setDescription((if (p != null) "Reprendre à $p % · " else "") + ch.group)
                .setPosterArtUri(poster(ctx, ch))
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3)
        } else if (style == "channel") {
            // Présentation « chaîne » : nom et logo, programme en description.
            val (now, next) = Repo.nowNext(ch)
            b.setType(TvContractCompat.PreviewPrograms.TYPE_CHANNEL)
                .setTitle(ch.name)
                .setDescription(listOfNotNull(now?.let { "${Ui.hm(it.start)} ${it.title}" }, next?.let { "puis ${it.title}" }).joinToString(" · ").ifBlank { ch.group })
                .setPosterArtUri(poster(ctx, ch))
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                .setLive(true)
        } else {
            val (now, next) = Repo.nowNext(ch)
            val art = try { Posters.make(ctx, ch, now, next) } catch (e: Exception) { poster(ctx, ch) }
            b.setType(TvContractCompat.PreviewPrograms.TYPE_CHANNEL)
                .setTitle(now?.title?.ifBlank { null } ?: ch.name)
                .setDescription(listOfNotNull(ch.name, now?.let { "${Ui.hm(it.start)}–${Ui.hm(it.end)}" }, next?.let { "puis ${it.title}" }).joinToString(" · "))
                .setPosterArtUri(art)
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                .setLive(true)
        }
        return b.build()
    }

    /** Rangées de l'accueil désactivées par l'utilisateur (« Tout retirer ») : plus rien n'est publié. */
    fun disabled(ctx: Context) = prefs(ctx).getBoolean("allRemoved", false)

    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("allRemoved", !on).apply()

    /**
     * Retire tout ce que l'application a placé sur le téléviseur : rangées de l'accueil, « Continuer à regarder »,
     * chaînes de l'onglet Direct et raccourcis. À faire avant de désinstaller, pour les téléviseurs dont
     * l'accueil garde ces éléments en mémoire après la désinstallation.
     */
    fun removeAll(ctx: Context): Int {
        if (!supported) {
            prefs(ctx).edit().clear().putBoolean("allRemoved", true).putBoolean("tif", false).apply()
            Shortcuts.removeAll(ctx)
            return 0
        }
        val cr = ctx.contentResolver
        var n = 0
        try { n += cr.delete(TvContractCompat.PreviewPrograms.CONTENT_URI, null, null) } catch (_: Exception) {}
        try { n += cr.delete(TvContractCompat.WatchNextPrograms.CONTENT_URI, null, null) } catch (_: Exception) {}
        try { n += cr.delete(TvContractCompat.Channels.CONTENT_URI, null, null) } catch (_: Exception) {}
        // Au cas où le téléviseur refuse la suppression globale : rangée par rangée.
        val pr = prefs(ctx)
        for ((k, v) in pr.all) {
            if (v is Long && v > 0) try { n += cr.delete(TvContractCompat.buildChannelUri(v), null, null) } catch (_: Exception) {}
        }
        pr.edit().clear().putBoolean("allRemoved", true).putBoolean("tif", false).apply()
        try { Posters.cleanup(ctx) } catch (_: Exception) {}
        Shortcuts.removeAll(ctx)
        return n
    }

    /** La rangée est-elle affichée par le téléviseur (acceptée sur l'accueil) ? null = inconnu. */
    fun isBrowsable(ctx: Context, slot: String): Boolean? {
        if (!supported) return null
        val id = prefs(ctx).getLong(slot, -1L)
        if (id <= 0) return false
        return try {
            ctx.contentResolver.query(TvContractCompat.buildChannelUri(id), arrayOf(TvContractCompat.Channels.COLUMN_BROWSABLE), null, null, null)
                ?.use { if (it.moveToFirst()) it.getInt(0) == 1 else false }
        } catch (e: Exception) { null }
    }

    /** Identifiant de la rangée principale (première rangée activée), si elle existe. */
    fun mainId(ctx: Context): Long? {
        val first = HomeRows.rows(ctx).firstOrNull { it.enabled } ?: return null
        return prefs(ctx).getLong(first.id, -1L).takeIf { it > 0 && channelExists(ctx, it) }
    }

    /**
     * Rétablit les rangées sur l'accueil : les rangées d'Omni sont supprimées puis recréées, la première
     * redevenant la rangée par défaut de l'application (celle que le téléviseur affiche d'office).
     */
    fun recreate(ctx: Context): Long? {
        if (!supported) return null
        val cr = ctx.contentResolver
        val pr = prefs(ctx)
        for ((_, v) in pr.all) if (v is Long && v > 0) try { cr.delete(TvContractCompat.buildChannelUri(v), null, null) } catch (_: Exception) {}
        try {
            cr.delete(TvContractCompat.Channels.CONTENT_URI, "${TvContractCompat.Channels.COLUMN_TYPE}=?", arrayOf(TvContractCompat.Channels.TYPE_PREVIEW))
        } catch (_: Exception) {}
        val tif = pr.getBoolean("tif", false)
        pr.edit().clear().putBoolean("tif", tif).putBoolean("cs1", true).apply()
        sync(ctx)
        return mainId(ctx)
    }

    /** Nombre d'éléments publiés dans la première rangée lors de la dernière mise à jour. */
    fun firstCount(ctx: Context) = prefs(ctx).getInt("firstCount", -1)

    /** Cartes effectivement acceptées par le téléviseur dans la première rangée (-1 : inconnu). */
    fun storedCount(ctx: Context) = prefs(ctx).getInt("storedCount", -1)

    /** Rangées regroupées dans la première (non affichées par le téléviseur). */
    fun mergedRows(ctx: Context): Set<String> = (prefs(ctx).getString("mergedRows", "") ?: "").split(',').filter { it.isNotBlank() }.toSet()

    /**
     * Met à jour toutes les rangées configurées (Réglages > Écran d'accueil du TV).
     * Google TV n'affiche qu'une rangée par application (la première) : le contenu des rangées que le
     * téléviseur n'affiche pas y est regroupé. Une rangée vide étant masquée par le téléviseur, la première
     * reçoit au besoin des chaînes de la source affichée.
     */
    fun sync(ctx: Context) {
        if (!supported || disabled(ctx)) return
        migrate(ctx)
        val gtv = isGoogleTv(ctx)
        val cr = ctx.contentResolver
        try { Posters.cleanup(ctx) } catch (_: Exception) {}
        val all = HomeRows.rows(ctx)
        all.filter { !it.enabled }.forEach { deleteChannel(ctx, it.id) }
        val rows = all.filter { it.enabled }
        if (rows.isEmpty()) return
        val ids = rows.mapIndexed { n, r -> ensureChannel(ctx, r.id, r.name, n == 0) }
        val itemsOf = rows.map { r -> try { HomeRows.items(r) } catch (e: Throwable) { emptyList() } }
        val mode = HomeRows.mergeMode(ctx)
        val merged = rows.indices.drop(1).filter { i ->
            when (mode) {
                "on" -> true
                "off" -> false
                else -> isBrowsable(ctx, rows[i].id) != true
            }
        }
        var first = itemsOf[0]
        if (merged.isNotEmpty()) first = (first + merged.flatMap { itemsOf[it] }).distinctBy { it.key }.take(maxOf(rows[0].max, 60))
        if (first.isEmpty()) first = try { HomeRows.fallback(rows[0].max) } catch (e: Throwable) { emptyList() }
        rows.forEachIndexed { n, row ->
            val id = ids[n] ?: return@forEachIndexed
            val list = if (n == 0) first else itemsOf[n]
            try {
                cr.delete(TvContractCompat.buildPreviewProgramsUriForChannel(id), null, null)
                list.forEachIndexed { i, ch ->
                    try { cr.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, program(ctx, id, ch, 1000 - i, row.style, gtv).toContentValues()) } catch (_: Exception) {}
                }
            } catch (_: Exception) {
            }
        }
        // La première rangée doit être visible : nouvelle demande si le téléviseur ne l'affiche pas.
        if (isBrowsable(ctx, rows[0].id) == false) ids[0]?.let { try { TvContractCompat.requestChannelBrowsable(ctx, it) } catch (_: Exception) {} }
        // Nombre de cartes réellement enregistrées par le téléviseur dans la première rangée (diagnostic).
        val stored = ids[0]?.let { id ->
            try { cr.query(TvContractCompat.buildPreviewProgramsUriForChannel(id), arrayOf(BaseColumns._ID), null, null, null)?.use { it.count } } catch (e: Exception) { null }
        } ?: -1
        prefs(ctx).edit().putInt("storedCount", stored).putInt("firstCount", first.size).putString("mergedRows", merged.joinToString(",") { rows[it].id }).apply()
    }

    /** Ajoute la chaîne (ou le film / l'épisode avec sa progression) à « Continuer à regarder ». */
    fun addWatchNext(ctx: Context, ch: Channel, pos: Long = 0L, dur: Long = 0L) {
        if (!supported) return
        if (ch.isVod && dur <= 0L) return
        if (disabled(ctx)) return
        try {
            removeWatchNext(ctx, ch.key)
            val b = WatchNextProgram.Builder()
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                .setLastEngagementTimeUtcMillis(System.currentTimeMillis())
                .setTitle(ch.name)
                .setPosterArtUri(poster(ctx, ch))
                .setPosterArtAspectRatio(TvContractCompat.WatchNextPrograms.ASPECT_RATIO_16_9)
                .setIntentUri(deepLink(ch))
                .setInternalProviderId(ch.key)
            if (ch.isVod) {
                val episode = ch.key.contains("|E")
                b.setType(if (episode) TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE else TvContractCompat.WatchNextPrograms.TYPE_MOVIE)
                    .setTitle(if (episode) "${ch.group} — ${ch.name}" else ch.name)
                    .setPosterArtAspectRatio(TvContractCompat.WatchNextPrograms.ASPECT_RATIO_2_3)
                    .setDescription(if (episode) "Épisode en cours" else ch.group)
                    .setLastPlaybackPositionMillis(pos.toInt())
                    .setDurationMillis(dur.toInt())
            } else {
                b.setType(TvContractCompat.WatchNextPrograms.TYPE_CHANNEL)
                    .setDescription(Repo.nowNext(ch).first?.title ?: ch.group)
                    .setLive(true)
            }
            ctx.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, b.build().toContentValues())
        } catch (_: Exception) {
        }
    }

    fun removeWatchNext(ctx: Context, key: String) {
        if (!supported) return
        try {
            val cr = ctx.contentResolver
            cr.query(
                TvContractCompat.WatchNextPrograms.CONTENT_URI,
                arrayOf(BaseColumns._ID, "internal_provider_id"), null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == key) cr.delete(TvContractCompat.buildWatchNextProgramUri(c.getLong(0)), null, null)
                }
            }
        } catch (_: Exception) {
        }
    }
}
