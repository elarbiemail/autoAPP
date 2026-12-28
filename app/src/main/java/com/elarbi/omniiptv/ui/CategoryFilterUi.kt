package com.elarbi.omniiptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import com.elarbi.omniiptv.data.CatFilter
import com.elarbi.omniiptv.data.Prefs
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.model.Source
import com.elarbi.omniiptv.model.SourceType
import java.util.Locale

/**
 * « Catégories à télécharger » d'une source : on coche ce qui est utile (direct, films, séries, ou par
 * langue / pays), le reste est purgé de la liste enregistrée et n'est plus téléchargé.
 */
object CategoryFilterUi {
    private val main = Handler(Looper.getMainLooper())
    private val KINDS = listOf(CatFilter.LIVE to "📺 Direct", CatFilter.MOVIE to "🎬 Films", CatFilter.SERIES to "🎞 Séries")
    private val UNITS = mapOf(CatFilter.LIVE to "chaînes", CatFilter.MOVIE to "films", CatFilter.SERIES to "séries")

    fun supported(s: Source) = s.type == SourceType.M3U || s.type == SourceType.XTREAM || s.type == SourceType.STALKER

    private class State(
        val s: Source,
        val cats: LinkedHashMap<String, CatFilter.Cat>,
        val kept: HashSet<String>,
        var ignoreNew: Boolean,
        val remoteOk: Boolean
    ) {
        fun of(kind: Int) = cats.values.filter { it.kind == kind }
    }

    /** [refresh] relance le téléchargement de la source ; [done] redessine l'écran appelant. */
    fun open(a: Activity, s: Source, refresh: (Source) -> Unit, done: () -> Unit) {
        if (!supported(s)) { Ui.toast(a, "Cette source n'a pas de catégories à choisir."); return }
        var cancelled = false
        val wait = AlertDialog.Builder(a).setTitle("📥 Catégories de « ${s.name} »")
            .setMessage(if (s.type == SourceType.M3U) "Lecture de la liste enregistrée…" else "Lecture de la liste enregistrée et demande des catégories au serveur…")
            .setNegativeButton("Annuler") { _, _ -> cancelled = true }
            .create()
        wait.show()
        Thread {
            val st = try { load(s) } catch (e: Throwable) { null }
            main.post {
                try { wait.dismiss() } catch (_: Exception) {}
                if (cancelled || a.isFinishing) return@post
                when {
                    st == null -> Ui.toast(a, "Lecture des catégories impossible.")
                    st.cats.isEmpty() -> AlertDialog.Builder(a).setTitle("Aucune catégorie")
                        .setMessage("La liste de « ${s.name} » n'est pas encore téléchargée et le serveur n'a pas donné ses catégories. " +
                            "Actualisez la source, puis revenez ici.")
                        .setPositiveButton("Actualiser") { _, _ -> refresh(s) }
                        .setNegativeButton("Fermer", null).show()
                    else -> summary(a, st, refresh, done)
                }
            }
        }.start()
    }

    private fun load(s: Source): State {
        val f = CatFilter.get(s.id)
        val stats = CatFilter.stats(Repo.listFile(s.id))
        val remote = Repo.remoteCategories(s)
        val cats = LinkedHashMap<String, CatFilter.Cat>()
        // Ordre du fournisseur quand il l'indique, puis ce qui n'est que dans la liste, puis les catégories déjà purgées.
        remote?.let { (live, mov, ser) ->
            for ((kind, l) in listOf(CatFilter.LIVE to live, CatFilter.MOVIE to mov, CatFilter.SERIES to ser))
                for (raw in l) {
                    val n = CatFilter.canon(raw)
                    if (n !in cats) cats[n] = stats[n] ?: CatFilter.Cat(n, kind, 0, false)
                }
        }
        for ((n, c) in stats) if (n !in cats) cats[n] = c
        f?.known?.forEach { n -> if (n !in cats) cats[n] = CatFilter.Cat(n, CatFilter.kindOfName(n), 0, false) }
        val kept = HashSet<String>()
        for (n in cats.keys) if (f == null || f.allows(n)) kept += n
        return State(s, cats, kept, f?.ignoreNew ?: true, remote != null)
    }

