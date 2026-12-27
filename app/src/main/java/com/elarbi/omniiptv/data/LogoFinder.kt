package com.elarbi.omniiptv.data

import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStreamReader

/**
 * Logos manquants (TNT, satellite, listes sans logos) trouvés par le nom de la chaîne dans la base publique iptv-org.
 * L'index « nom → logo » est construit une fois (lecture en flux, sans tout charger) puis gardé 14 jours.
 */
object LogoFinder {
    private const val API = "https://iptv-org.github.io/api"
    private const val MAX_AGE = 14L * 24 * 3600_000L
    @Volatile private var index: Map<String, String>? = null

    private fun file() = File(Repo.app.filesDir, "logo-index.tsv")

    /** Pays préférés quand plusieurs chaînes portent le même nom (Maroc, puis francophonie, puis monde arabe). */
    private fun countryScore(c: String) = when (c.uppercase()) {
        "MA" -> 6; "FR" -> 5; "BE", "CH", "CA" -> 3; "DZ", "TN", "AE", "SA", "QA", "EG", "LB" -> 2; else -> 0
    }

    private fun load(): Map<String, String> {
        index?.let { return it }
        val f = file()
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < MAX_AGE) {
            val m = HashMap<String, String>()
            try { f.forEachLine { l -> val i = l.indexOf('\t'); if (i > 0) m[l.substring(0, i)] = l.substring(i + 1) } } catch (_: Exception) {}
            if (m.isNotEmpty()) { index = m; return m }
        }
        val m = build()
        try { f.bufferedWriter().use { w -> for ((k, v) in m) { w.write(k); w.write('\t'.code); w.write(v); w.write('\n'.code) } } } catch (_: Exception) {}
        index = m
        return m
    }

    private fun build(): Map<String, String> {
        // 1) logos.json : meilleur logo par chaîne (utilisé, PNG/JPEG plutôt que SVG, logo principal plutôt que régional).
        val best = HashMap<String, Pair<Int, String>>()
        Http.open("$API/logos.json").use { input ->
            val r = JsonReader(InputStreamReader(input, Charsets.UTF_8))
            r.beginArray()
            while (r.hasNext()) {
                var ch = ""; var url = ""; var fmt = ""; var inUse = false; var feed = false
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "channel" -> ch = r.str()
                        "url" -> url = r.str()
                        "format" -> fmt = r.str()
                        "feed" -> feed = r.str().isNotEmpty()
                        "in_use" -> inUse = if (r.peek() == JsonToken.BOOLEAN) r.nextBoolean() else { r.skipValue(); false }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                if (ch.isBlank() || url.isBlank()) continue
                // Le décodeur d'images ne lit pas le SVG.
                if (fmt.equals("SVG", true) || url.endsWith(".svg", true)) continue
                val score = (if (inUse) 4 else 0) + (if (!feed) 2 else 0) + (if (fmt.equals("PNG", true)) 1 else 0)
                val k = ch.lowercase()
                if ((best[k]?.first ?: -1) < score) best[k] = score to url
            }
            r.endArray()
        }
        // 2) channels.json : noms et noms alternatifs → logo, en préférant les pays proches.
        val byName = HashMap<String, Pair<Int, String>>()
        Http.open("$API/channels.json").use { input ->
            val r = JsonReader(InputStreamReader(input, Charsets.UTF_8))
            r.beginArray()
            while (r.hasNext()) {
                var id = ""; var country = ""; var old = ""
                val names = ArrayList<String>()
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "id" -> id = r.str()
                        "name" -> names.add(r.str())
                        "country" -> country = r.str()
                        "logo" -> old = r.str()
                        "alt_names" -> if (r.peek() == JsonToken.BEGIN_ARRAY) {
                            r.beginArray(); while (r.hasNext()) names.add(r.str()); r.endArray()
                        } else r.skipValue()
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                val url = best[id.lowercase()]?.second ?: old.takeIf { it.isNotBlank() && !it.endsWith(".svg", true) } ?: continue
                val sc = countryScore(country)
                for (n in names) {
                    val k = EpgNorm.norm(n)
                    if (k.length < 2) continue
                    if ((byName[k]?.first ?: -1) < sc) byName[k] = sc to url
                }
                // L'identifiant (« 2MMonde.ma ») sert aussi : correspondance avec l'identifiant du guide TV.
                if (id.isNotBlank()) byName.putIfAbsent("id:" + id.lowercase(), sc to url)
            }
            r.endArray()
        }
        return byName.mapValues { it.value.second }
    }

    /** Logo trouvé pour ce nom de chaîne (ou identifiant de guide), sinon null. */
    fun find(name: String, epgId: String = ""): String? {
        val m = try { load() } catch (e: Exception) { return null }
        if (epgId.isNotBlank()) m["id:" + epgId.lowercase()]?.let { return it }
        // Chaînes du téléviseur : « 800  Aflam HD » → numéro retiré ; « Aflam » ↔ « Aflam TV ».
        val bare = name.replace(Regex("^\\s*\\d{1,5}[\\s.:-]+"), "")
        for (n in listOf(name, bare).distinct()) {
            val k = EpgNorm.norm(n)
            if (k.length < 2) continue
            for (v in listOf(k, k.removeSuffix("tv"), k + "tv", k.trimEnd { it.isDigit() })) {
                if (v.length < 2) continue
                m[v]?.let { return it }
            }
        }
        return null
    }

    /** Complète les logos manquants d'une source ; renvoie le nombre de logos ajoutés. */
    suspend fun fill(sid: String): Int = withContext(Dispatchers.IO) {
        val targets = Edits.view(sid, true).filter { it.logo.isBlank() && !it.isVod }
        if (targets.isEmpty()) return@withContext 0
        load()
        var n = 0
        for (c in targets) {
            val url = find(c.name, c.epgId) ?: continue
            Edits.setLogoQuiet(sid, c.key, url)
            n++
        }
        if (n > 0) Edits.save(sid)
        Repo.app.getSharedPreferences("logos", android.content.Context.MODE_PRIVATE).edit()
            .putLong("auto_$sid", System.currentTimeMillis()).apply()
        n
    }

    /** Après une actualisation : recherche automatique, au plus une fois par semaine et par source. */
    suspend fun autoFill(sid: String): Int {
        val last = Repo.app.getSharedPreferences("logos", android.content.Context.MODE_PRIVATE).getLong("auto_$sid", 0L)
        if (System.currentTimeMillis() - last < 7L * 24 * 3600_000L) return 0
        return try { fill(sid) } catch (e: Exception) { 0 }
    }

    private fun JsonReader.str(): String = when (peek()) {
        JsonToken.NULL -> { nextNull(); "" }
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        else -> { skipValue(); "" }
    }
}
