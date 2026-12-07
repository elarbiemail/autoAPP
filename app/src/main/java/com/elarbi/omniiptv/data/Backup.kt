package com.elarbi.omniiptv.data

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.elarbi.omniiptv.model.Source
import com.elarbi.omniiptv.model.SourceType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sauvegarde complète (v2) : sources, listes de favoris, modifications de listes, réglages,
 * thème, contrôle parental, reprises de lecture, rappels, chaînes YouTube et guides TV.
 *
 * Ce qui est propre à l'appareil n'est jamais sauvegardé ni restauré : rangées de l'écran
 * d'accueil Google TV, réglages du lanceur et de la touche Accueil, mode d'affichage (TV / téléphone),
 * listes de chaînes et guides en cache (rechargés depuis les sources).
 *
 * Les anciens formats sont aussi acceptés : sauvegarde « dépôt » (Omni 1.0 à 1.8) et envoi
 * de sources depuis le téléphone.
 */
object Backup {
    private val GROUPS = listOf("omni", "settings", "favlists", "audio", "omni_ui", "subtitles", "keyboard", "repos")

    /** Groupes remplacés seulement si la sauvegarde en contient (ex. clavier absent des versions Google TV). */
    private val OPTIONAL = setOf("audio", "subtitles", "keyboard", "repos")

    /** Réglages propres à l'appareil : conservés tels quels lors d'une restauration. */
    private val DEVICE_KEYS = mapOf("settings" to setOf("uiMode"))

    /** Fichiers de l'utilisateur (les listes en cache « ch_ », « epg » ne sont pas sauvegardées). */
    private val FILE_RE = Regex(
        """^(?:(?:favorites|recents|watchlist|resume|positions|reminders|watched)\.json|(?:favlist|edits)_[A-Za-z0-9._\-]+\.json|ch_youtube\.json|free_[A-Za-z0-9\-]+\.m3u)$"""
    )
    private const val MAX_FILE = 8L * 1024 * 1024

    /** Copie de l'état d'avant la dernière restauration (pour revenir en arrière). */
    const val UNDO = "backup_before_restore.json"

    enum class Kind { FULL, SOURCES, REPO }

    class Parsed(val o: JSONObject, val kind: Kind, val title: String, val detail: String, val text: String)

    // ---------------- Création ----------------

