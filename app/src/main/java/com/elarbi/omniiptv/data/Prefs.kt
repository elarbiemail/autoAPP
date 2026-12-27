package com.elarbi.omniiptv.data

import android.content.Context
import android.content.SharedPreferences
import com.elarbi.omniiptv.model.Channel

/** Réglages de l'application (démarrage, lecteur, contrôle parental, mises à jour). */
object Prefs {
    private val p: SharedPreferences get() = Repo.app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val adultRe = Regex("(adult|adulte|xxx|\\+18|18\\+|porn|erotic|érotique)", RegexOption.IGNORE_CASE)

    /** Vue d'ouverture : rows, list, grid, guide, multi. */
    var startView: String
        get() = p.getString("startView", "rows") ?: "rows"
        set(v) = p.edit().putString("startView", v).apply()

    /** Touche Accueil pendant une chaîne (Omni écran d'accueil) : barre superposée au lieu de quitter l'image. */
    var homeDock: Boolean
        get() = p.getBoolean("homeDock", true)
        set(v) = p.edit().putBoolean("homeDock", v).apply()
    /** Aperçu vidéo de la chaîne dans la vitrine de l'accueil. */
    /** Transparence des menus : « 100 » opaques, « 85 » translucides, « 65 » très translucides. */
    var glass: String
        get() = p.getString("glass", "85") ?: "85"
        set(v) = p.edit().putString("glass", v).apply()
    /** Habillage des menus posés sur l'image : round, wave, arc, glass, custom. */
    var skin: String
        get() = p.getString("skin", "round") ?: "round"
        set(v) = p.edit().putString("skin", v).apply()
    /** Fond de l'accueil d'Omni : une image générée (au hasard à chaque ouverture). */
    var homeWallpaper: Boolean
        get() = p.getBoolean("homeWallpaper", false)
        set(v) = p.edit().putBoolean("homeWallpaper", v).apply()
    /** Navigation par onglets en haut (comme les grands téléviseurs) plutôt que la barre latérale. */
    var navTabs: Boolean
        get() = p.getBoolean("navTabs", true)
        set(v) = p.edit().putBoolean("navTabs", v).apply()
    var heroPreview: Boolean
        get() = p.getBoolean("heroPreview", true)
        set(v) = p.edit().putBoolean("heroPreview", v).apply()
    var autoPlayLast: Boolean
        get() = p.getBoolean("autoPlayLast", false)
        set(v) = p.edit().putBoolean("autoPlayLast", v).apply()

    var refreshOnStart: Boolean
        get() = p.getBoolean("refreshOnStart", false)
        set(v) = p.edit().putBoolean("refreshOnStart", v).apply()

    /** Tampon : auto (selon la mémoire de l'appareil), low, normal, high, max. */
    var buffer: String
        get() = p.getString("buffer", "auto") ?: "auto"
        set(v) = p.edit().putString("buffer", v).apply()

    /** Décodage : auto (matériel + secours logiciel), hw (matériel seulement), sw (son décodé par FFmpeg en priorité). */
    var decoder: String
        get() = p.getString("decoder", "auto") ?: "auto"
        set(v) = p.edit().putString("decoder", v).apply()

    /** Résolution maximale (hauteur en pixels), 0 = sans limite. */
    var maxHeight: Int
        get() = p.getInt("maxHeight", 0)
        set(v) = p.edit().putInt("maxHeight", v).apply()

