package com.elarbi.omniiptv.ui

import android.app.Activity
import android.graphics.Color
import com.elarbi.omniiptv.R
import com.elarbi.omniiptv.data.Prefs

/** Gestionnaire de thèmes : couleur de fond et couleur d'accent, appliquées à tous les écrans. */
object ThemeManager {
    data class Bg(val id: String, val label: String, val style: Int, val bg: Int, val brand: Int)
    data class Accent(val id: String, val label: String, val style: Int, val color: Int)

    val backgrounds = listOf(
        Bg("night", "Nuit bleue", R.style.Bg_Night, Color.parseColor("#0B1320"), Color.parseColor("#123A5A")),
        Bg("black", "Noir profond (OLED)", R.style.Bg_Black, Color.parseColor("#000000"), Color.parseColor("#161616")),
        Bg("slate", "Ardoise", R.style.Bg_Slate, Color.parseColor("#1C1F24"), Color.parseColor("#2E3440")),
        Bg("ocean", "Océan", R.style.Bg_Ocean, Color.parseColor("#04232B"), Color.parseColor("#0B4F5C")),
        Bg("forest", "Forêt", R.style.Bg_Forest, Color.parseColor("#0E1D14"), Color.parseColor("#1E4D2B")),
        Bg("plum", "Prune", R.style.Bg_Plum, Color.parseColor("#1A0F24"), Color.parseColor("#3D1F5C")),
        Bg("desert", "Désert", R.style.Bg_Desert, Color.parseColor("#1F1710"), Color.parseColor("#5A3D1E"))
    )

    val accents = listOf(
        Accent("orange", "Orange", R.style.Accent_Orange, Color.parseColor("#FF9F1C")),
        Accent("sky", "Bleu ciel", R.style.Accent_Sky, Color.parseColor("#4FC3F7")),
        Accent("green", "Vert", R.style.Accent_Green, Color.parseColor("#66BB6A")),
        Accent("pink", "Rose", R.style.Accent_Pink, Color.parseColor("#F06292")),
        Accent("yellow", "Jaune", R.style.Accent_Yellow, Color.parseColor("#FFD54F")),
        Accent("red", "Rouge", R.style.Accent_Red, Color.parseColor("#EF5350")),
        Accent("violet", "Violet", R.style.Accent_Violet, Color.parseColor("#B388FF")),
        Accent("cyan", "Cyan", R.style.Accent_Cyan, Color.parseColor("#26C6DA"))
    )

    /** Thèmes prêts à l'emploi (fond + accent). */
    val presets = listOf(
        Triple("Classique", "night", "orange"),
        Triple("Cinéma", "black", "red"),
        Triple("Lagon", "ocean", "cyan"),
        Triple("Nature", "forest", "green"),
        Triple("Néon", "plum", "pink"),
        Triple("Sobre", "slate", "sky"),
        Triple("Sahara", "desert", "yellow")
    )

    data class Shape(val id: String, val label: String, val style: Int, val btnDp: Int, val cardDp: Int)

    val shapes = listOf(
        Shape("round", "Coins arrondis", R.style.Shape_Round, 12, 14),
        Shape("pill", "Capsule (bords tout ronds)", R.style.Shape_Pill, 100, 22),
        Shape("square", "Angles droits", R.style.Shape_Square, 2, 2)
    )

    /** Rayon des cartes (affiches, vignettes) dessinées dans le code. */
    fun cardRadius(ctx: android.content.Context): Float = Ui.dp(ctx, shape().cardDp).toFloat()

    /** Arrondit une vue (image comprise) selon la forme choisie. */
    fun round(v: android.view.View, radius: Float) {
        v.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, o: android.graphics.Outline) {
                o.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        v.clipToOutline = true
    }

    /** Opacité des menus posés sur l'image (bande des chaînes, bandeau, barre, fenêtres) : 0..255. */
    fun glassAlpha(): Int = when (Prefs.glass) { "100" -> 255; "65" -> 166; else -> 217 }

    /** Rend le fond d'un menu translucide selon le réglage (le contenu reste net). */
    fun glass(v: android.view.View?) {
        val b = v?.background?.mutate() ?: return
        b.alpha = glassAlpha()
    }

    val glassLevels = listOf("100" to "Opaques", "85" to "Translucides", "65" to "Très translucides")

    fun shape(): Shape = shapes.firstOrNull { it.id == Prefs.themeShape } ?: shapes[0]

    /** Rayon des boutons et puces dessinés dans le code. */
    fun btnRadius(ctx: android.content.Context): Float = Ui.dp(ctx, shape().btnDp).toFloat()

    fun bg(): Bg = backgrounds.firstOrNull { it.id == Prefs.themeBg } ?: backgrounds[0]
    fun accentDef(): Accent = accents.firstOrNull { it.id == Prefs.themeAccent } ?: accents[0]

    val accent: Int get() = accentDef().color
    val brand: Int get() = bg().brand
    val background: Int get() = bg().bg

    /** À appeler avant l'affichage de chaque écran (fait automatiquement par l'application). */
    fun apply(a: Activity) {
        a.theme.applyStyle(bg().style, true)
        a.theme.applyStyle(accentDef().style, true)
        a.theme.applyStyle(shape().style, true)
        a.theme.applyStyle(when (Prefs.glass) { "100" -> R.style.Glass_Opaque; "65" -> R.style.Glass_G65; else -> R.style.Glass_G85 }, true)
        when (Prefs.skin) {
            "wave" -> a.theme.applyStyle(R.style.Skin_Wave, true)
            "arc" -> a.theme.applyStyle(R.style.Skin_Arc, true)
            "glass" -> a.theme.applyStyle(R.style.Skin_Glass, true)
        }
        a.window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(background))
    }
}
