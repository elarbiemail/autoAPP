package com.elarbi.omniiptv.data

import android.content.Context
import android.util.Base64
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * Petit client ADB vers le téléviseur lui-même (débogage réseau, port 5555), pour régler ce que le menu
 * du fabricant ne montre pas (Accessibilité, application d'accueil). Le téléviseur demande une fois
 * « Autoriser le débogage ? » ; la clé est gardée pour les fois suivantes.
 */
object LocalAdb {
    private const val CNXN = 0x4e584e43
    private const val AUTH = 0x48545541
    private const val OPEN = 0x4e45504f
    private const val OKAY = 0x59414b4f
    private const val CLSE = 0x45534c43
    private const val WRTE = 0x45545257
    private const val VERSION = 0x01000000
    private const val MAXDATA = 4096

    /** Débogage fermé (aucune connexion possible). */
    class Closed : Exception("closed")
    /** Autorisation refusée sur le téléviseur. */
    class Refused : Exception("refused")

    private class Msg(val cmd: Int, val a0: Int, val a1: Int, val data: ByteArray)

    private class Conn(s: Socket) {
        private val inp = DataInputStream(s.getInputStream().buffered())
        private val out: OutputStream = s.getOutputStream()

        fun send(cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
            var sum = 0
            for (x in data) sum += (x.toInt() and 0xff)
            val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(sum).putInt(cmd.inv())
            b.put(data)
            out.write(b.array())
            out.flush()
        }

        fun read(): Msg {
            val h = ByteArray(24)
            inp.readFully(h)
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = b.int
            val a0 = b.int
            val a1 = b.int
            val len = b.int
            if (len < 0 || len > 1024 * 1024) throw java.io.IOException("message ADB invalide")
            val data = ByteArray(len)
            if (len > 0) inp.readFully(data)
            return Msg(cmd, a0, a1, data)
        }
    }

    // ---------------- Clé RSA (gardée dans l'application) ----------------
    private fun keys(ctx: Context): KeyPair {
        val dir = File(ctx.filesDir, "adb").apply { mkdirs() }
        val priv = File(dir, "key")
        val pub = File(dir, "key.pub")
        if (priv.exists() && pub.exists()) try {
            val kf = KeyFactory.getInstance("RSA")
            return KeyPair(kf.generatePublic(X509EncodedKeySpec(pub.readBytes())), kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes())))
        } catch (_: Exception) {}
        val g = KeyPairGenerator.getInstance("RSA")
        g.initialize(2048)
        val kp = g.genKeyPair()
        priv.writeBytes(kp.private.encoded)
        pub.writeBytes(kp.public.encoded)
        return kp
    }

    /** Remplissage PKCS#1 v1.5 + préfixe SHA-1 : ADB signe le jeton comme une empreinte SHA-1. */
    private val PADDING: ByteArray by lazy {
        val prefix = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)
        val p = ByteArray(256 - 20)
        p[0] = 0
        p[1] = 1
        for (i in 2 until p.size - prefix.size - 1) p[i] = 0xff.toByte()
        p[p.size - prefix.size - 1] = 0
        prefix.copyInto(p, p.size - prefix.size)
        p
    }

    private fun sign(kp: KeyPair, token: ByteArray): ByteArray {
        val c = Cipher.getInstance("RSA/ECB/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, kp.private)
        c.update(PADDING)
        return c.doFinal(token)
    }

    /** Clé publique au format attendu par Android (structure RSAPublicKey de mincrypt, en base64). */
    private fun adbPublicKey(pub: RSAPublicKey): ByteArray {
        val words = 64
        val r32 = BigInteger.ZERO.setBit(32)
        var n = pub.modulus
        var rr = BigInteger.ZERO.setBit(words * 32).modPow(BigInteger.valueOf(2), n)
        val n0inv = n.remainder(r32).modInverse(r32)
        val nw = IntArray(words)
        val rw = IntArray(words)
        for (i in 0 until words) {
            var res = rr.divideAndRemainder(r32)
            rr = res[0]; rw[i] = res[1].toInt()
            res = n.divideAndRemainder(r32)
            n = res[0]; nw[i] = res[1].toInt()
        }
        val b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(words)
        b.putInt(n0inv.negate().toInt())
        for (x in nw) b.putInt(x)
        for (x in rw) b.putInt(x)
        b.putInt(pub.publicExponent.toInt())
        val enc = Base64.encodeToString(b.array(), Base64.NO_WRAP)
        return "$enc omni-iptv@tv\u0000".toByteArray()
    }

    private fun localIps(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { ni ->
            ni.inetAddresses.toList().filter { it is Inet4Address && !it.isLoopbackAddress }.mapNotNull { it.hostAddress }
        }
    } catch (e: Exception) { emptyList() }

    private fun connect(): Socket {
        for (host in listOf("127.0.0.1") + localIps()) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(host, 5555), 2500)
                return s
            } catch (e: Exception) {
                try { s.close() } catch (_: Exception) {}
            }
        }
        throw Closed()
    }

    /**
     * Exécute des commandes shell sur le téléviseur et renvoie leurs sorties.
     * [onPrompt] : le téléviseur affiche sa demande d'autorisation (première fois).
     */
    fun run(ctx: Context, cmds: List<String>, onPrompt: () -> Unit): List<String> {
        val kp = keys(ctx)
        val s = connect()
        try {
            s.soTimeout = 15_000
            val c = Conn(s)
            c.send(CNXN, VERSION, MAXDATA, "host::\u0000".toByteArray())
            var sentSig = false
            var sentKey = false
            while (true) {
                val m = c.read()
                if (m.cmd == CNXN) break
                if (m.cmd != AUTH || m.a0 != 1) continue
                when {
                    !sentSig -> { sentSig = true; c.send(AUTH, 2, 0, sign(kp, m.data)) }
                    !sentKey -> {
                        sentKey = true
                        onPrompt()
                        s.soTimeout = 120_000
                        c.send(AUTH, 3, 0, adbPublicKey(kp.public as RSAPublicKey))
                    }
                    else -> throw Refused()
                }
            }
            s.soTimeout = 30_000
            val out = ArrayList<String>()
            var id = 0
            for (cmd in cmds) {
                id++
                c.send(OPEN, id, 0, "shell:$cmd\u0000".toByteArray())
                val sb = StringBuilder()
                while (true) {
                    val m = c.read()
                    if (m.a1 != id) continue
                    if (m.cmd == WRTE) { sb.append(String(m.data)); c.send(OKAY, id, m.a0) }
                    else if (m.cmd == CLSE) { c.send(CLSE, id, m.a0); break }
                }
                out += sb.toString().trim()
            }
            return out
        } catch (e: java.io.EOFException) {
            // Connexion coupée pendant l'autorisation : refus (ou débogage limité à l'USB).
            throw Refused()
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }
}
