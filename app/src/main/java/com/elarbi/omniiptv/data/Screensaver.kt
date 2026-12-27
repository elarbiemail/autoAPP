package com.elarbi.omniiptv.data

import android.content.Context
import android.provider.Settings

/** Écran de veille Omni : réglage système du téléviseur (avec retour à celui d'origine). */
object Screensaver {
    const val COMPONENT = "com.elarbi.omniiptv/com.elarbi.omniiptv.home.OmniDream"
    private const val KEY = "screensaver_components"

    fun isActive(ctx: Context): Boolean = try {
        Settings.Secure.getString(ctx.contentResolver, KEY).orEmpty().contains("com.elarbi.omniiptv/")
    } catch (_: Exception) { false }

    /** Choisit l'écran de veille d'Omni ; faux si le téléviseur ne l'autorise pas (réglage à faire à la main). */
    fun enable(ctx: Context): Boolean {
        if (!Launcher.canWriteSecure(ctx)) return false
        return try {
            val cr = ctx.contentResolver
            val old = Settings.Secure.getString(cr, KEY).orEmpty()
            val p = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
            if (!old.contains("com.elarbi.omniiptv/")) p.edit().putString("oldScreensaver", old).apply()
            Settings.Secure.putString(cr, KEY, COMPONENT)
            Settings.Secure.putInt(cr, "screensaver_enabled", 1)
            true
        } catch (e: Exception) { false }
    }

    /** Rend l'écran de veille d'origine du téléviseur. */
    fun disable(ctx: Context): Boolean {
        if (!Launcher.canWriteSecure(ctx)) return false
        return try {
            val p = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
            val old = p.getString("oldScreensaver", "").orEmpty()
            // Vide : le téléviseur reprend son écran de veille par défaut (Google TV : son mode Ambiance).
            Settings.Secure.putString(ctx.contentResolver, KEY, old.ifBlank { null })
            true
        } catch (e: Exception) { false }
    }
}
