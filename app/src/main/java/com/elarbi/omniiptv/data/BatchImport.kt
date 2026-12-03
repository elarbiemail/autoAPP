package com.elarbi.omniiptv.data

import com.elarbi.omniiptv.model.Source
import com.elarbi.omniiptv.model.SourceType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Ajout de sources par lots : on colle une liste (portails + adresses MAC, comptes Xtream, liens M3U),
 * chaque source est reconnue, vérifiée (compte, liste, lecture d'une chaîne), puis ajoutée.
 */
object BatchImport {
    enum class State { WAIT, RUNNING, OK, WARN, FAIL }

    class Candidate(
        val type: SourceType, val url: String, val mac: String = "", val user: String = "", val pass: String = ""
    ) {
        @Volatile var state = State.WAIT
        @Volatile var detail = ""
        @Volatile var checked = true
        @Volatile var existing = false

        val host: String get() = url.toHttpUrlOrNull()?.host ?: url.substringAfter("://").substringBefore('/').substringBefore(':')

        val label: String
            get() = when (type) {
                SourceType.STALKER -> "$host  ·  MAC …${mac.takeLast(8)}"
                SourceType.XTREAM -> "$host  ·  $user"
                else -> host + "  ·  " + (url.toHttpUrlOrNull()?.encodedPath ?: url.substringAfter(host).substringBefore('?')).take(40)
            }

        val typeShort: String get() = when (type) { SourceType.STALKER -> "MAC"; SourceType.XTREAM -> "Xtream"; else -> "M3U" }

        fun sameAs(s: Source): Boolean = s.type == type && s.url.trimEnd('/').equals(url.trimEnd('/'), true) &&
            s.mac.equals(mac, true) && s.username == user && s.password == pass

        fun toSource(name: String = label.replace("  ·  ", " · ")) = Source(
            id = UUID.randomUUID().toString().take(8), type = type, name = name, url = url,
            username = user, password = pass, mac = mac
        )
    }

    // ======================================================================
    // Reconnaissance du texte collé
    // ======================================================================
    private val urlRe = Regex("""https?://[^\s"'<>|,;]+""", RegexOption.IGNORE_CASE)
    private val macRe = Regex("""(?<![0-9A-Fa-f\:])([0-9A-Fa-f]{2}[\:\-]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f\:])""")
    private val userRe = Regex("""(?i)\b(?:user(?:name)?|login|utilisateur|usuario|uname)\b(?![\-\s]*agent)\s*[\:=>\-]*\s*([^\s|,;]+)""")
    private val passRe = Regex("""(?i)\b(?:pass(?:word)?|pwd|mot de passe|senha|pw)\b\s*[\:=>\-]*\s*([^\s|,;]+)""")
    private val stopWords = setOf("url", "portal", "portail", "host", "server", "serveur", "lien", "link", "real", "adresse",
        "address", "mac", "exp", "expiration", "expire", "m3u", "panel", "dns", "http", "https")

    /** Lien d'un compte Xtream (get.php, player_api.php ou /live/user/pass/…). */
    private fun xtreamFromUrl(u: String): Candidate? {
        val h = u.toHttpUrlOrNull() ?: return null
        val base = "${h.scheme}://${h.host}" + (if (h.port != 80 && h.port != 443) ":${h.port}" else "")
        val user = h.queryParameter("username")
        val pass = h.queryParameter("password")
        if (!user.isNullOrBlank() && !pass.isNullOrBlank() && (u.contains("get.php") || u.contains("player_api.php") || u.contains("xmltv.php")))
            return Candidate(SourceType.XTREAM, base, user = user, pass = pass)
        val seg = h.pathSegments
        if (seg.size >= 4 && seg[0] in setOf("live", "movie", "series") && seg[1].isNotBlank() && seg[2].isNotBlank())
            return Candidate(SourceType.XTREAM, base, user = seg[1], pass = seg[2])
        return null
    }

    private fun cleanUrl(u: String) = u.trimEnd('.', ')', ']', '}', '"', '\'')

    /**
     * Reconnaît les sources d'un texte : une par ligne ou en blocs (« Portal : … / MAC : … »),
     * un portail suivi de plusieurs MAC, des liens get.php, « adresse identifiant mot de passe »…
     * [forced] : type imposé (null = automatique).
     */
    fun parse(text: String, forced: SourceType?): List<Candidate> {
        val out = LinkedHashMap<String, Candidate>()
        fun add(c: Candidate) {
            val k = "${c.type}|${c.url.lowercase().trimEnd('/')}|${c.mac.uppercase()}|${c.user}|${c.pass}"
            if (!out.containsKey(k)) out[k] = c
        }
        val hasMac = macRe.containsMatchIn(text)
        var portal: String? = null      // dernier portail vu (pour les MAC des lignes suivantes)
        var host: String? = null        // dernière adresse vue (pour « identifiant / mot de passe » des lignes suivantes)
        var pendingUser: String? = null
        var pendingPass: String? = null
        val usedAsPortal = HashSet<String>()
        val loose = ArrayList<String>()
        for (raw in text.lines()) {
            val line = raw.replace('➤', ' ').replace('►', ' ').replace('→', ' ').replace('⇒', ' ').replace(' ', ' ').trim()
            if (line.isEmpty()) continue
            val urls = urlRe.findAll(line).map { cleanUrl(it.value) }.toList()
            val rest = urlRe.replace(line, " ")
            // 1) Liens Xtream complets
            var lineUsed = false
            for (u in urls) {
                val x = if (forced == null || forced == SourceType.XTREAM) xtreamFromUrl(u) else null
                if (x != null) { add(x); lineUsed = true }
            }
            val plain = urls.filter { xtreamFromUrl(it) == null || forced == SourceType.M3U || forced == SourceType.STALKER }
            if (plain.isNotEmpty()) { portal = plain.last(); host = plain.last() }
            // 2) Adresses MAC → portail courant
            val macs = macRe.findAll(rest).map { it.value.replace('-', ':').uppercase() }.toList()
            if (macs.isNotEmpty() && forced != SourceType.XTREAM && forced != SourceType.M3U) {
                val p = portal
                if (p != null) {
                    macs.forEach { add(Candidate(SourceType.STALKER, p, mac = it)) }
                    usedAsPortal += p
                }
                lineUsed = true
            }
            // 3) Identifiant / mot de passe (même ligne ou lignes suivantes)
            if (forced != SourceType.STALKER && forced != SourceType.M3U) {
                userRe.find(rest)?.let { pendingUser = it.groupValues[1] }
                passRe.find(rest)?.let { pendingPass = it.groupValues[1] }
                // « http://hôte:port identifiant motdepasse »
                if (plain.size == 1 && pendingUser == null && (forced == SourceType.XTREAM || !hasMac)) {
                    val toks = rest.split(Regex("[\\s|,;]+")).filter {
                        it.length >= 2 && !it.endsWith(":") && !macRe.matches(it) && it.lowercase().trimEnd(':') !in stopWords
                    }
                    if (toks.size == 2 && (forced == SourceType.XTREAM || plain[0].toHttpUrlOrNull()?.encodedPath.let { it == null || it == "/" })) {
                        pendingUser = toks[0]; pendingPass = toks[1]
                    }
                }
                val h = host
                val u = pendingUser
                val pw = pendingPass
                if (h != null && u != null && pw != null) {
                    val base = h.toHttpUrlOrNull()?.let { x -> "${x.scheme}://${x.host}" + (if (x.port != 80 && x.port != 443) ":${x.port}" else "") } ?: h
                    add(Candidate(SourceType.XTREAM, base, user = u, pass = pw))
                    usedAsPortal += h
                    pendingUser = null; pendingPass = null
                    lineUsed = true
                }
            }
            if (!lineUsed) loose += plain
        }
        // 4) Liens restants : listes M3U (si ce n'est pas un portail utilisé avec des MAC)
        if (forced == null || forced == SourceType.M3U) {
            for (u in loose.distinct()) {
                if (u in usedAsPortal) continue
                if (forced == null && hasMac && !u.contains("m3u", true)) continue
                add(Candidate(SourceType.M3U, u))
            }
        }
        val list = out.values.toList()
        for (c in list) if (Repo.sources.any { c.sameAs(it) }) { c.existing = true; c.checked = false; c.detail = "Déjà dans vos sources" }
        return list
    }

    // ======================================================================
    // Vérification
    // ======================================================================
    private val client: OkHttpClient by lazy {
        Http.client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build()
    }

    private fun getJson(url: String, ua: String): Any? {
        val req = Request.Builder().url(url).header("User-Agent", ua.ifBlank { Http.DEFAULT_UA }).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty().trim()
            return when {
                body.startsWith("{") -> JSONObject(body)
                body.startsWith("[") -> JSONArray(body)
                else -> throw java.io.IOException("réponse illisible")
            }
        }
    }

    private class Found(val parts: ArrayList<String> = ArrayList(), var level: State = State.OK) {
        fun warn(t: String) { parts += "⚠ $t"; if (level == State.OK) level = State.WARN }
    }

    /** Vérifie une source : compte, liste, puis (si demandé) quelques secondes de lecture d'une chaîne. */
    fun check(c: Candidate, testStream: Boolean) {
        c.state = State.RUNNING
        c.detail = "Vérification…"
        val f = Found()
        try {
            val sample: Pair<String, Map<String, String>>? = when (c.type) {
                SourceType.XTREAM -> checkXtream(c, f)
                SourceType.STALKER -> checkStalker(c, f)
                else -> checkM3u(c, f)
            }
            if (testStream) {
                if (sample == null) f.warn("aucune chaîne à essayer")
                else {
                    c.detail = (f.parts + "lecture d'une chaîne…").joinToString("  •  ")
                    val r = Diagnostics.Report { }
                    Diagnostics.probe(sample.first, sample.second, r, 6)
                    when {
                        r.worst == Diagnostics.Level.FAIL && r.problems.isNotEmpty() ->
                            f.warn("lecture : " + r.problems.first().substringBefore(" — ").take(70))
                        r.factor in 0.01..0.96 || r.gaps > 0 -> f.warn("lecture lente (${Diagnostics.mbps(r.downloadBps)})")
                        else -> f.parts += "▶ lecture OK" + when {
                            r.streamBps > 0 -> " (${Diagnostics.mbps(r.streamBps)})"
                            r.downloadBps > 0 -> " (${Diagnostics.mbps(r.downloadBps)})"
                            else -> ""
                        }
                    }
                }
            }
            c.state = f.level
            c.detail = f.parts.joinToString("  •  ")
        } catch (e: Exception) {
            c.state = State.FAIL
            c.detail = "❌ " + (e.message ?: e.javaClass.simpleName).take(120)
            if (c.checked && !c.existing) c.checked = false
        }
    }

    private fun checkXtream(c: Candidate, f: Found): Pair<String, Map<String, String>>? {
        val u = java.net.URLEncoder.encode(c.user, "UTF-8")
        val p = java.net.URLEncoder.encode(c.pass, "UTF-8")
        val api = "${c.url.trimEnd('/')}/player_api.php?username=$u&password=$p"
        val js = getJson(api, "") as? JSONObject ?: throw java.io.IOException("réponse illisible du serveur")
        val ui = js.optJSONObject("user_info")
        if (ui == null || ui.optInt("auth", 0) == 0) throw java.io.IOException("identifiants refusés")
        val status = ui.optString("status")
        if (status.isNotBlank() && !status.equals("Active", true)) throw java.io.IOException("compte $status")
        val exp = ui.optString("exp_date").toLongOrNull()
        if (exp != null && exp > 0) {
            val days = (exp * 1000 - System.currentTimeMillis()) / 86_400_000L
            val date = java.text.SimpleDateFormat("dd/MM/yyyy", Locale.FRANCE).format(java.util.Date(exp * 1000))
            if (days < 0) throw java.io.IOException("abonnement expiré le $date")
            if (days < 7) f.warn("expire le $date") else f.parts += "jusqu'au $date"
        }
        val max = ui.optString("max_connections").toIntOrNull()
        val active = ui.optString("active_cons").toIntOrNull()
        if (max != null && max > 0) {
            if (active != null && active >= max) f.warn("connexions $active/$max (toutes prises)") else f.parts += "connexions ${active ?: 0}/$max"
        }
        val cats = getJson("$api&action=get_live_categories", "") as? JSONArray ?: JSONArray()
        if (cats.length() == 0) { f.warn("aucune catégorie de chaînes"); return null }
        f.parts += "${cats.length()} catégories"
        // Première catégorie non vide : une chaîne à essayer.
        for (i in 0 until minOf(cats.length(), 4)) {
            val cid = cats.optJSONObject(i)?.optString("category_id") ?: continue
            val list = getJson("$api&action=get_live_streams&category_id=$cid", "") as? JSONArray ?: continue
            val o = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.firstOrNull() ?: continue
            val id = o.optString("stream_id")
            if (id.isBlank()) continue
            return "${c.url.trimEnd('/')}/live/$u/$p/$id.ts" to mapOf("User-Agent" to Http.DEFAULT_UA)
        }
        return null
    }

    private fun checkStalker(c: Candidate, f: Found): Pair<String, Map<String, String>>? {
        val src = c.toSource()
        val cl = StalkerClient(src)
        val (total, chans) = cl.quickCheck()
        if (total == 0) throw java.io.IOException("portail sans chaînes (abonnement inactif ?)")
        f.parts += "$total chaînes"
        try {
            val info = cl.accountInfo()
            Regex("Expiration : (.+)").find(info)?.groupValues?.get(1)?.trim()?.let { f.parts += "expire : $it" }
        } catch (_: Exception) {}
        val mac = java.net.URLEncoder.encode(c.mac.uppercase(), "UTF-8")
        val tz = java.net.URLEncoder.encode(java.util.TimeZone.getDefault().id, "UTF-8")
        val headers = mapOf(
            "User-Agent" to cl.userAgent, "X-User-Agent" to cl.xUserAgent,
            "Cookie" to "mac=$mac; stb_lang=fr; timezone=$tz"
        )
        for (ch in chans.take(3)) {
            val id = ch.key.substringAfter("|stk")
            val link = try { cl.liveLink(ch.url.removePrefix("stalker:"), id, 0).first } catch (e: Exception) { continue }
            return link to headers
        }
        f.warn("le portail ne donne pas de lien de lecture")
        return null
    }

    private fun checkM3u(c: Candidate, f: Found): Pair<String, Map<String, String>>? {
        val req = Request.Builder().url(c.url).header("User-Agent", Http.DEFAULT_UA).build()
        Http.client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
            .newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
                val reader = resp.body?.byteStream()?.bufferedReader() ?: throw java.io.IOException("réponse vide")
                var entries = 0
                var first: String? = null
                var firstUa = ""
                var header = true
                var lastInfo = ""
                val start = System.currentTimeMillis()
                while (true) {
                    val l = reader.readLine() ?: break
                    val t = l.trim()
                    if (header && t.isNotEmpty()) {
                        if (!t.startsWith("#EXTM3U") && !t.startsWith("#EXTINF")) throw java.io.IOException("ce n'est pas une liste M3U")
                        header = false
                    }
                    if (t.startsWith("#EXTINF")) { entries++; lastInfo = t }
                    else if (first == null && t.startsWith("http") && !Regex("\\.(mp4|mkv|avi)(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(t)) {
                        first = t
                        firstUa = Regex("""http-user-agent="([^"]*)"""", RegexOption.IGNORE_CASE).find(lastInfo)?.groupValues?.get(1).orEmpty()
                    }
                    if (System.currentTimeMillis() - start > 25_000) { f.warn("liste très longue (comptage partiel)"); break }
                }
                if (entries == 0) throw java.io.IOException("liste vide")
                f.parts += "$entries entrées"
                val u = first ?: return null
                return u to mapOf("User-Agent" to firstUa.ifBlank { Http.DEFAULT_UA })
            }
    }

    /** Résumé des états pour l'en-tête. */
    fun summary(list: List<Candidate>): String {
        val ok = list.count { it.state == State.OK }
        val warn = list.count { it.state == State.WARN }
        val fail = list.count { it.state == State.FAIL }
        val todo = list.count { it.state == State.WAIT || it.state == State.RUNNING }
        return "${list.size} source(s)" + (if (ok + warn + fail > 0) "  •  ✅ $ok  •  ⚠ $warn  •  ❌ $fail" else "") +
            (if (todo > 0 && ok + warn + fail > 0) "  •  ⏳ $todo" else "") +
            "  •  ${list.count { it.checked }} cochée(s)"
    }
}
