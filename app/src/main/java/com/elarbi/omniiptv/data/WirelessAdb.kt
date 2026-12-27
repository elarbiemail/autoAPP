package com.elarbi.omniiptv.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Débogage sans fil (Android 11 et plus) : association avec le code affiché par le téléviseur,
 * connexion chiffrée, puis commandes du système (comme « adb shell » depuis un ordinateur).
 * Sert à faire d'Omni IPTV l'écran d'accueil d'un téléviseur Google TV, depuis le téléviseur lui-même
 * (code saisi dans le navigateur d'un téléphone) ou depuis l'application du téléphone.
 */
object WirelessAdb {
    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    private class Manager(ctx: Context) : AbsAdbConnectionManager() {
        private val key: PrivateKey
        private val cert: Certificate

        init {
            // Fournisseur TLS 1.3 utilisé par l'association et la connexion chiffrée.
            try {
                if (java.security.Security.getProvider("Conscrypt") == null)
                    java.security.Security.addProvider(org.conscrypt.Conscrypt.newProvider())
            } catch (_: Throwable) {}
            setApi(Build.VERSION.SDK_INT)
            val dir = File(ctx.filesDir, "adb").apply { mkdirs() }
            val kf = File(dir, "tls_key.pk8")
            val cf = File(dir, "tls_cert.der")
            var k: PrivateKey? = null
            var c: Certificate? = null
            if (kf.exists() && cf.exists()) try {
                k = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
                c = CertificateFactory.getInstance("X.509").generateCertificate(cf.inputStream())
            } catch (_: Exception) { k = null; c = null }
            if (k == null || c == null) {
                val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
                val der = SelfCert.build(kp.public.encoded, kp.private, "Omni IPTV")
                k = kp.private
                c = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream())
                kf.writeBytes(kp.private.encoded)
                cf.writeBytes(der)
            }
            key = k!!
            cert = c!!
        }

        override fun getPrivateKey(): PrivateKey = key
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "Omni IPTV"
    }

    @Volatile private var mgr: Manager? = null
    private fun manager(ctx: Context): Manager =
        mgr ?: synchronized(this) { mgr ?: Manager(ctx.applicationContext).also { mgr = it } }

    val supported get() = Build.VERSION.SDK_INT >= 30

    /** Association avec le code à 6 chiffres affiché par le téléviseur. */
    fun pair(ctx: Context, host: String, port: Int, code: String): Boolean = manager(ctx).pair(host, port, code.trim())

    /** Connexion au service de débogage (port affiché sur l'écran « Débogage sans fil », ou trouvé sur le réseau). */
    fun connect(ctx: Context, host: String, port: Int): Boolean {
        val m = manager(ctx)
        // Une ancienne connexion peut être morte sans le savoir : on repart toujours d'une connexion neuve.
        if (m.isConnected) try { m.disconnect() } catch (_: Exception) {}
        var ok = false
        var error: Throwable? = null
        val t = Thread { try { ok = m.connect(host, port) } catch (e: Throwable) { error = e } }
        t.isDaemon = true
        t.start()
        t.join(15_000)
        if (t.isAlive) { try { m.disconnect() } catch (_: Exception) {}; throw java.util.concurrent.TimeoutException("connexion trop longue") }
        error?.let { if (it is Exception) throw it else throw RuntimeException(it) }
        return ok
    }

    fun connected(): Boolean = try { mgr?.isConnected == true } catch (e: Exception) { false }

    fun disconnect() { try { mgr?.disconnect() } catch (_: Exception) {} }

    /** Exécute une commande du système et renvoie sa sortie. */
    fun shell(ctx: Context, cmd: String, timeoutMs: Long = 15_000): String {
        // Lecture dans un fil à part : une commande qui ne répond pas ne bloque jamais l'opération entière.
        val out = ByteArrayOutputStream()
        val stream = java.util.concurrent.atomic.AtomicReference<io.github.muntashirakon.adb.AdbStream?>(null)
        var error: Throwable? = null
        val t = Thread {
            try {
                val st = manager(ctx).openStream("shell:$cmd")
                stream.set(st)
                val input = st.openInputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = try { input.read(buf) } catch (e: Exception) { -1 }
                    if (n < 0) break
                    synchronized(out) { out.write(buf, 0, n) }
                    if (out.size() > 256 * 1024) break
                }
            } catch (e: Throwable) { error = e }
        }
        t.isDaemon = true
        t.start()
        t.join(timeoutMs)
        try { stream.get()?.close() } catch (_: Exception) {}
        if (t.isAlive) throw java.util.concurrent.TimeoutException("le téléviseur ne répond pas (« ${cmd.take(40)} »)")
        error?.let { if (it is Exception) throw it else throw RuntimeException(it) }
        return synchronized(out) { out.toString("UTF-8") }.trim()
    }

    /**
     * Cherche un service de débogage annoncé sur le réseau local ([type] : association ou connexion).
     * [host] : adresse de l'appareil voulu ; null = n'importe lequel (le premier trouvé).
     */
    fun discover(ctx: Context, type: String, host: String?, timeoutMs: Long = 6000): Pair<String, Int>? {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val found = java.util.Collections.synchronizedList(ArrayList<NsdServiceInfo>())
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceFound(i: NsdServiceInfo) { found += i }
            override fun onServiceLost(i: NsdServiceInfo) {}
        }
        try { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) } catch (e: Exception) { return null }
        val until = System.currentTimeMillis() + timeoutMs
        var result: Pair<String, Int>? = null
        val tried = HashSet<String>()
        val resolved = ArrayList<Pair<String, Int>>()
        while (System.currentTimeMillis() < until && result == null) {
            val list = synchronized(found) { found.toList() }
            for (i in list) {
                if (!tried.add(i.serviceName)) continue
                val r = resolve(nsd, i) ?: continue
                resolved += r
                val addr = r.first
                if (host == null || addr == host || host == "127.0.0.1" && addr == SourceTransfer.localAddress()) { result = r; break }
            }
            if (result == null) Thread.sleep(300)
        }
        try { nsd.stopServiceDiscovery(listener) } catch (_: Exception) {}
        // Sur le téléviseur lui-même, une seule annonce trouvée (adresse IPv6, autre interface) : c'est la sienne.
        if (result == null && host == "127.0.0.1" && resolved.distinctBy { it.second }.size == 1) result = resolved[0]
        return result
    }

    @Suppress("DEPRECATION")
    private fun resolve(nsd: NsdManager, i: NsdServiceInfo): Pair<String, Int>? {
        val latch = CountDownLatch(1)
        var out: Pair<String, Int>? = null
        try {
            nsd.resolveService(i, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, e: Int) { latch.countDown() }
                override fun onServiceResolved(s: NsdServiceInfo) {
                    val h = s.host?.hostAddress
                    if (h != null && s.port > 0) out = h to s.port
                    latch.countDown()
                }
            })
            latch.await(4, TimeUnit.SECONDS)
        } catch (_: Exception) {}
        return out
    }
}

