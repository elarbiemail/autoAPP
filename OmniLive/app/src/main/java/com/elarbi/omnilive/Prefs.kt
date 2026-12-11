package com.elarbi.omnilive

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("omnilive", Context.MODE_PRIVATE)

    var host: String
        get() = sp.getString("host", "")!!.trim()
        set(v) = sp.edit().putString("host", v.trim()).apply()
    var srtPort: Int
        get() = sp.getInt("srtPort", 9000)
        set(v) = sp.edit().putInt("srtPort", v).apply()
    var wsPort: Int
        get() = sp.getInt("wsPort", 4455)
        set(v) = sp.edit().putInt("wsPort", v).apply()
    var password: String
        get() = sp.getString("password", "")!!
        set(v) = sp.edit().putString("password", v).apply()
    var caching: Int
        get() = sp.getInt("caching", 300)
        set(v) = sp.edit().putInt("caching", v.coerceIn(150, 2000)).apply()
    /** Accès par Internet (tunnels d'Omni Studio) : vidéo https://…, contrôle wss://… */
    var remoteVideo: String
        get() = sp.getString("remoteVideo", "")!!
        set(v) = sp.edit().putString("remoteVideo", v).apply()
    var remoteControl: String
        get() = sp.getString("remoteControl", "")!!
        set(v) = sp.edit().putString("remoteControl", v).apply()
    /** 0 = automatique, 1 = réseau local seulement, 2 = Internet seulement */
    var netMode: Int
        get() = sp.getInt("netMode", 0)
        set(v) = sp.edit().putInt("netMode", v).apply()
    /** Connexion actuelle par Internet (choisie automatiquement). */
    var viaInternet: Boolean
        get() = sp.getBoolean("viaInternet", false)
        set(v) = sp.edit().putBoolean("viaInternet", v).apply()
    val remoteReady: Boolean get() = remoteVideo.isNotEmpty() && remoteControl.isNotEmpty()

    var customUrl: String
        get() = sp.getString("customUrl", "")!!.trim()
        set(v) = sp.edit().putString("customUrl", v.trim()).apply()
    var fill: Boolean
        get() = sp.getBoolean("fill", false)
        set(v) = sp.edit().putBoolean("fill", v).apply()
    var bubbleSize: Int
        get() = sp.getInt("bubbleSize", 1)
        set(v) = sp.edit().putInt("bubbleSize", v).apply()
    var frontCamera: Boolean
        get() = sp.getBoolean("front", true)
        set(v) = sp.edit().putBoolean("front", v).apply()

    var remoteMode: Boolean
        get() = sp.getBoolean("remoteMode", false)
        set(v) = sp.edit().putBoolean("remoteMode", v).apply()
    /** Cible du mode contrôle : false = fenêtre capturée (jeu), true = écran entier du Mac. */
    var controlScreen: Boolean
        get() = sp.getBoolean("controlScreen", false)
        set(v) = sp.edit().putBoolean("controlScreen", v).apply()
    /** Onglet Scènes : n'afficher que les favorites. */
    var onlyFavScenes: Boolean
        get() = sp.getBoolean("onlyFavScenes", true)
        set(v) = sp.edit().putBoolean("onlyFavScenes", v).apply()
    var lastTab: Int
        get() = sp.getInt("lastTab", 0)
        set(v) = sp.edit().putInt("lastTab", v).apply()

    var pairedId: String
        get() = sp.getString("pairedId", "")!!
        set(v) = sp.edit().putString("pairedId", v).apply()
    var pairedName: String
        get() = sp.getString("pairedName", "")!!
        set(v) = sp.edit().putString("pairedName", v).apply()

    /** Omni Studio : flux du jeu servi par le serveur local du Mac (RTSP, port 8554, chemin « jeu »). */
    var rtspPort: Int
        get() = sp.getInt("rtspPort", 8554)
        set(v) = sp.edit().putInt("rtspPort", v).apply()
    var rtspPath: String
        get() = sp.getString("rtspPath", "jeu")!!
        set(v) = sp.edit().putString("rtspPath", v).apply()

    /** Appairé avec Omni Studio (QR ou Bonjour) plutôt qu'avec OBS Studio. */
    val omniStudio: Boolean get() = pairedId.isNotEmpty()

    val streamUrl: String
        get() = customUrl.ifEmpty {
            if (omniStudio && viaInternet && remoteVideo.isNotEmpty()) "${remoteVideo.trimEnd('/')}/omni/jeu/index.m3u8"
            else if (omniStudio) "rtsp://$host:$rtspPort/$rtspPath" else "srt://$host:$srtPort"
        }

    val configured: Boolean get() = host.isNotEmpty() || customUrl.isNotEmpty()
}
