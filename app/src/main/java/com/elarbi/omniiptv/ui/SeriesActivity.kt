package com.elarbi.omniiptv.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.elarbi.omniiptv.R
import com.elarbi.omniiptv.data.Library
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.data.XtreamClient
import com.elarbi.omniiptv.model.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Épisodes d'une série Xtream, avec reprise et enchaînement automatique. */
class SeriesActivity : FragmentActivity() {
    private lateinit var listView: ListView
    private lateinit var status: TextView
    private var episodes: List<Channel> = emptyList()
    private lateinit var adapter: ChannelRowAdapter
    private var series: Channel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_series)
        listView = findViewById(R.id.se_list)
        status = findViewById(R.id.se_status)
        adapter = ChannelRowAdapter(this, emptyList())
        listView.adapter = adapter
        val key = intent.getStringExtra("key") ?: return finish()
        val s = Repo.findChannel(key) ?: return finish()
        series = s
        findViewById<TextView>(R.id.se_title).text = s.name
        val watchBtn = findViewById<Button>(R.id.se_watch)
        fun label() { watchBtn.text = if (Library.isWatch(s.key)) "Retirer de « À regarder »" else "Ajouter la série à « À regarder »" }
        label()
        watchBtn.setOnClickListener { Library.toggleWatch(s); label() }
        findViewById<Button>(R.id.se_resume).setOnClickListener { play(nextIndex()) }
        listView.setOnItemClickListener { _, _, pos, _ -> play(pos) }
        // Appui long (ou touche Menu) sur un épisode : marquer vu / non vu.
        listView.setOnItemLongClickListener { _, _, pos, _ ->
            val ep = episodes.getOrNull(pos) ?: return@setOnItemLongClickListener true
            val seen = Library.isWatched(ep.key)
            val opts = arrayListOf<Pair<String, () -> Unit>>(
                (if (seen) "↺ Marquer comme non vu" else "✓ Marquer comme vu") to { Library.setWatched(ep, !seen, s.key) },
                "✓ Marquer vus tous les épisodes jusqu'à celui-ci" to { episodes.take(pos + 1).forEach { Library.setWatched(it, true, s.key) } },
                "▶ Lire depuis le début" to { Library.restart(ep.key); play(pos) }
            )
            if (Library.seriesWatched(s) > 0) opts += "🗑 Effacer tous les épisodes vus" to { Library.clearSeries(s) }
            android.app.AlertDialog.Builder(this).setTitle(ep.name)
                .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second(); adapter.notifyDataSetChanged(); updateStatus() }
                .setNegativeButton("Fermer", null).show()
            true
        }
        load(s)
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        adapter.notifyDataSetChanged()
    }

    private fun load(s: Channel) {
        val src = Repo.sources.firstOrNull { it.id == s.sourceId } ?: return
        status.text = "Chargement des épisodes…"
        lifecycleScope.launch {
            try {
                episodes = withContext(Dispatchers.IO) {
                    if (s.url.startsWith(com.elarbi.omniiptv.data.SeriesGrouper.PREFIX)) com.elarbi.omniiptv.data.SeriesGrouper.episodes(s)
                    else if (s.url.startsWith("stkseries:")) Repo.stalker(src.id).episodes(s.url, s.name)
                    else XtreamClient(src).episodes(s.url.removePrefix("xtseries:"), s.name)
                }
                adapter.items = episodes
                adapter.notifyDataSetChanged()
                updateStatus()
                listView.setSelection(nextIndex())
                listView.requestFocus()
            } catch (e: Exception) {
                status.text = "Erreur : ${e.message}"
            }
        }
    }

    private fun play(i: Int) {
        val ep = episodes.getOrNull(i) ?: return
        Repo.playContext = episodes
        startActivity(Intent(this, PlayerActivity::class.java).putExtra("key", ep.key).putExtra("series", series?.key))
    }

    /** Épisode à reprendre : celui en cours, sinon celui qui suit le dernier vu. */
    private fun nextIndex(): Int {
        val inProgress = episodes.indexOfFirst { Library.progress(it.key) != null }
        if (inProgress >= 0) return inProgress
        val last = episodes.indexOfLast { Library.isWatched(it.key) }
        return if (last >= 0 && last + 1 < episodes.size) last + 1 else 0
    }

    private fun updateStatus() {
        if (episodes.isEmpty()) return
        val seen = episodes.count { Library.isWatched(it.key) }
        status.text = "${episodes.size} épisodes" + if (seen > 0) " · ✓ $seen vu${if (seen > 1) "s" else ""}" else ""
    }
}