/** Certificat X.509 auto-signé minimal (identité d'Omni IPTV auprès du service de débogage). */
object SelfCert {
    private fun len(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        n < 0x10000 -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        else -> byteArrayOf(0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    }

    private fun tlv(tag: Int, body: ByteArray) = byteArrayOf(tag.toByte()) + len(body.size) + body
    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun int(v: BigInteger) = tlv(0x02, v.toByteArray())
    private fun oid(vararg parts: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(parts[0] * 40 + parts[1])
        for (p in parts.drop(2)) {
            val stack = ArrayList<Int>()
            var v = p
            stack += v and 0x7F
            v = v shr 7
            while (v > 0) { stack += (v and 0x7F) or 0x80; v = v shr 7 }
            stack.reversed().forEach { out.write(it) }
        }
        return tlv(0x06, out.toByteArray())
    }

    private fun time(d: Date): ByteArray {
        val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return tlv(0x17, f.format(d).toByteArray(Charsets.US_ASCII))
    }

    fun build(publicKeyInfo: ByteArray, key: PrivateKey, cn: String): ByteArray {
        val sha256Rsa = seq(oid(1, 2, 840, 113549, 1, 1, 11), byteArrayOf(0x05, 0x00))
        val name = seq(set(seq(oid(2, 5, 4, 3), tlv(0x0C, cn.toByteArray(Charsets.UTF_8)))))
        val now = System.currentTimeMillis()
        val tbs = seq(
            tlv(0xA0, int(BigInteger.valueOf(2))),
            int(BigInteger.valueOf(now)),
            sha256Rsa,
            name,
            seq(time(Date(now - 86_400_000L)), time(Date(now + 20L * 365 * 86_400_000L))),
            name,
            publicKeyInfo
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(tbs) }.sign()
        return seq(tbs, sha256Rsa, tlv(0x03, byteArrayOf(0) + sig))
    }
}

/**
 * Omni IPTV comme écran d'accueil, par le débogage sans fil : activation de l'écran d'accueil d'Omni,
 * choix de l'application d'accueil, et si le téléviseur impose le sien, mise en veille du lanceur Google TV
 * (réversible : « Rétablir le lanceur d'origine »).
 */
object LauncherAdb {
    private const val PKG = "com.elarbi.omniiptv"
    private const val HOME = "$PKG/com.elarbi.omniiptv.ui.HomeLauncherActivity"

