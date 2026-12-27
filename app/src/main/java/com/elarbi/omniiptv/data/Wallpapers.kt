package com.elarbi.omniiptv.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.net.URLEncoder

/**
 * Fonds d'écran générés par IA (service public Pollinations, sans compte) : écran de veille d'Omni
 * et fond de l'accueil. Les images restent sur le téléviseur (40 au plus).
 */
object Wallpapers {
    data class Theme(val label: String, val prompt: String)

    val themes = listOf(
        Theme("🏔 Paysages du Maroc", "breathtaking cinematic landscape of Morocco, Atlas mountains, palm oasis and Sahara dunes at golden hour, ultra detailed, 8k photography"),
        Theme("🕌 Riads, médinas et zellige", "beautiful Moroccan riad courtyard with zellige mosaic, carved cedar wood, fountain and orange trees, soft morning light, ultra detailed"),
        Theme("🌊 Mer et plages", "turquoise sea and golden sandy beach at sunset, gentle waves, cinematic wide shot, ultra detailed"),
        Theme("🌲 Montagnes, forêts et lacs", "misty mountains, pine forest and a calm mirror lake at sunrise, cinematic, ultra detailed"),
        Theme("🌌 Espace et galaxies", "deep space nebula and spiral galaxies, vivid colors, stars, ultra detailed astrophotography"),
        Theme("✒ Calligraphie et arabesques", "elegant abstract arabic calligraphy strokes and arabesque patterns in gold on deep blue background, luxury art, no readable letters"),
        Theme("🌃 Villes la nuit", "city skyline at night with glowing lights and reflections on water, cinematic, ultra detailed"),
        Theme("🎨 Art abstrait", "abstract fluid art, smooth flowing gradients, elegant colors, high resolution"),
        Theme("🌸 Nature et fleurs", "field of wild flowers in soft spring light with bokeh, dreamy, ultra detailed photography")
    )

    private const val MAX = 40

    fun dir(ctx: Context) = File(ctx.filesDir, "wallpapers").apply { mkdirs() }

    fun list(ctx: Context): List<File> =
        (dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".jpg") } ?: emptyArray()).sortedByDescending { it.lastModified() }

    fun random(ctx: Context): File? = list(ctx).randomOrNull()

    /** Génère une image 1920×1080 ; [prompt] en français ou en anglais. Appel bloquant (30 s à 1 min 30). */
    fun generate(ctx: Context, prompt: String, seed: Int = (1..999_999).random()): File {
        val full = "$prompt, wide 16:9 television wallpaper, high quality, no text, no watermark, no logo"
        val q = URLEncoder.encode(full, "UTF-8").replace("+", "%20")
        val url = "https://image.pollinations.ai/prompt/$q?width=1920&height=1080&nologo=true&seed=$seed"
        val tmp = File(dir(ctx), "tmp-$seed.part")
        try {
            Http.open(url).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            // Vérification : c'est bien une image, de taille raisonnable.
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.path, o)
            if (o.outWidth < 320 || o.outHeight < 180) throw java.io.IOException("le service n'a pas renvoyé d'image")
            val out = File(dir(ctx), "ai-${System.currentTimeMillis()}-$seed.jpg")
            if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
            trim(ctx)
            return out
        } finally {
            tmp.delete()
        }
    }

    private fun trim(ctx: Context) {
        list(ctx).drop(MAX).forEach { it.delete() }
    }

    fun deleteAll(ctx: Context) = list(ctx).forEach { it.delete() }

    /** Image réduite pour l'écran (évite de charger 8 Mo par fond sur les téléviseurs à peu de mémoire). */
    fun load(f: File, maxW: Int = 1280): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= maxW) s *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 })
    } catch (e: Throwable) { null }
}
