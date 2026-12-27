package com.elarbi.omniiptv.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.elarbi.omniiptv.model.Source
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

/**
 * Envoi des sources d'un appareil à un autre sur le réseau local (téléphone → téléviseur).
 * Le téléviseur ouvre un petit serveur et s'annonce sur le réseau (« _omniiptv._tcp ») ;
 * le téléphone le trouve, puis envoie ses sources avec le code à 4 chiffres affiché sur le téléviseur.
 * Rien ne passe par Internet.
 */
object SourceTransfer {
    const val SERVICE = "_omniiptv._tcp."
    const val PORT = 47860

    // ---------------- Contenu échangé ----------------
    fun export(withLists: Boolean): JSONObject {
        val o = JSONObject().put("app", "omniiptv").put("v", 1)
        val a = JSONArray()
        Repo.sources.filter { it.id != Repo.YT_ID && it.type != com.elarbi.omniiptv.model.SourceType.TUNER }.forEach { a.put(it.toJson()) }
        o.put("sources", a)
        if (withLists) {
            val l = JSONArray()
            for (fl in FavLists.lists()) {
                val items = JSONArray()
                FavLists.items(fl.id).forEach { items.put(it.toJson()) }
                l.put(JSONObject().put("name", fl.name).put("default", fl.id == FavLists.DEFAULT).put("items", items))
            }
            o.put("lists", l)
        }
        return o
    }

    /** Ajoute (ou met à jour) les sources reçues ; renvoie un résumé. */
    fun import(o: JSONObject): String {
        if (o.optString("app") != "omniiptv") throw IllegalArgumentException("Données non reconnues")
        val a = o.optJSONArray("sources") ?: JSONArray()
        var added = 0; var updated = 0
        for (i in 0 until a.length()) {
            val s = Source.fromJson(a.getJSONObject(i))
            // Même serveur et mêmes identifiants déjà présents : mise à jour plutôt que doublon.
            val same = Repo.sources.firstOrNull { it.id == s.id } ?: Repo.sources.firstOrNull {
                it.type == s.type && it.url.trimEnd('/') == s.url.trimEnd('/') && it.username == s.username && it.mac.equals(s.mac, true)
            }
            if (same != null) { Repo.upsertSource(s.copy(id = same.id)); updated++ } else { Repo.upsertSource(s); added++ }
        }
        var lists = 0
        o.optJSONArray("lists")?.let { ls ->
            for (i in 0 until ls.length()) {
                val l = ls.getJSONObject(i)
                val items = l.optJSONArray("items") ?: continue
                val chans = (0 until items.length()).mapNotNull { j -> try { com.elarbi.omniiptv.model.Channel.fromJson(items.getJSONObject(j)) } catch (e: Exception) { null } }
                if (chans.isEmpty()) continue
                val id = if (l.optBoolean("default")) FavLists.DEFAULT
                else FavLists.lists().firstOrNull { it.name == l.optString("name") }?.id ?: FavLists.create(l.optString("name", "Liste reçue")).id
                FavLists.add(id, chans)
                lists++
            }
        }
        if (Repo.activeSourceId == null) Repo.sources.firstOrNull()?.let { Repo.activeSourceId = it.id }
        Repo.bump()
        return buildString {
            append("$added source(s) ajoutée(s)")
            if (updated > 0) append(", $updated mise(s) à jour")
            if (lists > 0) append(", $lists liste(s) de favoris")
        }
    }

