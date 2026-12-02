package com.elarbi.omniiptv.ui

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import com.elarbi.omniiptv.data.Diagnostics
import com.elarbi.omniiptv.data.Diagnostics.Level
import com.elarbi.omniiptv.data.PlaybackLog
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.model.Channel
import com.elarbi.omniiptv.model.SourceType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostic : test des sources (serveur, compte, liste), débit réel d'une chaîne, coupures,
 * débit Internet du téléviseur, et journal des arrêts constatés pendant vos lectures.
 *
 * Extras : mode = "sources" (toutes), "source" (+ sid), "stream" (+ key), "internet", "log".
 */
class DiagnosticActivity : FragmentActivity() {
    private lateinit var lines: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var title: TextView
    private lateinit var buttons: LinearLayout
    @Volatile private var running = false
    private var worker: Thread? = null

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.apply(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ThemeManager.background)
            setPadding(dp(28), dp(18), dp(28), dp(12))
        }
        title = TextView(this).apply {
            textSize = 22f; setTextColor(ThemeManager.accent); setTypeface(typeface, Typeface.BOLD)
        }
        root.addView(title)
        root.addView(TextView(this).apply {
            textSize = 13f; setTextColor(HINT)
            text = "Les tests consomment une connexion du compte : la lecture est arrêtée pendant ce temps."
            setPadding(0, dp(2), 0, dp(8))
        })
        buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply { addView(buttons); isHorizontalScrollBarEnabled = false })
        lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(24)) }
        scroll = ScrollView(this).apply {
            addView(lines)
            isFocusable = true
            isFocusableInTouchMode = false
        }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        start(intent.getStringExtra("mode") ?: "sources")
    }

    override fun onDestroy() {
        Diagnostics.cancelled = true
        super.onDestroy()
    }

    // ---------------- Boutons ----------------
    private fun setButtons(mode: String) {
        buttons.removeAllViews()
        fun b(label: String, f: () -> Unit) = buttons.addView(Ui.button(this, label, fullWidth = false) { if (!running) f() })
        b("↻ Relancer") { start(mode) }
        val sid = intent.getStringExtra("sid")
        if (mode == "source" && sid != null) b("📺 Tester une autre chaîne") { pickChannel(sid) }
        if (mode != "sources") b("🔌 Toutes les sources") { start("sources") }
        if (mode != "internet") b("📶 Débit Internet") { start("internet") }
        if (mode != "log") b("🧾 Journal des arrêts") { start("log") }
        b("Fermer") { finish() }
        buttons.getChildAt(0)?.requestFocus()
    }

    // ---------------- Affichage ----------------
    private fun add(l: Diagnostics.Line) {
        val (icon, color) = when (l.level) {
            Level.HEAD -> "" to ThemeManager.accent
            Level.INFO -> "•  " to Color.parseColor("#C9D1E0")
            Level.OK -> "✅  " to Color.parseColor("#7BE38B")
            Level.WARN -> "⚠  " to Color.parseColor("#FFC857")
            Level.FAIL -> "❌  " to Color.parseColor("#FF7A7A")
        }
        lines.addView(TextView(this).apply {
            text = icon + l.text
            setTextColor(color)
            if (l.level == Level.HEAD) {
                textSize = 18f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(14), 0, dp(4))
            } else {
                textSize = 16f; setPadding(dp(8), dp(3), 0, dp(3))
            }
        })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun progressLine(t: String): TextView = TextView(this).apply {
        text = "⏳  $t"; textSize = 15f; setTextColor(HINT); setPadding(dp(8), dp(3), 0, dp(3)); gravity = Gravity.START
    }

    // ---------------- Tests ----------------
    private fun start(mode: String) {
        if (running) return
        lines.removeAllViews()
        setButtons(mode)
        if (mode == "log") { title.text = "Journal des arrêts"; showLog(); return }
        val sid = intent.getStringExtra("sid")
        val key = intent.getStringExtra("key")
        val sample: Channel? = intent.getStringExtra("sample")?.let { Repo.findChannelQuick(it) }
        title.text = when (mode) {
            "internet" -> "Test du débit Internet"
            "stream" -> "Test de la chaîne"
            "source" -> "Test de la source"
            else -> "Test des sources"
        }
        val wait = progressLine("Test en cours… (environ 30 secondes)")
        lines.addView(wait)
        running = true
        Diagnostics.cancelled = false
        worker = Thread {
            val r = Diagnostics.Report { l -> runOnUiThread { if (!isFinishing) add(l) } }
            try {
                Diagnostics.network(this, r)
                Diagnostics.internet(r)
                when (mode) {
                    "internet" -> {}
                    "stream" -> {
                        val ch = key?.let { Repo.findChannelQuick(it) } ?: Repo.playContext.firstOrNull { it.key == key }
                        if (ch == null) r.fail("Chaîne introuvable") else Diagnostics.stream(ch, r, 15)
                    }
                    "source" -> {
                        val s = Repo.sources.firstOrNull { it.id == sid }
                        if (s == null) r.fail("Source introuvable") else Diagnostics.source(this, s, r, sample)
                    }
                    else -> {
                        val list = Repo.sources.filter { it.type == SourceType.XTREAM || it.type == SourceType.STALKER || it.type == SourceType.M3U }
                        if (list.isEmpty()) r.info("Aucune source IPTV à tester.")
                        for (s in list) { if (Diagnostics.cancelled) break; Diagnostics.source(this, s, r) }
                    }
                }
                if (!Diagnostics.cancelled) Diagnostics.conclusion(r)
            } catch (e: Throwable) {
                r.fail("Test interrompu : ${e.message ?: e.javaClass.simpleName}")
            }
            runOnUiThread {
                running = false
                if (!isFinishing) { lines.removeView(wait); buttons.getChildAt(0)?.requestFocus() }
            }
        }.apply { start() }
    }

    private fun pickChannel(sid: String) {
        val all = (Repo.cachedChannels(sid) ?: emptyList()).filter { !it.isVod && !it.url.startsWith("tuner:") }
        if (all.isEmpty()) { Ui.toast(this, "Liste vide : actualisez la source."); return }
        val recent = Repo.recents.filter { it.sourceId == sid && !it.isVod }
        val choices = (recent + all).distinctBy { it.key }.take(300)
        AlertDialog.Builder(this).setTitle("Chaîne à tester")
            .setItems(choices.map { it.name }.toTypedArray()) { _, w ->
                intent.putExtra("sample", choices[w].key)
                start("source")
            }
            .setNegativeButton("Annuler", null).show()
    }

    // ---------------- Journal ----------------
    private fun showLog() {
        val all = PlaybackLog.load()
        if (all.isEmpty()) {
            add(Diagnostics.Line(Level.INFO, "Aucune lecture enregistrée pour l'instant. Regardez des chaînes : chaque arrêt, " +
                "relance et erreur sera noté ici."))
            return
        }
        add(Diagnostics.Line(Level.HEAD, "Bilan par source (7 derniers jours, directs)"))
        val names = Repo.sources.associate { it.id to it.name }
        for (sid in all.map { it.sourceId }.distinct()) {
            val st = PlaybackLog.stats(sid) ?: continue
            val h = st.watchedMs / 3_600_000.0
            val perHour = if (h > 0) st.stalls / h else 0.0
            val txt = String.format(Locale.FRANCE, "%s : %.1f h regardées, %d arrêts (%.1f/h, %d s perdues), %d relances",
                names[sid] ?: "Source supprimée", h, st.stalls, perHour, st.stallMs / 1000, st.reconnects)
            add(Diagnostics.Line(when { st.watchedMs < 300_000L -> Level.INFO; perHour < 1 -> Level.OK; perHour < 6 -> Level.WARN; else -> Level.FAIL }, txt))
        }
        add(Diagnostics.Line(Level.HEAD, "Dernières lectures"))
        val f = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE)
        for (s in all.takeLast(40).asReversed()) {
            val min = s.watchedMs / 60_000L
            val sec = (s.watchedMs / 1000L) % 60
            val txt = "${f.format(Date(s.time))}  ${s.name} — ${min} min ${sec} s, ${s.stalls} arrêt(s)" +
                (if (s.stallMs > 0) " (${s.stallMs / 1000} s)" else "") +
                (if (s.reconnects > 0) ", ${s.reconnects} relance(s)" else "") +
                (if (s.error.isNotBlank()) ", erreur ${s.error}" else "")
            add(Diagnostics.Line(when { s.stalls == 0 && s.reconnects == 0 && s.error.isBlank() -> Level.OK; s.stalls <= 2 && s.error.isBlank() -> Level.WARN; else -> Level.FAIL }, txt))
        }
        buttons.addView(Ui.button(this, "🗑 Effacer le journal", fullWidth = false) {
            PlaybackLog.clear(); start("log")
        })
    }

    companion object {
        private val HINT = Color.parseColor("#9AA3B5")
    }
}
