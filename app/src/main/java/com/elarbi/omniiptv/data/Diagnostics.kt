package com.elarbi.omniiptv.data

import android.content.Context
import com.elarbi.omniiptv.model.Channel
import com.elarbi.omniiptv.model.Source
import com.elarbi.omniiptv.model.SourceType
import com.elarbi.omniiptv.model.isEpisode
import com.elarbi.omniiptv.model.isSeries
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Tests des sources : serveur, compte, liste, débit réel d'une chaîne, coupures pendant la réception,
 * et débit Internet du téléviseur. Tout se passe hors du fil principal ; les lignes arrivent au fur et à mesure.
 */
object Diagnostics {
    enum class Level { HEAD, INFO, OK, WARN, FAIL }

    class Line(val level: Level, val text: String)

    /** Résultats chiffrés d'un test (pour la conclusion). */
    class Report(private val sink: (Line) -> Unit) {
        var worst = Level.OK
        var internetBps = 0.0
        var streamBps = 0.0
        var downloadBps = 0.0
        /** Vitesse de réception rapportée au temps réel (1,0 = juste assez). */
        var factor = 0.0
        var gaps = 0
        var connFull = false
        var authFail = false
        var expired = false
        var unreachable = false
        var wifiRssi: Int? = null
        val problems = ArrayList<String>()

        fun emit(l: Level, t: String) {
            sink(Line(l, t))
            if (l == Level.FAIL || l == Level.WARN) {
                if (l.ordinal > worst.ordinal) worst = l
                problems += t
            }
        }

        fun head(t: String) = emit(Level.HEAD, t)
        fun info(t: String) = emit(Level.INFO, t)
        fun ok(t: String) = emit(Level.OK, t)
        fun warn(t: String) = emit(Level.WARN, t)
        fun fail(t: String) = emit(Level.FAIL, t)
    }

    @Volatile var cancelled = false

    private val client: OkHttpClient by lazy {
        Http.client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun mbps(bps: Double): String = String.format(Locale.FRANCE, "%.1f Mbit/s", bps / 1e6)

    /** Qualité qu'un débit permet de regarder sans arrêts. */
    fun capacity(bps: Double): String = when {
        bps >= 25e6 -> "4K"
        bps >= 10e6 -> "Full HD"
        bps >= 5e6 -> "HD"
        bps >= 2.5e6 -> "SD"
        else -> "insuffisant pour la vidéo"
    }

    /** Qualité probable d'un flux d'après son débit. */
    fun qualityOf(bps: Double): String = when {
        bps >= 14e6 -> "4K probable"
        bps >= 5e6 -> "Full HD probable"
        bps >= 2.5e6 -> "HD probable"
        bps > 0 -> "SD probable"
        else -> "?"
    }

    private fun now() = System.nanoTime() / 1_000_000L

    // ======================================================================
    // Connexion du téléviseur
    // ======================================================================
    fun network(ctx: Context, r: Report) {
        r.head("Connexion du téléviseur")
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            @Suppress("DEPRECATION")
            val ni = cm.activeNetworkInfo
            @Suppress("DEPRECATION")
            when {
                ni == null || !ni.isConnected -> { r.fail("Aucune connexion réseau"); return }
                ni.type == android.net.ConnectivityManager.TYPE_ETHERNET -> r.ok("Câble Ethernet (le plus stable)")
                ni.type == android.net.ConnectivityManager.TYPE_WIFI -> {
                    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
                    val info = wm?.connectionInfo
                    val rssi = info?.rssi
                    if (rssi != null && rssi > -127 && rssi < 0) {
                        r.wifiRssi = rssi
                        val link = info?.linkSpeed?.takeIf { it > 0 }?.let { ", liaison $it Mbit/s" } ?: ""
                        val txt = "Wi-Fi : signal $rssi dBm$link"
                        when {
                            rssi >= -60 -> r.ok("$txt (bon)")
                            rssi >= -70 -> r.warn("$txt (moyen : coupures possibles en HD)")
                            else -> r.fail("$txt (faible : cause fréquente d'arrêts — rapprochez la box ou utilisez un câble)")
                        }
                    } else r.info("Wi-Fi")
                }
                else -> r.info("Réseau : ${ni.typeName}")
            }
        } catch (e: Exception) {
            r.info("Type de connexion inconnu")
        }
    }

