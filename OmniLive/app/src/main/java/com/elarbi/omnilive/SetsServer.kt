package com.elarbi.omnilive

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * Mini serveur HTTP (GET seulement) qui sert à OBS la page d'habillage,
 * l'état courant et les décors importés. OBS l'affiche dans une source navigateur.
 */
class SetsServer(private val ctx: Context, private val stateJson: () -> String) {

    @Volatile private var server: ServerSocket? = null
    val decorDir: File get() = File(ctx.filesDir, "decors").apply { mkdirs() }

    fun start() {
        if (server != null) return
        val ss = try { ServerSocket(PORT) } catch (e: Exception) { return }
        server = ss
        thread(name = "sets-http", isDaemon = true) {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { handle(s) }
            }
        }
    }

    fun stop() {
        server?.close()
        server = null
    }

    private fun handle(sock: Socket): Unit = sock.use { s ->
        handleIn(s)
    }

    private fun handleIn(s: Socket) {
        s.soTimeout = 5000
        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
        val line = reader.readLine() ?: return
        while (true) { val h = reader.readLine() ?: break; if (h.isEmpty()) break }
        val parts = line.split(" ")
        if (parts.size < 2 || parts[0] != "GET") return send(s.getOutputStream(), 405, "text/plain", "GET only".toByteArray())
        val path = URLDecoder.decode(parts[1].substringBefore('?'), "UTF-8")
        val out = s.getOutputStream()
        when {
            path == "/" || path == "/sets.html" ->
                send(out, 200, "text/html; charset=utf-8", ctx.assets.open("sets.html").use { it.readBytes() })
            path == "/state" ->
                send(out, 200, "application/json; charset=utf-8", stateJson().toByteArray())
            path.startsWith("/builtin/") -> {
                val name = path.removePrefix("/builtin/")
                val bytes = if (name.contains("/") || name.contains("..")) null
                else runCatching { ctx.assets.open("decors/$name").use { it.readBytes() } }.getOrNull()
                if (bytes == null) send(out, 404, "text/plain", "absent".toByteArray())
                else send(out, 200, mime(name), bytes, cache = true)
            }
            path.startsWith("/decor/") -> {
                val name = path.removePrefix("/decor/")
                val f = File(decorDir, name)
                if (name.contains("/") || name.contains("..") || !f.isFile) send(out, 404, "text/plain", "absent".toByteArray())
                else send(out, 200, mime(name), f.readBytes(), cache = true)
            }
            else -> send(out, 404, "text/plain", "absent".toByteArray())
        }
    }

    private fun mime(n: String) = when (n.substringAfterLast('.').lowercase()) {
        "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; else -> "image/jpeg"
    }

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray, cache: Boolean = false) {
        val status = when (code) { 200 -> "OK"; 404 -> "Not Found"; else -> "Error" }
        val head = "HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            (if (cache) "Cache-Control: max-age=3600\r\n" else "Cache-Control: no-store\r\n") +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray())
        out.write(body)
        out.flush()
    }

    companion object {
        const val PORT = 8765

        /** Adresse IPv4 du téléphone sur le réseau local (Wi-Fi de préférence). */
        fun localIp(): String? {
            val all = NetworkInterface.getNetworkInterfaces()?.toList() ?: return null
            val sorted = all.sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            for (ni in sorted) {
                if (!ni.isUp || ni.isLoopback) continue
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .firstOrNull { it.isSiteLocalAddress }?.let { return it.hostAddress }
            }
            return null
        }
    }
}