    // ---------------- Réception (téléviseur) ----------------
    /**
     * Petit serveur local. Il reçoit les sources envoyées par l'application du téléphone (POST /import)
     * et sert aussi une page web (GET /) : depuis le navigateur d'un téléphone ou d'un ordinateur,
     * on y envoie un fichier de sauvegarde (POST /restore) ou on récupère celle du téléviseur (GET /backup).
     * Tout est protégé par le code à 4 chiffres affiché sur le téléviseur.
     */
    class Receiver(
        private val ctx: Context, val code: String,
        private val onReceived: (String) -> Unit,
        private val onBackup: ((Backup.Parsed) -> Unit)? = null,
        private val onUpdate: ((Updates.Info) -> Unit)? = null,
        private val onAdb: ((LauncherAdb.Report) -> Unit)? = null
    ) {
        private var server: ServerSocket? = null
        private var reg: NsdManager.RegistrationListener? = null
        @Volatile private var running = false
        @Volatile private var fails = 0
        var port = PORT; private set

        fun start() {
            server = try { ServerSocket(PORT) } catch (e: Exception) { ServerSocket(0) }
            port = server!!.localPort
            running = true
            Thread({ loop() }, "omni-transfer").start()
            try {
                val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
                val serverPort = port
                val info = NsdServiceInfo().apply {
                    serviceName = "Omni IPTV · " + android.os.Build.MODEL
                    serviceType = SERVICE
                    setPort(serverPort)
                }
                val l = object : NsdManager.RegistrationListener {
                    override fun onServiceRegistered(i: NsdServiceInfo) {}
                    override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
                    override fun onServiceUnregistered(i: NsdServiceInfo) {}
                    override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
                }
                nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
                reg = l
            } catch (_: Throwable) {}
        }

        fun stop() {
            running = false
            try { server?.close() } catch (_: Exception) {}
            try { reg?.let { (ctx.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(it) } } catch (_: Throwable) {}
            reg = null
        }

        /** Une connexion par fil : un navigateur garde souvent une connexion ouverte sans rien envoyer. */
        private fun loop() {
            while (running) {
                val sock = try { server?.accept() } catch (e: Exception) { null } ?: break
                Thread({
                    try { handle(sock) } catch (_: Throwable) {} finally { try { sock.close() } catch (_: Exception) {} }
                }, "omni-transfer-req").start()
            }
        }

        /** Lit une ligne d'en-tête (octets jusqu'à CRLF). */
        private fun readLine(input: java.io.InputStream): String? {
            val b = java.io.ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8")
                if (c == '\n'.code) break
                if (c != '\r'.code) b.write(c)
                if (b.size() > 8192) break
            }
            return b.toString("UTF-8")
        }

        /** Vérifie le code ; trop d'essais faux bloquent la réception jusqu'à la réouverture de l'écran. */
        private fun codeOk(given: String?): Boolean {
            if (fails >= 20) return false
            if (given?.trim() == code) return true
            fails++
            return false
        }

        private fun handle(sock: Socket) {
            sock.soTimeout = 30_000
            val input = java.io.BufferedInputStream(sock.getInputStream())
            val requestLine = readLine(input) ?: return
            val headers = HashMap<String, String>()
            while (true) {
                val h = readLine(input) ?: break
                if (h.isEmpty()) break
                headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
            }
            val method = requestLine.substringBefore(' ')
            val target = requestLine.substringAfter(' ').substringBefore(' ')
            val path = target.substringBefore('?')
            val query = target.substringAfter('?', "").split('&').associate {
                java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
            }
            if (method == "POST" && path == "/update") { receiveApk(sock, input, headers); return }
            if (method == "POST" && path == "/adb") { adb(sock, input, headers); return }
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            val max = if (path == "/restore") 25_000_000 else 5_000_000
            if (len > max) { reply(sock, 413, "Fichier trop gros (${len / 1048576} Mo)."); return }
            // Corps lu en octets (la longueur annoncée est en octets, pas en caractères).
            val bytes = ByteArray(len)
            var n = 0
            while (n < len) { val k = input.read(bytes, n, len - n); if (k <= 0) break; n += k }
            val body = String(bytes, 0, n, Charsets.UTF_8)
            when {
                method == "GET" && (path == "/" || path == "/index.html") ->
                    reply(sock, 200, page(), "text/html; charset=utf-8")
                method == "GET" && path == "/hello" ->
                    reply(sock, 200, JSONObject().put("app", "omniiptv").put("name", android.os.Build.MODEL)
                        .put("restore", onBackup != null).put("update", onUpdate != null).put("apk", ownApk() != null)
                        .put("version", Updates.currentName(ctx)).put("versionCode", Updates.currentCode(ctx))
                        .put("variant", Updates.variant(ctx)).toString())
                method == "GET" && path == "/apk" -> {
                    val f = ownApk() ?: run { reply(sock, 404, "Application non disponible au téléchargement sur cet appareil."); return }
                    replyFile(sock, f, Updates.MIME, "OmniIPTV-${Updates.currentName(ctx)}.apk")
                }
                method == "GET" && path == "/backup" -> {
                    if (fails >= 20) { reply(sock, 429, "Trop d'essais. Rouvrez l'écran de réception sur le téléviseur."); return }
                    if (!codeOk(query["code"])) { reply(sock, 403, "Code incorrect : saisissez le code affiché sur le téléviseur."); return }
                    val json = try { Backup.full(ctx).toString(1) } catch (e: Exception) { reply(sock, 500, "Sauvegarde impossible : ${e.message}"); return }
                    val name = "omni-iptv-" + android.os.Build.MODEL.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').lowercase() + "-" +
                        Backup.fileName().removePrefix("omni-iptv-")
                    reply(sock, 200, json, "application/json; charset=utf-8", "Content-Disposition: attachment; filename=\"$name\"\r\n")
                }
                method == "POST" && path == "/restore" -> {
                    if (fails >= 20) { reply(sock, 429, "Trop d'essais. Rouvrez l'écran de réception sur le téléviseur."); return }
                    if (!codeOk(headers["x-omni-code"])) { reply(sock, 403, "Code incorrect : saisissez le code affiché sur le téléviseur."); return }
                    val cb = onBackup ?: run { reply(sock, 404, "Ce téléviseur n'accepte pas les sauvegardes sur cet écran."); return }
                    if (n < len) { reply(sock, 400, "Fichier reçu incomplet : réessayez."); return }
                    val p = try { Backup.inspect(body) } catch (e: Exception) { reply(sock, 400, e.message ?: "Fichier non reconnu"); return }
                    reply(sock, 200, "✅ ${p.title} reçue par le téléviseur.\n${p.detail}\n\nConfirmez la restauration sur l'écran du téléviseur.")
                    cb(p)
                }
                method == "POST" && path == "/import" -> {
                    if (!codeOk(headers["x-omni-code"])) { reply(sock, 403, "Code incorrect"); return }
                    val summary = try { import(JSONObject(body)) } catch (e: Exception) { reply(sock, 400, "Données invalides : ${e.message}"); return }
                    reply(sock, 200, summary)
                    onReceived(summary)
                }
                else -> reply(sock, 404, "Inconnu")
            }
        }

        private fun reply(sock: Socket, status: Int, text: String, type: String = "text/plain; charset=utf-8", extra: String = "") {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 $status ${if (status in 200..299) "OK" else "Error"}\r\nContent-Type: $type\r\n" +
                "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\n${extra}Connection: close\r\n\r\n"
            sock.getOutputStream().apply { write(head.toByteArray(Charsets.UTF_8)); write(bytes); flush() }
        }

        private fun page(): String = WebPage.html(
            android.os.Build.MODEL, onBackup != null, onUpdate != null,
            Updates.currentName(ctx) + " (" + Updates.variantLabel(Updates.variant(ctx)) + ")", ownApk() != null,
            WirelessAdb.supported
        )

        /**
         * Débogage sans fil du téléviseur : le code d'association est saisi sur la page (la fenêtre du téléviseur
         * qui l'affiche doit rester ouverte), Omni s'associe puis devient l'écran d'accueil (ou rétablit l'original).
         */
        private fun adb(sock: Socket, input: java.io.InputStream, headers: Map<String, String>) {
            val len = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 4096)
            val bytes = ByteArray(len)
            var n = 0
            while (n < len) { val k = input.read(bytes, n, len - n); if (k <= 0) break; n += k }
            val o = try { JSONObject(String(bytes, 0, n, Charsets.UTF_8)) } catch (e: Exception) { reply(sock, 400, "Données invalides"); return }
            if (!WirelessAdb.supported) { reply(sock, 400, "Le débogage sans fil demande Android 11 ou plus récent sur le téléviseur."); return }
            val code = o.optString("code").filter { it.isDigit() }
            val port = o.optString("port").filter { it.isDigit() }.toIntOrNull()
            val mode = o.optString("mode")
            val action: (Context) -> LauncherAdb.Report = when (mode) {
                "undo" -> { c -> LauncherAdb.undo(c, local = true) }
                "soft" -> { c -> LauncherAdb.setup(c, disableStock = false, local = true) }
                else -> { c -> LauncherAdb.setup(c, disableStock = true, local = true) }
            }
            val r = try {
                if (code.length == 6) LauncherAdb.selfPairAndRun(ctx, code, port, action)
                else LauncherAdb.reconnectAndRun(ctx, action)
            } catch (e: Throwable) { LauncherAdb.Report(false, false, listOf("Erreur : ${e.message ?: e}")) }
            reply(sock, if (r.ok) 200 else 400, r.text)
            onAdb?.invoke(r)
        }