    /** Débit Internet (téléchargement d'un fichier de test public). */
    fun internet(r: Report) {
        r.head("Débit Internet")
        val tries = listOf(
            "https://speed.cloudflare.com/__down?bytes=60000000",
            "https://proof.ovh.net/files/100Mb.dat"
        )
        for (u in tries) {
            if (cancelled) return
            try {
                val t0 = now()
                client.newCall(Request.Builder().url(u).header("User-Agent", "Mozilla/5.0 (Linux; Android) OmniIPTV").build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
                    val ttfb = now() - t0
                    val inp = resp.body?.byteStream() ?: throw java.io.IOException("vide")
                    val buf = ByteArray(64 * 1024)
                    var bytes = 0L
                    var startBytes = 0L
                    var startT = 0L
                    val begin = now()
                    while (!cancelled) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        bytes += n
                        val t = now()
                        // On ignore la première seconde (montée en vitesse de la connexion).
                        if (startT == 0L && t - begin >= 1000) { startT = t; startBytes = bytes }
                        if (t - begin >= 8000) break
                    }
                    val end = now()
                    val bps = if (startT > 0 && end > startT) (bytes - startBytes) * 8000.0 / (end - startT)
                    else bytes * 8000.0 / (end - begin).coerceAtLeast(1)
                    r.internetBps = bps
                    r.info("Temps de réponse : $ttfb ms")
                    val msg = "Débit : ${mbps(bps)} — suffisant pour : ${capacity(bps)}"
                    when {
                        bps >= 10e6 -> r.ok(msg)
                        bps >= 5e6 -> r.warn("$msg (juste pour le Full HD)")
                        else -> r.fail("$msg (arrêts probables en HD)")
                    }
                    return
                }
            } catch (e: Exception) {
                // Essai suivant
            }
        }
        r.warn("Test de débit Internet impossible (sites de test injoignables)")
    }

    // ======================================================================
    // Source
    // ======================================================================
    fun source(ctx: Context, s: Source, r: Report, sample: Channel? = null) {
        r.head("Source : ${s.name} (${s.typeLabel})")
        if (s.type == SourceType.YOUTUBE || s.type == SourceType.TUNER) {
            r.info("Pas de test réseau pour ce type de source.")
            return
        }
        server(s, r)
        if (cancelled) return
        when (s.type) {
            SourceType.XTREAM -> xtream(s, r)
            SourceType.STALKER -> stalker(s, r)
            SourceType.M3U -> m3u(s, r)
            else -> {}
        }
        if (cancelled || r.authFail || r.unreachable) return
        val list = try { Repo.cachedChannels(s.id) ?: Repo.channels(s.id) } catch (e: Throwable) { emptyList() }
        val live = list.count { !it.isVod }
        val vod = list.count { it.isVod && !it.isSeries && !it.isEpisode }
        val series = list.count { it.isSeries }
        if (list.isEmpty()) r.warn("Liste enregistrée vide : actualisez la source")
        else r.info("Liste enregistrée : $live chaînes, $vod films, $series séries")
        val ch = sample ?: list.firstOrNull { !it.isVod && !YouTube.isYouTube(it.url) && !it.url.startsWith("tuner:") }
        if (ch == null) { r.info("Aucune chaîne à tester."); return }
        stream(ch, r, 12)
        history(s.id, r)
    }

    private fun serverUrl(s: Source): String = s.url.trim().let { if (it.contains("://")) it else "http://$it" }

    private fun server(s: Source, r: Report) {
        val url = serverUrl(s).toHttpUrlOrNull()
        if (url == null) { r.info("Liste enregistrée sur l'appareil"); return }
        val t0 = now()
        val addr = try { InetAddress.getAllByName(url.host).first() } catch (e: Exception) {
            r.unreachable = true
            r.fail("Serveur introuvable : ${url.host} (nom inconnu)")
            return
        }
        val dns = now() - t0
        val t1 = now()
        try {
            Socket().use { it.connect(InetSocketAddress(addr, url.port), 6000) }
            val ms = now() - t1
            val txt = "Serveur ${url.host} : réponse en $ms ms (DNS $dns ms)"
            when {
                ms < 150 -> r.ok(txt)
                ms < 500 -> r.warn("$txt — serveur éloigné ou chargé")
                else -> r.warn("$txt — serveur très lent")
            }
        } catch (e: Exception) {
            r.unreachable = true
            r.fail("Serveur ${url.host} injoignable (port ${url.port}) : ${e.message ?: "délai dépassé"}")
        }
    }

    private fun get(url: String, headers: Map<String, String>): Pair<Int, String> {
        val b = Request.Builder().url(url)
        if (headers.keys.none { it.equals("User-Agent", true) }) b.header("User-Agent", Http.DEFAULT_UA)
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { resp ->
            val body = resp.body?.byteStream()?.use { readUpTo(it, 512 * 1024) } ?: ""
            return resp.code to body
        }
    }

    private fun readUpTo(inp: InputStream, max: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = inp.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }

    private fun xtream(s: Source, r: Report) {
        val base = s.url.trim().trimEnd('/').removeSuffix("/player_api.php").removeSuffix("/get.php").trimEnd('/')
        val u = java.net.URLEncoder.encode(s.username, "UTF-8")
        val p = java.net.URLEncoder.encode(s.password, "UTF-8")
        val t0 = now()
        val (code, body) = try {
            get("$base/player_api.php?username=$u&password=$p", if (s.userAgent.isBlank()) emptyMap() else mapOf("User-Agent" to s.userAgent))
        } catch (e: Exception) {
            r.fail("Compte : pas de réponse du serveur (${e.message})"); r.unreachable = true; return
        }
        val ms = now() - t0
        if (code != 200) {
            r.authFail = code == 401 || code == 403
            r.fail("Compte : le serveur répond HTTP $code" + if (r.authFail) " (identifiants refusés ou compte bloqué)" else "")
            return
        }
        val js = try { JSONObject(body) } catch (e: Exception) { r.fail("Compte : réponse illisible du serveur"); return }
        val ui = js.optJSONObject("user_info")
        if (ui == null || ui.optInt("auth", 0) == 0) {
            r.authFail = true
            r.fail("Identifiants refusés (nom d'utilisateur ou mot de passe)")
            return
        }
        r.ok("Connexion au compte : $ms ms")
        val status = ui.optString("status")
        if (status.isNotBlank()) {
            if (status.equals("Active", true)) r.ok("Statut : actif") else { r.fail("Statut : $status"); r.expired = true }
        }
        val exp = ui.optString("exp_date").toLongOrNull()
        if (exp != null && exp > 0) {
            val ms2 = exp * 1000
            val days = (ms2 - System.currentTimeMillis()) / 86_400_000L
            val date = java.text.SimpleDateFormat("d MMMM yyyy", Locale.FRANCE).format(java.util.Date(ms2))
            when {
                days < 0 -> { r.expired = true; r.fail("Abonnement expiré le $date") }
                days < 7 -> r.warn("Abonnement : expire le $date (dans $days jours)")
                else -> r.ok("Abonnement : jusqu'au $date ($days jours)")
            }
        } else r.info("Abonnement : sans date d'expiration")
        if (ui.optString("is_trial") == "1") r.info("Compte d'essai")
        val max = ui.optString("max_connections").toIntOrNull()
        val active = ui.optString("active_cons").toIntOrNull()
        if (max != null && max > 0) {
            val txt = "Connexions simultanées : ${active ?: 0} / $max"
            if (active != null && active >= max) {
                r.connFull = true
                r.warn("$txt — toutes utilisées : si un autre appareil regarde avec ce compte, la lecture s'arrête ou ne démarre pas")
            } else r.ok(txt)
        }
        js.optJSONObject("server_info")?.optString("timezone")?.takeIf { it.isNotBlank() }?.let { r.info("Fuseau du serveur : $it") }
    }

    private fun stalker(s: Source, r: Report) {
        val c = Repo.stalker(s.id)
        val t0 = now()
        try {
            c.login()
            r.ok("Connexion au portail : ${now() - t0} ms")
        } catch (e: Exception) {
            r.authFail = true
            r.fail("Portail : ${e.message ?: "connexion refusée"}")
            return
        }
        try {
            for (l in c.accountInfo().lines()) {
                if (l.isBlank()) continue
                val exp = Regex("Expiration : (.+)").find(l)?.groupValues?.get(1)
                val d = exp?.let { parseDate(it) }
                if (d != null) {
                    val days = (d - System.currentTimeMillis()) / 86_400_000L
                    when {
                        days < 0 -> { r.expired = true; r.fail("Abonnement expiré ($exp)") }
                        days < 7 -> r.warn("Abonnement : expire bientôt ($exp)")
                        else -> r.ok("Abonnement : jusqu'au $exp ($days jours)")
                    }
                } else if (l.startsWith("Statut : inactif")) r.warn(l) else r.info(l)
            }
        } catch (e: Exception) {
            r.info("Compte : informations non fournies par le portail")
        }
    }

    private fun parseDate(v: String): Long? {
        val formats = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd", "MMMM d, yyyy, h:mm a", "MMMM d, yyyy", "dd.MM.yyyy", "dd/MM/yyyy")
        for (f in formats) {
            try { return java.text.SimpleDateFormat(f, Locale.US).parse(v.trim())?.time } catch (_: Exception) {}
        }
        return null
    }

    private fun m3u(s: Source, r: Report) {
        if (!s.url.contains("://")) return
        val t0 = now()
        try {
            val b = Request.Builder().url(s.url.trim()).header("User-Agent", s.userAgent.ifBlank { Http.DEFAULT_UA })
            client.newCall(b.build()).execute().use { resp ->
                val ms = now() - t0
                if (!resp.isSuccessful) {
                    r.authFail = resp.code == 401 || resp.code == 403
                    r.fail("Liste : le serveur répond HTTP ${resp.code}"); return
                }
                val head = resp.body?.byteStream()?.use { readUpTo(it, 64 * 1024) } ?: ""
                if (!head.trimStart().startsWith("#EXTM3U") && !head.contains("#EXTINF")) {
                    r.fail("Liste : la réponse n'est pas une liste M3U (${head.trim().take(50)})"); return
                }
                val size = resp.body?.contentLength()?.takeIf { it > 0 }?.let { " (${it / 1024} Ko)" } ?: ""
                r.ok("Liste M3U reçue en $ms ms$size")
            }
        } catch (e: Exception) {
            r.unreachable = true
            r.fail("Liste injoignable : ${e.message}")
        }
    }

    /** Lectures récentes de cette source (arrêts constatés pendant que vous regardiez). */
    private fun history(sourceId: String, r: Report) {
        val st = PlaybackLog.stats(sourceId) ?: return
        val hours = st.watchedMs / 3_600_000.0
        if (st.watchedMs < 5 * 60_000L) return
        val perHour = st.stalls / hours
        val txt = String.format(Locale.FRANCE, "Vos lectures récentes : %.1f h regardées, %d arrêts (%.1f par heure), %d relances",
            hours, st.stalls, perHour, st.reconnects)
        when {
            perHour < 1 -> r.ok(txt)
            perHour < 6 -> r.warn(txt)
            else -> r.fail(txt)
        }
    }

    // ======================================================================
    // Flux d'une chaîne
    // ======================================================================
    fun stream(ch: Channel, r: Report, seconds: Int = 12) {
        r.head("Lecture : ${ch.name}")
        val t0 = now()
        val url = try {
            kotlinx.coroutines.runBlocking { StreamResolver.resolve(ch, 0) }
        } catch (e: Exception) {
            r.fail("Lien de lecture refusé : ${e.message}"); return
        }
        if (StreamResolver.isStalker(ch)) r.info("Lien obtenu en ${now() - t0} ms (${StreamResolver.lastStrategy})")
        val headers = HashMap(StreamResolver.headers(ch))
        headers["User-Agent"] = StreamResolver.userAgent(ch)
        if (ch.referer.isNotBlank()) headers["Referer"] = ch.referer
        probe(url, headers, r, seconds)
    }

    /** Ouvre un lien de lecture et mesure : premières données, format, débit, vitesse de réception, coupures. */
    fun probe(url: String, headers: Map<String, String>, r: Report, seconds: Int) {
        val t1 = now()
        try {
            val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            client.newCall(req).execute().use { resp ->
                val ttfb = now() - t1
                if (!resp.isSuccessful) {
                    val why = when (resp.code) {
                        401, 403 -> "accès refusé (abonnement, nombre de connexions ou adresse bloquée)"
                        404 -> "chaîne introuvable sur le serveur"
                        429, 458, 509 -> "limite de connexions atteinte"
                        in 500..599 -> "panne ou surcharge du serveur"
                        else -> "erreur du serveur"
                    }
                    if (resp.code == 458 || resp.code == 509 || resp.code == 429) r.connFull = true
                    r.fail("Le serveur répond HTTP ${resp.code} : $why"); return
                }
                val inp = resp.body?.byteStream() ?: run { r.fail("Réponse vide"); return }
                val first = ByteArray(4096)
                var n = 0
                while (n < 1024) { val k = inp.read(first, n, first.size - n); if (k <= 0) break; n += k }
                if (n <= 0) { r.fail("Le serveur n'envoie aucune donnée"); return }
                r.ok("Premières données en ${ttfb} ms")
                val head = String(first, 0, minOf(n, 64), Charsets.ISO_8859_1)
                when {
                    head.startsWith("#EXTM3U") -> {
                        val text = String(first, 0, n, Charsets.UTF_8) + readUpTo(inp, 256 * 1024)
                        hls(resp.request.url.toString(), text, headers, r)
                    }
                    n >= 189 && first[0] == 0x47.toByte() && first[188] == 0x47.toByte() || first.indexOf(0x47.toByte()).let { it in 0..187 && it + 188 < n && first[it + 188] == 0x47.toByte() } -> {
                        r.info("Format : flux MPEG-TS (direct)")
                        ts(inp, first, n, seconds, r)
                    }
                    head.trimStart().startsWith("<") || head.trimStart().startsWith("{") ->
                        r.fail("Le serveur renvoie une page d'erreur au lieu de la vidéo : ${head.trim().take(60)}")
                    else -> {
                        r.info("Format : fichier vidéo (film ou flux continu)")
                        progressive(inp, n, seconds, r)
                    }
                }
            }
        } catch (e: java.net.SocketTimeoutException) {
            r.gaps++
            r.fail("Le serveur ne répond pas (délai dépassé)")
        } catch (e: Exception) {
            r.fail("Lecture impossible : ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Lit un flux MPEG-TS en direct : débit reçu, débit réel du flux (horloge PCR), coupures. */
    private fun ts(inp: InputStream, first: ByteArray, n0: Int, seconds: Int, r: Report) {
        val pcr = PcrMeter()
        val start = now()
        pcr.feed(first, n0, start)
        var bytes = n0.toLong()
        var last = start
        var gaps = 0
        var maxGap = 0L
        var closedAt = -1L
        val buf = ByteArray(64 * 1024)
        while (!cancelled && now() - start < seconds * 1000L) {
            val k = try { inp.read(buf) } catch (e: java.net.SocketTimeoutException) {
                gaps++; maxGap = maxOf(maxGap, now() - last); break
            }
            val t = now()
            if (k < 0) { closedAt = t - start; break }
            val gap = t - last
            if (gap >= 1500) { gaps++; maxGap = maxOf(maxGap, gap) }
            last = t
            bytes += k
            pcr.feed(buf, k, t)
        }
        val wall = (now() - start).coerceAtLeast(1)
        val rate = bytes * 8000.0 / wall
        r.downloadBps = rate
        r.info("Débit reçu : ${mbps(rate)} (moyenne sur ${wall / 1000} s)")
        val content = pcr.contentBps()
        val f = pcr.factor()
        if (content > 0) {
            r.streamBps = content
            r.info("Débit de la chaîne : ${mbps(content)} (${qualityOf(content)})")
        }
        if (f > 0) {
            r.factor = f
            val txt = String.format(Locale.FRANCE, "Vitesse de réception : %.2f× le temps réel", f)
            when {
                f >= 0.97 -> r.ok("$txt — le flux arrive assez vite")
                f >= 0.9 -> r.warn("$txt — le flux arrive à peine assez vite : petits arrêts possibles")
                else -> r.fail("$txt — le flux arrive trop lentement : arrêts répétés")
            }
        }
        r.gaps += gaps
        if (gaps == 0 && closedAt < 0) r.ok("Aucune coupure pendant le test")
        else if (gaps > 0) r.fail("$gaps coupure(s) pendant le test (jusqu'à ${maxGap / 1000.0} s sans données)")
        if (closedAt >= 0) r.fail("Le serveur a fermé le flux au bout de ${closedAt / 1000} s")
    }

    private fun progressive(inp: InputStream, n0: Int, seconds: Int, r: Report) {
        val start = now()
        var bytes = n0.toLong()
        val buf = ByteArray(64 * 1024)
        while (!cancelled && now() - start < seconds * 1000L) {
            val k = try { inp.read(buf) } catch (e: java.net.SocketTimeoutException) { r.gaps++; break }
            if (k < 0) break
            bytes += k
        }
        val rate = bytes * 8000.0 / (now() - start).coerceAtLeast(1)
        r.downloadBps = rate
        val txt = "Débit de téléchargement : ${mbps(rate)} — permet : ${capacity(rate)}"
        when {
            rate >= 5e6 -> r.ok(txt)
            rate >= 2.5e6 -> r.warn(txt)
            else -> r.fail(txt)
        }
    }

    /** HLS : qualités proposées, puis téléchargement des derniers segments comparé à leur durée. */
    private fun hls(url: String, text0: String, headers: Map<String, String>, r: Report) {
        var playlist = url
        var text = text0
        if (text.contains("#EXT-X-STREAM-INF")) {
            val variants = ArrayList<Triple<Long, String, String>>()
            val lines = text.lines()
            for ((i, l) in lines.withIndex()) {
                if (!l.startsWith("#EXT-X-STREAM-INF")) continue
                val bw = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val res = Regex("RESOLUTION=(\\d+x\\d+)").find(l)?.groupValues?.get(1) ?: ""
                val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: continue
                variants += Triple(bw, res, uri)
            }
            if (variants.isEmpty()) { r.fail("Liste HLS sans flux"); return }
            r.info("Format : HLS — qualités : " + variants.sortedBy { it.first }.joinToString(", ") {
                (it.second.ifBlank { "?" }) + " " + mbps(it.first.toDouble())
            })
            val best = variants.maxByOrNull { it.first }!!
            playlist = resolve(url, best.third)
            text = try { get(playlist, headers).second } catch (e: Exception) { r.fail("Sous-liste HLS injoignable : ${e.message}"); return }
            r.info("Test de la meilleure qualité (${best.second.ifBlank { mbps(best.first.toDouble()) }})")
        } else r.info("Format : HLS")
        val segs = ArrayList<Pair<Double, String>>()
        var dur = 0.0
        for (l in text.lines()) {
            val t = l.trim()
            if (t.startsWith("#EXTINF:")) dur = t.removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull() ?: 0.0
            else if (t.isNotEmpty() && !t.startsWith("#")) { segs += dur to resolve(playlist, t); dur = 0.0 }
        }
        if (segs.isEmpty()) { r.fail("Liste HLS vide (aucun segment)"); return }
        val live = !text.contains("#EXT-X-ENDLIST")
        val pick = if (live) segs.takeLast(3) else segs.take(3)
        var totalBytes = 0L
        var totalMs = 0L
        var totalDur = 0.0
        for ((d, u) in pick) {
            if (cancelled) return
            val t0 = now()
            try {
                val b = Request.Builder().url(u).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
                client.newCall(b).execute().use { resp ->
                    if (!resp.isSuccessful) { r.fail("Segment refusé : HTTP ${resp.code}"); return }
                    val inp = resp.body?.byteStream() ?: return
                    val buf = ByteArray(64 * 1024)
                    var got = 0L
                    while (true) { val k = inp.read(buf); if (k < 0) break; got += k; if (got > 60L * 1024 * 1024) break }
                    totalBytes += got
                }
            } catch (e: java.net.SocketTimeoutException) {
                r.gaps++; r.fail("Segment trop long à venir (délai dépassé)"); return
            } catch (e: Exception) {
                r.fail("Segment injoignable : ${e.message}"); return
            }
            totalMs += now() - t0
            totalDur += d
        }
        if (totalDur <= 0 || totalMs <= 0) { r.info("Segments reçus (${totalBytes / 1024} Ko)"); return }
        val content = totalBytes * 8 / totalDur
        val dl = totalBytes * 8000.0 / totalMs
        val f = totalDur * 1000 / totalMs
        r.streamBps = content
        r.downloadBps = dl
        r.factor = f
        r.info("Débit de la chaîne : ${mbps(content)} (${qualityOf(content)})")
        val txt = String.format(Locale.FRANCE, "Téléchargement des segments : %s, soit %.1f× plus vite que la lecture", mbps(dl), f)
        when {
            f >= 1.5 -> r.ok("$txt — bonne marge")
            f >= 1.1 -> r.warn("$txt — marge faible : arrêts possibles aux heures chargées")
            else -> r.fail("$txt — plus lent que la lecture : arrêts répétés")
        }
    }

    private fun resolve(base: String, rel: String): String = try { java.net.URL(java.net.URL(base), rel).toString() } catch (e: Exception) { rel }

    /** Horloge PCR d'un flux MPEG-TS : durée de vidéo reçue, donc débit réel et vitesse de réception. */
    private class PcrMeter {
        private val pkt = ByteArray(188)
        private var fill = 0
        private var total = 0L
        private var pid = -1
        private var segStart = -1L
        private var last = -1L
        private var accTicks = 0L
        private var firstBytes = -1L
        private var lastBytes = 0L
        private var firstTime = 0L
        private var lastTime = 0L

        fun feed(b: ByteArray, n: Int, t: Long) {
            var i = 0
            while (i < n) {
                val k = minOf(188 - fill, n - i)
                System.arraycopy(b, i, pkt, fill, k)
                fill += k; i += k
                if (fill < 188) break
                if (pkt[0] != 0x47.toByte()) {
                    // Resynchronisation sur l'octet 0x47 suivant.
                    var j = 1
                    while (j < 188 && pkt[j] != 0x47.toByte()) j++
                    System.arraycopy(pkt, j, pkt, 0, 188 - j)
                    fill = 188 - j
                    continue
                }
                packet(t)
                total += 188
                fill = 0
            }
        }

        private fun packet(t: Long) {
            val afc = (pkt[3].toInt() shr 4) and 3
            if (afc != 2 && afc != 3) return
            val afLen = pkt[4].toInt() and 0xff
            if (afLen < 7 || (pkt[5].toInt() and 0x10) == 0) return
            val p = ((pkt[1].toInt() and 0x1f) shl 8) or (pkt[2].toInt() and 0xff)
            if (pid < 0) pid = p
            if (p != pid) return
            val b6 = pkt[6].toLong() and 0xff
            val b7 = pkt[7].toLong() and 0xff
            val b8 = pkt[8].toLong() and 0xff
            val b9 = pkt[9].toLong() and 0xff
            val b10 = pkt[10].toLong() and 0xff
            val b11 = pkt[11].toLong() and 0xff
            val base = (b6 shl 25) or (b7 shl 17) or (b8 shl 9) or (b9 shl 1) or (b10 shr 7)
            val pcr = base * 300 + (((b10 and 1) shl 8) or b11)
            if (segStart < 0) {
                segStart = pcr; last = pcr; firstBytes = total; firstTime = t
            } else {
                // Discontinuité (retour en arrière ou saut de plus de 5 s) : nouveau segment d'horloge.
                if (pcr < last || pcr - last > 27_000_000L * 5) { accTicks += last - segStart; segStart = pcr }
                last = pcr
            }
            lastBytes = total
            lastTime = t
        }

        private fun ticks() = if (segStart < 0) 0L else accTicks + (last - segStart)

        fun contentBps(): Double {
            val sec = ticks() / 27_000_000.0
            if (sec < 1.0) return 0.0
            return (lastBytes - firstBytes) * 8 / sec
        }

        fun factor(): Double {
            val sec = ticks() / 27_000_000.0
            val wall = (lastTime - firstTime) / 1000.0
            if (sec < 1.0 || wall < 2.0) return 0.0
            return sec / wall
        }
    }

    // ======================================================================
    // Conclusion
    // ======================================================================
    fun conclusion(r: Report) {
        r.head("Conclusion")
        val tips = ArrayList<String>()
        when {
            r.unreachable -> tips += "Le serveur du fournisseur ne répond pas : panne chez lui, adresse changée, ou blocage par votre opérateur. Essayez plus tard ou demandez la nouvelle adresse."
            r.authFail -> tips += "Le compte est refusé : vérifiez l'identifiant / mot de passe / adresse MAC (Sources > Modifier) ou contactez le fournisseur."
            r.expired -> tips += "L'abonnement est expiré ou inactif : à renouveler auprès du fournisseur."
        }
        if (r.connFull) tips += "Toutes les connexions du compte sont prises : fermez l'application sur les autres appareils (téléphone, autre TV) ; c'est une cause classique d'arrêts au bout de quelques minutes."
        val wifiBad = (r.wifiRssi ?: 0) < -70 && r.wifiRssi != null
        if (r.internetBps > 0 && r.streamBps > 0 && r.internetBps < r.streamBps * 1.5)
            tips += "Votre connexion Internet (${mbps(r.internetBps)}) est trop juste pour ce flux (${mbps(r.streamBps)}) : choisissez une qualité plus basse (Options > Qualité vidéo) ou améliorez la connexion."
        else if (r.factor in 0.01..0.96 || r.gaps > 0) {
            if (r.internetBps >= 10e6 && !wifiBad)
                tips += "Votre connexion est bonne mais le serveur du fournisseur envoie la chaîne trop lentement ou avec des coupures : le problème vient du fournisseur (serveur saturé). Essayez une autre version de la chaîne (HD/SD) ou un autre moment."
            else tips += "La chaîne arrive trop lentement : vérifiez le Wi-Fi (ou passez au câble), puis relancez le test."
        }
        if (wifiBad) tips += "Le signal Wi-Fi est faible : rapprochez la box, ou utilisez un câble Ethernet / un répéteur."
        if (tips.isEmpty()) {
            if (r.worst == Level.OK) r.ok("Tout fonctionne : connexion, compte et flux sont bons. Si des arrêts surviennent quand même, ils viennent probablement de pics de charge chez le fournisseur ; la relance automatique les rattrape.")
            else r.warn("Quelques points à surveiller (voir ci-dessus).")
        } else tips.forEach { r.emit(if (r.worst == Level.FAIL) Level.FAIL else Level.WARN, it) }
    }
}
