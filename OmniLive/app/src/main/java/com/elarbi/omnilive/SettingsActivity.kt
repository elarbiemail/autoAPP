package com.elarbi.omnilive

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import android.widget.Toast
import com.elarbi.omnilive.databinding.ActivitySettingsBinding
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class SettingsActivity : AppCompatActivity() {
    private val scan = registerForActivityResult(ScanContract()) { r ->
        val text = r.contents ?: return@registerForActivityResult
        val name = Pairing.applyQr(this, text)
        if (name == null) Toast.makeText(this, "Ce QR code ne vient pas d'Omni Studio", Toast.LENGTH_LONG).show()
        else {
            // On reste sur l'écran : les champs montrent ce que le QR a rempli (adresse, mot de passe…).
            Toast.makeText(this, "Appairé avec $name — vérifiez puis « Enregistrer »", Toast.LENGTH_LONG).show()
            fill()
            setResult(RESULT_OK)
        }
    }

    private lateinit var b: ActivitySettingsBinding

    /** Remplit le formulaire avec les réglages enregistrés (après ouverture ou après un scan). */
    private fun fill() {
        val p = Prefs(this)
        b.pairStatus.text = if (p.pairedId.isNotEmpty()) "Appairé avec Omni Studio : ${p.pairedName}\nVidéo : ${p.streamUrl}" else
            "Avec l'app Mac Omni Studio : scannez son QR code (Réglages › Téléphone, QR de droite). Avec OBS : remplissez les champs ci-dessous."
        b.etHost.setText(p.host)
        b.etSrtPort.setText(p.srtPort.toString())
        b.etWsPort.setText(p.wsPort.toString())
        b.etPassword.setText(p.password)
        b.etCaching.setText(p.caching.toString())
        b.etUrl.setText(p.customUrl)
        b.rgNet.check(when (p.netMode) { 1 -> R.id.rbLocal; 2 -> R.id.rbNet; else -> R.id.rbAuto })
        b.tvRemote.text = if (p.remoteReady) "🌍 Accès par Internet disponible (reçu avec le QR)." else
            "Pour l'accès par Internet : sur le Mac, Paramètres › Téléphone › activez « Accès par Internet », puis rescannez le QR."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnHelp.setOnClickListener { startActivity(android.content.Intent(this, HelpActivity::class.java)) }
        b.btnAbout.setOnClickListener {
            startActivity(android.content.Intent(this, HelpActivity::class.java).putExtra("anchor", "apropos"))
        }
        val p = Prefs(this)
        b.btnScan.setOnClickListener {
            scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Scannez le QR code affiché par Omni Studio").setBeepEnabled(false).setOrientationLocked(false))
        }
        fill()
        b.btnSave.setOnClickListener {
            p.host = b.etHost.text.toString()
            p.srtPort = b.etSrtPort.text.toString().toIntOrNull() ?: 9000
            p.wsPort = b.etWsPort.text.toString().toIntOrNull() ?: 4455
            p.password = b.etPassword.text.toString()
            p.caching = b.etCaching.text.toString().toIntOrNull() ?: 300
            p.customUrl = b.etUrl.text.toString()
            p.netMode = when (b.rgNet.checkedRadioButtonId) { R.id.rbLocal -> 1; R.id.rbNet -> 2; else -> 0 }
            setResult(RESULT_OK)
            finish()
        }
    }
}
