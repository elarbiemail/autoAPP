package com.elarbi.omniiptv.data

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Mises à jour d'Omni IPTV sans boutique : fichier APK envoyé depuis le navigateur d'un téléphone
 * ou d'un ordinateur, téléchargé depuis un autre appareil du réseau qui partage Omni IPTV,
 * depuis un lien, une clé USB, ou la dernière version publiée en ligne.
 * Chaque fichier est vérifié avant l'installation : même application, même clé de signature,
 * numéro de version, variante (Google TV, téléphone, TV sans Google / Denvel).
 */
object Updates {
    const val MIME = "application/vnd.android.package-archive"
    const val LATEST = "https://github.com/elarbiemail/autoAPP/releases/latest/download/"

    enum class Status { NEWER, SAME, OLDER, OTHER_VARIANT }

    class Info(
        val file: File, val versionName: String, val versionCode: Long, val variant: String,
        val status: Status, val currentName: String
    ) {
        val summary: String
            get() = "Omni IPTV $versionName (${variantLabel(variant)}) — installée : $currentName"
    }

    data class Peer(val name: String, val host: String, val port: Int, val versionName: String, val versionCode: Long, val variant: String, val shares: Boolean)

    // ---------------- Version installée ----------------

    private fun code(p: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()

    fun currentName(ctx: Context): String = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
    fun currentCode(ctx: Context): Long = try { code(ctx.packageManager.getPackageInfo(ctx.packageName, 0)) } catch (e: Exception) { 0L }

    /** Variante d'après le suffixe du nom de version (« -telephone », « -sansGoogle »). */
    fun variantOf(versionName: String): String = when {
        versionName.endsWith("-sansGoogle", true) -> "sansgoogle"
        versionName.endsWith("-telephone", true) -> "telephone"
        else -> "googletv"
    }

    fun variant(ctx: Context) = variantOf(currentName(ctx))

    fun variantLabel(v: String) = when (v) {
        "sansgoogle" -> "TV sans Google / Denvel"
        "telephone" -> "téléphone"
        else -> "Google TV"
    }

    /** Nom du fichier publié pour cette variante. */
    fun apkName(v: String) = when (v) {
        "sansgoogle" -> "OmniIPTV-Denvel-Android7.apk"
        "telephone" -> "OmniIPTV-Telephone.apk"
        else -> "OmniIPTV-GoogleTV.apk"
    }

    /** Ce que change le passage à une autre variante. */
    fun variantWarning(from: String, to: String): String = when {
        from == to -> ""
        from == "sansgoogle" -> "Attention : cette variante n'a ni la touche Accueil d'Omni (lanceur) ni le clavier Omni ; " +
            "sur un téléviseur sans Google comme le Denvel, gardez la version « TV sans Google / Denvel »."
        to == "sansgoogle" -> "Attention : cette variante contient le service d'accessibilité et le clavier : " +
            "sur Google TV, Play Protect peut la bloquer. Gardez la version « Google TV »."
        to == "telephone" -> "Attention : cette variante impose l'interface téléphone."
        else -> "Cette variante est prévue pour un autre type d'appareil."
    }

    // ---------------- Vérification d'un fichier ----------------

    @Suppress("DEPRECATION")
    private fun signatures(p: PackageInfo?): Set<String> {
        if (p == null) return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            p.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        } else p.signatures
        return sigs.orEmpty().map { it.toCharsString() }.toSet()
    }

    /** Vérifie que le fichier est bien Omni IPTV, signé par la même clé ; lève une erreur lisible sinon. */
    fun inspect(ctx: Context, f: File): Info {
        if (!f.exists() || f.length() < 1000) throw IllegalArgumentException("Fichier vide ou incomplet.")
        val head = ByteArray(2)
        f.inputStream().use { it.read(head) }
        if (head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) throw IllegalArgumentException(
            "Ce fichier n'est pas une application Android (.apk). Si c'est une page web, utilisez un lien de téléchargement direct."
        )
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val p = try { pm.getPackageArchiveInfo(f.absolutePath, flags) } catch (e: Exception) { null }
            ?: throw IllegalArgumentException("Application illisible : fichier abîmé ou incomplet. Renvoyez-le.")
        if (p.packageName != ctx.packageName) throw IllegalArgumentException(
            "Ce fichier n'est pas Omni IPTV (application « ${p.packageName} »)."
        )
        val mine = signatures(try { pm.getPackageInfo(ctx.packageName, flags) } catch (e: Exception) { null })
        val theirs = signatures(p)
        if (mine.isNotEmpty() && theirs.isNotEmpty() && mine.intersect(theirs).isEmpty()) throw IllegalArgumentException(
            "Cette version est signée par une autre clé : Android refusera de l'installer par-dessus. " +
                "Il faudrait désinstaller Omni IPTV d'abord (faites une sauvegarde avant)."
        )
        val name = p.versionName ?: "?"
        val vc = code(p)
        val cur = currentCode(ctx)
        val v = variantOf(name)
        val status = when {
            vc < cur -> Status.OLDER
            v != variant(ctx) -> Status.OTHER_VARIANT
            vc == cur -> Status.SAME
            else -> Status.NEWER
        }
        return Info(f, name, vc, v, status, currentName(ctx))
    }

