package com.elarbi.omniiptv.data

import android.content.Context
import com.elarbi.omniiptv.model.Channel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Catégories à télécharger, source par source : seules les catégories choisies sont demandées au serveur
 * (Xtream : par catégorie quand il y en a peu), enregistrées et gardées en mémoire. Les autres sont purgées.
 *
 * Une catégorie se désigne par son nom « canonique » : celui de la liste (« Films · … », « Séries · … »
 * ou le nom de la catégorie en direct), les épisodes rangés avec leur série, sans la marque « (18+) ».
 */
object CatFilter {
    const val LIVE = 0
    const val MOVIE = 1
    const val SERIES = 2
    private const val EP = "Épisodes · "

    class F(val kept: Set<String>, val known: Set<String>, val ignoreNew: Boolean) {
        /** Catégorie gardée : choisie, ou nouvelle chez le fournisseur quand les nouveautés sont acceptées. */
        fun allows(group: String): Boolean {
            val c = canon(group)
            return c in kept || (c !in known && !ignoreNew)
        }
        fun allows(ch: Channel) = allows(ch.group)
    }

    fun canon(g: String): String {
        var x = g
        if (x.startsWith(EP)) x = "Séries · " + x.substring(EP.length)
        if (x.endsWith(" (18+)")) x = x.removeSuffix(" (18+)")
        return x
    }

    private val p get() = Repo.app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun get(sourceId: String): F? {
        val raw = p.getString("catf_$sourceId", null) ?: return null
        return try {
            val o = JSONObject(raw)
            fun set(k: String): Set<String> = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) }.toHashSet() } ?: emptySet()
            F(set("k"), set("n"), o.optBoolean("x", true))
        } catch (e: Exception) { null }
    }

    fun set(sourceId: String, f: F?) {
        if (f == null) { p.edit().remove("catf_$sourceId").apply(); return }
        val o = JSONObject().put("k", JSONArray(f.kept.sorted())).put("n", JSONArray(f.known.sorted())).put("x", f.ignoreNew)
        p.edit().putString("catf_$sourceId", o.toString()).apply()
    }

    /** « 12 catégories sur 140 » pour la liste des sources (vide sans filtre). */
    fun summary(sourceId: String): String {
        val f = get(sourceId) ?: return ""
        return "${f.kept.size} catégorie(s) choisie(s) sur ${f.known.size}"
    }

    fun kindOf(c: Channel): Int = when {
        c.url.startsWith("xtseries:") || c.url.startsWith("stkseries:") || c.url.startsWith("grpseries:") -> SERIES
        c.group.startsWith(EP) || c.key.contains("|E") -> SERIES
        c.isVod -> MOVIE
        else -> LIVE
    }

    fun isEpisode(c: Channel) = c.group.startsWith(EP) || c.key.contains("|E")

    class Cat(val name: String, var kind: Int, var count: Int, var downloaded: Boolean)

    /**
     * Catégories de la liste enregistrée, lue en flux (même trop grosse pour la mémoire),
     * avec le nombre de chaînes, films ou séries de chacune.
     */
    fun stats(file: File): LinkedHashMap<String, Cat> {
        val byKind = HashMap<String, IntArray>()
        JsonStream.forEachChannel(file) { c ->
            val k = kindOf(c)
            val a = byKind.getOrPut(canon(c.group)) { IntArray(4) }
            if (k == SERIES && isEpisode(c)) a[3]++ else a[k]++
        }
        val out = LinkedHashMap<String, Cat>()
        for ((g, a) in byKind) {
            val series = a[2] + if (a[2] == 0) a[3] else 0
            val kind = when {
                g.startsWith("Films · ") -> MOVIE
                g.startsWith("Séries · ") -> SERIES
                a[0] >= a[1] && a[0] >= series -> LIVE
                a[1] >= series -> MOVIE
                else -> SERIES
            }
            out[g] = Cat(g, kind, when (kind) { LIVE -> a[0]; MOVIE -> a[1]; else -> series }, true)
        }
        return out
    }

    /** Type d'une catégorie connue seulement par son nom. */
    fun kindOfName(g: String): Int = when {
        g.startsWith("Films · ") -> MOVIE
        g.startsWith("Séries · ") -> SERIES
        else -> LIVE
    }

    /** Nom affiché, sans « Films · » / « Séries · ». */
    fun label(g: String) = g.removePrefix("Films · ").removePrefix("Séries · ")

    private val prefixRe = Regex("^[^\\p{L}\\d]*(\\p{Lu}{2,4})\\s*[|:\\-–\\]_/»]")
    private val notPrefix = setOf("TV", "VIP", "HD", "FHD", "UHD", "SD", "VOD", "NEW", "TOP", "THE", "LES", "LA", "LE")

    /** Préfixe de langue ou de pays (« FR | Sport » → « FR », « [AR] MBC » → « AR »). */
    fun prefix(g: String): String? {
        val m = prefixRe.find(label(g)) ?: return null
        val v = m.groupValues[1].uppercase()
        return if (v in notPrefix) null else v
    }
}