    /** Aperçu vidéo de la chaîne sélectionnée dans l'onglet Direct. */
    var livePreview: Boolean
        get() = p.getBoolean("livePreview", (Repo.app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
            .let { !it.isLowRamDevice && it.memoryClass >= 192 })
        set(v) = p.edit().putBoolean("livePreview", v).apply()

    /** Langue audio préférée (code ISO, vide = langue du téléviseur). */
    var audioLang: String
        get() = p.getString("audioLang", "") ?: ""
        set(v) = p.edit().putString("audioLang", v).apply()

    /** Langue audio choisie pour une chaîne (vide = langue préférée). */
    fun channelAudio(key: String): String = Repo.app.getSharedPreferences("audio", Context.MODE_PRIVATE).getString(key, "") ?: ""
    fun setChannelAudio(key: String, lang: String) =
        Repo.app.getSharedPreferences("audio", Context.MODE_PRIVATE).edit().putString(key, lang).apply()

    /** Sources exclues de « Toutes les sources » dans les onglets. */
    var hiddenSources: Set<String>
        get() = p.getStringSet("hiddenSources", emptySet())?.toSet() ?: emptySet()
        set(v) = p.edit().putStringSet("hiddenSources", v).apply()

    /** Source choisie dans chaque onglet (live, movies, series) ; vide = toutes. */
    fun tabSource(tab: String): String = p.getString("tabsrc_$tab", "") ?: ""
    fun setTabSource(tab: String, id: String) = p.edit().putString("tabsrc_$tab", id).apply()

    /** Sources chargées sans films ni séries (portails trop volumineux pour l'appareil). */
    var liveOnlySources: Set<String>
        get() = p.getStringSet("liveOnly", emptySet())?.toSet() ?: emptySet()
        set(v) = p.edit().putStringSet("liveOnly", v).apply()

    /** Démarrage en cours (effacé quand l'écran est affiché) : sert à détecter un démarrage qui a échoué. */
    var launching: Boolean
        get() = p.getBoolean("launching", false)
        set(v) { p.edit().putBoolean("launching", v).commit() }

    /** Dernière mise à jour des rangées de l'accueil du téléviseur. */
    var lastHomeSync: Long
        get() = p.getLong("lastHomeSync", 0L)
        set(v) = p.edit().putLong("lastHomeSync", v).apply()

    /** Dernière liste de favoris ouverte. */
    var favList: String
        get() = p.getString("favList", "fav") ?: "fav"
        set(v) = p.edit().putString("favList", v).apply()

    /** Mode tunnel (lecture vidéo confiée au téléviseur). */
    var tunneling: Boolean
        get() = p.getBoolean("tunneling", false)
        set(v) = p.edit().putBoolean("tunneling", v).apply()

    /** Actualisation automatique des listes : 0 = jamais (liste conservée), sinon tous les N jours. */
    var autoRefreshDays: Int
        get() = p.getInt("autoRefreshDays", 0)
        set(v) = p.edit().putInt("autoRefreshDays", v).apply()

    var autoReconnect: Boolean
        get() = p.getBoolean("autoReconnect", true)
        set(v) = p.edit().putBoolean("autoReconnect", v).apply()

    /** 0 adapter, 1 zoom, 2 étirer. */
    var aspect: Int
        get() = p.getInt("aspect", 0)
        set(v) = p.edit().putInt("aspect", v).apply()

    /** Interface : auto, tv, phone. */
    var uiMode: String
        get() = p.getString("uiMode", "auto") ?: "auto"
        set(v) = p.edit().putString("uiMode", v).apply()

    /** Sources affichées ensemble (vide = la source active seule). */
    var shownSources: Set<String>
        get() = p.getStringSet("shownSources", emptySet())?.toSet() ?: emptySet()
        set(v) { p.edit().putStringSet("shownSources", v).apply(); Repo.bump() }

    var themeBg: String
        get() = p.getString("themeBg", "night") ?: "night"
        set(v) = p.edit().putString("themeBg", v).apply()

    var themeAccent: String
        get() = p.getString("themeAccent", "orange") ?: "orange"
        set(v) = p.edit().putString("themeAccent", v).apply()

    /** Forme des cartes, boutons et lignes : « round » (coins arrondis), « pill » (capsule), « square » (angles droits). */
    var themeShape: String
        get() = p.getString("themeShape", "round") ?: "round"
        set(v) = p.edit().putString("themeShape", v).apply()

    /** Portail / source choisi dans la médiathèque (vide = sources affichées). */
    var browseSource: String
        get() = p.getString("browseSource", "") ?: ""
        set(v) = p.edit().putString("browseSource", v).apply()

    var showClock: Boolean
        get() = p.getBoolean("showClock", true)
        set(v) = p.edit().putBoolean("showClock", v).apply()

    // ---------- Contrôle parental ----------
    var pin: String
        get() = p.getString("pin", "") ?: ""
        set(v) = p.edit().putString("pin", v).apply()

    var hideAdult: Boolean
        get() = p.getBoolean("hideAdult", false)
        set(v) { p.edit().putBoolean("hideAdult", v).apply(); Repo.bump() }

    var lockedGroups: Set<String>
        get() = p.getStringSet("lockedGroups", emptySet())?.toSet() ?: emptySet()
        set(v) = p.edit().putStringSet("lockedGroups", v).apply()

    /** Déverrouillage valable jusqu'à la fermeture de l'application. */
    @Volatile
    var unlocked = false

    fun isAdultGroup(group: String) = adultRe.containsMatchIn(group)

    fun isLocked(ch: Channel): Boolean =
        pin.isNotBlank() && !unlocked && (ch.group in lockedGroups || isAdultGroup(ch.group))

    fun isHiddenAdult(ch: Channel): Boolean = hideAdult && isAdultGroup(ch.group)
}
