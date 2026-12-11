package com.elarbi.omnilive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Écran « Émettre » : caméra du téléphone ou écran de l'appareil (téléphone, TV Google TV / Android TV)
 * vers le Mac appairé (RTMP) ou en serveur SRT qu'un autre téléphone / le Mac vient lire.
 * Utilisable à la télécommande (boutons focalisables).
 */
class EmitActivity : AppCompatActivity() {
    private val prefs by lazy { Prefs(this) }
    private var source = EmitterService.SOURCE_BACK
    private var dest = 0          // 0 = Mac, 1 = serveur SRT, 2+ = service
    private val toMac get() = dest == 0
    private var mic = true
    private lateinit var status: TextView
    private val ui = Handler(Looper.getMainLooper())

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK && r.data != null) launchService(r.data)
        else status.text = "Capture d'écran refusée"
    }
    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { start() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Émettre"
        val isTv = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        if (isTv) source = EmitterService.SOURCE_SCREEN
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 40, 48, 40) }
        setContentView(ScrollView(this).apply { addView(box) })

        box.addView(Ui.label(this, "Que voulez-vous envoyer ?"))
        val sources = listOf(EmitterService.SOURCE_SCREEN to "Écran de cet appareil (TV ou téléphone)",
            EmitterService.SOURCE_BACK to "Caméra arrière", EmitterService.SOURCE_FRONT to "Caméra avant")
        box.addView(Ui.dropdown(this, "Source", sources.map { it.second }, sources.indexOfFirst { it.first == source }) {
            source = sources[it].first
        })
        box.addView(Ui.label(this, "Sur Android 14+, la fenêtre système permet de choisir « Une seule application » pour n'envoyer qu'elle.", true))

        val svc = ServicesActivity.services.filter { it.server.isNotEmpty() }
        val dests = listOf("Vers le Mac appairé (Omni Studio)", "Serveur SRT : un autre téléphone ou le Mac vient le lire") +
            svc.map { "Directement vers ${it.title}" }
        box.addView(Ui.dropdown(this, "Destination", dests, dest) { dest = it; refreshHint() })
        box.addView(Ui.button(this, "🌐 Se connecter aux services / clés…") { startActivity(Intent(this, ServicesActivity::class.java)) })
        box.addView(Ui.switch(this, "Envoyer le son du micro", mic) { mic = it })
        status = Ui.label(this, "")
        box.addView(Ui.buttonRow(this,
            Ui.button(this, "▶ Démarrer", tonal = false) { start() },
            Ui.button(this, "■ Arrêter") { stopService(Intent(this, EmitterService::class.java)) }))
        box.addView(status)
        refreshHint()
        ui.post(object : Runnable {
            override fun run() {
                if (EmitterService.running || EmitterService.status.isNotEmpty()) status.text = EmitterService.status + "\n" + hint()
                ui.postDelayed(this, 1000)
            }
        })
    }

    private fun service() = ServicesActivity.services.filter { it.server.isNotEmpty() }.getOrNull(dest - 2)

    private fun hint(): String = if (dest >= 2) {
        val s = service()
        if (s == null || ServicesActivity.keyPref(this, s.id).isEmpty()) "Récupérez d'abord la clé : « Se connecter aux services »."
        else "Envoi direct vers ${s.title}."
    } else if (toMac) {
        if (prefs.pairedId.isEmpty() && prefs.host.isEmpty()) "Appairez d'abord le Mac (Réglages › Scanner le QR)."
        else "Envoi vers rtmp://${prefs.host}:1935/${streamName()} — dans Omni Studio : source « Caméra du téléphone »."
    } else "Sur le récepteur, lire : srt://${SetsServer.localIp() ?: "IP-de-cet-appareil"}:9001"

    private fun refreshHint() { status.text = hint() }

    private fun streamName() = if (source == EmitterService.SOURCE_SCREEN) "tv" else "phone"

    private fun start() {
        val need = mutableListOf<String>()
        if (mic) need += Manifest.permission.RECORD_AUDIO
        if (source != EmitterService.SOURCE_SCREEN) need += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty() && !askedOnce) { askedOnce = true; perms.launch(missing.toTypedArray()); return }
        if (source == EmitterService.SOURCE_SCREEN) {
            val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection.launch(pm.createScreenCaptureIntent())
        } else launchService(null)
    }
    private var askedOnce = false

    private fun launchService(projectionData: Intent?) {
        val url = when {
            dest >= 2 -> service()?.let { s -> ServicesActivity.keyPref(this, s.id).takeIf { it.isNotEmpty() }?.let { "${s.server}/$it" } }
                ?: run { status.text = hint(); return }
            toMac -> "rtmp://${prefs.host}:1935/${streamName()}"
            else -> "srt://0.0.0.0:9001?mode=listener"
        }
        val i = Intent(this, EmitterService::class.java)
            .putExtra(EmitterService.EXTRA_SOURCE, source).putExtra(EmitterService.EXTRA_URL, url)
            .putExtra(EmitterService.EXTRA_MIC, mic).putExtra(EmitterService.EXTRA_BITRATE, 4_000_000)
        if (projectionData != null) i.putExtra(EmitterService.EXTRA_PROJECTION, projectionData)
        ContextCompat.startForegroundService(this, i)
        status.text = "Démarrage…"
    }
}
