package com.elarbi.omniiptv.data

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Omni comme point d'entrée unique du streaming : les applications de vidéo installées sur le téléviseur
 * (Oscar TV, Ostora TV, CloudStream, Netflix, YouTube, Shahid…) réunies sur l'accueil, et la recherche
 * transmise à celles qui l'acceptent. Omni ne lit pas leurs contenus : il ouvre l'application.
 */
object StreamingApps {
    /** Applications de vidéo connues (ordre d'affichage par défaut). */
    private val known = listOf(
        "com.drama.mp4",                      // Oscar TV
        "com.t4w.ostora516",                  // Ostora TV (الأسطورة)
        "com.lagradost.cloudstream3",         // CloudStream
        "net.mbc.shahidTV",                   // Shahid
        "com.netflix.ninja",                  // Netflix
        "com.google.android.youtube.tv",      // YouTube
        "com.amazon.amazonvideo.livingroom",  // Prime Video
        "com.disney.disneyplus",              // Disney+
        "com.osn.go", "com.starzplay.tv", "com.wavo.tv",
        "iptv.player.pro",                    // VU IPTV Player
        "com.tdm.manager",                    // TDM
        "info.t4w.vp",                        // Url Video Player
        "com.nst.iptvsmarterstvbox", "com.ottplay.ottplay", "ar.tvplayer.tv", "org.xbmc.kodi",
        "com.google.android.youtube.tvmusic"
    )

    /** Applications de streaming installées (connues, ou au nom évocateur), sans Omni lui-même. */
    fun installed(ctx: Context, apps: List<Launcher.App>): List<Launcher.App> {
        val words = Regex("(?i)\\b(tv|iptv|stream|cin[eé]ma?|film|movie|series?|sport|player|live|vod|play)\\b")
        val byPkg = apps.associateBy { it.pkg }
        val first = known.mapNotNull { byPkg[it] }
        val other = apps.filter { a ->
            a.pkg != ctx.packageName && a.pkg !in known && words.containsMatchIn(a.label) &&
                !a.pkg.startsWith("com.android.") && !a.pkg.startsWith("com.mediatek.") && !a.pkg.contains("settings")
        }
        return (first + other).distinctBy { it.pkg }
    }

    /** Applications qui acceptent une recherche envoyée par Omni : (paquet, intention). */
    fun searchTargets(ctx: Context, apps: List<Launcher.App>, q: String): List<Pair<Launcher.App, Intent>> {
        val pm = ctx.packageManager
        val out = ArrayList<Pair<Launcher.App, Intent>>()
        for (a in installed(ctx, apps)) {
            val search = Intent(Intent.ACTION_SEARCH).setPackage(a.pkg).putExtra(SearchManager.QUERY, q)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = try { pm.queryIntentActivities(search, 0).isNotEmpty() } catch (e: Exception) { false }
            if (ok) { out += a to search; continue }
            if (a.pkg == "com.netflix.ninja") {
                val v = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.netflix.com/search?q=" + Uri.encode(q)))
                    .setPackage(a.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (try { pm.queryIntentActivities(v, 0).isNotEmpty() } catch (e: Exception) { false }) out += a to v
            }
        }
        return out
    }
}
