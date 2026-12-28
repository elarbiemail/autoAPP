package com.elarbi.omniiptv.data

import com.elarbi.omniiptv.model.Channel
import com.elarbi.omniiptv.model.Programme
import com.elarbi.omniiptv.model.Source
import com.elarbi.omniiptv.model.isSeries
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.TimeZone

/**
 * Client des portails Stalker / Ministra et portails MAG (portal.php), authentification par adresse MAC.
 *
 * Déroulement : handshake (jeton) → get_profile (identité MAG : sn, device_id, signature, métriques)
 * → do_auth facultatif (identifiant / mot de passe) → appels authentifiés (Bearer + cookie mac encodé).
 * Le jeton est renouvelé automatiquement s'il expire (HTTP 401/403, « Authorization failed », 50 min).
 */
class StalkerClient(private val s: Source) {
    companion object {
        const val MAG_UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"
        private const val X_UA = "Model: MAG250; Link: WiFi"
        private const val MAX_CHANNEL_PAGES = 400
        private const val MAX_VOD_PAGES = 150
        private const val TOKEN_LIFETIME = 50 * 60_000L

        private fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it) }
        private fun hash(algo: String, v: String) = hex(MessageDigest.getInstance(algo).digest(v.toByteArray()))
        private fun randomHex(n: Int): String {
            val b = ByteArray(n / 2)
            SecureRandom().nextBytes(b)
            return hex(b)
        }

        /** Retire les préfixes de lecteur (ffmpeg, ffrt, auto) d'une commande de lecture. */
        fun stripPrefix(v: String): String {
            val t = v.trim()
            for (p in listOf("ffrt3", "ffrt2", "ffrt", "ffmpeg", "auto")) {
                if (t.startsWith("$p ")) return t.removePrefix(p).trim()
            }
            return t
        }
    }

    /** Jeton expiré ou refusé : il faut refaire la connexion. */
    private class AuthExpired : IOException("Session expirée")

    private val input: String
    private var token = ""
    private var tokenTime = 0L
    private var api = ""

    private val mac = s.mac.trim().uppercase()

    /** Modèle de boîtier imité : champ « User-Agent » de la source = MAG250 (défaut), MAG254, MAG270, MAG322, MAG420, ou un User-Agent complet. */
    val model: String = Regex("^MAG\\d{3}$", RegexOption.IGNORE_CASE).find(s.userAgent.trim())?.value?.uppercase() ?: "MAG250"
    val userAgent: String = when {
        s.userAgent.isNotBlank() && !s.userAgent.trim().uppercase().matches(Regex("^MAG\\d{3}$")) -> s.userAgent.trim()
        model == "MAG250" -> MAG_UA
        else -> "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 4 rev: 2721 Mobile Safari/533.3"
    }
    val xUserAgent: String get() = "Model: $model; Link: Ethernet"
    private val tz: String = TimeZone.getDefault().id
    private val sn = hash("MD5", mac).take(13)
    private val deviceId = hash("SHA-256", mac)
    private val signature = hash("SHA-256", sn + mac)
    private val hwVersion2 = hash("SHA-1", mac).lowercase()

    init {
        var u = s.url.trim().substringBefore('?').substringBefore('#').trimEnd('/')
        if (u.endsWith("/index.html")) u = u.removeSuffix("/index.html")
        if (u.endsWith("/c")) u = u.removeSuffix("/c")
        input = u
    }

    // ---------------- Adresses ----------------
    private fun candidates(): List<String> = when {
        input.endsWith(".php") -> listOf(input)
        input.endsWith("/stalker_portal") -> listOf("$input/server/load.php", "${input.removeSuffix("/stalker_portal")}/portal.php")
        else -> listOf("$input/portal.php", "$input/stalker_portal/server/load.php", "$input/server/load.php")
    }

    private fun portalBase(endpoint: String = api) =
        endpoint.removeSuffix("/server/load.php").removeSuffix("/portal.php").removeSuffix("/load.php")

    private fun hostBase(endpoint: String = api): String = try {
        val u = URI(endpoint)
        "${u.scheme}://${u.rawAuthority}"
    } catch (e: Exception) {
        portalBase(endpoint)
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun headers(endpoint: String): Map<String, String> {
        val cookie = "mac=${enc(mac)}; stb_lang=fr; timezone=${enc(tz)}" + if (token.isNotEmpty()) "; token=$token" else ""
        val h = mutableMapOf(
            "User-Agent" to userAgent,
            "X-User-Agent" to xUserAgent,
            "Cookie" to cookie,
            "Referer" to "${portalBase(endpoint)}/c/",
            "Accept" to "*/*"
        )
        if (token.isNotEmpty()) h["Authorization"] = "Bearer $token"
        return h
    }

    /** Requête brute vers un point d'accès du portail. Renvoie le contenu de « js ». */
    private fun raw(endpoint: String, query: String): Any? {
        val txt = try {
            Http.get("$endpoint?$query&JsHttpRequest=1-xml", headers(endpoint))
        } catch (e: IOException) {
            val m = e.message.orEmpty()
            if (m.contains("401") || m.contains("403")) throw AuthExpired()
            throw e
        }
        if (txt.contains("Authorization failed", ignoreCase = true)) throw AuthExpired()
        val start = txt.indexOf('{')
        if (start < 0) throw IOException("Réponse inattendue du portail")
        return JSONObject(txt.substring(start)).opt("js")
    }

    /** Appel authentifié, avec reconnexion automatique si le jeton a expiré. */
    private fun call(query: String): Any? {
        login()
        return try {
            raw(api, query)
        } catch (e: AuthExpired) {
            synchronized(this) { token = "" }
            login()
            raw(api, query)
        }
    }

    /** Réponse lue en flux (très grosses listes) : onJs reçoit le lecteur positionné sur « js ». */
    private fun rawStream(endpoint: String, query: String, onJs: (JsonReader) -> Unit) {
        val input = try {
            Http.open("$endpoint?$query&JsHttpRequest=1-xml", headers(endpoint))
        } catch (e: IOException) {
            val m = e.message.orEmpty()
            if (m.contains("401") || m.contains("403")) throw AuthExpired()
            throw e
        }
        input.use { raw ->
            // Certains portails écrivent des avertissements PHP avant le JSON : on saute jusqu'au premier « { ».
            val it = java.io.BufferedInputStream(raw, 65536)
            it.mark(65536)
            val head = ByteArray(65536)
            val n = it.read(head).coerceAtLeast(0)
            it.reset()
            val start = (0 until n).firstOrNull { i -> head[i] == '{'.code.toByte() } ?: 0
            if (start > 0) it.skip(start.toLong())
            val r = JsonStream.reader(it)
            var authFailed = false
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "js" -> onJs(r)
                    "text" -> if (JsonStream.value(r).contains("Authorization failed", true)) authFailed = true
                    else -> r.skipValue()
                }
            }
            if (authFailed) throw AuthExpired()
        }
    }

    private fun callStream(query: String, onJs: (JsonReader) -> Unit) {
        login()
        try {
            rawStream(api, query, onJs)
        } catch (e: AuthExpired) {
            synchronized(this) { token = "" }
            login()
            rawStream(api, query, onJs)
        }
    }

    // ---------------- Connexion ----------------
    @Synchronized
    fun login() {
        if (token.isNotEmpty() && api.isNotEmpty() && System.currentTimeMillis() - tokenTime < TOKEN_LIFETIME) return
        if (!Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}").matches(mac)) throw IOException("Adresse MAC invalide : $mac")
        val list = (listOfNotNull(api.ifBlank { null }) + candidates()).distinct()
        var last: Exception? = null
        for ((n, c) in list.withIndex()) {
            try {
                Loading.step("Connexion au portail (adresse ${n + 1}/${list.size})…")
                token = ""
                var js = try {
                    raw(c, "type=stb&action=handshake&token=") as? JSONObject
                } catch (e: IOException) {
                    if (e is AuthExpired || e.message.orEmpty().contains("404")) null else throw e
                }
                if (js == null || js.str("token").isBlank()) {
                    // Certains portails exigent un jeton proposé par l'appareil et son « prehash ».
                    val gen = randomHex(32)
                    js = raw(c, "type=stb&action=handshake&token=$gen&prehash=${hash("SHA-1", gen)}") as? JSONObject
                }
                val t = js?.str("token").orEmpty()
                if (t.isBlank()) continue
                token = t
                tokenTime = System.currentTimeMillis()
                api = c
                Loading.step("Authentification de l'adresse MAC…")
                profile()
                if (s.username.isNotBlank()) doAuth()
                return
            } catch (e: Exception) {
                token = ""
                last = e
                // Message explicite du portail (MAC refusée, compte bloqué…) : inutile d'essayer d'autres adresses.
                if (e is PortalMessage) throw IOException(e.message)
            }
        }
        throw IOException("Portail injoignable ou adresse MAC non autorisée" + (last?.message?.let { " ($it)" } ?: ""))
    }

    private class PortalMessage(msg: String) : IOException(msg)

    private fun metrics(): String = JSONObject()
        .put("mac", mac).put("sn", sn).put("type", "STB").put("model", model)
        .put("uid", deviceId).put("random", randomHex(40).lowercase())
        .toString()

    /** Profil de l'appareil : obligatoire pour activer la session sur la plupart des portails. */
    private fun profile() {
        val ver = "ImageDescription: 0.2.18-r23-250; ImageDate: Fri Jan 15 15:20:44 EET 2016; PORTAL version: 5.6.1; " +
            "API Version: JS API version: 343; STB API version: 146; Player Engine version: 0x58c"
        val q = "type=stb&action=get_profile&hd=1&ver=${enc(ver)}&num_banks=2&sn=$sn&stb_type=$model&client_type=STB" +
            "&image_version=218&video_out=hdmi&device_id=$deviceId&device_id2=$deviceId&signature=$signature" +
            "&auth_second_step=1&hw_version=1.7-BD-00&not_valid_token=0&metrics=${enc(metrics())}" +
            "&hw_version_2=$hwVersion2&timestamp=${System.currentTimeMillis() / 1000}&api_signature=262&prehash="
        val js = try { raw(api, q) as? JSONObject } catch (e: AuthExpired) { throw PortalMessage("Adresse MAC refusée par le portail") }
        js?.str("token")?.takeIf { it.isNotBlank() }?.let { token = it }
        val block = js?.str("block_msg").orEmpty()
        if (block.isNotBlank()) throw PortalMessage("Message du portail : $block")
    }

    /** Portails avec identifiant et mot de passe en plus de la MAC. */
    private fun doAuth() {
        val r = raw(
            api, "type=stb&action=do_auth&login=${enc(s.username)}&password=${enc(s.password)}" +
                "&device_id=$deviceId&device_id2=$deviceId"
        )
        if (r == false || r?.toString() == "false") throw PortalMessage("Identifiant ou mot de passe refusé par le portail")
    }

    // ---------------- Pagination ----------------
    /** Récupère toutes les pages d'une liste (total_items / max_page_items). */
    private fun paged(
        baseQuery: String, maxPages: Int, onPage: ((page: Int, pages: Int, count: Int) -> Unit)? = null
    ): Pair<List<JSONObject>, Int> {
        val out = ArrayList<JSONObject>()
        var p = 1
        var pages = 1
        var fetched = 0
        while (p <= pages && p <= maxPages) {
            val js = call("$baseQuery&p=$p") as? JSONObject ?: break
            fetched++
            val data = js.optJSONArray("data") ?: break
            for (i in 0 until data.length()) data.optJSONObject(i)?.let { out += it }
            if (data.length() == 0) break
            val total = js.str("total_items").toIntOrNull() ?: 0
            val per = js.str("max_page_items").toIntOrNull()?.takeIf { it > 0 } ?: data.length()
            pages = if (total > 0) (total + per - 1) / per else p
            onPage?.invoke(p, minOf(pages, maxPages), out.size)
            p++
        }
        return out to fetched
    }

    private fun categories(type: String, action: String): List<Pair<String, String>> = try {
        val a = call("type=$type&action=$action") as? JSONArray ?: JSONArray()
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { it.str("id") to it.str("title") }
    } catch (e: Exception) {
        emptyList()
    }

    private fun logoUrl(v: String): String = when {
        v.isBlank() -> ""
        v.startsWith("http") -> v
        v.startsWith("/") -> hostBase() + v
        else -> "${portalBase()}/misc/logos/320/$v"
    }

    private fun imageUrl(v: String): String = when {
        v.isBlank() -> ""
        v.startsWith("http") -> v
        v.startsWith("/") -> hostBase() + v
        else -> "${portalBase()}/$v"
    }

    // ---------------- Chaînes ----------------
    private val channelKeys = setOf("id", "name", "cmd", "logo", "tv_genre_id", "censored", "xmltv_id")

    fun channels(): List<Channel> {
        login()
        Loading.step("Catégories de chaînes…")
        val genres = categories("itv", "get_genres").toMap()
        val items = ArrayList<Map<String, String>>()
        try {
            Loading.step("Liste complète des chaînes…")
            // Lecture en flux : seuls les champs utiles de chaque chaîne sont gardés en mémoire.
            callStream("type=itv&action=get_all_channels") { r ->
                items.clear()
                val collect: (JsonReader) -> Unit = { o ->
                    items += JsonStream.flat(o, channelKeys)
                    if (items.size % 1000 == 0) { Loading.step("Liste complète des chaînes : ${items.size} reçues…"); Loading.items(items.size) }
                }
                when (r.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        r.beginObject()
                        while (r.hasNext()) { if (r.nextName() == "data") JsonStream.forEachObject(r, collect) else r.skipValue() }
                        r.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> JsonStream.forEachObject(r, collect)
                    else -> r.skipValue()
                }
            }
        } catch (e: OutOfMemoryError) {
            throw e
        } catch (_: Exception) {
            items.clear()
        }
        if (items.isEmpty()) {
            // Portails qui n'autorisent que la liste paginée.
            paged("type=itv&action=get_ordered_list&genre=*&fav=0&sortby=number", MAX_CHANNEL_PAGES) { p, pages, n ->
                Loading.step("Chaînes : page $p / $pages", p, pages)
                Loading.items(n)
            }.first.forEach { o -> items += channelKeys.associateWith { k -> o.str(k) } }
        }
        if (items.isEmpty()) throw IOException("Aucune chaîne renvoyée par le portail (abonnement inactif ?)")
        Loading.items(items.size)
        val seen = HashSet<String>()
        val out = ArrayList<Channel>(items.size)
        for (o in items) {
            val id = o["id"].orEmpty()
            if (!seen.add(id)) continue
            val adult = o["censored"] == "1"
            val group = (genres[o["tv_genre_id"].orEmpty()]?.ifBlank { null } ?: "Chaînes") + if (adult) " (18+)" else ""
            out += Channel(
                key = "${s.id}|stk$id", sourceId = s.id, name = o["name"].orEmpty(),
                url = "stalker:" + o["cmd"].orEmpty(), logo = logoUrl(o["logo"].orEmpty()), group = group,
                epgId = o["xmltv_id"].orEmpty().ifBlank { "stk:$id" }, userAgent = userAgent
            )
        }
        return out
    }

    /**
     * Contrôle rapide (ajout par lots) : nombre de chaînes annoncé par le portail et les chaînes de la
     * première page, sans télécharger toute la liste.
     */
    fun quickCheck(): Pair<Int, List<Channel>> {
        login()
        val js = call("type=itv&action=get_ordered_list&genre=*&fav=0&sortby=number&p=1") as? JSONObject
            ?: throw IOException("Liste des chaînes refusée par le portail")
        val data = js.optJSONArray("data") ?: JSONArray()
        val out = ArrayList<Channel>()
        for (i in 0 until data.length()) {
            val o = data.optJSONObject(i) ?: continue
            val id = o.str("id")
            out += Channel(key = "${s.id}|stk$id", sourceId = s.id, name = o.str("name"), url = "stalker:" + o.str("cmd"), userAgent = userAgent)
        }
        val total = js.str("total_items").toIntOrNull() ?: 0
        return maxOf(total, out.size) to out
    }

    /** Lien de lecture temporaire d'une chaîne (type itv) ou d'un film / épisode (type vod). */
    fun createLink(cmd: String, type: String = "itv", series: String = "", id: String = ""): String {
        val direct = clean(cmd)
        var lastError: Exception? = null
        for (attempt in 0..1) {
            try {
                if (attempt == 1) synchronized(this) { token = "" }   // second essai avec une session neuve
                val js = call(
                    "type=$type&action=create_link&cmd=${encCmd(cmd)}&series=${enc(series)}" +
                        "&forced_storage=undefined&disable_ad=0&download=0"
                ) as? JSONObject
                var c = clean(js?.str("cmd")?.ifBlank { null } ?: js?.str("url").orEmpty())
                // Bogue connu des portails (Ministra, panneaux Xtream-UI) : lien rendu avec « stream= » vide,
                // que le serveur coupe aussitôt. On y remet le numéro de la chaîne (comme mac2list / STB-Player).
                if (type == "itv" && hasEmptyStream(c)) {
                    val n = streamNumber(cmd, id)
                    c = if (n.isNotEmpty()) fillStream(c, n) else ""
                }
                if (c.isNotBlank() && !isPlaceholder(c)) return c
                val err = js?.str("error").orEmpty()
                if (err.isNotBlank()) lastError = IOException("Le portail refuse la lecture : $err")
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (!isPlaceholder(direct) && direct.startsWith("http") && !hasEmptyStream(direct)) return direct
        throw IOException(
            "Le portail n'a pas fourni de lien de lecture pour cette chaîne" +
                (lastError?.message?.let { " ($it)" } ?: " (chaîne non incluse dans l'abonnement, ou connexion déjà utilisée ailleurs)")
        )
    }

    /**
     * Lien d'une chaîne en direct selon l'essai n° [attempt], comme le font les clients de référence :
     *  0 → create_link (lien temporaire, « stream= » réparé) — QiTV, stalkerhek, MacAttack ;
     *  1 → la commande listée telle quelle si c'est déjà un vrai lien — extension Kodi (use_http_tmp_link = 0), QiTV 2.8.4 ;
     *  2 → lien construit « /play/live.php?mac=…&stream=N&extension=ts » — QiTV (export).
     * Si une stratégie n'est pas possible, on passe à la suivante.
     */
    fun liveLink(cmd: String, id: String, attempt: Int): Pair<String, String> {
        val order = listOf(0, 1, 2).let { l -> l.drop(attempt % 3) + l.take(attempt % 3) }
        var last: Exception? = null
        for (k in order) {
            try {
                when (k) {
                    0 -> return createLink(cmd, "itv", "", id) to "lien temporaire du portail"
                    1 -> {
                        val d = clean(cmd)
                        if (d.startsWith("http") && !isPlaceholder(d) && !hasEmptyStream(d)) return d to "lien listé par le portail"
                    }
                    2 -> {
                        val n = streamNumber(cmd, id)
                        if (n.isNotEmpty()) {
                            login()
                            return "${hostBase()}/play/live.php?mac=$mac&stream=$n&extension=ts" to "lien direct play/live.php"
                        }
                    }
                }
            } catch (e: Exception) { last = e }
        }
        throw last ?: IOException("Le portail n'a pas fourni de lien de lecture pour cette chaîne")
    }

    /** « stream= » présent mais vide dans le lien. */
    private fun hasEmptyStream(u: String) = Regex("[?&]stream=(&|$)").containsMatchIn(u)

    private fun fillStream(u: String, n: String) = u.replace(Regex("([?&]stream=)(?=&|$)"), "$1$n")

    /** Numéro du flux : « /ch/123_ » ou « stream=123 » dans la commande, sinon l'identifiant de la chaîne. */
    fun streamNumber(cmd: String, id: String): String =
        Regex("/ch/(\\d+)").find(cmd)?.groupValues?.get(1)
            ?: Regex("[?&]stream=(\\d+)").find(cmd)?.groupValues?.get(1)
            ?: id.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }.orEmpty()

    /** La commande est encodée comme le font les boîtiers et les autres clients (espace → %20, « / » et « : » gardés). */
    private fun encCmd(v: String): String =
        URLEncoder.encode(v, "UTF-8").replace("+", "%20").replace("%2F", "/").replace("%3A", ":")

    /** Commande « fictive » (http://localhost/…) qui ne peut être lue sans create_link. */
    private fun isPlaceholder(u: String) = u.contains("://localhost") || u.isBlank() || !u.contains("://")

    private fun clean(v: String): String {
        val t = stripPrefix(v)
        return if (t.startsWith("/") && api.isNotEmpty()) hostBase() + t else t
    }

    // ---------------- Films et séries ----------------
    /** Films et séries du portail (limité pour garder un chargement rapide). */
    /** Nombre d'éléments par catégorie au dernier chargement (pour ne recharger que ce qui a changé). */
    val vodCounts = HashMap<String, Int>()

    /** Catégories du portail (direct, films, séries), sans télécharger les listes. */
    fun categoryNames(): Triple<List<String>, List<String>, List<String>> {
        login()
        val live = categories("itv", "get_genres").filter { it.first != "*" }.map { it.second }.filter { it.isNotBlank() }
        val vod = categories("vod", "get_categories").filter { it.first != "*" && it.first.isNotBlank() }.map { "Films · ${it.second}" }
        val ser = try { categories("series", "get_categories").filter { it.first != "*" && it.first.isNotBlank() }.map { "Séries · ${it.second}" } }
            catch (e: Exception) { emptyList() }
        return Triple(live, vod, ser)
    }

    /** Catégorie du module « vod » à demander : ses films, ou ses séries si elles ont été choisies. */
    private fun wantVod(f: CatFilter.F?, title: String) =
        f == null || f.allows("Films · $title") || CatFilter.canon("Séries · $title") in f.kept

    fun vod(
        previous: List<Channel> = emptyList(), savedCounts: Map<String, Int> = emptyMap(),
        filter: CatFilter.F? = null,
        onBatch: ((List<Channel>) -> Unit)? = null
    ): List<Channel> {
        val previousByGroup = previous.groupBy { it.group }
        var reused = 0
        login()
        val out = ArrayList<Channel>()
        var budget = MAX_VOD_PAGES
        val base = Loading.items
        Loading.step("Catégories de films et séries…")
        val cats = categories("vod", "get_categories").filter { it.first != "*" && it.first.isNotBlank() && wantVod(filter, it.second) }
        for ((ci, cat) in cats.withIndex()) {
            val (cid, title) = cat
            if (budget <= 0) break
            Loading.step("Films et séries : « $title » (${ci + 1}/${cats.size})", ci + 1, cats.size)
            // Comparaison rapide : si le nombre d'éléments de la catégorie n'a pas changé, on garde la liste enregistrée.
            val first = try { call("type=vod&action=get_ordered_list&category=$cid&sortby=added&p=1") as? JSONObject } catch (e: Exception) { null }
            val total = first?.str("total_items")?.toIntOrNull() ?: -1
            if (total >= 0) vodCounts[cid] = total
            val kept = previousByGroup["Films · $title"].orEmpty() + previousByGroup["Séries · $title"].orEmpty()
                .filter { !it.key.contains("|SR") } + previousByGroup["Épisodes · $title"].orEmpty()
            if (total > 0 && savedCounts[cid] == total && kept.isNotEmpty()) {
                out += kept
                reused++
                Loading.step("Films et séries : « $title » inchangée (${ci + 1}/${cats.size})", ci + 1, cats.size)
                onBatch?.invoke(ArrayList(out))
                continue
            }
            if (total == 0) continue
            val (items, used) = paged("type=vod&action=get_ordered_list&category=$cid&sortby=added", minOf(budget, 20)) { p, pages, n ->
                Loading.step("Films et séries : « $title » (${ci + 1}/${cats.size}) — page $p/$pages", ci + 1, cats.size)
                Loading.items(base + out.size + n)
            }
            budget -= used
            for (o in items) {
                val id = o.str("id")
                val img = imageUrl(o.str("screenshot_uri").ifBlank { o.str("logo") })
                if (isSeriesItem(o)) {
                    // Ancien format : liste de numéros d'épisodes et commande unique.
                    val nums = o.optJSONArray("series")?.let { a -> (0 until a.length()).joinToString(",") { a.optString(it) } }.orEmpty()
                    val extra = if (nums.isNotBlank()) "|$nums|${o.str("cmd")}" else ""
                    out += Channel(
                        key = "${s.id}|SS$id", sourceId = s.id, name = o.str("name"), url = "stkseries:$id$extra",
                        logo = img, group = "Séries · $title", userAgent = userAgent, isVod = true
                    )
                } else {
                    out += Channel(
                        key = "${s.id}|SV$id", sourceId = s.id, name = o.str("name"), url = "stkvod::" + o.str("cmd"),
                        logo = img, group = "Films · $title", userAgent = userAgent, isVod = true
                    )
                }
            }
            // Enregistrement progressif, catégorie par catégorie.
            onBatch?.invoke(ArrayList(out))
        }
        if (reused > 0) Loading.step("Films et séries : $reused catégorie(s) inchangée(s) reprises de la liste enregistrée")
        seriesModule(out, previous, savedCounts, filter, onBatch)
        return if (filter == null) out else out.filter { filter.allows(it) }
    }

    /** Série dans le module « vod » : drapeau is_series (texte, nombre ou booléen) ou liste d'épisodes non vide. */
    private fun isSeriesItem(o: JSONObject): Boolean {
        val f = o.opt("is_series")
        if (f == true || f == 1 || f?.toString() == "1" || f?.toString().equals("true", true)) return true
        val eps = o.optJSONArray("series")
        return eps != null && eps.length() > 0
    }

    /**
     * Module « series » des portails récents (Ministra 5, panneaux Xtream-UI) : les séries y sont rangées à part
     * des films (type=series&action=get_categories / get_ordered_list), comme le font QiTV et mac2list.
     */
    private fun seriesModule(
        out: ArrayList<Channel>, previous: List<Channel>, savedCounts: Map<String, Int>,
        filter: CatFilter.F?, onBatch: ((List<Channel>) -> Unit)?
    ) {
        val cats = try {
            categories("series", "get_categories").filter { it.first != "*" && it.first.isNotBlank() && (filter == null || filter.allows("Séries · ${it.second}")) }
        } catch (e: Exception) { return }
        if (cats.isEmpty()) return
        val known = out.filter { it.isSeries }.map { EpgNorm.norm(it.name) }.toHashSet()
        val previousByGroup = previous.filter { it.key.contains("|SR") }.groupBy { it.group }
        var budget = MAX_VOD_PAGES
        val base = Loading.items
        for ((ci, cat) in cats.withIndex()) {
            val (cid, title) = cat
            if (budget <= 0) break
            Loading.step("Séries : « $title » (${ci + 1}/${cats.size})", ci + 1, cats.size)
            val first = try { call("type=series&action=get_ordered_list&category=$cid&sortby=added&p=1") as? JSONObject } catch (e: Exception) { null }
            val total = first?.str("total_items")?.toIntOrNull() ?: -1
            if (total >= 0) vodCounts["s:$cid"] = total
            val kept = previousByGroup["Séries · $title"].orEmpty()
            if (total > 0 && savedCounts["s:$cid"] == total && kept.isNotEmpty()) {
                out += kept
                onBatch?.invoke(ArrayList(out))
                continue
            }
            if (total == 0) continue
            val (items, used) = paged("type=series&action=get_ordered_list&category=$cid&sortby=added", minOf(budget, 20)) { p, pages, n ->
                Loading.step("Séries : « $title » (${ci + 1}/${cats.size}) — page $p/$pages", ci + 1, cats.size)
                Loading.items(base + out.size + n)
            }
            budget -= used
            for (o in items) {
                val id = o.str("id")
                val name = o.str("name").ifBlank { o.str("title") }
                if (id.isBlank() || !known.add(EpgNorm.norm(name))) continue
                out += Channel(
                    key = "${s.id}|SR$id", sourceId = s.id, name = name, url = "stkseries:@$id",
                    logo = imageUrl(o.str("screenshot_uri").ifBlank { o.str("cover").ifBlank { o.str("logo") } }),
                    group = "Séries · $title", userAgent = userAgent, isVod = true
                )
            }
            onBatch?.invoke(ArrayList(out))
        }
    }

    /**
     * Épisodes d'une série. Trois formes rencontrées sur les portails :
     *  - saisons (season_id=0) puis épisodes de chaque saison, chacun avec sa commande (QiTV) ;
     *  - saisons portant la liste des numéros d'épisodes et une commande de saison : lecture par
     *    create_link&cmd=<saison>&series=<n° d'épisode> (mac2list, Ministra) ;
     *  - ancien format : numéros d'épisodes et commande directement sur la série.
     * « stkseries:@id » = série du module « series », « stkseries:id » = série du module « vod ».
     */
    fun episodes(seriesUrl: String, seriesName: String): List<Channel> {
        val spec = seriesUrl.removePrefix("stkseries:")
        val seriesModule = spec.startsWith("@")
        val id = spec.removePrefix("@").substringBefore('|')
        val modules = if (seriesModule) listOf("series", "vod") else listOf("vod", "series")
        val out = ArrayList<Channel>()
        for (module in modules) {
            val seasons = try {
                (call("type=$module&action=get_ordered_list&movie_id=$id&season_id=0&episode_id=0") as? JSONObject)?.optJSONArray("data")
            } catch (e: Exception) { null }
            val all = (0 until (seasons?.length() ?: 0)).mapNotNull { seasons?.optJSONObject(it) }
            val marked = all.filter { it.str("is_season") == "1" || it.str("is_season").equals("true", true) }
            val seasonObjs = marked.ifEmpty { all }
            for ((n, season) in seasonObjs.withIndex()) {
                val sid = season.str("id")
                val sNum = season.str("season_number").ifBlank {
                    Regex("(\\d+)").find(season.str("name"))?.value ?: (n + 1).toString()
                }
                val nums = season.optJSONArray("series")
                val seasonCmd = season.str("cmd")
                if (nums != null && nums.length() > 0 && seasonCmd.isNotBlank()) {
                    for (i in 0 until nums.length()) {
                        val num = nums.optString(i)
                        out += Channel(
                            key = "${s.id}|E${id}_${sid}_$num", sourceId = s.id, name = "S$sNum E$num",
                            url = "stkvod:$num:$seasonCmd", logo = imageUrl(season.str("screenshot_uri")),
                            group = seriesName, userAgent = userAgent, isVod = true
                        )
                    }
                    continue
                }
                val eps = try {
                    (call("type=$module&action=get_ordered_list&movie_id=$id&season_id=$sid&episode_id=0") as? JSONObject)?.optJSONArray("data")
                } catch (e: Exception) { null } ?: continue
                for (i in 0 until eps.length()) {
                    val e = eps.optJSONObject(i) ?: continue
                    val cmd = e.str("cmd")
                    if (cmd.isBlank()) continue
                    val en = e.str("series_number").ifBlank { (i + 1).toString() }
                    out += Channel(
                        key = "${s.id}|E${id}_${sid}_${e.str("id")}", sourceId = s.id,
                        name = "S$sNum E$en" + e.str("name").let { if (it.isNotBlank() && it != en) " · $it" else "" },
                        url = "stkvod::$cmd", logo = imageUrl(e.str("screenshot_uri")),
                        group = seriesName, userAgent = userAgent, isVod = true
                    )
                }
            }
            if (out.isNotEmpty()) break
        }
        if (out.isEmpty() && spec.contains('|')) {
            val parts = spec.removePrefix("@").split('|', limit = 3)
            val nums = parts.getOrNull(1).orEmpty().split(',').filter { it.isNotBlank() }
            val cmd = parts.getOrNull(2).orEmpty()
            nums.forEach { num ->
                out += Channel(
                    key = "${s.id}|E${id}_$num", sourceId = s.id, name = "Épisode $num", url = "stkvod:$num:$cmd",
                    group = seriesName, userAgent = userAgent, isVod = true
                )
            }
        }
        if (out.isEmpty()) throw IOException("Le portail n'a renvoyé aucun épisode pour « $seriesName ».")
        return out
    }

    // ---------------- Guide TV ----------------
    private fun ts(o: JSONObject, vararg keys: String): Long {
        for (k in keys) {
            val v = o.str(k)
            val n = v.toLongOrNull() ?: continue
            return if (n > 10_000_000_000L) n else n * 1000
        }
        return 0L
    }

    private fun programmes(a: JSONArray): List<Programme> = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
        Programme(
            ts(o, "start_timestamp", "start"), ts(o, "stop_timestamp", "end", "stop"),
            o.str("name").ifBlank { o.str("title") }, o.str("descr").ifBlank { o.str("description") }
        )
    }.filter { it.start > 0 && it.end > it.start }.sortedBy { it.start }

    private val epgKeys = setOf("name", "title", "descr", "description", "start_timestamp", "stop_timestamp", "start", "end", "stop")

    /**
     * Guide du portail, lu en flux et limité à ce qui sert (−3 h / +24 h, 40 programmes par chaîne,
     * descriptions courtes, 250 000 programmes au plus) : sur un gros portail, le guide complet
     * saturait la mémoire et le stockage du téléviseur.
     */
    fun epg(): Map<String, List<Programme>> {
        val out = HashMap<String, List<Programme>>()
        val now = System.currentTimeMillis()
        val from = now - 3 * 3600_000L
        val to = now + 24 * 3600_000L
        var total = 0
        fun t(o: Map<String, String>, vararg keys: String): Long {
            for (k in keys) { val n = o[k]?.toLongOrNull() ?: continue; return if (n > 10_000_000_000L) n else n * 1000 }
            return 0L
        }
        try {
            callStream("type=itv&action=get_epg_info&period=24") { r ->
                out.clear()
                if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return@callStream }
                r.beginObject()
                while (r.hasNext()) {
                    if (r.nextName() != "data" || r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                    r.beginObject()
                    while (r.hasNext()) {
                        val id = r.nextName()
                        if (r.peek() != JsonToken.BEGIN_ARRAY) { r.skipValue(); continue }
                        val l = ArrayList<Programme>()
                        r.beginArray()
                        while (r.hasNext()) {
                            if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                            val o = JsonStream.flat(r, epgKeys)
                            val st = t(o, "start_timestamp", "start")
                            val en = t(o, "stop_timestamp", "end", "stop")
                            if (st > 0 && en > st && en > from && st < to && l.size < 40 && total < 150_000) {
                                l += Programme(st, en, o["name"].orEmpty().ifBlank { o["title"].orEmpty() },
                                    o["descr"].orEmpty().ifBlank { o["description"].orEmpty() }.take(120))
                                total++
                            }
                        }
                        r.endArray()
                        if (l.isNotEmpty()) out["stk:$id"] = l.sortedBy { it.start }
                    }
                    r.endObject()
                }
                r.endObject()
            }
        } catch (e: OutOfMemoryError) {
            throw e
        } catch (_: Exception) {
        }
        return out
    }

    /** Guide court d'une chaîne (secours quand le guide global est vide). */
    fun shortEpg(chId: String): List<Programme> {
        val js = call("type=itv&action=get_short_epg&ch_id=$chId&size=10")
        val a = when (js) {
            is JSONArray -> js
            is JSONObject -> js.optJSONArray("data") ?: js.optJSONArray("epg")
            else -> null
        } ?: return emptyList()
        return programmes(a)
    }

    // ---------------- Compte ----------------
    /** Informations du compte (identifiant, date d'expiration, offre). */
    fun accountInfo(): String {
        val js = call("type=account_info&action=get_main_info") as? JSONObject ?: return "Aucune information fournie par le portail."
        val lines = ArrayList<String>()
        js.str("login").takeIf { it.isNotBlank() }?.let { lines += "Identifiant : $it" }
        lines += "Adresse MAC : ${js.str("mac").ifBlank { mac }}"
        val exp = js.str("expire_billing_date").ifBlank { js.str("phone") }.ifBlank { js.str("end_date") }
        if (exp.isNotBlank()) lines += "Expiration : $exp"
        js.str("tariff_plan").takeIf { it.isNotBlank() }?.let { lines += "Offre : $it" }
        js.str("status").takeIf { it.isNotBlank() }?.let { lines += "Statut : " + if (it == "1" || it == "0") (if (it == "1") "actif" else "inactif") else it }
        lines += "Numéro de série (sn) : $sn"
        return lines.joinToString("\n")
    }

    /** Signal de présence (certains portails coupent la session sans lui). */
    fun watchdog() {
        try { call("type=watchdog&action=get_events&event_active_id=0&init=0&cur_play_type=1") } catch (_: Exception) {}
    }

    /** Diagnostic pour l'écran des sources. */
    fun diagnostic(): String = buildString {
        appendLine("Adresse saisie : ${s.url}")
        appendLine("Adresse MAC : $mac   (sn $sn)")
        appendLine("Boîtier imité : $model")
        try {
            login()
            appendLine("Point d'accès : $api")
            appendLine("Connexion : OK (jeton obtenu)")
        } catch (e: Exception) {
            appendLine("Connexion : ÉCHEC — ${e.message}")
            return@buildString
        }
        try { appendLine(accountInfo()) } catch (e: Exception) { appendLine("Compte : ${e.message}") }
        // Test de lecture sur la première chaîne
        try {
            val ch = channels().firstOrNull() ?: run { appendLine("Chaînes : aucune"); return@buildString }
            appendLine("Chaînes : ${channels().size} — test sur « ${ch.name} »")
            val cmd = ch.url.removePrefix("stalker:")
            val id = ch.key.substringAfterLast("|stk", "")
            appendLine("Commande : ${cmd.take(90)}")
            // Les trois façons d'obtenir le lien, testées l'une après l'autre.
            val seen = HashSet<String>()
            for (k in 0..2) {
                try {
                    val (link, how) = liveLink(cmd, id, k)
                    if (!seen.add(how)) continue
                    appendLine("")
                    appendLine("• $how")
                    appendLine("  Lien : ${link.replace(Regex("(play_token|token)=[^&]+"), "$1=…").take(140)}")
                    appendLine("  " + probe(link))
                } catch (e: Exception) {
                    appendLine("• Stratégie ${k + 1} : ÉCHEC — ${e.message}")
                }
            }
        } catch (e: Exception) {
            appendLine("Test de lecture : ÉCHEC — ${e.message}")
        }
    }

    /** Ouvre le lien comme le lecteur (en-têtes MAG) et identifie le format reçu. */
    private fun probe(link: String): String = try {
        val h = mapOf(
            "User-Agent" to userAgent, "X-User-Agent" to xUserAgent,
            "Cookie" to "mac=${enc(mac)}; stb_lang=fr; timezone=${enc(tz)}"
        )
        Http.open(link, h).use { input ->
            val buf = ByteArray(2048)
            var n = 0
            while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r <= 0) break; n += r }
            val head = String(buf, 0, minOf(n, 64), Charsets.ISO_8859_1)
            val format = when {
                n >= 189 && buf[0] == 0x47.toByte() && buf[188] == 0x47.toByte() -> "flux MPEG-TS valide"
                head.startsWith("#EXTM3U") -> "liste HLS (m3u8) valide"
                head.contains("ftyp") -> "fichier MP4"
                head.trimStart().startsWith("<") || head.trimStart().startsWith("{") -> "page d'erreur du serveur : " + head.trim().take(60)
                n == 0 -> "réponse vide"
                else -> "format inconnu (${n} octets reçus)"
            }
            "Test de lecture : réponse reçue — $format"
        }
    } catch (e: Exception) {
        "Test de lecture : ÉCHEC — ${e.message} (lien refusé, expiré, ou serveur de diffusion injoignable)"
    }
}