        /** Fichier de l'application installée (un seul fichier : pas de version découpée). */
        private fun ownApk(): java.io.File? {
            val ai = ctx.applicationInfo
            if (!ai.splitSourceDirs.isNullOrEmpty()) return null
            return java.io.File(ai.sourceDir).takeIf { it.canRead() }
        }

        /** Mise à jour envoyée depuis le navigateur : écrite directement sur le disque, puis vérifiée. */
        private fun receiveApk(sock: Socket, input: java.io.InputStream, headers: Map<String, String>) {
            if (fails >= 20) { reply(sock, 429, "Trop d'essais. Rouvrez l'écran Réseau sur le téléviseur."); return }
            if (!codeOk(headers["x-omni-code"])) { reply(sock, 403, "Code incorrect : saisissez le code affiché sur le téléviseur."); return }
            val cb = onUpdate ?: run { reply(sock, 404, "Cet écran n'accepte pas les mises à jour."); return }
            val len = headers["content-length"]?.toLongOrNull() ?: -1L
            if (len <= 0) { reply(sock, 411, "Taille du fichier inconnue : réessayez avec un autre navigateur."); return }
            if (len > 200_000_000L) { reply(sock, 413, "Fichier trop gros pour une mise à jour d'Omni IPTV."); return }
            if (ctx.cacheDir.usableSpace < len + 20_000_000L) { reply(sock, 507, "Stockage du téléviseur presque plein : libérez de l'espace."); return }
            val f = Updates.newFile(ctx)
            var got = 0L
            try {
                f.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (got < len) {
                        val k = input.read(buf, 0, minOf(buf.size.toLong(), len - got).toInt())
                        if (k <= 0) break
                        out.write(buf, 0, k); got += k
                    }
                }
            } catch (e: Exception) { f.delete(); reply(sock, 400, "Envoi interrompu : réessayez."); return }
            if (got < len) { f.delete(); reply(sock, 400, "Fichier reçu incomplet (${got / 1048576} Mo sur ${len / 1048576} Mo) : réessayez."); return }
            val info = try { Updates.inspect(ctx, f) } catch (e: Exception) { f.delete(); reply(sock, 400, e.message ?: "Fichier non reconnu"); return }
            val note = when (info.status) {
                Updates.Status.NEWER -> "Mise à jour reçue"
                Updates.Status.SAME -> "Cette version est déjà installée"
                Updates.Status.OLDER -> "Version plus ancienne que celle installée"
                Updates.Status.OTHER_VARIANT -> "Autre variante reçue"
            }
            reply(sock, 200, "✅ $note : ${info.summary}.\n\nConfirmez l'installation sur l'écran du téléviseur.")
            cb(info)
        }

        private fun replyFile(sock: Socket, f: java.io.File, type: String, name: String) {
            val head = "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${f.length()}\r\n" +
                "Content-Disposition: attachment; filename=\"$name\"\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            val out = sock.getOutputStream()
            out.write(head.toByteArray(Charsets.UTF_8))
            f.inputStream().use { it.copyTo(out, 65536) }
            out.flush()
        }
    }

    /** Adresse IPv4 locale de l'appareil (Wi-Fi ou Ethernet). */
    fun localAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.hostAddress
    } catch (e: Exception) { null }

    // ---------------- Envoi (téléphone) ----------------
    data class Target(val name: String, val host: String, val port: Int)

    /** Recherche des téléviseurs Omni IPTV prêts à recevoir, pendant [ms] millisecondes. */
    fun discover(ctx: Context, ms: Long = 4000): List<Target> {
        val found = java.util.concurrent.CopyOnWriteArrayList<Target>()
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        val lock = try { wifi?.createMulticastLock("omni")?.apply { setReferenceCounted(false); acquire() } } catch (e: Throwable) { null }
        val pending = java.util.concurrent.LinkedBlockingQueue<NsdServiceInfo>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) { pending.offer(i) }
        }
        try {
            nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
            val end = System.currentTimeMillis() + ms
            // Résolution une par une (Android n'en accepte qu'une à la fois).
            while (System.currentTimeMillis() < end) {
                val i = pending.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                val done = java.util.concurrent.CountDownLatch(1)
                @Suppress("DEPRECATION")
                nsd.resolveService(i, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, e: Int) { done.countDown() }
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = s.host?.hostAddress
                        if (host != null && found.none { it.host == host }) found += Target(s.serviceName, host, s.port)
                        done.countDown()
                    }
                })
                done.await(2, java.util.concurrent.TimeUnit.SECONDS)
            }
        } catch (_: Throwable) {
        } finally {
            try { nsd.stopServiceDiscovery(listener) } catch (_: Throwable) {}
            try { lock?.release() } catch (_: Throwable) {}
        }
        return found.toList()
    }

    /** Envoie les sources au téléviseur ; renvoie sa réponse (résumé) ou lève une erreur lisible. */
    fun send(host: String, port: Int, code: String, withLists: Boolean): String {
        val c = URL("http://$host:$port/import").openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 20000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.setRequestProperty("X-Omni-Code", code)
        c.outputStream.use { it.write(export(withLists).toString().toByteArray(Charsets.UTF_8)) }
        val status = c.responseCode
        val text = (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        if (status == 403) throw IllegalStateException("Code incorrect : vérifiez le code affiché sur le téléviseur.")
        if (status !in 200..299) throw IllegalStateException("Le téléviseur a refusé l'envoi ($status) : $text")
        return text
    }

    /** Envoie une sauvegarde complète au téléviseur (écran « Recevoir » ouvert). */
    fun sendBackup(ctx: Context, host: String, port: Int, code: String): String {
        val c = URL("http://$host:$port/restore").openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 60000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.setRequestProperty("X-Omni-Code", code)
        val data = Backup.full(ctx).toString().toByteArray(Charsets.UTF_8)
        c.setFixedLengthStreamingMode(data.size)
        c.outputStream.use { it.write(data) }
        val status = c.responseCode
        val text = (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        if (status == 403) throw IllegalStateException("Code incorrect : vérifiez le code affiché sur le téléviseur.")
        if (status == 404) throw IllegalStateException("Le téléviseur n'accepte pas les sauvegardes : mettez à jour Omni IPTV sur le téléviseur (1.9 ou plus).")
        if (status !in 200..299) throw IllegalStateException("Le téléviseur a refusé l'envoi ($status) : $text")
        return text
    }
}
