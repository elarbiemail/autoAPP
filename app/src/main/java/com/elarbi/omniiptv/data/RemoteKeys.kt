package com.elarbi.omniiptv.data

import android.content.Context
import android.view.KeyEvent

/**
 * Touches de la télécommande : action de chaque touche dans le lecteur et à l'accueil.
 * Valeurs par défaut pensées pour les télécommandes de téléviseurs (touches de couleur, INFO, Guide…),
 * modifiables dans Réglages › Touches de la télécommande (la touche est reconnue en l'appuyant).
 */
object RemoteKeys {
    const val PLAYER = "p"
    const val HOME = "h"

    const val A_NONE = "none"
    const val A_DOCK = "dock"
    const val A_FAV = "fav"
    const val A_GUIDE = "guide"
    const val A_AUDIO = "audio"
    const val A_SUBS = "subs"
    const val A_INFO = "info"
    const val A_LIST = "list"
    const val A_LISTS = "lists"
    const val A_PREVIOUS = "previous"
    const val A_OPTIONS = "options"
    const val A_MULTI = "multi"
    const val A_STATS = "stats"
    const val A_APPS = "apps"
    const val A_HOME = "home"
    const val A_SEARCH = "search"
    const val A_SETTINGS = "settings"
    const val A_SLEEP = "sleep"
    const val A_ASPECT = "aspect"
    const val A_LIVE = "live"
    const val A_MOVIES = "movies"
    const val A_SERIES = "series"
    const val A_RESUME = "resume"
    const val A_INPUTS = "inputs"

    /** Actions proposées, par écran : (identifiant, libellé). */
    val playerActions = listOf(
        A_NONE to "Rien (comportement normal)",
        A_DOCK to "Barre de raccourcis (par-dessus l'image)",
        A_LIST to "Liste des chaînes",
        A_LISTS to "Mes listes et sources",
        A_FAV to "Favori ★ (ajouter / retirer)",
        A_GUIDE to "Guide TV",
        A_INFO to "Infos du programme",
        A_PREVIOUS to "Chaîne précédente",
        A_AUDIO to "Langue audio",
        A_SUBS to "Sous-titres",
        A_OPTIONS to "Options de lecture",
        A_ASPECT to "Format de l'image",
        A_MULTI to "Multi-écran",
        A_STATS to "Débit et statistiques",
        A_SLEEP to "Minuterie de mise en veille",
        A_SEARCH to "Rechercher",
        A_APPS to "Applications",
        A_HOME to "Accueil d'Omni",
        A_SETTINGS to "Réglages d'Omni"
    )
    val homeActions = listOf(
        A_NONE to "Rien (comportement normal)",
        A_RESUME to "Reprendre la dernière chaîne",
        A_LIVE to "Direct",
        A_GUIDE to "Guide TV",
        A_MOVIES to "Films",
        A_SERIES to "Séries",
        A_LISTS to "Mes listes",
        A_APPS to "Applications",
        A_MULTI to "Multi-écran",
        A_INPUTS to "Entrées du téléviseur (HDMI…)",
        A_SEARCH to "Rechercher",
        A_SETTINGS to "Réglages d'Omni"
    )

    /** Touches qui ont une action par défaut (les autres gardent leur rôle habituel). */
    private val playerDefaults = mapOf(
        KeyEvent.KEYCODE_PROG_RED to A_FAV,
        KeyEvent.KEYCODE_PROG_GREEN to A_GUIDE,
        KeyEvent.KEYCODE_PROG_YELLOW to A_AUDIO,
        KeyEvent.KEYCODE_PROG_BLUE to A_SUBS,
        KeyEvent.KEYCODE_INFO to A_INFO,
        KeyEvent.KEYCODE_GUIDE to A_GUIDE,
        KeyEvent.KEYCODE_TV_TELETEXT to A_GUIDE,
        KeyEvent.KEYCODE_CAPTIONS to A_SUBS,
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK to A_AUDIO,
        KeyEvent.KEYCODE_BOOKMARK to A_FAV,
        KeyEvent.KEYCODE_MEDIA_RECORD to A_PREVIOUS,
        KeyEvent.KEYCODE_TV_ZOOM_MODE to A_ASPECT,
        KeyEvent.KEYCODE_SEARCH to A_SEARCH
    )
    private val homeDefaults = mapOf(
        KeyEvent.KEYCODE_PROG_RED to A_LIVE,
        KeyEvent.KEYCODE_PROG_GREEN to A_GUIDE,
        KeyEvent.KEYCODE_PROG_YELLOW to A_MOVIES,
        KeyEvent.KEYCODE_PROG_BLUE to A_SERIES,
        KeyEvent.KEYCODE_GUIDE to A_GUIDE,
        KeyEvent.KEYCODE_TV_TELETEXT to A_GUIDE,
        KeyEvent.KEYCODE_MEDIA_RECORD to A_RESUME,
        KeyEvent.KEYCODE_BOOKMARK to A_LISTS
    )

    /** Touches jamais réaffectées : navigation, chiffres, volume, chaînes. */
    fun reserved(code: Int) = code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || code in listOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MENU,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_UNKNOWN
    )

    private val prefs get() = Repo.app.getSharedPreferences("remote_keys", Context.MODE_PRIVATE)

    /** Action de la touche dans cet écran, ou null pour son rôle habituel. */
    fun action(screen: String, code: Int): String? {
        if (reserved(code)) return null
        val v = try { prefs.getString("$screen$code", null) } catch (_: Exception) { null }
            ?: (if (screen == PLAYER) playerDefaults[code] else homeDefaults[code])
        return v?.takeIf { it != A_NONE }
    }

    fun set(screen: String, code: Int, action: String) {
        prefs.edit().putString("$screen$code", action).putBoolean("seen$code", true).apply()
    }

    fun reset() = prefs.edit().clear().apply()

    /** Touches déjà vues dans l'écran de réglage, pour les lister. */
    fun seen(): List<Int> = prefs.all.keys.filter { it.startsWith("seen") }.mapNotNull { it.removePrefix("seen").toIntOrNull() }.sorted()

    fun remember(code: Int) { if (!reserved(code)) prefs.edit().putBoolean("seen$code", true).apply() }

    fun label(screen: String, action: String?): String =
        (if (screen == PLAYER) playerActions else homeActions).firstOrNull { it.first == (action ?: A_NONE) }?.second ?: "Rien"

    /** Nom lisible d'une touche (« Touche rouge », « INFO »…). */
    fun keyName(code: Int): String = when (code) {
        KeyEvent.KEYCODE_PROG_RED -> "Touche rouge"
        KeyEvent.KEYCODE_PROG_GREEN -> "Touche verte"
        KeyEvent.KEYCODE_PROG_YELLOW -> "Touche jaune"
        KeyEvent.KEYCODE_PROG_BLUE -> "Touche bleue"
        KeyEvent.KEYCODE_INFO -> "INFO"
        KeyEvent.KEYCODE_GUIDE -> "Guide"
        KeyEvent.KEYCODE_TV_TELETEXT -> "Télétexte"
        KeyEvent.KEYCODE_MEDIA_RECORD -> "Enregistrement ●"
        KeyEvent.KEYCODE_CAPTIONS -> "Sous-titres"
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> "Audio"
        KeyEvent.KEYCODE_MENU -> "Menu ≡"
        KeyEvent.KEYCODE_BOOKMARK -> "Favori"
        KeyEvent.KEYCODE_SEARCH -> "Recherche"
        KeyEvent.KEYCODE_TV_ZOOM_MODE -> "Format"
        else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ')
    }
}