    fun full(ctx: Context): JSONObject {
        val o = SourceTransfer.export(true)
        o.put("kind", "backup").put("v", 2)
        o.put("date", System.currentTimeMillis())
        o.put("device", (Build.MANUFACTURER + " " + Build.MODEL).trim())
        o.put("version", try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "" })
        o.put("description", "Sauvegarde Omni IPTV. Contient des identifiants : ne pas publier.")
        val yt = JSONArray()
        try { Repo.youtubeChannels().forEach { yt.put(JSONObject().put("name", it.name).put("url", it.url).put("group", it.group)) } } catch (_: Exception) {}
        o.put("youtube", yt)
        o.put("epgGuides", JSONArray(Repo.globalEpgUrls()))
        val prefs = JSONObject()
        for (g in GROUPS) {
            val m = JSONObject()
            for ((k, v) in ctx.getSharedPreferences(g, Context.MODE_PRIVATE).all) {
                if (k in DEVICE_KEYS[g].orEmpty()) continue
                val e = when (v) {
                    is String -> JSONObject().put("t", "s").put("v", v)
                    is Boolean -> JSONObject().put("t", "b").put("v", v)
                    is Int -> JSONObject().put("t", "i").put("v", v)
                    is Long -> JSONObject().put("t", "l").put("v", v)
                    is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                    is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                    else -> null
                } ?: continue
                m.put(k, e)
            }
            prefs.put(g, m)
        }
        o.put("prefs", prefs)
        val files = JSONObject()
        for (f in ctx.filesDir.listFiles() ?: emptyArray()) {
            if (!f.isFile || !FILE_RE.matches(f.name) || f.length() > MAX_FILE) continue
            try { files.put(f.name, f.readText()) } catch (_: Exception) {}
        }
        o.put("files", files)
        o.put("filesDir", ctx.filesDir.absolutePath)
        return o
    }

    fun fileName(): String =
        "omni-iptv-sauvegarde-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date()) + ".json"

    /** Écrit la sauvegarde complète dans « Téléchargements » et renvoie son emplacement. */
    fun export(ctx: Context): String {
        val name = fileName()
        val data = full(ctx).toString(1).toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = try { ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) } catch (e: Exception) { null }
            if (uri != null) {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(data) }
                return "Téléchargements/$name"
            }
        } else if (ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            try {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
                val f = File(dir, name)
                f.writeBytes(data)
                return f.absolutePath
            } catch (_: Exception) {}
        }
        val f = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, name)
        f.writeBytes(data)
        return f.absolutePath
    }

    // ---------------- Lecture ----------------

    /** Reconnaît le contenu d'un fichier de sauvegarde (tous formats) ; lève une erreur lisible sinon. */
    fun inspect(text: String): Parsed {
        val t = text.trim().removePrefix("﻿")
        if (t.startsWith("#EXTM3U")) throw IllegalArgumentException(
            "Ce fichier est une liste de chaînes M3U, pas une sauvegarde : ajoutez-la comme source (Sources › Liste M3U)."
        )
        if (t.startsWith("<")) throw IllegalArgumentException(
            "Le lien mène à une page web et non au fichier lui-même. Utilisez un lien de téléchargement direct."
        )
        val o = try { JSONObject(t) } catch (e: Exception) {
            throw IllegalArgumentException("Ce fichier n'est pas une sauvegarde Omni IPTV (contenu illisible).")
        }
        val app = o.optString("app") == "omniiptv"
        return when {
            app && o.optString("kind") == "backup" -> {
                val lists = o.optJSONArray("lists") ?: JSONArray()
                val favs = (0 until lists.length()).sumOf { lists.optJSONObject(it)?.optJSONArray("items")?.length() ?: 0 }
                val yt = o.optJSONArray("youtube")?.length() ?: 0
                val date = o.optLong("date").takeIf { it > 0 }?.let { SimpleDateFormat("dd/MM/yyyy à HH:mm", Locale.FRANCE).format(Date(it)) }
                val files = o.optJSONObject("files")
                val detail = buildString {
                    append(listOfNotNull(
                        o.optString("device").ifBlank { null }?.let { "Appareil : $it" },
                        o.optString("version").ifBlank { null }?.let { "Omni $it" },
                        date
                    ).joinToString(" · "))
                    append("\n• ${o.optJSONArray("sources")?.length() ?: 0} source(s)")
                    append("\n• ${lists.length()} liste(s) de favoris ($favs chaînes)")
                    if (yt > 0) append("\n• $yt chaîne(s) YouTube Live")
                    if (files?.has("resume.json") == true || files?.has("positions.json") == true) append("\n• Reprises de lecture et « À regarder »")
                    if (files?.has("reminders.json") == true) append("\n• Rappels de programmes")
                    append("\n• Réglages, thème, contrôle parental, sous-titres")
                }
                Parsed(o, Kind.FULL, "Sauvegarde complète", detail, t)
            }
            app && o.has("sources") -> {
                val n = o.optJSONArray("sources")?.length() ?: 0
                val l = o.optJSONArray("lists")?.length() ?: 0
                Parsed(o, Kind.SOURCES, "Sources envoyées par Omni IPTV", "• $n source(s)" + if (l > 0) "\n• $l liste(s) de favoris" else "", t)
            }
            o.has("items") -> {
                val a = o.optJSONArray("items") ?: JSONArray()
                val types = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("type")?.lowercase()?.ifBlank { "m3u" } }
                val src = types.count { it == "m3u" || it == "xtream" || it == "stalker" }
                val yt = types.count { it == "youtube" }
                Parsed(
                    o, Kind.REPO, o.optString("name").ifBlank { "Ancienne sauvegarde Omni IPTV" },
                    "• $src source(s)" + (if (yt > 0) "\n• $yt chaîne(s) YouTube Live" else "") +
                        "\n(ancien format : sources, comptes et chaînes YouTube seulement)", t
                )
            }
            else -> throw IllegalArgumentException("Ce fichier n'est pas une sauvegarde Omni IPTV.")
        }
    }

    /** Convertit un lien de partage courant en lien de téléchargement direct. */
    fun directLink(input: String): String {
        var u = input.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        Regex("^https?://pastebin\\.com/(?!raw/)([A-Za-z0-9]+)/?$").find(u)?.let { return "https://pastebin.com/raw/${it.groupValues[1]}" }
        Regex("drive\\.google\\.com/(?:file/d/|open\\?id=|uc\\?(?:.*&)?id=)([A-Za-z0-9_\\-]+)").find(u)?.let {
            return "https://drive.google.com/uc?export=download&id=${it.groupValues[1]}"
        }
        if (u.contains("dropbox.com/")) {
            return when {
                Regex("[?&]dl=0").containsMatchIn(u) -> u.replace(Regex("([?&])dl=0"), "$1dl=1")
                Regex("[?&]dl=1").containsMatchIn(u) -> u
                u.contains("?") -> "$u&dl=1"
                else -> "$u?dl=1"
            }
        }
        Regex("^https?://github\\.com/([^/]+)/([^/]+)/blob/(.+)$").find(u)?.let {
            return "https://raw.githubusercontent.com/${it.groupValues[1]}/${it.groupValues[2]}/${it.groupValues[3]}"
        }
        return u
    }

    // ---------------- Restauration ----------------

    /** Remplace la configuration de l'appareil par celle de la sauvegarde ; un redémarrage doit suivre. */
    fun restoreAll(ctx: Context, o: JSONObject): String {
        val prefs = o.optJSONObject("prefs") ?: throw IllegalArgumentException("Sauvegarde sans réglages : utilisez « Ajouter ».")
        val oldDir = o.optString("filesDir")
        val newDir = ctx.filesDir.absolutePath
        // Filet de sécurité : l'état actuel est gardé pour pouvoir revenir en arrière.
        try { File(ctx.filesDir, UNDO).writeText(full(ctx).toString()) } catch (_: Exception) {}
        for (g in GROUPS) {
            val m = prefs.optJSONObject(g) ?: continue
            if (g in OPTIONAL && m.length() == 0) continue
            val sp = ctx.getSharedPreferences(g, Context.MODE_PRIVATE)
            val keep = DEVICE_KEYS[g].orEmpty()
            val e = sp.edit()
            for (k in sp.all.keys) if (k !in keep) e.remove(k)
            val keys = m.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k in keep) continue
                val v = m.optJSONObject(k) ?: continue
                when (v.optString("t")) {
                    "s" -> {
                        var s = v.optString("v")
                        if (g == "omni" && k == "sources") s = fixPaths(s, oldDir, newDir)
                        e.putString(k, s)
                    }
                    "b" -> e.putBoolean(k, v.optBoolean("v"))
                    "i" -> e.putInt(k, v.optInt("v"))
                    "l" -> e.putLong(k, v.optLong("v"))
                    "f" -> e.putFloat(k, v.optDouble("v").toFloat())
                    "ss" -> {
                        val a = v.optJSONArray("v") ?: JSONArray()
                        e.putStringSet(k, (0 until a.length()).map { a.optString(it) }.toSet())
                    }
                }
            }
            e.commit()
        }
        val files = o.optJSONObject("files") ?: JSONObject()
        for (f in ctx.filesDir.listFiles() ?: emptyArray()) if (f.isFile && FILE_RE.matches(f.name)) f.delete()
        var n = 0
        val names = files.keys()
        while (names.hasNext()) {
            val name = names.next()
            if (!FILE_RE.matches(name)) continue
            val tmp = File(ctx.filesDir, "$name.tmp")
            tmp.writeText(files.optString(name))
            if (tmp.renameTo(File(ctx.filesDir, name))) n++ else tmp.delete()
        }
        val sources = o.optJSONArray("sources")?.length() ?: 0
        val lists = o.optJSONArray("lists")?.length() ?: 0
        val summary = "$sources source(s), $lists liste(s) de favoris, réglages et $n fichier(s) restaurés."
        ctx.getSharedPreferences("restore", Context.MODE_PRIVATE).edit()
            .putString("summary", summary).putLong("at", System.currentTimeMillis()).commit()
        return summary
    }

    /** Les listes gratuites enregistrées par l'application suivent le dossier de l'appareil. */
    private fun fixPaths(json: String, oldDir: String, newDir: String): String = try {
        val a = JSONArray(json)
        val re = Regex("^/data/(?:user/\\d+|data)/com\\.elarbi\\.omniiptv/files/")
        for (i in 0 until a.length()) {
            val s = a.optJSONObject(i) ?: continue
            val u = s.optString("url")
            val fixed = when {
                oldDir.isNotBlank() && u.startsWith("$oldDir/") -> "$newDir/" + u.removePrefix("$oldDir/")
                re.containsMatchIn(u) -> u.replace(re, "$newDir/")
                else -> u
            }
            if (fixed != u) s.put("url", fixed)
        }
        a.toString()
    } catch (e: Exception) { json }

    /** Ajoute les sources, listes de favoris et chaînes YouTube de la sauvegarde sans rien retirer. */
    fun merge(p: Parsed): String {
        val o = p.o
        val parts = ArrayList<String>()
        if (p.kind == Kind.REPO) {
            val r = Repos.parse("sauvegarde", p.text)
            var added = 0; var updated = 0; var yt = 0
            for (item in r.items) when (item.type) {
                "m3u", "xtream", "stalker" -> {
                    val type = when (item.type) { "xtream" -> SourceType.XTREAM; "stalker" -> SourceType.STALKER; else -> SourceType.M3U }
                    val s = Source(
                        id = item.sourceId, type = type, name = item.name, url = item.url,
                        username = item.username, password = item.password,
                        mac = if (type == SourceType.STALKER) item.mac.ifBlank { Repo.deviceMac }.uppercase() else "",
                        epgUrl = item.epg
                    )
                    val same = Repo.sources.firstOrNull { it.id == s.id } ?: Repo.sources.firstOrNull {
                        it.type == s.type && it.url.trimEnd('/') == s.url.trimEnd('/') && it.username == s.username
                    }
                    if (same != null) { Repo.upsertSource(s.copy(id = same.id)); updated++ } else { Repo.upsertSource(s); added++ }
                }
                "youtube" -> if (addYoutube(item.name, item.url, item.group)) yt++
            }
            parts += "$added source(s) ajoutée(s)" + if (updated > 0) ", $updated mise(s) à jour" else ""
            if (yt > 0) parts += "$yt chaîne(s) YouTube"
        } else {
            parts += SourceTransfer.import(o)
            var yt = 0
            o.optJSONArray("youtube")?.let { a ->
                for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (addYoutube(it.optString("name"), it.optString("url"), it.optString("group"))) yt++ }
            }
            if (yt > 0) parts += "$yt chaîne(s) YouTube"
            o.optJSONArray("epgGuides")?.let { g ->
                val extra = (0 until g.length()).map { g.optString(it) }.filter { it.startsWith("http") }
                if (extra.isNotEmpty()) Repo.setGlobalEpgUrls(Repo.globalEpgUrls() + extra)
            }
        }
        if (Repo.activeSourceId == null) Repo.sources.firstOrNull()?.let { Repo.activeSourceId = it.id }
        Repo.bump()
        return parts.joinToString(", ")
    }

    private fun addYoutube(name: String, url: String, group: String): Boolean {
        if (url.isBlank()) return false
        val n = YouTube.normalize(url)
        if (Repo.youtubeChannels().any { it.url == n }) return false
        Repo.addYoutube(name.ifBlank { url }, url, group)
        return true
    }

    // ---------------- Fichiers présents sur l'appareil ----------------

    /** Sauvegardes trouvées dans Téléchargements et dans le dossier de l'application. */
    fun findFiles(ctx: Context): List<File> {
        @Suppress("DEPRECATION")
        val dirs = listOfNotNull(
            try { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) } catch (e: Exception) { null },
            ctx.getExternalFilesDir(null),
            try { Environment.getExternalStorageDirectory() } catch (e: Exception) { null }
        )
        return dirs.flatMap { d ->
            try {
                d.listFiles()?.filter { f ->
                    f.isFile && f.canRead() && f.length() in 10..40L * 1024 * 1024 &&
                        (f.name.endsWith(".json", true) || f.name.endsWith(".txt", true)) &&
                        (f.name.contains("omni", true) || f.name.contains("sauvegarde", true) || f.name.contains("backup", true))
                }.orEmpty()
            } catch (e: Exception) { emptyList() }
        }.distinctBy { it.absolutePath }.sortedByDescending { it.lastModified() }
    }

    fun undoAvailable(ctx: Context): Long = File(ctx.filesDir, UNDO).let { if (it.exists()) it.lastModified() else 0L }

    fun undoText(ctx: Context): String = File(ctx.filesDir, UNDO).readText()
}
