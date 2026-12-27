package com.elarbi.omniiptv.data

import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Fils d'actualités : flux RSS / Atom (sites d'information, podcasts, chaînes YouTube) lus dans Omni.
 * Les vidéos (YouTube ou fichiers joints) se regardent sans quitter Omni ; les articles s'affichent en résumé.
 */
object Feeds {
    data class Feed(val id: String, val title: String, val url: String)
    data class Item(
        val feed: String, val title: String, val link: String, val image: String,
        val video: String, val youtubeId: String, val summary: String, val date: Long
    )

    /** Suggestions (sites publics d'information) proposées à l'ajout. */
    val suggestions = listOf(
        Feed("s-f24", "France 24 (français)", "https://www.france24.com/fr/rss"),
        Feed("s-f24ar", "France 24 (arabe)", "https://www.france24.com/ar/rss"),
        Feed("s-bbcar", "BBC عربي", "https://feeds.bbci.co.uk/arabic/rss.xml"),
        Feed("s-hespress", "Hespress (français)", "https://fr.hespress.com/feed"),
        Feed("s-lemonde", "Le Monde — À la une", "https://www.lemonde.fr/rss/une.xml"),
        Feed("s-rfi", "RFI Afrique", "https://www.rfi.fr/fr/afrique/rss")
    )

    private val file get() = File(Repo.app.filesDir, "feeds.json")
    private val cacheFile get() = File(Repo.app.filesDir, "feeds-items.json")
    @Volatile private var items: List<Item> = emptyList()
    @Volatile private var fetchedAt = 0L

    fun list(): List<Feed> = try {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { Feed(it.optString("id"), it.optString("t"), it.optString("u")) }
    } catch (e: Exception) { emptyList() }

