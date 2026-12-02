package com.elarbi.omniiptv.ime

import android.content.Context

/** Une touche du Clavier Omni : texte affiché, texte tapé, largeur (en colonnes) et rôle. */
class Key(val label: String, val out: String = label, val w: Float = 1f, val code: Int = 0) {
    val special get() = code != 0
    /** Touches répétées quand on maintient OK (ou le doigt). */
    val repeat get() = code == DEL || code == LEFT || code == RIGHT

    companion object {
        const val SHIFT = 1
        const val DEL = 2
        const val ENTER = 3
        const val SPACE = 4
        const val LANG = 5
        const val SYM = 6
        const val LEFT = 7
        const val RIGHT = 8
        const val ABC = 9
    }
}

/** Dispositions : 12 colonnes, 5 rangées (chiffres, 3 rangées de lettres, rangée du bas). */
object Layouts {
    val NAMES = linkedMapOf("ar" to "العربية", "fr" to "Français", "en" to "English")
    val SHORT = mapOf("ar" to "AR", "fr" to "FR", "en" to "EN")

    private fun keys(s: String) = s.split(' ').filter { it.isNotEmpty() }.map { Key(it) }

    private val digits = keys("1 2 3 4 5 6 7 8 9 0") + Key("⌫", "", 2f, Key.DEL)

    private fun letters(lang: String): List<List<Key>> = when (lang) {
        "ar" -> listOf(
            keys("ض ص ث ق ف غ ع ه خ ح ج د"),
            keys("ش س ي ب ل ا ت ن م ك ط ذ"),
            keys("ئ ء ؤ ر ى ة و ز ظ أ إ آ")
        )
        "en" -> listOf(
            keys("q w e r t y u i o p - _"),
            keys("a s d f g h j k l ' : /"),
            listOf(Key("⇧", "", 2f, Key.SHIFT)) + keys("z x c v b n m , . ?")
        )
        else -> listOf(
            keys("a z e r t y u i o p é è"),
            keys("q s d f g h j k l m à ç"),
            listOf(Key("⇧", "", 2f, Key.SHIFT)) + keys("w x c v b n ' , . -")
        )
    }

    private val symbols = listOf(
        keys("! @ # $ % & * ( ) = + /"),
        keys(": ; \" ' ? , . _ - [ ] \\"),
        listOf(Key("◀", "", 1f, Key.LEFT), Key("▶", "", 1f, Key.RIGHT)) + keys("~ ` ^ { } < > | € £")
    )

    fun build(lang: String, sym: Boolean, enter: String): List<List<Key>> {
        val lk = Key("🌐 " + (SHORT[lang] ?: lang.uppercase()), "", 1.5f, Key.LANG)
        val ok = Key(enter, "", if (sym) 3f else 2f, Key.ENTER)
        val bottom = if (sym) listOf(
            lk, Key("ABC", "", 1.5f, Key.ABC), Key(".com", ".com", 1.5f), Key("espace", " ", 3f, Key.SPACE),
            Key("www.", "www.", 1.5f), ok
        ) else if (lang == "ar") listOf(
            lk, Key("?123", "", 1.5f, Key.SYM), Key("،"), Key(NAMES[lang] ?: "", " ", 4f, Key.SPACE), Key("؟"), Key("."), ok
        ) else listOf(
            lk, Key("?123", "", 1.5f, Key.SYM), Key("@"), Key(NAMES[lang] ?: "", " ", 4f, Key.SPACE), Key("/"), Key(":"), ok
        )
        return listOf(digits) + (if (sym) symbols else letters(lang)) + listOf(bottom)
    }
}

/** Réglages du clavier (indépendants de la langue de l'interface). */
object KPrefs {
    private fun p(c: Context) = c.getSharedPreferences("keyboard", Context.MODE_PRIVATE)

    /** Langues proposées par la touche 🌐, dans l'ordre. */
    fun langs(c: Context): List<String> {
        val v = (p(c).getString("langs", "fr,ar,en") ?: "").split(',').filter { it in Layouts.NAMES }
        return v.ifEmpty { listOf("fr") }
    }
    fun setLangs(c: Context, l: List<String>) = p(c).edit().putString("langs", l.joinToString(",")).apply()

    fun lang(c: Context): String = p(c).getString("lang", null)?.takeIf { it in langs(c) } ?: langs(c).first()
    fun setLang(c: Context, l: String) {
        p(c).edit().putString("lang", l).apply()
        if (l != "ar") p(c).edit().putString("latin", l).apply()
    }

    /** Dernière langue latine utilisée (adresses, e-mails, mots de passe). */
    fun lastLatin(c: Context): String = p(c).getString("latin", null)?.takeIf { it != "ar" }
        ?: langs(c).firstOrNull { it != "ar" } ?: "fr"

    fun latinForUrls(c: Context) = p(c).getBoolean("latinUrls", true)
    fun setLatinForUrls(c: Context, on: Boolean) = p(c).edit().putBoolean("latinUrls", on).apply()
}
