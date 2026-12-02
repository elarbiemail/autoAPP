package com.elarbi.omniiptv.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Journal des lectures : pour chaque séance (chaîne regardée), durée, arrêts (rechargements),
 * temps perdu, relances automatiques et dernière erreur. Sert au diagnostic des coupures.
 */
object PlaybackLog {
    class Session(
        val time: Long, val name: String, val sourceId: String, val watchedMs: Long,
        val stalls: Int, val stallMs: Long, val reconnects: Int, val speedBps: Long, val error: String, val vod: Boolean
    ) {
        fun toJson(): JSONObject = JSONObject().put("t", time).put("n", name).put("s", sourceId).put("w", watchedMs)
            .put("st", stalls).put("sm", stallMs).put("r", reconnects).put("b", speedBps).put("e", error).put("v", vod)

        companion object {
            fun from(o: JSONObject) = Session(
                o.optLong("t"), o.optString("n"), o.optString("s"), o.optLong("w"), o.optInt("st"), o.optLong("sm"),
                o.optInt("r"), o.optLong("b"), o.optString("e"), o.optBoolean("v")
            )
        }
    }

    class Stat(val sourceId: String, val sessions: Int, val watchedMs: Long, val stalls: Int, val stallMs: Long, val reconnects: Int)

    private fun file() = File(Repo.app.filesDir, "playback_log.json")

    @Synchronized
    fun load(): List<Session> = try {
        val f = file()
        if (!f.exists()) emptyList() else JSONArray(f.readText()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Session::from) } }
    } catch (e: Exception) { emptyList() }

    @Synchronized
    fun add(s: Session) {
        // Zappings très courts sans incident : pas d'intérêt pour le diagnostic.
        if (s.watchedMs < 15_000L && s.stalls == 0 && s.reconnects == 0 && s.error.isBlank()) return
        val list = (load() + s).takeLast(200)
        try { file().writeText(JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()) } catch (_: Exception) {}
    }

    @Synchronized
    fun clear() { file().delete() }

    /** Bilan des 7 derniers jours pour une source (null si rien). */
    fun stats(sourceId: String): Stat? {
        val since = System.currentTimeMillis() - 7 * 86_400_000L
        val l = load().filter { it.sourceId == sourceId && it.time >= since && !it.vod }
        if (l.isEmpty()) return null
        return Stat(sourceId, l.size, l.sumOf { it.watchedMs }, l.sumOf { it.stalls }, l.sumOf { it.stallMs }, l.sumOf { it.reconnects })
    }
}