    private fun n(v: Int) = String.format(Locale.FRANCE, "%,d", v).replace('\u202f', ' ').replace('\u00a0', ' ')
    private fun mo(b: Long) = String.format(Locale.FRANCE, "%.1f Mo", b / 1048576.0)

    private fun summary(a: Activity, st: State, refresh: (Source) -> Unit, done: () -> Unit) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        val liveOnly = st.s.id in Prefs.liveOnlySources
        for ((kind, label) in KINDS) {
            val l = st.of(kind)
            if (l.isEmpty()) continue
            val k = l.filter { it.name in st.kept }
            val items = k.sumOf { it.count }
            val off = liveOnly && kind != CatFilter.LIVE
            opts += "$label : ${k.size} / ${l.size} catégories" +
                (if (items > 0) "  •  ${n(items)} ${UNITS[kind]}" else "") +
                (if (off) "  (non téléchargés : chaînes seulement)" else "") to { pick(a, st, kind, label) { summary(a, st, refresh, done) } }
        }
        opts += "🌍 Garder seulement certaines langues / pays (FR, AR, MA…)" to { byPrefix(a, st) { summary(a, st, refresh, done) } }
        opts += (if (st.ignoreNew) "🆕 Nouvelles catégories du fournisseur : ignorées" else "🆕 Nouvelles catégories du fournisseur : ajoutées") to {
            st.ignoreNew = !st.ignoreNew; summary(a, st, refresh, done)
        }
        opts += "✓ Enregistrer et purger les autres catégories" to { save(a, st, refresh, done) }
        if (CatFilter.get(st.s.id) != null) opts += "↺ Tout télécharger à nouveau (sans choix de catégories)" to {
            CatFilter.set(st.s.id, null)
            done()
            AlertDialog.Builder(a).setTitle("Toutes les catégories")
                .setMessage("Le choix des catégories de « ${st.s.name} » est retiré. Actualisez pour retélécharger toute la liste.")
                .setPositiveButton("Actualiser") { _, _ -> refresh(st.s) }
                .setNegativeButton("Plus tard", null).show()
        }
        val size = Repo.listFileSize(st.s.id)
        AlertDialog.Builder(a)
            .setTitle("📥 Catégories à télécharger — ${st.s.name}" + if (size > 0) "  (liste : ${mo(size)})" else "")
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Annuler", null).show()
    }

    /** Cases à cocher des catégories d'un type ; « Toutes / Aucune » sans fermer la fenêtre. */
    private fun pick(a: Activity, st: State, kind: Int, label: String, back: () -> Unit) {
        val l = st.of(kind)
        val names = l.map { c ->
            CatFilter.label(c.name) + when {
                c.count > 0 -> "   (${n(c.count)})"
                !c.downloaded -> "   (non téléchargée)"
                else -> ""
            }
        }.toTypedArray()
        val checked = BooleanArray(l.size) { l[it].name in st.kept }
        val dlg = AlertDialog.Builder(a)
            .setTitle("$label : catégories à garder")
            .setMultiChoiceItems(names, checked) { _, w, v -> checked[w] = v }
            .setPositiveButton("OK") { _, _ ->
                l.forEachIndexed { i, c -> if (checked[i]) st.kept += c.name else st.kept -= c.name }
                back()
            }
            .setNeutralButton("Toutes / aucune", null)
            .setNegativeButton("Annuler") { _, _ -> back() }
            .setOnCancelListener { back() }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                val v = !checked.all { it }
                for (i in checked.indices) { checked[i] = v; dlg.listView.setItemChecked(i, v) }
            }
        }
        dlg.show()
    }

    /** Garde les catégories des langues / pays cochés (préfixe « FR | », « AR - », « [MA] »…). */
    private fun byPrefix(a: Activity, st: State, back: () -> Unit) {
        val groups = st.cats.values.mapNotNull { c -> CatFilter.prefix(c.name)?.let { it to c } }.groupBy({ it.first }, { it.second })
        if (groups.isEmpty()) {
            Ui.toast(a, "Aucune langue ni aucun pays repéré au début des noms de catégories (« FR | », « AR - »…).")
            back(); return
        }
        val order = groups.entries.sortedByDescending { it.value.size }.take(60)
        val labels = order.map { (p, l) ->
            val items = l.sumOf { it.count }
            "$p   —  ${l.size} catégorie(s)" + if (items > 0) "  •  ${n(items)} éléments" else ""
        }.toTypedArray()
        val checked = BooleanArray(order.size) { i -> order[i].value.all { it.name in st.kept } }
        AlertDialog.Builder(a)
            .setTitle("🌍 Langues / pays à garder (les catégories sans préfixe ne changent pas)")
            .setMultiChoiceItems(labels, checked) { _, w, v -> checked[w] = v }
            .setPositiveButton("Appliquer") { _, _ ->
                order.forEachIndexed { i, (_, l) -> l.forEach { c -> if (checked[i]) st.kept += c.name else st.kept -= c.name } }
                back()
            }
            .setNegativeButton("Annuler") { _, _ -> back() }
            .setOnCancelListener { back() }
            .show()
    }

    private fun save(a: Activity, st: State, refresh: (Source) -> Unit, done: () -> Unit) {
        val known = st.cats.keys.toHashSet()
        if (st.kept.isEmpty()) {
            Ui.toast(a, "Gardez au moins une catégorie."); summary(a, st, refresh, done); return
        }
        val all = st.kept.containsAll(known)
        CatFilter.set(st.s.id, if (all && !st.ignoreNew) null else CatFilter.F(HashSet(st.kept), known, st.ignoreNew))
        // Films ou séries cochés : la source n'est plus limitée aux chaînes.
        val wantsVod = st.cats.values.any { it.kind != CatFilter.LIVE && it.name in st.kept }
        if (wantsVod && st.s.id in Prefs.liveOnlySources && !all) Prefs.liveOnlySources = Prefs.liveOnlySources - st.s.id
        val missing = st.cats.values.count { it.name in st.kept && !it.downloaded }
        if (Repo.listFileSize(st.s.id) == 0L) {
            // Rien d'enregistré encore : on télécharge tout de suite les seules catégories choisies.
            Ui.toast(a, "${st.kept.size} catégorie(s) choisie(s) : téléchargement…")
            done(); refresh(st.s); return
        }
        val wait = AlertDialog.Builder(a).setTitle("Purge en cours…").setMessage("Allègement de la liste et du guide TV de « ${st.s.name} ».")
            .setCancelable(false).create()
        wait.show()
        Thread {
            val r = try { Repo.purgeCategories(st.s.id) } catch (e: Throwable) { null }
            main.post {
                try { wait.dismiss() } catch (_: Exception) {}
                done()
                if (a.isFinishing) return@post
                val msg = StringBuilder()
                if (r == null) msg.append("La purge n'a pas pu se faire ; elle aura lieu à la prochaine actualisation.")
                else if (r.before > 0) {
                    msg.append("Liste : ${mo(r.before)} → ${mo(r.after)}\n")
                    val parts = KINDS.mapNotNull { (k, _) -> r.removed[k].takeIf { it > 0 }?.let { "${n(it)} ${UNITS[k]}" } }
                    msg.append(if (parts.isEmpty()) "Rien à retirer." else "Retirés : " + parts.joinToString(", ") + ".")
                    msg.append("\nGardés : ${n(r.kept)} éléments. Le guide TV ne garde que les chaînes restantes.")
                } else msg.append("La liste n'est pas encore téléchargée.")
                if (missing > 0) msg.append("\n\n$missing catégorie(s) choisie(s) ne sont pas encore téléchargées : actualisez pour les recevoir.")
                if (st.ignoreNew) msg.append("\n\nLes nouvelles catégories du fournisseur seront ignorées.")
                AlertDialog.Builder(a).setTitle("✓ Catégories de « ${st.s.name} » enregistrées").setMessage(msg.toString())
                    .apply { if (missing > 0) setNeutralButton("Actualiser maintenant") { _, _ -> refresh(st.s) } }
                    .setPositiveButton("OK", null).show()
            }
        }.start()
    }
}