    /** Lanceurs d'origine connus (Google TV, son assistant de configuration, Android TV classique). */
    val STOCK = listOf(
        "com.google.android.apps.tv.launcherx",
        "com.google.android.tungsten.setupwraith",
        "com.google.android.tvlauncher",
        "com.google.android.leanbacklauncher"
    )

    class Report(val ok: Boolean, val homeIsOmni: Boolean, val lines: List<String>) {
        val text get() = lines.joinToString("\n")
    }

    private fun run(ctx: Context, lines: MutableList<String>, label: String, cmd: String): String {
        val out = try { WirelessAdb.shell(ctx, cmd) } catch (e: Exception) { "erreur : ${e.message}" }
        val bad = out.contains("Exception") || out.contains("Error", true) || out.contains("erreur") || out.contains("Unknown", true)
        lines += (if (bad) "⚠ " else "✓ ") + label + if (bad && out.isNotBlank()) " — ${out.lines().firstOrNull { it.isNotBlank() }?.take(140)}" else ""
        return out
    }

    /** Écran d'accueil actuel du téléviseur (paquet), d'après le système. */
    fun currentHome(ctx: Context): String {
        val out = try {
            WirelessAdb.shell(ctx, "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
        } catch (e: Exception) { "" }
        return out.lines().lastOrNull { it.contains('/') }?.substringBefore('/')?.trim() ?: ""
    }

    private fun installed(ctx: Context): Set<String> = try {
        WirelessAdb.shell(ctx, "pm list packages").lines().map { it.removePrefix("package:").trim() }.toSet()
    } catch (e: Exception) { emptySet() }

    /** Fait d'Omni IPTV l'écran d'accueil ; [disableStock] : met aussi en veille le lanceur imposé par le téléviseur. */
    fun setup(ctx: Context, disableStock: Boolean, local: Boolean): Report {
        val lines = ArrayList<String>()
        // Android 14 refuse au débogage d'activer l'écran d'accueil d'une application : Omni l'active elle-même.
        if (local) {
            try { Launcher.setEnabled(ctx, true); lines += "✓ Écran d'accueil d'Omni activé" } catch (e: Exception) { lines += "⚠ Écran d'accueil d'Omni : ${e.message}" }
        } else {
            val out = try { WirelessAdb.shell(ctx, "pm enable $HOME") } catch (e: Exception) { e.message.orEmpty() }
            if (out.contains("Exception")) {
                lines += "ℹ Sur le téléviseur, ouvrez Omni IPTV › Réglages › Lanceur › « Utiliser Omni IPTV comme écran d'accueil » (Android ne permet pas de l'activer à distance), puis relancez cette configuration."
            } else lines += "✓ Écran d'accueil d'Omni activé"
        }
        run(ctx, lines, "Autorisation « paramètres sécurisés » accordée", "pm grant $PKG android.permission.WRITE_SECURE_SETTINGS")
        run(ctx, lines, "Omni IPTV choisie comme application d'accueil", "cmd package set-home-activity --user 0 $HOME")
        run(ctx, lines, "Rôle « écran d'accueil » attribué à Omni", "cmd role add-role-holder --user 0 android.app.role.HOME $PKG")
        var home = currentHome(ctx)
        val stock = installed(ctx).let { all -> STOCK.filter { it in all } }
        // Le lanceur d'origine n'est mis en veille que si l'écran d'accueil d'Omni est bien actif (sinon : écran vide).
        val omniReady = try { WirelessAdb.shell(ctx, "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME").contains("$PKG/") } catch (e: Exception) { false }
        if (home != PKG && disableStock && stock.isNotEmpty() && omniReady) {
            for (p in stock) run(ctx, lines, "Lanceur d'origine « $p » mis en veille", "pm disable-user --user 0 $p")
            ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
                .putString("stockDisabled", stock.joinToString(",")).apply()
            run(ctx, lines, "Omni IPTV choisie comme application d'accueil", "cmd package set-home-activity --user 0 $HOME")
            home = currentHome(ctx)
        }
        val omni = home == PKG
        lines += if (omni) "🏠 La touche Accueil ouvre maintenant Omni IPTV."
        else "La touche Accueil ouvre encore « ${home.ifBlank { "?" }} »" +
            if (stock.isNotEmpty() && !disableStock) " : le téléviseur impose son lanceur. Relancez avec « mettre le lanceur d'origine en veille »." else "."
        ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit().putBoolean("adbHome", omni).apply()
        if (omni) try {
            WirelessAdb.shell(ctx, "am start -a android.intent.action.MAIN -c android.intent.category.HOME")
        } catch (_: Exception) {}
        return Report(true, omni, lines)
    }

    /** Rétablit le lanceur d'origine du téléviseur. */
    fun undo(ctx: Context, local: Boolean): Report {
        val lines = ArrayList<String>()
        val p = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
        val all = installed(ctx)
        val stock = (p.getString("stockDisabled", "").orEmpty().split(',').filter { it.isNotBlank() } + STOCK.filter { it in all }).distinct()
        for (s in stock) if (s in all || p.getString("stockDisabled", "").orEmpty().contains(s)) run(ctx, lines, "Lanceur « $s » réactivé", "pm enable $s")
        run(ctx, lines, "Rôle d'accueil retiré à Omni", "cmd role remove-role-holder --user 0 android.app.role.HOME $PKG")
        stock.firstOrNull { it in all && it != "com.google.android.tungsten.setupwraith" }?.let {
            run(ctx, lines, "Rôle d'accueil rendu à « $it »", "cmd role add-role-holder --user 0 android.app.role.HOME $it")
        }
        // Sur le téléviseur lui-même, Omni retire son écran d'accueil une fois le lanceur d'origine revenu.
        if (local && Launcher.canLeave(ctx)) try { Launcher.setEnabled(ctx, false); lines += "✓ Écran d'accueil d'Omni retiré" } catch (_: Exception) {}
        p.edit().remove("stockDisabled").putBoolean("adbHome", false).apply()
        try { WirelessAdb.shell(ctx, "am start -a android.intent.action.MAIN -c android.intent.category.HOME") } catch (_: Exception) {}
        lines += "Le lanceur d'origine est rétabli."
        return Report(true, false, lines)
    }

    fun stockDisabled(ctx: Context): Boolean =
        !ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE).getString("stockDisabled", "").isNullOrBlank()

