package com.elarbi.omniiptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import com.elarbi.omniiptv.data.Feeds
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.model.Channel

/** Fils d'actualités : gestion des flux et ouverture d'un élément (vidéo dans Omni, article en résumé). */
object FeedsUi {
    private val main = Handler(Looper.getMainLooper())

    fun manage(a: Activity, done: () -> Unit) {
        val feeds = Feeds.list()
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "▶ Ajouter une chaîne YouTube (@nom ou adresse)…" to { addYoutube(a, done) }
        opts += "📰 Ajouter un flux RSS (adresse)…" to { addUrl(a, done) }
        val sugg = Feeds.suggestions.filter { s -> feeds.none { it.url == s.url } }
        if (sugg.isNotEmpty()) opts += "⭐ Suggestions de sites d'information…" to {
            val names = sugg.map { it.title }.toTypedArray()
            val pick = BooleanArray(sugg.size)
            AlertDialog.Builder(a).setTitle("Ajouter des fils d'actualités")
                .setMultiChoiceItems(names, pick) { _, w, c -> pick[w] = c }
                .setPositiveButton("Ajouter") { _, _ ->
                    sugg.filterIndexed { i, _ -> pick[i] }.forEach { Feeds.add(it.title, it.url) }
                    refresh(a, done)
                }.setNegativeButton("Annuler", null).show()
        }
        for (f in feeds) opts += "🗑 Retirer « ${f.title} »" to { Feeds.remove(f.id); done() }
        if (feeds.isNotEmpty()) opts += "↻ Actualiser les fils" to { refresh(a, done) }
        AlertDialog.Builder(a).setTitle("📰 Fils d'actualités" + if (feeds.isNotEmpty()) "  (${feeds.size})" else "")
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Fermer", null).show()
    }

    private fun addUrl(a: Activity, done: () -> Unit) {
        val e = EditText(a).apply { hint = "https://exemple.ma/feed"; isSingleLine = true }
        AlertDialog.Builder(a).setTitle("Adresse du flux RSS ou Atom").setView(e)
            .setPositiveButton("Ajouter") { _, _ ->
                val u = e.text.toString().trim()
                if (!u.startsWith("http")) { Ui.toast(a, "Adresse invalide."); return@setPositiveButton }
                Feeds.add(Uri.parse(u).host?.removePrefix("www.") ?: u, u)
                refresh(a, done)
            }.setNegativeButton("Annuler", null).show()
    }

    private fun addYoutube(a: Activity, done: () -> Unit) {
        val e = EditText(a).apply { hint = "@nomdelachaine"; isSingleLine = true }
        AlertDialog.Builder(a).setTitle("Chaîne YouTube").setView(e)
            .setPositiveButton("Ajouter") { _, _ ->
                val q = e.text.toString().trim()
                if (q.length < 2) return@setPositiveButton
                Thread {
                    val r = Feeds.youtubeFeed(q)
                    main.post {
                        if (r == null) Ui.toast(a, "Chaîne YouTube introuvable : vérifiez le nom (@…).")
                        else { Feeds.add(r.first, r.second); refresh(a, done) }
                    }
                }.start()
            }.setNegativeButton("Annuler", null).show()
    }

    fun refresh(a: Activity, done: () -> Unit) {
        Ui.toast(a, "Lecture des fils d'actualités…")
        Thread {
            val n = try { Feeds.refresh().size } catch (e: Exception) { 0 }
            main.post { if (!a.isFinishing) { Ui.toast(a, "📰 $n nouvelles."); done() } }
        }.start()
    }

    /** Vidéo (YouTube ou fichier) : lecture dans Omni ; article : résumé, et lien si un navigateur existe. */
    fun open(a: Activity, it: Feeds.Item) {
        when {
            it.youtubeId.isNotBlank() -> a.startActivity(Intent(a, YouTubeEmbedActivity::class.java).putExtra("videoId", it.youtubeId).putExtra("title", it.title))
            it.video.isNotBlank() -> {
                val ch = Channel(key = "feed|" + it.video.hashCode(), sourceId = "", name = it.title, url = it.video, logo = it.image, group = Feeds.feedTitle(it.feed), isVod = true)
                Repo.playContext = listOf(ch)
                a.startActivity(Intent(a, PlayerActivity::class.java).putExtra("key", ch.key))
            }
            else -> {
                val b = AlertDialog.Builder(a).setTitle(it.title)
                    .setMessage(Feeds.feedTitle(it.feed) + "\n\n" + it.summary.ifBlank { "Pas de résumé pour cet article." })
                    .setPositiveButton("Fermer", null)
                val view = Intent(Intent.ACTION_VIEW, Uri.parse(it.link))
                if (it.link.startsWith("http") && view.resolveActivity(a.packageManager) != null)
                    b.setNeutralButton("Ouvrir l'article") { _, _ -> try { a.startActivity(view) } catch (_: Exception) {} }
                b.show()
            }
        }
    }
}
