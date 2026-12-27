package com.elarbi.omniiptv.home

import android.service.dreams.DreamService
import com.elarbi.omniiptv.ui.ScreensaverView

/** Écran de veille Omni IPTV (choisi dans Réglages › Affichage, ou dans les paramètres du téléviseur). */
class OmniDream : DreamService() {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        setContentView(ScreensaverView(this))
    }
}