    /**
     * Sur le téléviseur lui-même : association (port trouvé automatiquement si [port] est nul), connexion,
     * puis [then] (mise en place ou retour en arrière).
     */
    fun selfPairAndRun(ctx: Context, code: String, port: Int?, then: (Context) -> Report): Report {
        if (!WirelessAdb.supported) return Report(false, false, listOf("Le débogage sans fil demande Android 11 ou plus récent."))
        val lines = ArrayList<String>()
        val pairPort = port ?: WirelessAdb.discover(ctx, WirelessAdb.PAIRING, "127.0.0.1")?.second
            ?: return Report(false, false, listOf("Écran d'association introuvable : laissez ouverte la fenêtre « Associer l'appareil avec un code » sur le téléviseur et saisissez aussi le port affiché."))
        val paired = try { WirelessAdb.pair(ctx, "127.0.0.1", pairPort, code) } catch (e: Exception) {
            return Report(false, false, listOf("Association refusée : ${e.message ?: "code incorrect ou expiré"}. Rouvrez « Associer l'appareil avec un code » et recommencez avec le nouveau code."))
        }
        if (!paired) return Report(false, false, listOf("Association refusée : code incorrect ou expiré."))
        lines += "✓ Omni IPTV associée au débogage sans fil"
        return connectSelf(ctx, lines, then)
    }

