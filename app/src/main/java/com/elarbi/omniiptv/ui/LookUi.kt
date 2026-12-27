package com.elarbi.omniiptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import com.elarbi.omniiptv.data.Http
import com.elarbi.omniiptv.data.Prefs
import com.elarbi.omniiptv.data.Screensaver
import com.elarbi.omniiptv.data.Wallpapers
import java.io.File

/** Apparence : fonds d'écran générés par IA, habillages des menus, écran de veille. */
object LookUi {
    private val main = Handler(Looper.getMainLooper())

    // ---------------- Fonds d'écran (IA) ----------------
    fun wallpapers(a: Activity, done: () -> Unit = {}) {
        val n = Wallpapers.list(a).size
        val opts = ArrayList<Pair<String, () -> Unit>>()
        for (t in Wallpapers.themes) opts += t.label to { generate(a, t.prompt, t.label, done) }
        opts += "✏ Ma description (en français ou en anglais)…" to {
            val e = EditText(a).apply { hint = "ex. : coucher de soleil sur Chefchaouen, style aquarelle" }
            AlertDialog.Builder(a).setTitle("Décrivez l'image voulue").setView(e)
                .setPositiveButton("Générer") { _, _ -> e.text.toString().trim().takeIf { it.length >= 3 }?.let { generate(a, it, "Votre description", done) } }
                .setNegativeButton("Annuler", null).show()
        }
        opts += (if (Prefs.homeWallpaper) "✓ Fond de l'accueil d'Omni : activé" else "🖼 Utiliser comme fond de l'accueil d'Omni") to {
            Prefs.homeWallpaper = !Prefs.homeWallpaper
            Ui.toast(a, if (Prefs.homeWallpaper) "Fond d'écran activé (une image au hasard à chaque ouverture)." else "Fond d'écran de l'accueil désactivé.")
            done()
        }
        if (n > 0) {
            opts += "👁 Voir les images (écran de veille)" to { a.startActivity(Intent(a, ScreensaverActivity::class.java)) }
            opts += "🗑 Supprimer les $n images" to { Wallpapers.deleteAll(a); Prefs.homeWallpaper = false; done() }
        }
        AlertDialog.Builder(a)
            .setTitle("🖼 Fonds d'écran générés par IA" + if (n > 0) "  ($n)" else "")
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Fermer", null).show()
    }

    /** Génère 4 images du thème, l'une après l'autre, avec suivi et annulation. */
    private fun generate(a: Activity, prompt: String, label: String, done: () -> Unit) {
        var cancelled = false
        val dlg = AlertDialog.Builder(a).setTitle("Génération : $label")
            .setMessage("Image 1 sur 4… (30 secondes à 1 minute par image)")
            .setCancelable(false)
            .setNegativeButton("Arrêter") { _, _ -> cancelled = true }
            .create()
        dlg.show()
        Thread {
            var ok = 0
            var err: String? = null
            for (i in 1..4) {
                if (cancelled) break
                main.post { if (dlg.isShowing) dlg.setMessage("Image $i sur 4… (30 secondes à 1 minute par image)\n$ok prête(s).") }
                try { Wallpapers.generate(a, prompt); ok++ } catch (e: Exception) { err = e.message }
            }
            main.post {
                try { dlg.dismiss() } catch (_: Exception) {}
                if (a.isFinishing) return@post
                AlertDialog.Builder(a).setTitle(if (ok > 0) "✓ $ok image(s) prête(s)" else "Génération impossible")
                    .setMessage(if (ok > 0) "Elles servent à l'écran de veille d'Omni" + (if (Prefs.homeWallpaper) " et au fond de l'accueil." else ".") +
                        "\n\nVous pouvez aussi en faire le fond de l'accueil d'Omni."
                    else "Le service d'images ne répond pas (${err ?: "connexion"}). Réessayez dans un moment.")
                    .apply {
                        if (ok > 0) setNeutralButton("Voir") { _, _ -> a.startActivity(Intent(a, ScreensaverActivity::class.java)) }
                        if (ok > 0 && !Prefs.homeWallpaper) setNegativeButton("Fond de l'accueil") { _, _ -> Prefs.homeWallpaper = true; done() }
                    }
                    .setPositiveButton("OK") { _, _ -> done() }.show()
            }
        }.start()
    }

    // ---------------- Habillages ----------------
    fun skins(a: Activity, done: () -> Unit) {
        val l = Skins.list
        AlertDialog.Builder(a).setTitle("Habillage des menus sur l'image")
            .setSingleChoiceItems(l.map { it.second }.toTypedArray(), l.indexOfFirst { it.first == Prefs.skin }.coerceAtLeast(0)) { d, w ->
                d.dismiss()
                val id = l[w].first
                if (id == "custom") customSkin(a, done) else { Prefs.skin = id; done() }
            }.setNegativeButton("Annuler", null).show()
    }

    /** Image PNG à transparence (adresse web) : le menu en prend la silhouette. */
    private fun customSkin(a: Activity, done: () -> Unit) {
        val e = EditText(a).apply { hint = "https://…/mon-habillage.png"; isSingleLine = true }
        AlertDialog.Builder(a).setTitle("Mon image PNG")
            .setMessage("Adresse d'une image PNG (ou GIF) à fond transparent : la barre et les menus prennent sa forme. " +
                "Format conseillé : large et peu haute (par exemple 1920 × 400).")
            .setView(e)
            .setPositiveButton("Télécharger") { _, _ ->
                val url = e.text.toString().trim()
                if (!url.startsWith("http")) { Ui.toast(a, "Adresse invalide."); return@setPositiveButton }
                Thread {
                    val ok = try {
                        val tmp = File(a.filesDir, "skin.part")
                        Http.open(url).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                        val bmp = android.graphics.BitmapFactory.decodeFile(tmp.path)
                        if (bmp == null) { tmp.delete(); false } else {
                            Skins.customFile(a).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                            tmp.delete(); true
                        }
                    } catch (_: Exception) { false }
                    main.post {
                        if (ok) { Prefs.skin = "custom"; Ui.toast(a, "Habillage installé.") } else Ui.toast(a, "Image illisible ou injoignable.")
                        done()
                    }
                }.start()
            }
            .setNegativeButton("Annuler", null).show()
    }

    // ---------------- Écran de veille ----------------
    fun screensaver(a: Activity, done: () -> Unit) {
        val active = Screensaver.isActive(a)
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "👁 Aperçu" to { a.startActivity(Intent(a, ScreensaverActivity::class.java)) }
        if (!active) opts += "🌙 Utiliser l'écran de veille d'Omni" to {
            if (Screensaver.enable(a)) Ui.toast(a, "Écran de veille d'Omni activé.")
            else {
                Ui.toast(a, "Choisissez « Omni IPTV » dans l'écran de veille du téléviseur.")
                try { a.startActivity(Intent(android.provider.Settings.ACTION_DREAM_SETTINGS)) } catch (_: Exception) { com.elarbi.omniiptv.data.Launcher.openSystemSettings(a) }
            }
            done()
        } else opts += "↩ Revenir à l'écran de veille d'origine" to {
            if (!Screensaver.disable(a)) try { a.startActivity(Intent(android.provider.Settings.ACTION_DREAM_SETTINGS)) } catch (_: Exception) {}
            done()
        }
        opts += "🖼 Images de l'écran de veille (IA)…" to { wallpapers(a, done) }
        AlertDialog.Builder(a)
            .setTitle("🌙 Écran de veille" + if (active) " — Omni (actif)" else " — images, heure et programmes des favoris")
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Fermer", null).show()
    }
}