    private fun save(l: List<Feed>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("id", it.id).put("t", it.title).put("u", it.url)) }
        file.writeText(a.toString())
    }

    fun add(title: String, url: String) {
        val l = list()
        if (l.any { it.url == url }) return
        save(l + Feed("f" + System.currentTimeMillis(), title, url))
        fetchedAt = 0
    }

    fun remove(id: String) { save(list().filter { it.id != id }); items = items.filter { it.feed != id }; fetchedAt = 0 }

    /** Derniers éléments (en mémoire, sinon le cache du téléviseur). */
    fun cached(): List<Item> {
        if (items.isEmpty()) try { items = readCache() } catch (_: Exception) {}
        return items
    }

    fun stale() = System.currentTimeMillis() - fetchedAt > 30 * 60_000L

    /** Lit tous les fils (bloquant) ; 15 éléments au plus par fil, les plus récents d'abord. */
    fun refresh(): List<Item> {
        val all = ArrayList<Item>()
        for (f in list()) {
            try { all += parse(f) } catch (_: Exception) {}
        }
        val sorted = all.sortedByDescending { it.date }
        if (sorted.isNotEmpty() || list().isEmpty()) {
            items = sorted
            fetchedAt = System.currentTimeMillis()
            try { writeCache(sorted) } catch (_: Exception) {}
        }
        return items
    }

    fun feedTitle(id: String) = list().firstOrNull { it.id == id }?.title.orEmpty()

    // ---------------- Lecture RSS 2.0 / Atom ----------------
    private fun parse(f: Feed): List<Item> {
        val out = ArrayList<Item>()
        Http.open(f.url).use { input ->
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(input, null)
            var inItem = false
            var title = ""; var link = ""; var image = ""; var video = ""; var yt = ""; var summary = ""; var date = 0L
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT && out.size < 15) {
                val name = p.name?.lowercase()
                if (ev == XmlPullParser.START_TAG) {
                    when {
                        name == "item" || name == "entry" -> {
                            inItem = true; title = ""; link = ""; image = ""; video = ""; yt = ""; summary = ""; date = 0L
                        }
                        !inItem -> {}
                        name == "title" -> title = text(p)
                        name == "link" -> {
                            val href = p.getAttributeValue(null, "href")
                            link = if (!href.isNullOrBlank()) { if (link.isBlank() || p.getAttributeValue(null, "rel") == "alternate") href else link } else text(p)
                        }
                        name == "yt:videoid" -> yt = text(p)
                        name == "media:thumbnail" -> p.getAttributeValue(null, "url")?.let { if (image.isBlank()) image = it }
                        name == "media:content" || name == "enclosure" -> {
                            val u = p.getAttributeValue(null, "url").orEmpty()
                            val t = (p.getAttributeValue(null, "type") ?: p.getAttributeValue(null, "medium")).orEmpty()
                            when {
                                t.startsWith("image") || u.matches(Regex("(?i).*\\.(jpe?g|png|webp)(\\?.*)?$")) -> if (image.isBlank()) image = u
                                t.startsWith("video") || t.startsWith("audio") || u.matches(Regex("(?i).*\\.(mp4|m3u8|mp3|m4a)(\\?.*)?$")) -> if (video.isBlank()) video = u
                            }
                        }
                        name == "description" || name == "summary" || name == "content" || name == "media:description" ->
                            if (summary.isBlank()) summary = text(p)
                        name == "pubdate" || name == "published" || name == "updated" || name == "dc:date" ->
                            if (date == 0L) date = parseDate(text(p))
                    }
                } else if (ev == XmlPullParser.END_TAG && (name == "item" || name == "entry") && inItem) {
                    inItem = false
                    if (yt.isBlank()) yt = YouTube.videoId(link).orEmpty()
                    if (image.isBlank()) image = Regex("<img[^>]+src=[\"']([^\"']+)").find(summary)?.groupValues?.get(1).orEmpty()
                    if (image.isBlank() && yt.isNotBlank()) image = "https://i.ytimg.com/vi/$yt/hqdefault.jpg"
                    if (title.isNotBlank()) out += Item(f.id, clean(title), link, image, video, yt, clean(summary).take(600), date)
                }
                ev = p.next()
            }
        }
        return out
    }

    private fun text(p: XmlPullParser): String = try { p.nextText().trim() } catch (e: Exception) { "" }

    private fun clean(s: String) = android.text.Html.fromHtml(s, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
        .replace(Regex("\\s+"), " ").replace("\uFFFC", "").trim()

    private val formats = listOf("EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm Z", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ss'Z'")
    private fun parseDate(s: String): Long {
        for (f in formats) try { return SimpleDateFormat(f, Locale.ENGLISH).parse(s)?.time ?: continue } catch (_: Exception) {}
        return 0L
    }

    /** Chaîne YouTube (« @nom », adresse de la chaîne ou identifiant UC…) → adresse de son flux RSS. */
    fun youtubeFeed(input: String): Pair<String, String>? {
        val t = input.trim()
        Regex("UC[\\w-]{22}").find(t)?.let { return "YouTube" to "https://www.youtube.com/feeds/videos.xml?channel_id=${it.value}" }
        val page = when {
            t.startsWith("http") -> t
            t.startsWith("@") -> "https://www.youtube.com/$t"
            else -> "https://www.youtube.com/@$t"
        }
        val html = try { Http.get(page, mapOf("User-Agent" to "Mozilla/5.0", "Accept-Language" to "fr")) } catch (e: Exception) { return null }
        val id = Regex("\"(?:channelId|externalId)\":\"(UC[\\w-]{22})\"").find(html)?.groupValues?.get(1) ?: return null
        val name = Regex("<meta property=\"og:title\" content=\"([^\"]+)\"").find(html)?.groupValues?.get(1) ?: t
        return name to "https://www.youtube.com/feeds/videos.xml?channel_id=$id"
    }

    private fun writeCache(l: List<Item>) {
        val a = JSONArray()
        l.take(200).forEach { a.put(JSONObject().put("f", it.feed).put("t", it.title).put("l", it.link).put("i", it.image)
            .put("v", it.video).put("y", it.youtubeId).put("s", it.summary).put("d", it.date)) }
        cacheFile.writeText(a.toString())
    }

    private fun readCache(): List<Item> {
        val a = JSONArray(cacheFile.readText())
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Item(it.optString("f"), it.optString("t"), it.optString("l"), it.optString("i"), it.optString("v"), it.optString("y"), it.optString("s"), it.optLong("d"))
        }
    }
}