    /** Reconnexion (déjà associée) : le débogage sans fil doit être allumé (Omni l'allume si elle en a le droit). */
    fun reconnectAndRun(ctx: Context, then: (Context) -> Report): Report {
        if (!WirelessAdb.supported) return Report(false, false, listOf("Le débogage sans fil demande Android 11 ou plus récent."))
        val lines = ArrayList<String>()
        if (Launcher.canWriteSecure(ctx)) try {
            android.provider.Settings.Global.putInt(ctx.contentResolver, "adb_wifi_enabled", 1)
            Thread.sleep(1500)
        } catch (_: Exception) {}
        return connectSelf(ctx, lines, then)
    }

    private fun connectSelf(ctx: Context, lines: MutableList<String>, then: (Context) -> Report): Report {
        val target = WirelessAdb.discover(ctx, WirelessAdb.CONNECT, "127.0.0.1", 8000)
            ?: return Report(false, false, lines + "Service de débogage introuvable : vérifiez que « Débogage sans fil » est activé, puis réessayez.")
        val ok = try { WirelessAdb.connect(ctx, "127.0.0.1", target.second) } catch (e: Exception) {
            try { WirelessAdb.connect(ctx, target.first, target.second) } catch (e2: Exception) {
                return Report(false, false, lines + "Connexion impossible : ${e2.message}")
            }
        }
        if (!ok) return Report(false, false, lines + "Connexion refusée par le téléviseur.")
        lines += "✓ Connectée au téléviseur"
        val r = then(ctx)
        WirelessAdb.disconnect()
        return Report(r.ok, r.homeIsOmni, lines + r.lines)
    }

    /** Depuis un téléphone : association avec le téléviseur [host], connexion, puis [then]. */
    fun remotePairAndRun(ctx: Context, host: String, pairPort: Int, code: String, connectPort: Int?, then: (Context) -> Report): Report {
        val lines = ArrayList<String>()
        if (code.isNotBlank()) {
            val paired = try { WirelessAdb.pair(ctx, host, pairPort, code) } catch (e: Exception) {
                return Report(false, false, listOf("Association refusée : ${e.message ?: "code incorrect ou expiré"}."))
            }
            if (!paired) return Report(false, false, listOf("Association refusée : code incorrect ou expiré."))
            lines += "✓ Téléphone associé au téléviseur"
        }
        val port = connectPort ?: WirelessAdb.discover(ctx, WirelessAdb.CONNECT, host, 8000)?.second
            ?: return Report(false, false, lines + "Port de connexion introuvable : saisissez celui de l'écran « Débogage sans fil » du téléviseur (Adresse IP et port).")
        val ok = try { WirelessAdb.connect(ctx, host, port) } catch (e: Exception) {
            return Report(false, false, lines + "Connexion impossible : ${e.message}")
        }
        if (!ok) return Report(false, false, lines + "Connexion refusée par le téléviseur.")
        lines += "✓ Connecté au téléviseur"
        val r = then(ctx)
        WirelessAdb.disconnect()
        return Report(r.ok, r.homeIsOmni, lines + r.lines)
    }
}