    // ---------------- Fichiers et téléchargements ----------------

    fun dir(ctx: Context): File = File(ctx.cacheDir, "update").apply { mkdirs() }

    /** Fichier de destination neuf (les envois précédents sont effacés). */
    fun newFile(ctx: Context): File {
        val d = dir(ctx)
        d.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 60_000) it.delete() }
        return File(d, "omni-update-${System.currentTimeMillis()}.apk")
    }

    /** Télécharge un APK (lien en ligne ou autre appareil du réseau) puis le vérifie. */
    fun download(ctx: Context, url: String): Info {
        val f = newFile(ctx)
        Loading.start("Mise à jour")
        try {
            Http.openTracked(url, "Téléchargement").use { input -> f.outputStream().use { input.copyTo(it, 65536) } }
        } catch (e: Exception) {
            f.delete()
            throw IllegalStateException("Téléchargement impossible : ${e.message}")
        } finally { Loading.finish() }
        return try { inspect(ctx, f) } catch (e: Exception) { f.delete(); throw e }
    }

    /** Copie un fichier choisi (clé USB, Téléchargements, sélecteur) puis le vérifie. */
    fun copy(ctx: Context, input: java.io.InputStream): Info {
        val f = newFile(ctx)
        input.use { i -> f.outputStream().use { i.copyTo(it, 65536) } }
        return try { inspect(ctx, f) } catch (e: Exception) { f.delete(); throw e }
    }

    /** Dernière version publiée en ligne pour cette variante : (nom, numéro, lien) ; null si l'information manque. */
    fun latest(ctx: Context): Triple<String, Long, String>? {
        val o = try { JSONObject(Http.get(LATEST + "version.json")) } catch (e: Exception) { return null }
        val vc = o.optLong("versionCode")
        if (vc <= 0) return null
        val base = o.optString("versionName").substringBefore('-')
        val v = variant(ctx)
        val name = base + when (v) { "sansgoogle" -> "-sansGoogle"; "telephone" -> "-telephone"; else -> "" }
        return Triple(name, vc, LATEST + apkName(v))
    }

    /** APK trouvés dans Téléchargements, à la racine du stockage et sur les clés USB. */
    @Suppress("DEPRECATION")
    fun findApks(ctx: Context): List<File> {
        val roots = ArrayList<File>()
        try { roots += android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS) } catch (_: Exception) {}
        try { roots += android.os.Environment.getExternalStorageDirectory() } catch (_: Exception) {}
        // Clés USB et cartes : /storage/XXXX-XXXX (et leur dossier Download).
        try {
            File("/storage").listFiles()?.filter { it.isDirectory && it.name != "self" && it.name != "emulated" }?.forEach {
                roots += it; roots += File(it, "Download")
            }
        } catch (_: Exception) {}
        return roots.flatMap { d ->
            try {
                d.listFiles()?.filter { f -> f.isFile && f.canRead() && f.name.endsWith(".apk", true) && f.length() > 1000 }.orEmpty()
            } catch (e: Exception) { emptyList() }
        }.distinctBy { it.absolutePath }
            .sortedWith(compareByDescending<File> { it.name.contains("omni", true) }.thenByDescending { it.lastModified() })
    }

    // ---------------- Autres appareils du réseau ----------------

    /** Appareils du réseau qui partagent Omni IPTV (écran « Réseau » ouvert), avec leur version. */
    fun peers(ctx: Context): List<Peer> = SourceTransfer.discover(ctx).map { t ->
        try {
            val c = URL("http://${t.host}:${t.port}/hello").openConnection() as HttpURLConnection
            c.connectTimeout = 3000; c.readTimeout = 3000
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            c.disconnect()
            Peer(t.name.removePrefix("Omni IPTV · "), t.host, t.port, o.optString("version"), o.optLong("versionCode"),
                o.optString("variant").ifBlank { variantOf(o.optString("version")) }, o.optBoolean("apk"))
        } catch (e: Exception) {
            Peer(t.name.removePrefix("Omni IPTV · "), t.host, t.port, "", 0, "", false)
        }
    }
}
