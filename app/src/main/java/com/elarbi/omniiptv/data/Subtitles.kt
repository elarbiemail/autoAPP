package com.elarbi.omniiptv.data

import android.content.Context
import androidx.media3.common.MimeTypes
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Sous-titres externes : recherche et téléchargement sur OpenSubtitles.com (clé API gratuite de
 * l'utilisateur), ou fichier .srt / .vtt / .ass donné par un lien. Les fichiers sont gardés en UTF-8.
 */
object Subtitles {
    private const val API = "https://api.opensubtitles.com/api/v1"
    private const val UA = "OmniIPTV v1.6"

    class Found(
        val fileId: Long, val title: String, val lang: String, val release: String,
        val downloads: Int, val hearingImpaired: Boolean
    )

    private fun prefs() = Repo.app.getSharedPreferences("subtitles", Context.MODE_PRIVATE)

    /** Clé API OpenSubtitles (gratuite : opensubtitles.com → Consumers / API). */
    var apiKey: String
        get() = prefs().getString("key", "") ?: ""
        set(v) = prefs().edit().putString("key", v.trim()).apply()

    var user: String
        get() = prefs().getString("user", "") ?: ""
        set(v) = prefs().edit().putString("user", v.trim()).remove("token").apply()

    var password: String
        get() = prefs().getString("pass", "") ?: ""
        set(v) = prefs().edit().putString("pass", v).remove("token").apply()

    /** Langues recherchées, dans l'ordre de préférence. */
    var languages: String
        get() = prefs().getString("langs", "fr,ar,en") ?: "fr,ar,en"
        set(v) = prefs().edit().putString("langs", v).apply()

    /** Taille du texte des sous-titres (pourcentage). */
    var sizePercent: Int
        get() = prefs().getInt("size", 100)
        set(v) = prefs().edit().putInt("size", v).apply()

    val configured: Boolean get() = apiKey.isNotBlank()

    // ---------------- Titre recherché ----------------
    /** Nom d'un film / épisode nettoyé (préfixes « FR | », qualité, année…) → titre, année, saison, épisode. */
    fun parseTitle(raw: String): Triple<String, Int?, Pair<Int, Int>?> {
        var t = raw
        val ep = Regex("(?i)\\bS(\\d{1,2})\\s*E(\\d{1,3})\\b").find(t)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            ?: Regex("(?i)\\b(\\d{1,2})x(\\d{1,3})\\b").find(t)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            ?: Regex("(?i)saison\\s*(\\d{1,2}).{0,12}?[éeÉE]pisode\\s*(\\d{1,3})").find(t)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        val year = Regex("[(\\[ ._](19[3-9]\\d|20[0-4]\\d)(?![0-9])").find(" $t ")?.groupValues?.get(1)?.toIntOrNull()
        t = t.replace(Regex("^\\s*[A-Z]{2,4}\\s*[|:\\-–]\\s*"), "")          // « FR | », « AR: »
            .replace(Regex("(?i)\\bS\\d{1,2}\\s*E\\d{1,3}.*$"), "")
            .replace(Regex("(?i)\\b\\d{1,2}x\\d{1,3}.*$"), "")
            .replace(Regex("(?i)saison\\s*\\d.*$"), "")
            .replace(Regex("[(\\[].*?[)\\]]"), " ")
            .replace(Regex("(?i)\\b(19[3-9]\\d|20[0-4]\\d)\\b"), " ")
            .replace(Regex("(?i)\\b(4k|uhd|fhd|hd|sd|1080p|720p|2160p|x264|x265|hevc|multi|vostfr|vf|vo|vff|truefrench|french|arabic|web-?dl|bluray|webrip)\\b"), " ")
            .replace(Regex("[._]+"), " ")
            .replace(Regex("\\s+"), " ").trim { it.isWhitespace() || it in "-|:–" }
        return Triple(t.ifBlank { raw.trim() }, year, ep)
    }

    // ---------------- OpenSubtitles ----------------
    private fun req(path: String): Request.Builder = Request.Builder().url("$API$path")
        .header("Api-Key", apiKey).header("User-Agent", UA).header("Accept", "application/json")

    private fun explain(code: Int, body: String): String {
        val msg = try { JSONObject(body).optString("message") } catch (e: Exception) { "" }
        return when (code) {
            401 -> "Clé API OpenSubtitles refusée : vérifiez-la dans Réglages > Lecture > Sous-titres."
            403 -> "Accès refusé par OpenSubtitles." + if (msg.isNotBlank()) " ($msg)" else ""
            406, 429 -> "Quota de téléchargements atteint pour aujourd'hui" + if (msg.isNotBlank()) " : $msg" else ". Un compte OpenSubtitles (gratuit) l'augmente."
            else -> "OpenSubtitles : erreur $code" + if (msg.isNotBlank()) " ($msg)" else ""
        }
    }

    private fun token(): String? {
        if (user.isBlank() || password.isBlank()) return null
        prefs().getString("token", null)?.let { return it }
        val body = JSONObject().put("username", user).put("password", password).toString()
            .toRequestBody("application/json".toMediaType())
        Http.client.newCall(req("/login").post(body).build()).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw java.io.IOException(if (r.code == 401) "Identifiant ou mot de passe OpenSubtitles refusé." else explain(r.code, txt))
            val t = JSONObject(txt).optString("token")
            if (t.isNotBlank()) prefs().edit().putString("token", t).apply()
            return t.ifBlank { null }
        }
    }

    fun search(query: String, year: Int?, episode: Pair<Int, Int>?, langs: String = languages): List<Found> {
        if (!configured) throw java.io.IOException("Clé API OpenSubtitles manquante (Réglages > Lecture > Sous-titres).")
        val q = StringBuilder("/subtitles?query=").append(java.net.URLEncoder.encode(query.lowercase(), "UTF-8"))
            .append("&languages=").append(langs.lowercase().replace(" ", ""))
        if (episode != null) q.append("&season_number=${episode.first}&episode_number=${episode.second}&type=episode")
        else if (year != null) q.append("&year=$year")
        Http.client.newCall(req(q.toString()).get().build()).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw java.io.IOException(explain(r.code, txt))
            val data = JSONObject(txt).optJSONArray("data") ?: return emptyList()
            val order = langs.split(',').map { it.trim().lowercase() }
            val out = ArrayList<Found>()
            for (i in 0 until data.length()) {
                val a = data.optJSONObject(i)?.optJSONObject("attributes") ?: continue
                val file = a.optJSONArray("files")?.optJSONObject(0) ?: continue
                val fd = a.optJSONObject("feature_details")
                val title = listOfNotNull(
                    fd?.optString("title")?.ifBlank { null } ?: fd?.optString("movie_name")?.ifBlank { null },
                    fd?.optInt("year")?.takeIf { it > 0 }?.toString()
                ).joinToString(" ")
                out += Found(
                    file.optLong("file_id"), title.ifBlank { query }, a.optString("language"),
                    a.optString("release").ifBlank { file.optString("file_name") }, a.optInt("download_count"),
                    a.optBoolean("hearing_impaired")
                )
            }
            return out.sortedWith(compareBy<Found> { order.indexOf(it.lang.lowercase()).let { i -> if (i < 0) 99 else i } }
                .thenByDescending { it.downloads })
        }
    }

    /** Télécharge un sous-titre OpenSubtitles ; renvoie le fichier (UTF-8) et le nombre de téléchargements restants. */
    fun download(ctx: Context, f: Found): Pair<File, Int?> {
        val tok = try { token() } catch (e: Exception) { null }
        val body = JSONObject().put("file_id", f.fileId).put("sub_format", "srt").toString().toRequestBody("application/json".toMediaType())
        val b = req("/download").post(body).header("Content-Type", "application/json")
        if (tok != null) b.header("Authorization", "Bearer $tok")
        val (link, remaining) = Http.client.newCall(b.build()).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw java.io.IOException(explain(r.code, txt))
            val js = JSONObject(txt)
            js.optString("link") to (if (js.has("remaining")) js.optInt("remaining") else null)
        }
        if (link.isBlank()) throw java.io.IOException("OpenSubtitles n'a pas fourni le fichier.")
        val file = fetch(ctx, link, "os_${f.fileId}.srt", f.lang)
        return file to remaining
    }

    // ---------------- Fichier par lien ----------------
    /** Sous-titres depuis un lien direct (.srt, .vtt, .ass, ou .zip qui en contient). */
    fun fromLink(ctx: Context, url: String, lang: String = ""): File {
        val name = url.substringBefore('?').substringAfterLast('/').ifBlank { "sous-titres.srt" }
        return fetch(ctx, url, "link_${url.hashCode().toUInt()}_$name", lang)
    }

    private fun fetch(ctx: Context, url: String, name: String, lang: String): File {
        val bytes = Http.client.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("Téléchargement impossible (HTTP ${r.code})")
            r.body?.bytes() ?: ByteArray(0)
        }
        if (bytes.isEmpty()) throw java.io.IOException("Fichier vide")
        var data = bytes
        var fileName = name
        // Archive .zip : premier fichier de sous-titres.
        if (bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    if (Regex("(?i)\\.(srt|vtt|ass|ssa)$").containsMatchIn(e.name)) { data = z.readBytes(); fileName = name.substringBeforeLast('.') + "." + e.name.substringAfterLast('.'); break }
                    e = z.nextEntry
                }
            }
        }
        val text = decode(data, lang)
        val dir = File(ctx.cacheDir, "subs").apply { mkdirs() }
        // On ne garde que les 30 derniers fichiers.
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(30)?.forEach { it.delete() }
        val ext = fileName.substringAfterLast('.', "srt").lowercase().let { if (it in setOf("srt", "vtt", "ass", "ssa")) it else if (text.trimStart().startsWith("WEBVTT")) "vtt" else "srt" }
        val out = File(dir, fileName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80) + "." + ext)
        out.writeText(text, Charsets.UTF_8)
        return out
    }

    /** Texte en UTF-8 ; sinon encodage arabe (Windows-1256) ou occidental (Windows-1252). */
    private fun decode(b: ByteArray, lang: String): String {
        val noBom = if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) b.copyOfRange(3, b.size) else b
        if (noBom.size >= 2 && ((noBom[0] == 0xFF.toByte() && noBom[1] == 0xFE.toByte()) || (noBom[0] == 0xFE.toByte() && noBom[1] == 0xFF.toByte())))
            return String(noBom, Charsets.UTF_16)
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(noBom)).toString()
        } catch (e: Exception) {
            val cs = if (lang.startsWith("ar", true) || arabicLikely(noBom)) "windows-1256" else "windows-1252"
            String(noBom, Charset.forName(cs))
        }
    }

    /** Beaucoup d'octets 0xC0–0xFF sans structure UTF-8 : très probablement de l'arabe en Windows-1256. */
    private fun arabicLikely(b: ByteArray): Boolean {
        var high = 0
        for (x in b) if ((x.toInt() and 0xFF) >= 0xC1) high++
        return high > b.size / 6
    }

    fun mimeOf(f: File): String = when (f.extension.lowercase()) {
        "vtt" -> MimeTypes.TEXT_VTT
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}
