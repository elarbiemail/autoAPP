package com.elarbi.omniiptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.elarbi.omniiptv.data.Subtitles

/** Réglages des sous-titres en ligne (OpenSubtitles) : clé API, compte facultatif, langues, taille. */
object SubtitleUi {
    private fun field(a: Activity, hint: String, value: String, pass: Boolean = false) = EditText(a).apply {
        this.hint = hint
        setText(value)
        setTextColor(Color.WHITE)
        setHintTextColor(0x88FFFFFF.toInt())
        isSingleLine = true
        inputType = if (pass) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    }

    /** Saisie de la clé API (et du compte facultatif). [done] est appelé si une clé est enregistrée. */
    fun configure(a: Activity, done: () -> Unit = {}) {
        val pad = Ui.dp(a, 20)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        box.addView(TextView(a).apply {
            textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            text = "La recherche de sous-titres utilise OpenSubtitles.com, la plus grande base de sous-titres. " +
                "Il faut une clé API gratuite :\n" +
                "  1. créez un compte sur opensubtitles.com (sur votre téléphone) ;\n" +
                "  2. ouvrez la page « API Consumers » de votre profil et créez une application ;\n" +
                "  3. recopiez ici sa clé API.\n" +
                "Identifiant et mot de passe : facultatifs, ils augmentent le nombre de téléchargements par jour."
        })
        val key = field(a, "Clé API OpenSubtitles", Subtitles.apiKey)
        val user = field(a, "Identifiant OpenSubtitles (facultatif)", Subtitles.user)
        val pass = field(a, "Mot de passe (facultatif)", Subtitles.password, pass = true)
        val langs = field(a, "Langues (ex. fr,ar,en)", Subtitles.languages)
        listOf(key, user, pass, langs).forEach { box.addView(it) }
        AlertDialog.Builder(a).setTitle("Sous-titres en ligne").setView(box)
            .setPositiveButton("Enregistrer") { _, _ ->
                Subtitles.apiKey = key.text.toString()
                Subtitles.user = user.text.toString()
                Subtitles.password = pass.text.toString()
                langs.text.toString().replace(" ", "").lowercase().takeIf { Regex("^[a-z]{2,3}(,[a-z]{2,3})*$").matches(it) }?.let { Subtitles.languages = it }
                if (Subtitles.configured) done() else Ui.toast(a, "Sans clé API, seule la recherche en ligne est indisponible.")
            }
            .setNegativeButton("Annuler", null).show()
    }

    fun sizeMenu(a: Activity, done: () -> Unit) {
        val sizes = listOf(70, 85, 100, 125, 150, 180)
        AlertDialog.Builder(a).setTitle("Taille des sous-titres")
            .setSingleChoiceItems(sizes.map { "$it %" }.toTypedArray(), sizes.indexOf(Subtitles.sizePercent).coerceAtLeast(2)) { d, w ->
                Subtitles.sizePercent = sizes[w]; d.dismiss(); done()
            }.show()
    }
}
