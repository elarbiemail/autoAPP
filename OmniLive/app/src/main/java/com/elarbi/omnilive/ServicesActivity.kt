package com.elarbi.omnilive

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Services et applis :
 *  • applications de streaming installées sur l'appareil (ouvrir, lancer le LIVE TikTok…) ;
 *  • connexion aux services par navigateur intégré (session conservée) pour récupérer la clé de diffusion.
 */
class ServicesActivity : AppCompatActivity() {

    data class Service(val id: String, val title: String, val server: String, val dashboard: String, val keyRegex: String?)
    data class App(val pkg: String, val name: String, val role: String)

    companion object {
        val services = listOf(
            Service("youtube", "YouTube Live", "rtmp://a.rtmp.youtube.com/live2", "https://www.youtube.com/live_dashboard",
                "\\b[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{4}(-[a-z0-9]{4})?\\b"),
            Service("facebook", "Facebook Live", "rtmps://live-api-s.facebook.com:443/rtmp", "https://www.facebook.com/live/producer",
                "\\bFB-[0-9]+-[0-9]+-[A-Za-z0-9_-]+\\b"),
            Service("twitch", "Twitch", "rtmp://live.twitch.tv/app", "https://dashboard.twitch.tv/settings/stream", "\\blive_[0-9]+_[A-Za-z0-9]+\\b"),
            Service("kick", "Kick", "rtmps://fa723fc1b171.global-contribute.live-video.net/app", "https://kick.com/dashboard/settings/stream", "\\bsk_[A-Za-z0-9_]+\\b"),
            Service("tiktok", "TikTok LIVE Studio / LIVE Center (accès ordinateur requis)", "", "https://livecenter.tiktok.com/producer", null),
            Service("instagram", "Instagram Live", "", "https://www.instagram.com/", null),
        )
        val apps = listOf(
            App("com.zhiliaoapp.musically", "TikTok", "LIVE « Jeu mobile » (partage d'écran)"),
            App("com.ss.android.ugc.trill", "TikTok", "LIVE « Jeu mobile »"),
            App("com.zhiliaoapp.musically.go", "TikTok Lite", "LIVE"),
            App("com.google.android.youtube", "YouTube", "Direct depuis le téléphone"),
            App("com.google.android.apps.youtube.creator", "YouTube Studio", "Gestion des directs"),
            App("com.facebook.katana", "Facebook", "Vidéo en direct"),
            App("com.instagram.android", "Instagram", "En direct"),
            App("tv.twitch.android.app", "Twitch", "Diffusion"),
            App("com.kick.mobile", "Kick", "Diffusion"),
            App("com.streamlabs", "Streamlabs", "Diffusion mobile"),
            App("com.prism.live", "PRISM Live Studio", "Diffusion multiple"),
            App("com.wmspanel.larix_broadcaster", "Larix Broadcaster", "Émetteur RTMP / SRT"),
            App("com.vaultmicro.camerafi.live", "CameraFi Live", "Émetteur RTMP"),
            App("org.videolan.vlc", "VLC", "Lecteur de flux"),
            App("com.discord", "Discord", "Partage d'écran"),
        )

        fun keyPref(ctx: Context, service: String) = ctx.getSharedPreferences("services", Context.MODE_PRIVATE).getString("key_$service", "") ?: ""
        fun saveKey(ctx: Context, service: String, key: String) =
            ctx.getSharedPreferences("services", Context.MODE_PRIVATE).edit().putString("key_$service", key).apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Services et applis"
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 32, 40, 32) }
        setContentView(ScrollView(this).apply { addView(box) })

        box.addView(Ui.subTitle(this, "Applications de streaming sur cet appareil"))
        val installed = apps.filter { packageManager.getLaunchIntentForPackage(it.pkg) != null }
        if (installed.isEmpty()) box.addView(Ui.label(this, "Aucune application connue détectée.", true))
        installed.forEach { a ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, 8, 0, 8) }
            val icon = ImageView(this).apply { setImageDrawable(runCatching { packageManager.getApplicationIcon(a.pkg) }.getOrNull()) }
            row.addView(icon, LinearLayout.LayoutParams(96, 96))
            val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 0, 0, 0) }
            txt.addView(Ui.label(this, a.name)); txt.addView(Ui.label(this, a.role, true))
            row.addView(txt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Ui.button(this, "Ouvrir") { packageManager.getLaunchIntentForPackage(a.pkg)?.let { startActivity(it) } })
            box.addView(row)
        }
        box.addView(Ui.label(this, "Astuce TikTok : ouvrez TikTok › + › LIVE › Jeu mobile, puis revenez dans Omni Live.", true))

        box.addView(Ui.subTitle(this, "Se connecter aux services (navigateur intégré)"))
        services.forEach { s ->
            val k = keyPref(this, s.id)
            box.addView(Ui.label(this, s.title + if (k.isEmpty()) "" else "  ·  clé enregistrée ✓"))
            box.addView(Ui.buttonRow(this,
                Ui.button(this, "Navigateur du téléphone", tonal = false) { openExternal(s) },
                Ui.button(this, "Navigateur intégré") { openBrowser(s) },
                Ui.button(this, if (k.isEmpty()) "Pas de clé" else "Effacer") { saveKey(this, s.id, ""); recreate() }))
        }
        box.addView(Ui.label(this, "« Navigateur du téléphone » : connectez-vous dans votre navigateur habituel (Chrome…), copiez la clé de diffusion, puis revenez dans Omni Live : la clé copiée est détectée et proposée à l'enregistrement.\n« Navigateur intégré » : la session reste dans Omni Live ; « Détecter la clé » la lit sur la page. La clé sert à émettre directement depuis ce téléphone (📡 Émettre › Service).", true))
    }

    /** Service ouvert dans le navigateur du téléphone : au retour, on regarde le presse-papiers. */
    private var waitingFor: Service? = null

    private fun openExternal(s: Service) {
        waitingFor = s
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(s.dashboard))) }
            .onFailure { waitingFor = null; Toast.makeText(this, "Aucun navigateur trouvé", Toast.LENGTH_LONG).show() }
    }

    // Le presse-papiers n'est lisible que lorsque l'app a le focus (Android 10+) : d'où ce moment-là.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val s = waitingFor ?: return
        if (!hasFocus) return
        waitingFor = null
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        val key = s.keyRegex?.let { Regex(it).find(text)?.value }
            ?: text.takeIf { it.length in 8..300 && !it.contains(' ') && !it.startsWith("http") }
        if (key == null) {
            Toast.makeText(this, "De retour. Copiez la clé de diffusion sur la page du service pour l'enregistrer ici.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(s.title)
            .setMessage("Clé détectée dans le presse-papiers :\n${key.take(6)}…${key.takeLast(4)}\n\nL'enregistrer pour ce service ?")
            .setPositiveButton("Enregistrer") { _, _ -> saveKey(this, s.id, key); recreate() }
            .setNegativeButton("Non", null).show()
    }

    private fun openBrowser(s: Service) {
        startActivity(Intent(this, WebLoginActivity::class.java).putExtra("service", s.id))
    }

    override fun onResume() {
        super.onResume()
        if (waitingFor == null && resumedOnce) recreate() else resumedOnce = true   // rafraîchit « Clé ✓ » au retour
    }
    private var resumedOnce = false
}
