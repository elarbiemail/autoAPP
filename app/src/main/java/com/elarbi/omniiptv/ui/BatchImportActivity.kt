package com.elarbi.omniiptv.ui

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import com.elarbi.omniiptv.data.BatchImport
import com.elarbi.omniiptv.data.BatchImport.Candidate
import com.elarbi.omniiptv.data.BatchImport.State
import com.elarbi.omniiptv.data.Http
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.home.HomeSyncWorker
import com.elarbi.omniiptv.model.SourceType
import okhttp3.Request
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Ajout de sources par lots : coller (ou charger depuis un lien) une liste de sources de même forme,
 * les vérifier (compte, liste, lecture d'une chaîne), puis ajouter celles qui marchent.
 */
class BatchImportActivity : FragmentActivity() {
    private lateinit var input: EditText
    private lateinit var summary: TextView
    private lateinit var listView: ListView
    private lateinit var btnTest: Button
    private lateinit var btnAdd: Button
    private lateinit var btnStream: Button
    private val typeButtons = ArrayList<Pair<SourceType?, Button>>()
    private var forced: SourceType? = null
    private var testStream = true
    private val cands = ArrayList<Candidate>()
    private var pool: ExecutorService? = null
    @Volatile private var pending = 0
    /** Série de vérifications en cours (les résultats d'une série arrêtée sont ignorés). */
    private var gen = 0

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.apply(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ThemeManager.background)
            setPadding(dp(28), dp(16), dp(28), dp(10))
        }
        root.addView(TextView(this).apply {
            text = "Ajouter des sources par lots"
            textSize = 22f; setTextColor(ThemeManager.accent); setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            textSize = 13f; setTextColor(HINT); setPadding(0, dp(2), 0, dp(6))
            text = "Collez une liste : un portail suivi de ses adresses MAC (une ou plusieurs), des comptes Xtream " +
                "(lien get.php, ou « adresse identifiant mot de passe »), ou des liens M3U. Les blocs « Portal : … / MAC : … » " +
                "et « Host / Username / Password » sont reconnus."
        })
        // Type de sources
        val types = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((t, label) in listOf(null to "Automatique", SourceType.STALKER to "Portails MAC", SourceType.XTREAM to "Xtream", SourceType.M3U to "M3U")) {
            val b = Ui.button(this, label, fullWidth = false) { forced = t; paintTypes(); if (cands.isNotEmpty()) analyse() }
            typeButtons += t to b
            types.addView(b)
        }
        root.addView(HorizontalScrollView(this).apply { addView(types); isHorizontalScrollBarEnabled = false })
        input = EditText(this).apply {
            hint = "http://portail.exemple.com:8080/c/\n00:1A:79:AA:BB:CC\n00:1A:79:11:22:33\n\nhttp://serveur.exemple:8000/get.php?username=…&password=…"
            setHintTextColor(0x66FFFFFF)
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = false
            minLines = 3; maxLines = 6
            setBackgroundColor(0x22FFFFFF)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        root.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        val acts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        acts.addView(Ui.button(this, "🔍 Reconnaître les sources", fullWidth = false) { analyse() })
        acts.addView(Ui.button(this, "🌐 Charger depuis un lien", fullWidth = false) { loadFromLink() })
        acts.addView(Ui.button(this, "📋 Coller", fullWidth = false) { paste() })
        btnStream = Ui.button(this, "", fullWidth = false) { testStream = !testStream; paintStream() }
        acts.addView(btnStream)
        root.addView(HorizontalScrollView(this).apply { addView(acts); isHorizontalScrollBarEnabled = false })
        summary = TextView(this).apply { textSize = 15f; setTextColor(Color.WHITE); setPadding(0, dp(6), 0, dp(4)) }
        root.addView(summary)
        listView = ListView(this).apply {
            adapter = Adapter()
            divider = null
            itemsCanFocus = false
            selector = android.graphics.drawable.ColorDrawable(0x55FFB020)
            setOnItemClickListener { _, _, pos, _ -> cands.getOrNull(pos)?.let { c -> if (!c.existing) { c.checked = !c.checked; refresh() } } }
            setOnItemLongClickListener { _, _, pos, _ -> cands.getOrNull(pos)?.let { itemMenu(it) }; true }
        }
        root.addView(listView, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnTest = Ui.button(this, "▶ Vérifier", fullWidth = false) { if (pending > 0) stopTests() else testAll() }
        bottom.addView(btnTest)
        bottom.addView(Ui.button(this, "☑ Garder celles qui marchent", fullWidth = false) {
            cands.forEach { if (!it.existing) it.checked = it.state == State.OK || (it.state == State.WARN && it.checked) }
            refresh()
        })
        btnAdd = Ui.button(this, "", fullWidth = false) { addChecked() }
        bottom.addView(btnAdd)
        root.addView(HorizontalScrollView(this).apply { addView(bottom); isHorizontalScrollBarEnabled = false })
        setContentView(root)
        paintTypes(); paintStream()
        val kept = keep
        if (savedInstanceState != null && kept != null) {
            // Écran recréé (rotation, mémoire, clavier) : on retrouve la liste et les résultats.
            forced = kept.forced; testStream = kept.stream
            cands.addAll(kept.list)
            paintTypes(); paintStream()
        } else intent.getStringExtra("text")?.let { input.setText(it); analyse() }
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        keep = Kept(ArrayList(cands), forced, testStream)
    }

    /** On ne quitte pas l'écran de vérification par erreur : les résultats seraient perdus. */
    override fun onBackPressed() {
        val pendingAdd = cands.count { !it.existing && it.state != State.FAIL }
        if (pendingAdd > 0 || pending > 0) {
            AlertDialog.Builder(this).setTitle("Quitter la vérification ?")
                .setMessage("$pendingAdd source(s) reconnue(s) ne sont pas encore ajoutées. Les résultats seront perdus.")
                .setPositiveButton("Rester", null)
                .setNegativeButton("Quitter") { _, _ -> keep = null; finish() }
                .show()
            return
        }
        keep = null
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onDestroy() {
        pool?.shutdownNow()
        super.onDestroy()
    }

    private fun paintTypes() {
        for ((t, b) in typeButtons) b.alpha = if (t == forced) 1f else 0.55f
    }

    private fun paintStream() {
        btnStream.text = if (testStream) "▶ Tester aussi la lecture : oui" else "▶ Tester aussi la lecture : non"
    }

    // ---------------- Texte ----------------
    private fun analyse() {
        stopTests()
        val text = input.text.toString()
        cands.clear()
        cands += BatchImport.parse(text, forced)
        refresh()
        if (cands.isEmpty()) {
            summary.text = if (text.isBlank()) "Collez une liste ou chargez-la depuis un lien." else
                "Aucune source reconnue. Vérifiez le type choisi ou le format (adresse http://…, adresse MAC 00:1A:79:…)."
        } else listView.requestFocus()
    }

    private fun paste() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val t = try { cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() } catch (e: Exception) { null }
        if (t.isNullOrBlank()) { Ui.toast(this, "Le presse-papiers est vide."); return }
        input.setText((input.text.toString().trimEnd() + "\n" + t).trim())
        analyse()
    }

    /** Liste publiée en ligne (texte brut, Pastebin, Gist…) : pratique sur le téléviseur. */
    private fun loadFromLink() {
        val e = EditText(this).apply {
            hint = "https://pastebin.com/…  ou  https://…/liste.txt"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        AlertDialog.Builder(this).setTitle("Charger la liste depuis un lien").setView(e)
            .setPositiveButton("Charger") { _, _ ->
                var u = e.text.toString().trim()
                if (u.isBlank()) return@setPositiveButton
                if (!u.contains("://")) u = "https://$u"
                // Pastebin : version texte brut.
                Regex("^https?://pastebin\\.com/(?!raw/)([A-Za-z0-9]+)$").find(u)?.let { u = "https://pastebin.com/raw/${it.groupValues[1]}" }
                summary.text = "Chargement de la liste…"
                Thread {
                    val res = try {
                        Http.client.newCall(Request.Builder().url(u).header("User-Agent", Http.DEFAULT_UA).build()).execute().use { r ->
                            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                            val body = r.body?.byteStream()?.use { s -> s.readBytes().take(2_000_000).toByteArray().toString(Charsets.UTF_8) } ?: ""
                            Result.success(body)
                        }
                    } catch (ex: Exception) { Result.failure(ex) }
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        res.onSuccess { t ->
                            // Page web : on garde le texte visible.
                            val text = if (t.contains("<html", true)) android.text.Html.fromHtml(t).toString() else t
                            input.setText(text.take(200_000))
                            analyse()
                        }.onFailure { ex -> summary.text = "Lien injoignable : ${ex.message}" }
                    }
                }.start()
            }
            .setNegativeButton("Annuler", null).show()
        e.requestFocus()
    }

    // ---------------- Vérification ----------------
    private fun testAll() {
        val todo = cands.filter { !it.existing && (it.state == State.WAIT || it.state == State.FAIL || it.state == State.WARN || it.state == State.OK) }
        if (todo.isEmpty()) { Ui.toast(this, "Rien à vérifier : reconnaissez d'abord les sources."); return }
        test(todo)
    }

    private fun test(list: List<Candidate>) {
        stopTests()
        val p = Executors.newFixedThreadPool(3)
        pool = p
        val g = ++gen
        com.elarbi.omniiptv.data.Diagnostics.cancelled = false
        pending = list.size
        list.forEach { it.state = State.WAIT; it.detail = "En attente…" }
        refresh()
        for (c in list) p.execute {
            try { BatchImport.check(c, testStream) } catch (_: Throwable) {}
            runOnUiThread {
                if (g != gen) { if (!isFinishing) refresh(); return@runOnUiThread }
                pending = (pending - 1).coerceAtLeast(0)
                if (!isFinishing) refresh()
                if (pending == 0 && !isFinishing) done()
            }
        }
        p.shutdown()
    }

    private fun stopTests() {
        gen++
        pool?.shutdownNow()
        pool = null
        if (pending > 0) {
            cands.forEach { if (it.state == State.RUNNING || (it.state == State.WAIT && it.detail == "En attente…")) { it.state = State.WAIT; it.detail = "Vérification arrêtée" } }
        }
        pending = 0
        refresh()
    }

    /** Fin de la vérification : on reste ici, avec le bilan et le choix de la suite. */
    private fun done() {
        val ok = cands.count { it.state == State.OK }
        val warn = cands.count { it.state == State.WARN }
        val fail = cands.count { it.state == State.FAIL }
        listView.requestFocus()
        listView.setSelection(0)
        AlertDialog.Builder(this).setTitle("Vérification terminée")
            .setMessage("✅ $ok source(s) qui marchent\n⚠ $warn à surveiller (lecture lente, expiration proche, connexions prises…)\n" +
                "❌ $fail en échec\n\nConsultez le détail de chaque source dans la liste (OK maintenu : détail complet), puis décidez.")
            .setPositiveButton(if (ok > 0) "Ajouter les $ok qui marchent" else "Voir les résultats") { _, _ ->
                if (ok > 0) {
                    cands.forEach { if (!it.existing) it.checked = it.state == State.OK }
                    refresh(); addChecked()
                }
            }
            .setNegativeButton("Voir les résultats", null)
            .show()
    }

    // ---------------- Ajout ----------------
    private fun addChecked() {
        val chosen = cands.filter { it.checked && !it.existing }
        if (chosen.isEmpty()) { Ui.toast(this, "Cochez au moins une source."); return }
        val failing = chosen.count { it.state == State.FAIL }
        val untested = chosen.count { it.state == State.WAIT }
        val warn = buildString {
            if (failing > 0) append("$failing source(s) cochée(s) n'ont pas fonctionné à la vérification.\n")
            if (untested > 0) append("$untested source(s) n'ont pas été vérifiées.\n")
        }
        AlertDialog.Builder(this).setTitle("Ajouter ${chosen.size} source(s) ?")
            .setMessage(warn + "Les listes de chaînes seront ensuite chargées (cela peut prendre quelques minutes pour beaucoup de portails).")
            .setPositiveButton("Ajouter et charger") { _, _ -> save(chosen, true) }
            .setNeutralButton("Ajouter seulement") { _, _ -> save(chosen, false) }
            .setNegativeButton("Annuler", null).show()
    }

    private fun save(chosen: List<Candidate>, load: Boolean) {
        keep = null
        val used = HashSet(Repo.sources.map { it.name })
        val sources = chosen.map { c ->
            var name = c.label.replace("  ·  ", " · ")
            var n = 2
            while (name in used) name = c.label.replace("  ·  ", " · ") + " ($n)".also { n++ }
            used += name
            c.toSource(name).also { Repo.upsertSource(it); c.existing = true; c.checked = false; c.detail = "Ajoutée" }
        }
        if (Repo.activeSourceId == null) Repo.activeSourceId = sources.first().id
        refresh()
        if (!load) { Ui.toast(this, "${sources.size} source(s) ajoutée(s)"); finish(); return }
        ProgressUi.run(this, "Chargement de ${sources.size} source(s)", {
            val out = StringBuilder()
            for (s in sources) {
                try { val n = Repo.refresh(s, withEpg = false); out.append("✅ ${s.name} : $n éléments\n") }
                catch (e: Exception) { out.append("❌ ${s.name} : ${e.message}\n") }
            }
            out.toString().trim()
        }) { r ->
            HomeSyncWorker.runNow(this)
            r.onSuccess { msg ->
                AlertDialog.Builder(this).setTitle("Sources ajoutées").setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
            }.onFailure { e -> Ui.toast(this, "Échec : ${e.message}"); finish() }
        }
    }

    private fun itemMenu(c: Candidate) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        if (!c.existing) {
            opts += (if (c.checked) "☐ Ne pas ajouter" else "☑ Ajouter") to { c.checked = !c.checked; refresh() }
            opts += "▶ Vérifier cette source" to { test(listOf(c)) }
        }
        opts += "ℹ Détail de la vérification" to {
            val who = when (c.type) {
                SourceType.STALKER -> "Portail : ${c.url}\nMAC : ${c.mac}"
                SourceType.XTREAM -> "Serveur : ${c.url}\nIdentifiant : ${c.user}"
                else -> "Liste : ${c.url}"
            }
            AlertDialog.Builder(this).setTitle(c.label)
                .setMessage(who + "\n\n" + c.detail.ifBlank { "Pas encore vérifiée." }.replace("  •  ", "\n"))
                .setPositiveButton("OK", null).show()
        }
        opts += "🗑 Retirer de la liste" to { cands.remove(c); refresh() }
        AlertDialog.Builder(this).setTitle(c.label)
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    // ---------------- Affichage ----------------
    private fun refresh() {
        (listView.adapter as BaseAdapter).notifyDataSetChanged()
        summary.text = if (cands.isEmpty()) "Aucune source pour l'instant." else BatchImport.summary(cands)
        btnAdd.text = "➕ Ajouter (${cands.count { it.checked && !it.existing }})"
        btnTest.text = if (pending > 0) "⏹ Arrêter ($pending)" else "▶ Vérifier"
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = cands.size
        override fun getItem(position: Int) = cands[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val c = cands[position]
            val box = (convertView as? LinearLayout) ?: LinearLayout(this@BatchImportActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                addView(TextView(context).apply { textSize = 16f; setTextColor(Color.WHITE) })
                addView(TextView(context).apply { textSize = 13f })
            }
            val t1 = box.getChildAt(0) as TextView
            val t2 = box.getChildAt(1) as TextView
            val mark = when { c.existing -> "•"; c.checked -> "☑"; else -> "☐" }
            t1.text = "$mark  [${c.typeShort}]  ${c.label}"
            t1.alpha = if (c.checked || c.existing) 1f else 0.6f
            val (icon, color) = when (c.state) {
                State.WAIT -> "" to HINT
                State.RUNNING -> "⏳ " to Color.parseColor("#9FC5FF")
                State.OK -> "✅ " to Color.parseColor("#7BE38B")
                State.WARN -> "⚠ " to Color.parseColor("#FFC857")
                State.FAIL -> "" to Color.parseColor("#FF7A7A")
            }
            t2.text = icon + c.detail.ifBlank { if (c.state == State.WAIT) "Pas encore vérifiée" else "" }
            t2.setTextColor(color)
            return box
        }
    }

    private class Kept(val list: List<Candidate>, val forced: SourceType?, val stream: Boolean)

    companion object {
        private val HINT = Color.parseColor("#9AA3B5")
        /** Résultats gardés si l'écran est recréé. */
        private var keep: Kept? = null
    }
}
