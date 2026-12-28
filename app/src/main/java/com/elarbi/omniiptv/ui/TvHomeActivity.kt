package com.elarbi.omniiptv.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.elarbi.omniiptv.R
import com.elarbi.omniiptv.data.Edits
import com.elarbi.omniiptv.data.EpgNorm
import com.elarbi.omniiptv.data.FavLists
import com.elarbi.omniiptv.data.Feeds
import com.elarbi.omniiptv.data.Launcher
import com.elarbi.omniiptv.data.Library
import com.elarbi.omniiptv.data.Prefs
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.data.StreamResolver
import com.elarbi.omniiptv.data.TunerSource
import com.elarbi.omniiptv.home.HomeSyncWorker
import com.elarbi.omniiptv.model.Channel
import com.elarbi.omniiptv.model.Source
import com.elarbi.omniiptv.model.SourceType
import com.elarbi.omniiptv.model.isSeries
import com.elarbi.omniiptv.model.isMovie
import com.elarbi.omniiptv.player.PlayerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Interface principale pour téléviseur, sur le modèle des applications IPTV professionnelles :
 * barre de navigation latérale qui se déploie au focus, onglets de sources en haut,
 * Direct en trois colonnes (catégories, chaînes, aperçu + guide), Films et Séries en affiches,
 * listes de favoris multiples, gestionnaire de listes et gestion des sources.
 */
open class TvHomeActivity : FragmentActivity() {
    /** Vrai pour l'écran d'accueil du téléviseur (HomeLauncherActivity). */
    protected open val isHome: Boolean get() = false

    private enum class Sec(val icon: String, val label: String, val opens: Boolean = false) {
        SEARCH("🔍", "Rechercher", true),
        HOME("🏠", "Accueil"),
        LIVE("📺", "Direct"),
        GUIDE("📅", "Guide TV", true),
        MOVIES("🎬", "Films"),
        SERIES("🎞", "Séries"),
        FAV("★", "Mes listes"),
        APPS("📱", "Applications"),
        LISTS("🗂", "Gestion des listes"),
        SOURCES("🔌", "Sources"),
        SETTINGS("⚙", "Réglages", true)
    }

    private data class Cat(val label: String, val sid: String? = null, val group: String? = null, val special: String? = null)

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var rail: LinearLayout
    private val railItems = LinkedHashMap<Sec, TextView>()
    private lateinit var titleView: TextView
    private lateinit var chipsBox: LinearLayout
    private lateinit var clock: TextView
    private lateinit var status: TextView
    private lateinit var content: FrameLayout
    private var sec = Sec.HOME
    /** Navigation par onglets en haut (Réglages › Affichage) ; sinon barre latérale. */
    private val tabsMode = Prefs.navTabs
    private var tabClock: TextView? = null

    /** Libellé d'onglet : icône seule pour Rechercher et Réglages, « Pour vous » pour l'accueil. */
    private fun tabText(s: Sec) = when (s) {
        Sec.SEARCH, Sec.SETTINGS -> s.icon
        Sec.HOME -> "Pour vous"
        else -> s.label
    }
    private var railExpanded = false
    private var builtVersion = -1
    private var lastBack = 0L
    /** Listes préparées par source (calculées en arrière-plan, jamais sur le fil de l'écran). */
    private val viewCache = java.util.concurrent.ConcurrentHashMap<String, List<Channel>>()
    private val fullCache = java.util.concurrent.ConcurrentHashMap<String, List<Channel>>()
    /** Liste de Repo d'où vient chaque entrée de viewCache (pour savoir si une actualisation l'a remplacée). */
    private val viewOrigin = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private var loadingSec: Sec? = null
    private var safeMode = false

    // Direct
    private var liveShown: List<Channel> = emptyList()
    private var preview: ExoPlayer? = null
    private var previewView: PlayerView? = null
    private var previewKey = ""
    private var pendingPreview: Channel? = null
    private val previewRun = Runnable { startPreview() }
    private var digits = ""
    private val zapRun = Runnable { zapToNumber() }
    private var liveList: android.widget.AbsListView? = null

    // Gestion des listes : sélection mémorisée
    private var mgrSource: String? = null
    private var mgrGroup: String? = null
    /** Catégorie en cours de déplacement aux flèches : (section, nom). */
    private var movingGroup: Pair<String, String>? = null
    /** Après « Placer en tête / en fin » : le curseur reste à cette place. */
    private var keepGroupIndex: Int? = null
    private var mgrVisible: List<Pair<String, String>> = emptyList()
    private var mgrGrpList: ListView? = null
    private var swallowOkUp = false

    private val tunerPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> AppActions.loadTuner(this) { invalidate() } }

    // ======================================================================
    // Cadre : barre latérale, barre du haut, contenu
    // ======================================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(ThemeManager.background)
        }
        // Fond d'écran généré par IA (Réglages › Thème) : une image au hasard, voilée pour garder le texte lisible.
        if (Prefs.homeWallpaper) com.elarbi.omniiptv.data.Wallpapers.random(this)?.let { f ->
            com.elarbi.omniiptv.data.Wallpapers.load(f)?.let { bmp ->
                val veil = (ThemeManager.background and 0x00FFFFFF) or 0xB8000000.toInt()
                root.background = android.graphics.drawable.LayerDrawable(arrayOf(
                    android.graphics.drawable.BitmapDrawable(resources, bmp).apply { gravity = Gravity.FILL },
                    android.graphics.drawable.ColorDrawable(veil)
                ))
            }
        }
        rail = LinearLayout(this).apply {
            orientation = if (tabsMode) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (tabsMode) gravity = Gravity.CENTER_VERTICAL else setBackgroundColor(darker(ThemeManager.brand))
            if (tabsMode) setPadding(0, 0, 0, 0) else setPadding(dp(10), dp(14), dp(10), dp(10))
        }
        rail.addView(TextView(this).apply {
            text = if (tabsMode) "Omni TV" else "Omni"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ThemeManager.accent)
            gravity = Gravity.CENTER
            setPadding(0, 0, if (tabsMode) dp(14) else 0, if (tabsMode) 0 else dp(10))
        }, if (tabsMode) LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        for (s in Sec.values()) {
            val item = TextView(this).apply {
                textSize = 16f
                setTextColor(Color.WHITE)
                isSingleLine = true
                isFocusable = true
                isFocusableInTouchMode = false
                background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_rail)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(7), dp(14), dp(7))
                if (tabsMode) text = tabText(s)
                setOnClickListener { select(s, true) }
                setOnFocusChangeListener { _, f ->
                    if (f && !s.opens && s != sec) {
                        handler.removeCallbacks(railSwitch)
                        railTarget = s
                        handler.postDelayed(railSwitch, 450)
                    }
                }
            }
            railItems[s] = item
            if (tabsMode) rail.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4)
            }) else rail.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            })
        }
        if (!tabsMode) root.addView(rail, LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.MATCH_PARENT))

        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(10))
        }
        // Onglets en haut (comme les grands téléviseurs) : Pour vous, Direct, Films, Séries…, et l'heure à droite.
        if (tabsMode) {
            val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            bar.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(rail)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tabClock = TextView(this).apply { textSize = 20f; setTextColor(Color.WHITE); setPadding(dp(14), 0, 0, 0) }
            bar.addView(tabClock)
            // Trait d'habillage (vague, arc, verre) sous les onglets.
            Skins.line(this, ThemeManager.accent)?.let { bar.background = it; bar.setPadding(0, 0, 0, dp(10)) }
            main.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleView = TextView(this).apply {
            textSize = 24f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD); setPadding(0, 0, dp(18), 0)
            if (tabsMode) visibility = View.GONE
        }
        top.addView(titleView)
        chipsBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsBox)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        clock = TextView(this).apply { textSize = 20f; setTextColor(Color.WHITE); setPadding(dp(14), 0, 0, 0); if (tabsMode) visibility = View.GONE }
        top.addView(clock)
        main.addView(top)
        status = TextView(this).apply { textSize = 13f; setTextColor(HINT); setPadding(0, dp(4), 0, dp(8)) }
        main.addView(status)
        content = FrameLayout(this)
        main.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // Aide discrète : ce que font les touches sur l'élément sélectionné.
        hints = TextView(this).apply { textSize = 13f; setTextColor(HINT); setPadding(dp(4), dp(6), 0, 0); isSingleLine = true }
        main.addView(hints)
        root.addView(main, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        setContentView(root)

        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            setRailExpanded(now != null && now.parent === rail)
            updateHints(now)
        }

        // Démarrage précédent interrompu (liste trop grosse, mémoire ou stockage plein) : mode sans échec.
        safeMode = savedInstanceState == null && Prefs.launching
        Prefs.launching = true
        sec = if (safeMode) Sec.SOURCES else initialSection()
        builtVersion = Repo.version
        show(sec)
        handler.post(tick)
        handler.postDelayed({ Prefs.launching = false }, 8000)
        val crash = if (savedInstanceState == null) com.elarbi.omniiptv.data.CrashLog.takePending() else null
        when {
            crash != null -> handler.post { crashDialog(crash) }
            safeMode -> handler.post { safeModeDialog() }
        }
        if (!safeMode && crash == null && savedInstanceState == null) startup()
        // Au démarrage, la sélection est sur le contenu (« Reprendre », première rangée), pas sur le menu.
        if (!safeMode && savedInstanceState == null && Repo.sources.isNotEmpty()) focusContent()
        builtTheme = themeSig()
        if (savedInstanceState == null && !safeMode && crash == null) handler.postDelayed({ launcherHints() }, 1500)
    }

    // ======================================================================
    // Écran d'accueil du téléviseur (lanceur)
    // ======================================================================
    private var builtTheme = ""
    private fun themeSig() = "${ThemeManager.background}|${ThemeManager.brand}|${ThemeManager.accent}"
    /** Listes libérées pendant que l'écran était caché (mémoire du téléviseur) : à reconstruire au retour. */
    private var cacheDropped = false
    private var appsCache: List<Launcher.App>? = null
    private var appsSig = 0
    private var appsHiddenView = false
    private val iconCache = HashMap<String, android.graphics.drawable.Drawable?>()
    /** Vignette dont on a ouvert le menu : (rangée, position), à retrouver après l'action. */
    private var keepTile: Pair<String, Int>? = null
    private var restoring: Pair<String, Int>? = null

    /**
     * Écran d'accueil : les écrans ouverts depuis lui vont dans leur propre tâche (comme avec tout lanceur) ;
     * ceux d'Omni repartent à neuf pour ne pas réafficher un lecteur resté en arrière-plan.
     */
    override fun startActivity(intent: Intent?, options: Bundle?) {
        if (isHome && intent != null) {
            val own = intent.component?.packageName == packageName || intent.`package` == packageName
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (own && !intent.hasCategory(Intent.CATEGORY_HOME)) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        super.startActivity(intent, options)
    }

    private fun launcherHints() {
        if (isFinishing) return
        if (Launcher.takeAutoDisabled()) {
            AlertDialog.Builder(this).setTitle("Écran d'accueil d'origine rétabli")
                .setMessage("Omni IPTV s'est arrêtée plusieurs fois de suite alors qu'elle servait d'écran d'accueil : par sécurité, " +
                    "le lanceur d'origine a repris la main.\n\nVous pouvez la remettre dans Réglages > Lanceur du téléviseur.")
                .setPositiveButton("OK", null).show()
            return
        }
        // Téléviseur avec tuner (TNT, satellite, câble) : ses chaînes rejoignent Omni IPTV en un clic.
        if (!Launcher.askedTuner && Repo.sources.none { it.id == TunerSource.ID } &&
            TunerSource.inputs(this).any { it.kind.startsWith("Antenne") }) {
            Launcher.askedTuner = true
            AlertDialog.Builder(this).setTitle("Chaînes TNT / satellite du téléviseur")
                .setMessage("Ce téléviseur a un tuner. Ajouter ses chaînes (TNT, satellite, câble) à Omni IPTV, " +
                    "avec vos autres chaînes : Direct, listes de favoris, guide ?")
                .setPositiveButton("Ajouter") { _, _ -> importTuner() }
                .setNegativeButton("Plus tard", null).show()
            return
        }
        // Écran d'accueil demandé mais refusé par le téléviseur (lanceur imposé) : on propose la touche Accueil.
        if (Launcher.keyServiceAvailable(this) && Launcher.isEnabled(this) && !Launcher.isDefault(this) &&
            !Launcher.keyMode(this) && !Launcher.askedKey) {
            Launcher.askedKey = true
            AlertDialog.Builder(this).setTitle("Le téléviseur garde son lanceur")
                .setMessage("Ce téléviseur impose son écran d'accueil d'origine. Omni IPTV peut quand même prendre la touche Accueil " +
                    "(maison) de la télécommande et remplacer le lanceur d'origine quand il apparaît, grâce à un petit service d'accessibilité.")
                .setPositiveButton("Activer") { _, _ -> LauncherUi.keyModeSetup(this) }
                .setNegativeButton("Plus tard", null).show()
            return
        }
        // Touche Accueil demandée mais service pas encore actif (pas de page Accessibilité sur ce téléviseur).
        if (Launcher.keyMode(this) && !Launcher.serviceEnabled(this) && !Launcher.enableServiceDirect(this) && !Launcher.askedAuto) {
            Launcher.askedAuto = true
            AlertDialog.Builder(this).setTitle("Activer la touche Accueil")
                .setMessage("La touche Accueil (maison) n'ouvre pas encore Omni IPTV : le service n'est pas activé, et ce téléviseur " +
                    "n'a peut-être pas de page Accessibilité. Omni peut le régler elle-même (configuration automatique).")
                .setPositiveButton("Configuration automatique") { _, _ -> LauncherUi.autoSetup(this) }
                .setNegativeButton("Plus tard", null).show()
            return
        }
        if (!isHome && !Launcher.asked && Launcher.suggested(this)) {
            Launcher.asked = true
            AlertDialog.Builder(this).setTitle("Utiliser Omni IPTV comme écran d'accueil ?")
                .setMessage("Ce téléviseur n'a pas l'écran d'accueil de Google TV. Omni IPTV peut le remplacer : chaînes, films, " +
                    "applications et entrées HDMI / AV au même endroit, et la touche Accueil (maison) de la télécommande y revient.\n\n" +
                    "Vous pourrez revenir à l'écran d'origine à tout moment (Réglages > Lanceur du téléviseur).")
                .setPositiveButton("Oui, utiliser Omni") { _, _ -> LauncherUi.makeHome(this) }
                .setNegativeButton("Plus tard", null).show()
        }
    }

    private fun appsList(): List<Launcher.App> {
        val sig = Launcher.signature(this)
        if (appsCache == null || sig != appsSig) { appsCache = Launcher.apps(this); appsSig = sig; iconCache.clear() }
        return appsCache ?: emptyList()
    }

    private fun appIcon(a: Launcher.App) = iconCache.getOrPut(a.pkg) { Launcher.icon(this, a) }

    private fun appIconOf(pkg: String): android.graphics.drawable.Drawable? {
        if (pkg.isEmpty()) return null
        return try { packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }
    }

    /** Vignette générique (application, entrée, réglage). */
    private class LTile(
        val label: String, val sub: String, val badge: String = "", val wide: Boolean = false,
        val res: Int = R.drawable.ic_tv, val icon: (() -> android.graphics.drawable.Drawable?)? = null,
        val onLong: (() -> Unit)? = null, val onClick: () -> Unit
    )

    private inner class LTileAdapter(val items: List<LTile>, val row: String) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tile, parent, false)
            v.layoutParams.width = dp(180)
            v.background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_card)
            v.isFocusable = true
            v.findViewById<View>(R.id.tile_progress).visibility = View.GONE
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val t = items[position]
            val v = holder.itemView
            v.findViewById<TextView>(R.id.tile_name).text = t.label
            v.findViewById<TextView>(R.id.tile_sub).text = t.sub
            v.findViewById<TextView>(R.id.tile_badge).apply { text = t.badge; visibility = if (t.badge.isEmpty()) View.GONE else View.VISIBLE }
            val img = v.findViewById<ImageView>(R.id.tile_img)
            Glide.with(this@TvHomeActivity).clear(img)
            val p = if (t.wide) 0 else dp(16)
            img.setPadding(p, p / 2, p, p / 2)
            val d = try { t.icon?.invoke() } catch (e: Throwable) { null }
            if (d != null) img.setImageDrawable(d) else img.setImageResource(t.res)
            v.setOnClickListener { t.onClick() }
            v.setOnLongClickListener { keepTile = row to position; t.onLong?.invoke(); t.onLong != null }
            v.setOnFocusChangeListener { x, f ->
                x.animate().scaleX(if (f) 1.07f else 1f).scaleY(if (f) 1.07f else 1f).setDuration(120).start()
                if (f) { heroPinned = true; heroSet(t.label, t.sub.ifBlank { "Application" }, "OK : ouvrir  •  OK maintenu : favori, déplacer, masquer", d ?: t.res, "APPLICATION") }
            }
            // Bannière d'application (Google TV) : l'image occupe toute la vignette, aux coins arrondis.
            if (t.wide && d != null) ThemeManager.round(img, ThemeManager.cardRadius(this@TvHomeActivity))
        }
    }

    private fun appTile(a: Launcher.App, row: String) = LTile(
        a.label, if (a.pkg == Launcher.tvApp) "Application TV" else "",
        badge = if (Launcher.isFavorite(a.pkg)) "★" else "", wide = a.leanback,
        icon = { appIcon(a) }, onLong = { appMenu(a) }
    ) { if (!Launcher.launch(this, a)) Ui.toast(this, "Impossible d'ouvrir ${a.label}.") }

    private fun appMenu(a: Launcher.App) {
        val fav = Launcher.isFavorite(a.pkg)
        val hidden = a.pkg in Launcher.hidden
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "▶ Ouvrir" to { Launcher.launch(this, a); Unit }
        opts += (if (fav) "☆ Retirer des favoris de l'Accueil" else "★ Ajouter aux favoris de l'Accueil") to { Launcher.toggleFavorite(a.pkg); reshowKeep() }
        if (fav) {
            opts += "◀ Déplacer vers la gauche" to { Launcher.moveFavorite(a.pkg, -1); moveKeep(-1) }
            opts += "▶ Déplacer vers la droite" to { Launcher.moveFavorite(a.pkg, 1); moveKeep(1) }
        }
        opts += (if (hidden) "👁 Afficher dans la liste" else "🚫 Masquer de la liste") to { Launcher.toggleHidden(a.pkg); reshowKeep() }
        opts += "📺 Utiliser comme application TV (HDMI, AV, antenne)" to { Launcher.tvApp = a.pkg; Ui.toast(this, "${a.label} : application TV"); reshowKeep() }
        opts += "ℹ Informations sur l'application" to { Launcher.openAppDetails(this, a.pkg); Unit }
        opts += "🗑 Désinstaller" to { Launcher.uninstall(this, a.pkg); Unit }
        AlertDialog.Builder(this).setTitle(a.label)
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    private fun moveKeep(d: Int) { keepTile = keepTile?.let { it.first to (it.second + d).coerceAtLeast(0) }; reshowKeep() }

    /** Réaffiche la section en gardant la vignette sélectionnée. */
    private fun reshowKeep() {
        appsCache = null
        restoring = keepTile
        try { show(sec) } finally { restoring = null; keepTile = null }
    }

    /** Place la sélection sur la vignette mémorisée (après une action). */
    private fun restoreTile(row: String, v: RecyclerView) {
        val k = restoring ?: return
        if (k.first != row) return
        val pos = k.second.coerceAtMost((v.adapter?.itemCount ?: 1) - 1).coerceAtLeast(0)
        when (v) {
            is androidx.leanback.widget.BaseGridView -> v.selectedPosition = pos
            else -> v.scrollToPosition(pos)
        }
        handler.post { v.requestFocus() }
    }

    /** Rangées de l'accueil : applications et téléviseur. */
    private fun launcherRows(box: LinearLayout) {
        val apps = appsList()
        val hidden = Launcher.hidden
        val favs = Launcher.favorites.mapNotNull { p -> apps.firstOrNull { it.pkg == p } }
        val shown = if (favs.isNotEmpty()) favs else apps.filter { it.pkg !in hidden }.take(12)
        val tiles = shown.map { appTile(it, "apps") } +
            LTile("Toutes les applications", "${apps.count { it.pkg !in hidden }} applications", res = R.drawable.ic_apps) {
                show(Sec.APPS); focusContent()
            }
        tileRow(box, "Vos applications", tiles, "apps")
        tileRow(box, "📺 Téléviseur", tvTiles(), "tv")
    }

    private fun tvTiles(): List<LTile> {
        val out = ArrayList<LTile>()
        for (i in TunerSource.inputs(this)) {
            out += LTile(i.label, i.kind, res = R.drawable.ic_input, onLong = {
                AlertDialog.Builder(this).setTitle(i.label)
                    .setItems(arrayOf("▶ Afficher dans Omni IPTV", "📺 Ouvrir avec l'application TV")) { _, w ->
                        if (w == 0) LauncherUi.openInput(this, i) { ch -> play(ch, listOf(ch)) } else LauncherUi.openTv(this)
                    }.show()
            }) { LauncherUi.openInput(this, i) { ch -> play(ch, listOf(ch)) } }
        }
        val tvPkg = Launcher.tvApp
        val tvLabel = if (tvPkg.isNotEmpty()) Launcher.label(this, tvPkg) else "Application TV"
        out += LTile(tvLabel, "HDMI, AV, antenne", res = R.drawable.ic_tv,
            icon = { appIconOf(tvPkg) },
            onLong = { LauncherUi.chooseTvApp(this) { reshowKeep() } }) { LauncherUi.openTv(this) }
        for (h in Launcher.otherHomes(this)) {
            out += LTile(h.label, "Écran d'accueil d'origine", res = R.drawable.ic_home,
                icon = { appIconOf(h.pkg) }) {
                if (!Launcher.launchHome(this, h)) Ui.toast(this, "Impossible d'ouvrir ${h.label}.")
            }
        }
        out += LTile("Paramètres", "Réglages du téléviseur", res = R.drawable.ic_settings) {
            if (!Launcher.openSystemSettings(this)) Ui.toast(this, "Paramètres introuvables.")
        }
        out += LTile("Wi-Fi", "Réseau sans fil", res = R.drawable.ic_wifi) {
            if (!Launcher.openSystemSettings(this, android.provider.Settings.ACTION_WIFI_SETTINGS)) Ui.toast(this, "Réglage Wi-Fi introuvable.")
        }
        out += LTile("Assistant Google", "Recherche vocale", res = R.drawable.ic_apps) {
            if (!assistant()) startActivity(Intent(this, SearchActivity::class.java))
        }
        out += LTile("Bluetooth", "Télécommandes et accessoires", res = R.drawable.ic_settings) {
            if (!Launcher.openSystemSettings(this, android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) Ui.toast(this, "Réglage Bluetooth introuvable.")
        }
        return out
    }

    private fun tileRow(box: LinearLayout, title: String, tiles: List<LTile>, key: String) {
        if (tiles.isEmpty()) return
        box.addView(TextView(this).apply {
            text = title
            textSize = 18f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4), dp(10), 0, dp(6))
        })
        val rv = androidx.leanback.widget.HorizontalGridView(this)
        rv.adapter = LTileAdapter(tiles, key)
        rv.setItemSpacing(dp(12))
        rv.clipToPadding = false
        rv.setPadding(dp(4), dp(6), dp(4), dp(6))
        box.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(196)))
        restoreTile(key, rv)
    }

    /** Section Applications : toutes les applications du téléviseur. */
    private fun buildApps(): View {
        val apps = appsList()
        val hidden = Launcher.hidden
        chip("Toutes  ${apps.count { it.pkg !in hidden }}", !appsHiddenView) { appsHiddenView = false; reshow() }
        if (hidden.isNotEmpty() || appsHiddenView) chip("Masquées  ${hidden.size}", appsHiddenView) { appsHiddenView = true; reshow() }
        chip("⚙ Paramètres du téléviseur", false) { Launcher.openSystemSettings(this) }
        chip("📺 Entrées TV", false) { LauncherUi.inputs(this) { ch -> play(ch, listOf(ch)) } }
        if (!(Launcher.isEnabled(this) && Launcher.isDefault(this))) chip("🏠 Utiliser comme écran d'accueil", false) { LauncherUi.makeHome(this) { reshow() } }
        status.text = "OK : ouvrir  •  Menu ou OK maintenu : favori, déplacer, masquer, désinstaller"
        val favs = Launcher.favorites
        val list = apps.filter { (it.pkg in hidden) == appsHiddenView }
            .sortedBy { a -> favs.indexOf(a.pkg).let { if (it < 0) Int.MAX_VALUE else it } }
        if (list.isEmpty()) return text(17f, HINT, false).apply {
            text = if (appsHiddenView) "Aucune application masquée." else "Aucune application trouvée."
            setPadding(dp(8), dp(24), dp(8), 0)
        }
        val grid = androidx.leanback.widget.VerticalGridView(this)
        val cols = ((resources.configuration.screenWidthDp - 76 - 50) / 192).coerceIn(3, 7)
        grid.setNumColumns(cols)
        grid.setColumnWidth(dp(180))
        grid.setItemSpacing(dp(12))
        grid.clipToPadding = false
        grid.setPadding(dp(4), dp(8), dp(4), dp(8))
        grid.adapter = LTileAdapter(list.map { appTile(it, "grid") }, "grid")
        restoreTile("grid", grid)
        return grid
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Écran caché (une autre application est ouverte) et mémoire du téléviseur réclamée : on rend les listes.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !hasWindowFocus()) {
            stopPreview()
            viewCache.clear(); fullCache.clear(); viewOrigin.clear()
            iconCache.clear(); appsCache = null
            content.removeAllViews()
            cacheDropped = true
        }
    }

    /** Cause du dernier plantage : à photographier pour la correction. */
    private fun crashDialog(text: String) {
        val tv = TextView(this).apply {
            this.text = text.lines().take(18).joinToString("\n")
            textSize = 12f; setTextColor(Color.WHITE); setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true)
        }
        AlertDialog.Builder(this).setTitle("L'application s'est arrêtée la dernière fois")
            .setView(ScrollView(this).apply { addView(tv) })
            .setMessage("Prenez cette fenêtre en photo pour la correction. Le journal complet est dans Réglages > Sauvegarde et aide.")
            .setPositiveButton("Fermer", null)
            .setNeutralButton("Libérer de l'espace") { _, _ -> freeSpace() }
            .show()
    }

    override fun onStop() {
        super.onStop()
        Prefs.launching = false
    }

    private fun safeModeDialog() {
        val st = Repo.storage()
        AlertDialog.Builder(this).setTitle("Démarrage sans échec")
            .setMessage(
                "Omni IPTV s'est fermée lors du dernier démarrage. C'est en général une liste trop volumineuse pour la mémoire " +
                    "du téléviseur, ou un stockage plein.\n\n" +
                    "Espace libre : ${st.free / 1048576} Mo • listes : ${st.lists / 1048576} Mo • guides TV : ${st.guides / 1048576} Mo • " +
                    "images : ${st.images / 1048576} Mo\n\n" +
                    "Dans Sources, choisissez « 📥 Alléger : catégories à télécharger », ou pour un portail « Chaînes seulement (sans films ni séries) » ou « Vider la liste enregistrée ». " +
                    "Vous pouvez aussi libérer de l'espace maintenant."
            )
            .setPositiveButton("Libérer de l'espace") { _, _ -> freeSpace() }
            .setNegativeButton("Fermer", null).show()
    }

    private fun freeSpace() {
        lifecycleScope.launch {
            val before = withContext(Dispatchers.IO) { Repo.storage().free }
            withContext(Dispatchers.IO) { try { Repo.freeSpace() } catch (_: Throwable) {} }
            val after = withContext(Dispatchers.IO) { Repo.storage().free }
            Ui.toast(this@TvHomeActivity, "Espace libéré : ${(after - before).coerceAtLeast(0) / 1048576} Mo. " +
                "Les guides TV seront retéléchargés à la prochaine actualisation.")
            if (sec == Sec.SOURCES) show(Sec.SOURCES)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Touche Accueil pendant une chaîne : la chaîne revient aussitôt, avec la barre superposée.
        if (isHome && intent.hasCategory(Intent.CATEGORY_HOME) && PlayerActivity.bounceBack(this)) return
        setIntent(intent)
        val target = intent.getStringExtra("section")?.let { n -> Sec.values().firstOrNull { it.name.equals(n, true) } }
        when {
            target != null -> { show(target); focusContent() }
            // Touche Accueil (maison) alors qu'Omni est l'écran d'accueil : retour à l'Accueil.
            intent.hasCategory(Intent.CATEGORY_HOME) || intent.getBooleanExtra("homeKey", false) -> {
                if (sec != Sec.HOME || cacheDropped) { cacheDropped = false; show(Sec.HOME) }
                focusContent()
            }
        }
    }

    private fun initialSection(): Sec {
        intent?.getStringExtra("section")?.let { n -> Sec.values().firstOrNull { it.name.equals(n, true) }?.let { return it } }
        return when (Prefs.startView) {
            "list", "grid", "live" -> Sec.LIVE
            "movies" -> Sec.MOVIES
            "series" -> Sec.SERIES
            "fav" -> Sec.FAV
            else -> if (Repo.sources.isEmpty()) Sec.SOURCES else Sec.HOME
        }
    }

    /** Comportement au lancement : actualisation, guide / multi-écran, dernière chaîne. */
    private fun startup() {
        BackupUi.afterRestore(this) { invalidate() }
        // Mise à jour des rangées de l'accueil du téléviseur : au plus toutes les 30 minutes au lancement.
        if (System.currentTimeMillis() - Prefs.lastHomeSync > 30 * 60_000L) HomeSyncWorker.runNow(this)
        // Logos manquants (TNT, listes sans logos) : recherche par le nom, au plus une fois par semaine et par source.
        Repo.scope.launch {
            var n = 0
            for (src in Repo.sources.toList()) n += try { com.elarbi.omniiptv.data.LogoFinder.autoFill(src.id) } catch (_: Throwable) { 0 }
            if (n > 0) withContext(Dispatchers.Main) { Repo.bump(); invalidate(); Ui.toast(this@TvHomeActivity, "🖼 $n logos de chaînes ajoutés.") }
        }
        if (intent?.data?.host == "home") return
        if (Prefs.refreshOnStart) Repo.activeSource()?.let { s ->
            Repo.scope.launch { try { Repo.refresh(s) } catch (_: Exception) {} }
        }
        when (Prefs.startView) {
            "guide" -> startActivity(Intent(this, GuideActivity::class.java))
            "multi" -> startActivity(Intent(this, MultiViewActivity::class.java))
        }
        if (Prefs.autoPlayLast) Repo.recents.firstOrNull()?.let { ch -> play(ch, listOf(ch)) }
    }

    private val tick = object : Runnable {
        override fun run() {
            clock.text = SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date())
            tabClock?.text = clock.text
            handler.postDelayed(this, 20_000)
        }
    }

    private var railTarget: Sec? = null
    private val railSwitch = Runnable { railTarget?.let { if (it != sec) show(it) } }

    private fun setRailExpanded(e: Boolean) {
        if (tabsMode || e == railExpanded) return
        railExpanded = e
        rail.layoutParams = rail.layoutParams.apply { width = dp(if (e) 236 else 76) }
        for ((s, v) in railItems) v.text = if (e) "${s.icon}   ${s.label}" else s.icon
        (rail.getChildAt(0) as TextView).text = if (e) "Omni IPTV" else "Omni"
    }

    private fun select(s: Sec, click: Boolean) {
        handler.removeCallbacks(railSwitch)
        when (s) {
            Sec.SEARCH -> startActivity(Intent(this, SearchActivity::class.java))
            Sec.GUIDE -> startActivity(Intent(this, GuideActivity::class.java))
            Sec.SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
            else -> {
                if (s != sec) show(s)
                if (click) focusContent()
            }
        }
    }

    private fun focusContent() {
        handler.post { content.getChildAt(0)?.let { v -> if (!v.requestFocus(View.FOCUS_RIGHT)) v.requestFocus() } }
    }

    private fun show(s: Sec) {
        stopPreview()
        handler.removeCallbacks(heroRotate)
        sec = s
        for ((k, v) in railItems) {
            v.isActivated = k == s
            v.text = if (tabsMode) tabText(k) else if (railExpanded) "${k.icon}   ${k.label}" else k.icon
        }
        titleView.text = s.label
        chipsBox.removeAllViews()
        status.text = ""
        status.visibility = View.VISIBLE
        content.removeAllViews()
        liveList = null
        // Les listes nécessaires sont préparées en arrière-plan ; l'écran reste fluide pendant ce temps.
        val need = neededSources(s).filter { !viewCache.containsKey(it) }
        if (need.isNotEmpty()) { showLoading(s, need); return }
        val v = try {
            when (s) {
                Sec.HOME -> buildHome()
                Sec.LIVE -> buildLive()
                Sec.MOVIES -> buildVod(series = false)
                Sec.SERIES -> buildVod(series = true)
                Sec.FAV -> buildFav()
                Sec.LISTS -> buildManager()
                Sec.SOURCES -> buildSources()
                Sec.APPS -> buildApps()
                else -> View(this)
            }
        } catch (e: Throwable) {
            if (e is OutOfMemoryError) { viewCache.clear(); fullCache.clear(); Repo.trimMemory() }
            text(17f, Color.WHITE, false).apply {
                text = "Impossible d'afficher cette section : ${if (e is OutOfMemoryError) "mémoire du téléviseur insuffisante pour cette liste" else e.message}.\n\n" +
                    "Dans Sources, choisissez « Chaînes seulement (sans films ni séries) » pour le portail concerné, ou videz sa liste."
                setPadding(dp(8), dp(24), dp(8), 0)
            }
        }
        content.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Sources dont la liste doit être prête pour afficher la section. */
    private fun neededSources(s: Sec): List<String> = when (s) {
        Sec.LIVE -> tabSourceIds("live")
        Sec.MOVIES -> tabSourceIds("movies")
        Sec.SERIES -> tabSourceIds("series")
        Sec.LISTS -> listOfNotNull(mgrSource?.takeIf { id -> Repo.sources.any { it.id == id } } ?: Repo.sources.firstOrNull()?.id)
        else -> emptyList()
    }

    private fun showLoading(s: Sec, need: List<String>) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val names = need.joinToString { id -> "« ${srcName(id)} » (${Repo.listFileSize(id) / 1048576 + 1} Mo)" }
        box.addView(ProgressBar(this))
        box.addView(text(17f, Color.WHITE, false).apply {
            text = "Chargement de $names…"; gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0)
        })
        content.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (loadingSec == s) return
        loadingSec = s
        lifecycleScope.launch {
            val failed = withContext(Dispatchers.Default) {
                val f = ArrayList<String>()
                for (id in need) {
                    try {
                        val origin = Repo.channels(id)
                        if (id in Repo.loadFailed) f += id
                        viewCache[id] = Edits.view(id).filter { !Prefs.isHiddenAdult(it) }
                        viewOrigin[id] = origin
                        if (s == Sec.LISTS) fullCache[id] = Edits.view(id, true)
                        if (s == Sec.LIVE) Repo.epg(id)
                    } catch (e: Throwable) {
                        f += id
                        viewCache[id] = emptyList()
                        if (e is OutOfMemoryError) Repo.trimMemory()
                    }
                }
                f
            }
            loadingSec = null
            if (isFinishing) return@launch
            if (sec == s) show(s)
            if (failed.isNotEmpty()) tooBig(failed)
        }
    }

    /** Liste trop volumineuse pour la mémoire de ce téléviseur : propose de garder seulement les chaînes. */
    private fun tooBig(ids: List<String>) {
        val src = Repo.sources.firstOrNull { it.id == ids.first() } ?: return
        AlertDialog.Builder(this).setTitle("Liste trop volumineuse")
            .setMessage("La liste de « ${src.name} » (${Repo.listFileSize(src.id) / 1048576} Mo) ne tient pas dans la mémoire de ce téléviseur.\n\n" +
                "Solutions : ne garder que les catégories utiles (les autres sont purgées), ou la recharger avec les chaînes seulement (sans films ni séries).")
            .setPositiveButton("Chaînes seulement") { _, _ ->
                Prefs.liveOnlySources = Prefs.liveOnlySources + src.id
                Repo.clearList(src.id)
                refreshSources(listOf(src))
            }
            .setNeutralButton("Choisir les catégories") { _, _ -> chooseCategories(src) }
            .setNegativeButton("Fermer", null).show()
    }

    private fun dropCache(id: String) { viewCache.remove(id); fullCache.remove(id); viewOrigin.remove(id) }

    override fun onResume() {
        super.onResume()
        if (builtTheme.isNotEmpty() && themeSig() != builtTheme) { recreate(); return }
        if (sec == Sec.HOME) { handler.removeCallbacks(heroRotate); handler.postDelayed(heroRotate, 9000) }
        val appsShown = sec == Sec.APPS || (sec == Sec.HOME && Launcher.showOnHome(this))
        if (cacheDropped || (appsShown && appsCache != null && Launcher.signature(this) != appsSig)) {
            cacheDropped = false
            appsCache = null
            show(sec)
            return
        }
        if (builtVersion != Repo.version) {
            builtVersion = Repo.version
            // Seules les listes remplacées (actualisation, mémoire libérée) sont recalculées.
            for (id in viewCache.keys.toList()) {
                val cur = Repo.cachedChannels(id)
                if (cur == null || cur !== viewOrigin[id]) dropCache(id)
            }
            val f = currentFocus
            val inRail = f != null && f.parent === rail
            val key = focusedKey()
            show(sec)
            if (inRail) railItems[sec]?.requestFocus() else if (key != null) restoreFocus(key)
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(heroRotate)
        stopPreview()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopPreview()
        super.onDestroy()
    }

    private lateinit var hints: TextView

    /** Clé de la chaîne sélectionnée (vignette, ligne de liste ou case de grille). */
    private fun focusedKey(): String? {
        val f = currentFocus ?: return null
        (f.getTag(R.id.tag_key) as? String)?.let { return it }
        if (f is android.widget.AdapterView<*>) (f.selectedItem as? Channel)?.let { return it.key }
        return null
    }

    /** Remet la sélection sur la même chaîne après la reconstruction de l'écran (retour de la lecture). */
    private fun restoreFocus(key: String) {
        handler.post {
            fun walk(v: View): Boolean {
                when (v) {
                    is androidx.leanback.widget.BaseGridView -> {
                        val ad = v.adapter as? RowAdapter
                        val i = ad?.items?.indexOfFirst { it.key == key } ?: -1
                        if (i >= 0) {
                            v.selectedPosition = i
                            v.requestFocus()
                            (v.parent?.parent as? ScrollView)?.let { sv -> sv.post { sv.smoothScrollTo(0, (v.top - dp(40)).coerceAtLeast(0)) } }
                            return true
                        }
                    }
                    is android.widget.AbsListView -> {
                        val items = (v.adapter as? ChannelRowAdapter)?.items ?: (v.adapter as? TileAdapter)?.items ?: (v.adapter as? LiveTileAdapter)?.items
                        val i = items?.indexOfFirst { it.key == key } ?: -1
                        if (i >= 0) { v.requestFocus(); v.setSelection(i); return true }
                    }
                    is ViewGroup -> for (c in 0 until v.childCount) if (walk(v.getChildAt(c))) return true
                }
                return false
            }
            content.getChildAt(0)?.let { walk(it) }
        }
    }

    /** Ligne d'aide selon l'élément sélectionné. */
    private fun updateHints(v: View?) {
        if (!::hints.isInitialized) return
        hints.text = when {
            v == null -> ""
            v.parent === rail -> "▲ ▼ : rubriques   •   OK ou ▶ : ouvrir   •   Retour : Accueil"
            v.parent === chipsBox -> "OK : choisir   •   ▼ : contenu"
            v.getTag(R.id.tag_key) != null || (v is android.widget.AdapterView<*> && v.selectedItem is Channel) ->
                "OK : regarder   •   OK maintenu ou ☰ : options (favoris, vu…)   •   ◀ : menu   •   CH+ / ▶❙❙ : reprendre la dernière chaîne"
            v is EditText -> "OK : saisir   •   ▼ : résultats"
            else -> "OK : choisir   •   ◀ : menu   •   Retour : menu"
        }
    }

    /** Dernière chaîne regardée, avec sa catégorie pour pouvoir zapper. */
    private fun resumeLast(): Boolean {
        val ch = Repo.recents.firstOrNull() ?: return false
        val ctx = srcView(ch.sourceId).filter { it.group == ch.group && it.isVod == ch.isVod }.ifEmpty { Repo.recents.filter { !it.isVod } }
        play(ch, if (ctx.any { it.key == ch.key }) ctx else listOf(ch) + ctx)
        return true
    }

    @Deprecated("Navigation Retour des téléviseurs")
    override fun onBackPressed() {
        val f = currentFocus
        if (f != null && f.parent !== rail) { railItems[sec]?.requestFocus(); return }
        if (sec != Sec.HOME) { show(Sec.HOME); railItems[Sec.HOME]?.requestFocus(); return }
        // Écran d'accueil du téléviseur : Retour ne quitte pas (il n'y a rien derrière).
        if (isHome) { railItems[Sec.HOME]?.requestFocus(); return }
        val now = System.currentTimeMillis()
        if (now - lastBack < 2000) { @Suppress("DEPRECATION") super.onBackPressed(); return }
        lastBack = now
        android.widget.Toast.makeText(this, "Appuyez encore sur Retour pour quitter", android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Touche Menu sur une chaîne, une vignette, une catégorie : son menu d'options (comme OK maintenu).
        if (keyCode == KeyEvent.KEYCODE_MENU && event.repeatCount == 0 && contextMenuOnFocus()) return true
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) {
            startActivity(Intent(this, SettingsActivity::class.java)); return true
        }
        if (keyCode == KeyEvent.KEYCODE_SEARCH) { startActivity(Intent(this, SearchActivity::class.java)); return true }
        // Touches de couleur et touches réglées (Réglages › Touches de la télécommande).
        if (currentFocus !is EditText) com.elarbi.omniiptv.data.RemoteKeys.action(com.elarbi.omniiptv.data.RemoteKeys.HOME, keyCode)?.let { act ->
            if (event.repeatCount == 0) homeKey(act)
            return true
        }
        // CH+ / CH− / Lecture : on retrouve la télévision là où on l'a laissée (comme sur un décodeur).
        if (keyCode in listOf(KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_LAST_CHANNEL) && currentFocus !is EditText && resumeLast()) return true
        // Un numéro tapé ailleurs que dans Direct : on y va et on cherche la chaîne.
        if (sec != Sec.LIVE && keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 && currentFocus !is EditText && Repo.sources.isNotEmpty()) {
            show(Sec.LIVE)
            digits = ""
        }
        if (keyCode == KeyEvent.KEYCODE_GUIDE) { startActivity(Intent(this, GuideActivity::class.java)); return true }
        // Touche « Source » / « Input » de la télécommande : entrées HDMI / AV, application TV.
        if (keyCode == KeyEvent.KEYCODE_TV_INPUT) { LauncherUi.inputs(this) { ch -> play(ch, listOf(ch)) }; return true }
        // Saisie d'un numéro de chaîne dans Direct
        if (sec == Sec.LIVE && keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 && currentFocus !is EditText) {
            digits = (digits + (keyCode - KeyEvent.KEYCODE_0)).takeLast(5)
            status.text = "Chaîne n° $digits…"
            handler.removeCallbacks(zapRun)
            handler.postDelayed(zapRun, 1300)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Action d'une touche réglée, sur l'accueil. */
    private fun homeKey(act: String) {
        val K = com.elarbi.omniiptv.data.RemoteKeys
        when (act) {
            K.A_RESUME -> if (!resumeLast()) Ui.toast(this, "Aucune chaîne regardée pour l'instant.")
            K.A_LIVE -> { show(Sec.LIVE); focusContent() }
            K.A_MOVIES -> { show(Sec.MOVIES); focusContent() }
            K.A_SERIES -> { show(Sec.SERIES); focusContent() }
            K.A_LISTS -> { show(Sec.FAV); focusContent() }
            K.A_APPS -> { show(Sec.APPS); focusContent() }
            K.A_GUIDE -> startActivity(Intent(this, GuideActivity::class.java))
            K.A_MULTI -> startActivity(Intent(this, MultiViewActivity::class.java))
            K.A_INPUTS -> LauncherUi.inputs(this) { ch -> play(ch, listOf(ch)) }
            K.A_SEARCH -> startActivity(Intent(this, SearchActivity::class.java))
            K.A_SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun zapToNumber() {
        val n = digits.toIntOrNull() ?: return
        digits = ""
        val i = n - 1
        val ch = liveShown.getOrNull(i) ?: run { status.text = "Pas de chaîne n° $n dans cette catégorie"; return }
        liveList?.setSelection(i)
        play(ch, liveShown)
    }

    // ======================================================================
    // Données des onglets
    // ======================================================================
    /** Liste préparée d'une source (vide si elle n'est pas encore chargée : jamais de lecture sur le fil de l'écran). */
    private fun srcView(id: String): List<Channel> = viewCache[id] ?: emptyList()

    private fun inTab(tab: String, ch: Channel): Boolean = when (tab) {
        "live" -> !ch.isVod
        "movies" -> ch.isMovie
        "series" -> ch.isSeries
        else -> true
    }

    private fun selectedSource(tab: String): String? =
        Prefs.tabSource(tab).takeIf { id -> id.isNotEmpty() && Repo.sources.any { it.id == id } }

    /** Sources qui composent l'onglet (une seule si choisie, sinon toutes celles incluses). */
    private fun tabSourceIds(tab: String): List<String> =
        selectedSource(tab)?.let { listOf(it) } ?: Repo.sources.filter { it.id !in Prefs.hiddenSources }.map { it.id }

    private fun tabItems(tab: String): List<Channel> {
        val out = ArrayList<Channel>()
        for (id in tabSourceIds(tab)) srcView(id).filterTo(out) { inTab(tab, it) }
        return out
    }

    private fun srcName(id: String) = Repo.sources.firstOrNull { it.id == id }?.name ?: "?"

    private fun typeIcon(t: SourceType) = when (t) {
        SourceType.STALKER -> "📡"; SourceType.XTREAM -> "🔑"; SourceType.M3U -> "📄"
        SourceType.YOUTUBE -> "▶"; SourceType.TUNER -> "📺"
    }

    /** Onglets de sources en haut de Direct, Films et Séries. */
    private fun sourceChips(tab: String) {
        val sel = selectedSource(tab)
        // Nombre d'éléments seulement pour les listes déjà chargées (on ne charge rien pour les afficher).
        val counts = Repo.sources.associate { s -> s.id to (viewCache[s.id]?.count { inTab(tab, it) } ?: -1) }
        chip("Toutes les sources", sel == null) { Prefs.setTabSource(tab, ""); reshow() }
        for (s in Repo.sources) {
            val n = counts[s.id] ?: -1
            if (n == 0 && s.id != sel) continue
            chip("${typeIcon(s.type)} ${s.name}" + if (n > 0) "  ${fmt(n)}" else "", s.id == sel) { Prefs.setTabSource(tab, s.id); reshow() }
        }
        chip("＋ Source", false) { addSourceDialog() }
    }

    private fun reshow() { val f = currentFocus; show(sec); if (f != null && f.parent === chipsBox) chipsBox.getChildAt(0)?.requestFocus() }

    private fun chip(label: String, active: Boolean, onLong: (() -> Unit)? = null, onClick: () -> Unit): TextView {
        val v = TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            isSingleLine = true
            isFocusable = true
            isActivated = active
            background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_chip)
            setPadding(dp(16), dp(7), dp(16), dp(7))
            setOnClickListener { onClick() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }
        chipsBox.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        })
        return v
    }

    /** Catégories d'une liste : groupes dans l'ordre, avec le nom de la source s'il y en a plusieurs. */
    private fun categories(items: List<Channel>, multi: Boolean): Pair<List<Cat>, Map<String, List<Channel>>> {
        val index = LinkedHashMap<String, MutableList<Channel>>()
        for (c in items) index.getOrPut(c.sourceId + "\u0000" + c.group) { ArrayList() }.add(c)
        val cats = index.map { (k, l) ->
            val sid = k.substringBefore('\u0000')
            val g = k.substringAfter('\u0000')
            val name = g.removePrefix("Films · ").removePrefix("Séries · ")
            val lock = if (Prefs.pin.isNotBlank() && (g in Prefs.lockedGroups || Prefs.isAdultGroup(g))) "🔒 " else ""
            Cat("$lock${if (multi) "${srcName(sid)} · " else ""}$name  (${fmt(l.size)})", sid, g)
        }
        return cats to index
    }

    private fun catItems(c: Cat, all: List<Channel>, index: Map<String, List<Channel>>, tab: String): List<Channel> = when {
        c.special == "fav" -> FavLists.items(FavLists.DEFAULT).filter { inTab(tab, it) }
        c.special == "recent" -> Repo.recents.filter { inTab(tab, it) }
        c.sid == null -> all
        else -> index[c.sid + "\u0000" + c.group] ?: emptyList()
    }

    // ======================================================================
    // Accueil : rangées
    // ======================================================================
    private fun buildHome(): View {
        val launcher = isHome || Launcher.showOnHome(this)
        if (launcher) {
            // Omni est l'écran d'accueil : les raccourcis du téléviseur d'abord (comme Google TV).
            chip("🎙 Assistant", false) { if (!assistant()) startActivity(Intent(this, SearchActivity::class.java)) }
            chip("⚙ Paramètres", false) { if (!Launcher.openSystemSettings(this)) Ui.toast(this, "Paramètres introuvables.") }
            chip("📺 Entrées", false) { LauncherUi.inputs(this) { ch -> play(ch, listOf(ch)) } }
            chip("↻ Actualiser", false) { refreshAll(onlyShown = true) }
        } else {
            chip("↻ Actualiser", false) { refreshAll(onlyShown = true) }
            if (com.elarbi.omniiptv.home.HomeScreen.supported) chip("📺 Accueil du téléviseur", false) {
                HomeRowUi.menu(this) { startActivity(Intent(this, SettingsActivity::class.java).putExtra("cat", 4)) }
            }
        }
        chip("▦ Multi-écran", false) { startActivity(Intent(this, MultiViewActivity::class.java)) }
        chip("📰 Fils d'actualités", false) { FeedsUi.manage(this) { reshow() } }
        chip("＋ Ajouter une source", false) { addSourceDialog() }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (Repo.sources.isEmpty()) {
            if (launcher) launcherRows(box)
            box.addView(welcome())
            return ScrollView(this).apply { addView(box) }
        }
        // Écran d'accueil du téléviseur : pas de liste technique des sources (place pour la vitrine et les rangées).
        status.text = if (launcher) "" else Repo.sources.joinToString("  •  ") { "${typeIcon(it.type)} ${it.name}" }
        status.visibility = if (status.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        val srcTiles = Repo.sources.map { src ->
            val cached = viewCache[src.id]
            val sub = cached?.let { l -> "${fmt(l.count { !it.isVod })} chaînes" + if (hasVod(src)) " · films · séries" else "" }
                ?: (src.typeLabel + "  ·  OK : chaînes en direct")
            LTile("${typeIcon(src.type)} ${src.name}", sub, res = if (src.type == SourceType.TUNER) R.drawable.ic_input else R.drawable.ic_tv,
                onLong = {
                    val o = ArrayList<Pair<String, () -> Unit>>()
                    o += "📺 Chaînes en direct" to { openLive(src) }
                    if (hasVod(src)) {
                        o += "🎬 Films" to { Prefs.setTabSource("movies", src.id); show(Sec.MOVIES); focusContent() }
                        o += "🎞 Séries" to { Prefs.setTabSource("series", src.id); show(Sec.SERIES); focusContent() }
                    }
                    o += "⚙ Gérer la source…" to { sourceMenu(src) }
                    menu(src.name, o)
                }) { openLive(src) }
        }
        // Toutes les applications de streaming au même endroit (Oscar TV, Ostora TV, CloudStream, Netflix…).
        val streaming = com.elarbi.omniiptv.data.StreamingApps.installed(this, appsList()).filter { it.pkg !in Launcher.hidden }
        tileRow(box, "🎬 Mes applis de streaming", streaming.map { appTile(it, "stream") }, "stream")
        tileRow(box, "📡 Mes sources  ·  OK : direct  ·  OK maintenu : films et séries", srcTiles, "sources")
        if (launcher) launcherRows(box)
        fun row(title: String, items: List<Channel>, ctx: List<Channel> = items) {
            if (items.isEmpty()) return
            box.addView(TextView(this).apply {
                text = "$title  ·  ${items.size}"
                textSize = 18f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(4), dp(10), 0, dp(6))
            })
            val rv = androidx.leanback.widget.HorizontalGridView(this)
            rv.adapter = RowAdapter(items.take(60), { play(it, ctx) }, { itemMenu(it, ctx, null) })
            rv.setItemSpacing(dp(12))
            rv.clipToPadding = false
            rv.setPadding(dp(4), dp(6), dp(4), dp(6))
            box.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(196)))
        }
        row("▶ Reprendre", Library.resume.values.toList())
        // Fil « En ce moment » : ce que diffusent vos chaînes (favoris, récentes, chaînes sport), les matchs d'abord.
        row("📡 En ce moment sur vos chaînes", nowOnAir())
        feedsRow(box)
        for (l in FavLists.lists()) row("★ ${l.name}", FavLists.items(l.id))
        row("🕘 Regardées récemment", Repo.recents.toList())

        if (box.childCount == 0) box.addView(TextView(this).apply {
            text = "Ouvrez Direct, Films ou Séries dans la barre de gauche. Vos listes de favoris, reprises et chaînes " +
                "récentes apparaîtront ici."
            textSize = 18f; setTextColor(HINT); setPadding(dp(4), dp(20), dp(4), 0)
        })
        val scroll = ScrollView(this).apply { addView(box); isFillViewport = true }
        // Vitrine fixe en haut (comme les grands téléviseurs) : la dernière chaîne en direct, sans le son,
        // puis ce qui est sélectionné dans les rangées. OK sur la vitrine : reprendre en plein écran.
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(buildHero(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(206)).apply { bottomMargin = dp(6) })
        wrap.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        heroDefault()
        return wrap
    }

    // ---------------- Vitrine (écran d'accueil du téléviseur) ----------------
    private var heroImg: ImageView? = null
    private var heroTitle: TextView? = null
    private var heroSub: TextView? = null
    private var heroMeta: TextView? = null
    private var heroBar: ProgressBar? = null
    private var heroKicker: TextView? = null
    /** Chaîne montrée par la vitrine au repos (OK sur la vitrine la reprend). */
    private var heroCh: Channel? = null

    private fun buildHero(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // Les boutons de la vitrine prennent la sélection (Regarder, Ma liste, Programme), pas la carte entière.
        isFocusable = false
        background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_tile)
        ThemeManager.round(this, ThemeManager.cardRadius(this@TvHomeActivity))
        setPadding(dp(22), dp(10), dp(10), dp(10))
        val texts = LinearLayout(this@TvHomeActivity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        val k = text(13f, ThemeManager.accent, true).apply { maxLines = 1 }
        val t = TextView(this@TvHomeActivity).apply {
            textSize = 26f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val sub = TextView(this@TvHomeActivity).apply {
            textSize = 17f; setTextColor(Color.WHITE); maxLines = 2; setPadding(0, dp(4), 0, 0)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val bar = ProgressBar(this@TvHomeActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = android.content.res.ColorStateList.valueOf(ThemeManager.accent); visibility = View.GONE
        }
        val m = TextView(this@TvHomeActivity).apply { textSize = 14f; setTextColor(HINT); maxLines = 1; setPadding(0, dp(6), 0, 0) }
        texts.addView(k); texts.addView(t); texts.addView(sub)
        texts.addView(bar, LinearLayout.LayoutParams(dp(260), dp(5)).apply { topMargin = dp(8) })
        texts.addView(m)
        val btns = LinearLayout(this@TvHomeActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val watch = heroButton("▶  Regarder", true) {
            heroCh?.let { c -> if (heroIdx == 0 && Repo.recents.firstOrNull()?.key == c.key) { if (!resumeLast()) play(c, listOf(c)) } else play(c, heroList.filter { it.isVod == c.isVod }) } ?: show(Sec.LIVE)
        }
        // ◀ sur « Regarder » : élément précédent du carrousel.
        watch.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && ev.action == KeyEvent.ACTION_DOWN && heroList.size > 1) { heroShow(heroIdx - 1); restartRotation(); true } else false
        }
        btns.addView(watch)
        btns.addView(heroButton("＋  Ma liste", false) { heroCh?.let { favDialog(it) } ?: Ui.toast(this@TvHomeActivity, "Regardez d'abord une chaîne.") },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        val guide = heroButton("📅  Programme", false) { startActivity(Intent(this@TvHomeActivity, GuideActivity::class.java)) }
        // ▶ sur « Programme » : élément suivant.
        guide.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && ev.action == KeyEvent.ACTION_DOWN && heroList.size > 1) { heroShow(heroIdx + 1); restartRotation(); true } else false
        }
        btns.addView(guide, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        heroDots = LinearLayout(this@TvHomeActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        texts.addView(btns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        texts.addView(heroDots, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(14)).apply { topMargin = dp(8) })
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(14) })
        // Image (logo, affiche) et, par-dessus, l'aperçu vidéo de la chaîne.
        val frame = FrameLayout(this@TvHomeActivity).apply { setBackgroundColor(0xFF05080D.toInt()) }
        ThemeManager.round(frame, ThemeManager.cardRadius(this@TvHomeActivity))
        val img = ImageView(this@TvHomeActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        frame.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(dp(18), dp(14), dp(18), dp(14))
        })
        if (Prefs.heroPreview) {
            previewView = PlayerView(this@TvHomeActivity).apply {
                useController = false; setShutterBackgroundColor(Color.TRANSPARENT); visibility = View.INVISIBLE
                isFocusable = false
            }
            frame.addView(previewView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else previewView = null
        addView(frame, LinearLayout.LayoutParams(dp(334), dp(188)))
        heroImg = img; heroTitle = t; heroSub = sub; heroMeta = m; heroBar = bar; heroKicker = k
    }

    /** Bouton de la vitrine : plein (blanc) pour l'action principale, translucide pour les autres. */
    private fun heroButton(label: String, primary: Boolean, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        isFocusable = true
        isClickable = true
        setPadding(dp(18), dp(8), dp(20), dp(8))
        val r = ThemeManager.btnRadius(this@TvHomeActivity).coerceAtMost(dp(22).toFloat())
        fun pill(c: Int) = android.graphics.drawable.GradientDrawable().apply { cornerRadius = r; setColor(c) }
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), pill(ThemeManager.accent))
            addState(intArrayOf(), pill(if (primary) Color.WHITE else 0x33FFFFFF))
        }
        setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(0xFF141414.toInt(), if (primary) 0xFF141414.toInt() else Color.WHITE)
        ))
        setOnClickListener { action() }
        setOnLongClickListener { heroCh?.let { itemMenu(it, Repo.recents.toList(), null) }; heroCh != null }
        setOnFocusChangeListener { v, f ->
            v.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(110).start()
            if (f && heroPinned) { heroPinned = false; heroShow(heroIdx) }
        }
    }

    private fun heroSet(title: String, sub: String, meta: String, image: Any?, kicker: String = "", video: Channel? = null, pct: Int = -1) {
        val img = heroImg ?: return
        heroTitle?.text = title
        heroSub?.text = sub
        heroMeta?.text = meta
        heroKicker?.text = kicker
        heroKicker?.visibility = if (kicker.isEmpty()) View.GONE else View.VISIBLE
        heroBar?.apply { visibility = if (pct >= 0) View.VISIBLE else View.GONE; if (pct >= 0) progress = pct }
        Glide.with(this).clear(img)
        when (image) {
            is String -> if (image.isNotBlank()) Glide.with(this).load(image).error(R.drawable.ic_tv).into(img) else img.setImageResource(R.drawable.ic_tv)
            is android.graphics.drawable.Drawable -> img.setImageDrawable(image)
            is Int -> img.setImageResource(image)
            else -> img.setImageDrawable(null)
        }
        // Aperçu en direct dans la vitrine : seulement pour une chaîne (pas une application ni un film).
        if (video != null && !video.isVod) schedulePreview(video)
        else if (sec == Sec.HOME) { handler.removeCallbacks(previewRun); pendingPreview = null; stopPlayerOnly() }
    }

    // ---------- Fils d'actualités ----------
    private val sportRe = Regex("(?i)\\b(vs|v\\.|match|botola|ligue|liga|cup|coupe|derby|football|basket|tennis|سبورت|مباراة)\\b| - ")

    /** Programmes en cours sur les chaînes connues (sans charger de grosses listes) : sport et matchs d'abord. */
    private fun nowOnAir(): List<Channel> {
        val pool = LinkedHashMap<String, Channel>()
        (FavLists.lists().flatMap { FavLists.items(it.id) } + Repo.recents).filter { !it.isVod }.forEach { pool.putIfAbsent(it.key, it) }
        for (l in viewCache.values) for (c in l) {
            if (pool.size >= 400) break
            if (!c.isVod && c.group.contains("sport", true)) pool.putIfAbsent(c.key, c)
        }
        val now = System.currentTimeMillis()
        return pool.values.mapNotNull { c -> Repo.nowNext(c).first?.takeIf { it.end > now }?.let { c to it } }
            .sortedByDescending { (c, p) -> (if (sportRe.containsMatchIn(p.title)) 2 else 0) + (if (c.group.contains("sport", true)) 1 else 0) }
            .take(24).map { it.first }
    }

    private var feedAdapter: FeedAdapter? = null

    /** Rangée des fils d'actualités (articles et vidéos), actualisée en arrière-plan toutes les 30 minutes. */
    private fun feedsRow(box: LinearLayout) {
        feedAdapter = null
        if (Feeds.list().isEmpty()) {
            tileRow(box, "📰 Fils d'actualités", listOf(LTile("＋ Ajouter des fils", "Sites d'information, chaînes YouTube, podcasts", res = R.drawable.ic_add) {
                FeedsUi.manage(this) { reshow() }
            }), "feeds")
            return
        }
        val items = Feeds.cached()
        val ad = FeedAdapter(items.take(40))
        feedAdapter = ad
        box.addView(TextView(this).apply {
            text = "📰 Fils d'actualités"
            textSize = 18f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4), dp(10), 0, dp(6))
        })
        val rv = androidx.leanback.widget.HorizontalGridView(this)
        rv.adapter = ad
        rv.setItemSpacing(dp(12))
        rv.clipToPadding = false
        rv.setPadding(dp(4), dp(6), dp(4), dp(6))
        box.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(196)))
        if (Feeds.stale()) lifecycleScope.launch {
            val fresh = withContext(Dispatchers.IO) { try { Feeds.refresh() } catch (e: Exception) { emptyList() } }
            if (fresh.isNotEmpty() && feedAdapter === ad) { ad.items = fresh.take(40); ad.notifyDataSetChanged() }
        }
    }

    private fun age(t: Long): String {
        if (t <= 0) return ""
        val m = (System.currentTimeMillis() - t) / 60000
        return when { m < 60 -> "il y a ${m.coerceAtLeast(1)} min"; m < 1440 -> "il y a ${m / 60} h"; else -> "il y a ${m / 1440} j" }
    }

    private inner class FeedAdapter(var items: List<Feeds.Item>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tile, parent, false)
            v.layoutParams.width = dp(240)
            v.background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_card)
            v.isFocusable = true
            v.findViewById<ImageView>(R.id.tile_img).scaleType = ImageView.ScaleType.CENTER_CROP
            ThemeManager.round(v.findViewById(R.id.tile_img), ThemeManager.cardRadius(this@TvHomeActivity))
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val it = items[position]
            val v = holder.itemView
            v.findViewById<TextView>(R.id.tile_name).text = it.title
            v.findViewById<TextView>(R.id.tile_sub).text = listOf(Feeds.feedTitle(it.feed), age(it.date)).filter { s -> s.isNotBlank() }.joinToString("  ·  ")
            v.findViewById<TextView>(R.id.tile_badge).text = if (it.youtubeId.isNotBlank() || it.video.isNotBlank()) "▶ VIDÉO" else "ARTICLE"
            v.findViewById<ProgressBar>(R.id.tile_progress).visibility = View.INVISIBLE
            val img = v.findViewById<ImageView>(R.id.tile_img)
            if (it.image.isNotBlank()) Glide.with(this@TvHomeActivity).load(it.image).error(R.drawable.ic_info).into(img)
            else { Glide.with(this@TvHomeActivity).clear(img); img.setImageResource(R.drawable.ic_info) }
            v.setOnClickListener { _ -> FeedsUi.open(this@TvHomeActivity, it) }
            v.setOnFocusChangeListener { x, f ->
                x.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(120).start()
                if (f) { heroPinned = true; heroSet(it.title, it.summary.take(160), listOf(Feeds.feedTitle(it.feed), age(it.date)).filter { s -> s.isNotBlank() }.joinToString("  ·  "),
                    if (it.image.isNotBlank()) it.image else R.drawable.ic_info, "📰 ACTUALITÉ") }
            }
        }
    }

    // ---------- Vitrine en carrousel (comme Oscar TV) : la dernière chaîne, puis vos favoris ----------
    private var heroList: List<Channel> = emptyList()
    private var heroIdx = 0
    private var heroDots: LinearLayout? = null
    /** Vrai quand la vitrine montre l'élément sélectionné dans une rangée (le carrousel s'arrête). */
    private var heroPinned = false
    private val heroRotate = object : Runnable {
        override fun run() {
            if (sec == Sec.HOME && !heroPinned && heroList.size > 1 && !isFinishing) heroShow(heroIdx + 1)
            handler.postDelayed(this, 9000)
        }
    }

    /** Vitrine au repos : la dernière chaîne regardée, puis les favoris (chaînes, films, séries) qui défilent. */
    private fun heroDefault() {
        val last = Repo.recents.firstOrNull()
        val favs = (FavLists.items(FavLists.DEFAULT) + FavLists.lists().filter { it.id != FavLists.DEFAULT }.flatMap { FavLists.items(it.id) })
        heroList = (listOfNotNull(last) + favs).distinctBy { it.key }.take(12)
        heroPinned = false
        heroShow(0)
        handler.removeCallbacks(heroRotate)
        handler.postDelayed(heroRotate, 9000)
    }

    private fun heroShow(i: Int) {
        val n = heroList.size
        if (n == 0) {
            heroCh = null
            val day = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(Date()).replaceFirstChar { it.uppercase() }
            heroSet("Omni TV", day, "Chaînes, films, séries et applications au même endroit", R.drawable.ic_tv,
                if (Repo.sources.isEmpty()) "BIENVENUE" else "OUVREZ DIRECT POUR COMMENCER")
            dots(0, 0)
            return
        }
        heroIdx = ((i % n) + n) % n
        val ch = heroList[heroIdx]
        heroCh = ch
        val last = heroIdx == 0 && Repo.recents.firstOrNull()?.key == ch.key
        val kicker = when {
            last && ch.isVod -> "▶ REPRENDRE"
            last -> "EN DIRECT  ·  DERNIÈRE CHAÎNE"
            ch.isVod -> "★ FAVORI  ·  " + if (ch.isSeries) "SÉRIE" else "FILM"
            else -> "★ FAVORI  ·  EN DIRECT"
        }
        // Vidéo seulement pour la dernière chaîne : les favoris défilent en images (pas de connexions en rafale).
        heroChannel(ch, null, kicker, video = last)
        dots(heroIdx, n)
    }

    private fun restartRotation() { handler.removeCallbacks(heroRotate); handler.postDelayed(heroRotate, 12_000) }

    /** Points du carrousel : celui de l'élément affiché en couleur. */
    private fun dots(cur: Int, n: Int) {
        val box = heroDots ?: return
        box.removeAllViews()
        if (n < 2) return
        for (k in 0 until n) box.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(4).toFloat(); setColor(if (k == cur) ThemeManager.accent else 0x55FFFFFF)
            }
        }, LinearLayout.LayoutParams(dp(if (k == cur) 18 else 7), dp(7)).apply { marginEnd = dp(5) })
    }

    private fun heroChannel(ch: Channel, meta: String? = null, kicker: String? = null, video: Boolean = true) {
        val now = if (ch.isVod) null else Repo.nowNext(ch).first
        val next = if (ch.isVod) null else Repo.nowNext(ch).second
        val sub = when {
            ch.isVod -> Library.progress(ch.key)?.let { "Vu à $it %" } ?: if (Library.isWatched(ch.key)) "✓ Déjà vu" else ch.group
            now != null -> "${Ui.hm(now.start)} – ${Ui.hm(now.end)}   ${now.title}"
            else -> ch.group
        }
        val pct = when {
            now != null -> (((System.currentTimeMillis() - now.start) * 100) / (now.end - now.start).coerceAtLeast(1)).toInt()
            ch.isVod -> Library.progress(ch.key) ?: -1
            else -> -1
        }
        val src = listOfNotNull(Repo.sources.firstOrNull { it.id == ch.sourceId }?.name, ch.group.ifBlank { null }).joinToString(" • ")
        heroSet(ch.name, sub, meta ?: (next?.let { "Ensuite : ${Ui.hm(it.start)}  ${it.title}" } ?: src),
            if (ch.logo.isBlank() && !ch.isVod) LetterLogo.drawable(this, ch.name) else ch.logo,
            kicker ?: if (ch.isVod) "FILM" else "EN DIRECT", if (video) ch else null, pct)
    }

    /** Assistant Google ou recherche vocale du téléviseur. */
    private fun assistant(): Boolean = listOf(
        Intent(Intent.ACTION_ASSIST), Intent("android.intent.action.VOICE_ASSIST"),
        Intent(Intent.ACTION_VOICE_COMMAND), Intent(android.speech.RecognizerIntent.ACTION_WEB_SEARCH)
    ).any { i -> try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false } }

    /** Grande carte « Reprendre » : une seule touche pour retrouver la dernière chaîne ou le dernier film. */
    private fun resumeCard(ch: Channel): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_card)
        setPadding(dp(14), dp(10), dp(18), dp(10))
        setTag(R.id.tag_key, ch.key)
        val logo = ImageView(this@TvHomeActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        if (ch.logo.isNotBlank()) com.bumptech.glide.Glide.with(this@TvHomeActivity).load(ch.logo).into(logo)
        addView(logo, LinearLayout.LayoutParams(dp(120), dp(68)).apply { marginEnd = dp(16) })
        val texts = LinearLayout(this@TvHomeActivity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this@TvHomeActivity).apply {
            text = "▶ Reprendre : ${ch.name}"
            textSize = 20f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD); isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val sub = when {
            ch.isVod -> Library.progress(ch.key)?.let { "Vu à $it % — reprise là où vous vous êtes arrêté" } ?: ch.group
            else -> Repo.nowNext(ch).first?.let { "En ce moment : ${it.title}" } ?: ch.group
        }
        texts.addView(TextView(this@TvHomeActivity).apply { text = sub; textSize = 15f; setTextColor(HINT); isSingleLine = true })
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        setOnClickListener { resumeLast() }
        setOnLongClickListener { itemMenu(ch, Repo.recents.toList(), null); true }
        setOnFocusChangeListener { x, f -> x.animate().scaleX(if (f) 1.02f else 1f).scaleY(if (f) 1.02f else 1f).setDuration(120).start() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4); bottomMargin = dp(6)
        }
    }

    private fun welcome(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(24), dp(8), 0)
        addView(TextView(this@TvHomeActivity).apply {
            text = "Bienvenue dans Omni IPTV"
            textSize = 26f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
        })
        addView(TextView(this@TvHomeActivity).apply {
            text = "Ajoutez une première source pour remplir Direct, Films et Séries."
            textSize = 17f; setTextColor(HINT); setPadding(0, dp(6), 0, dp(16))
        })
        val r = LinearLayout(this@TvHomeActivity).apply { orientation = LinearLayout.HORIZONTAL }
        r.addView(Ui.button(this@TvHomeActivity, "📡 Portail MAC (Stalker)", false) { addSource(SourceType.STALKER) })
        r.addView(Ui.button(this@TvHomeActivity, "🔑 Compte Xtream", false) { addSource(SourceType.XTREAM) })
        r.addView(Ui.button(this@TvHomeActivity, "📄 Liste M3U", false) { addSource(SourceType.M3U) })
        r.addView(Ui.button(this@TvHomeActivity, "📋 Par lots", false) { startActivity(Intent(this@TvHomeActivity, BatchImportActivity::class.java)) })
        r.addView(Ui.button(this@TvHomeActivity, "📺 TNT / satellite", false) { importTuner() })
        r.addView(Ui.button(this@TvHomeActivity, "📲 Depuis le téléphone", false) { receiveFromPhone() })
        r.addView(Ui.button(this@TvHomeActivity, "Plus…", false) { addSourceDialog() })
        addView(r)
    }

    /** Vignettes des rangées de l'accueil (agrandies au focus). */
    private inner class RowAdapter(
        val items: List<Channel>, val onClick: (Channel) -> Unit, val onLong: (Channel) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            // Les paramètres de disposition viennent de la rangée elle-même (gonflage avec le parent) :
            // on ne change que la largeur, sans les remplacer (la rangée TV exige les siens).
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tile, parent, false)
            v.layoutParams.width = dp(180)
            v.background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_card)
            v.isFocusable = true
            v.setOnFocusChangeListener { x, f -> x.animate().scaleX(if (f) 1.07f else 1f).scaleY(if (f) 1.07f else 1f).setDuration(120).start() }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val ch = items[position]
            TileAdapter.bind(this@TvHomeActivity, holder.itemView, ch, position)
            holder.itemView.setTag(R.id.tag_key, ch.key)
            holder.itemView.setOnFocusChangeListener { x, f ->
                x.animate().scaleX(if (f) 1.07f else 1f).scaleY(if (f) 1.07f else 1f).setDuration(120).start()
                if (f) { heroPinned = true; heroChannel(ch) }
            }
            holder.itemView.setOnClickListener { onClick(ch) }
            holder.itemView.setOnLongClickListener { onLong(ch); true }
        }
    }

    // ======================================================================
    // Direct : catégories | chaînes | aperçu et guide
    // ======================================================================
    private fun buildLive(): View {
        sourceChips("live")
        // Boutons dédiés : films et séries de la même source.
        val cur = selectedSource("live")
        val curSrc = Repo.sources.firstOrNull { it.id == cur }
        if (curSrc == null || hasVod(curSrc)) {
            chip("🎬 Films", false) { Prefs.setTabSource("movies", cur ?: ""); show(Sec.MOVIES); focusContent() }
            chip("🎞 Séries", false) { Prefs.setTabSource("series", cur ?: ""); show(Sec.SERIES); focusContent() }
        }
        val all = tabItems("live")
        val multi = tabSourceIds("live").size > 1
        val (groupCats, index) = categories(all, multi)
        val cats = listOf(
            Cat("Toutes les chaînes  (${fmt(all.size)})"),
            Cat("★ Favoris  (${FavLists.items(FavLists.DEFAULT).count { inTab("live", it) }})", special = "fav"),
            Cat("🕘 Récentes", special = "recent")
        ) + groupCats

        // Mur du direct : catégories | grand aperçu + programme, puis les chaînes en vignettes et la soirée de la chaîne.
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val catList = listView()
        catList.adapter = ArrayAdapter(this, R.layout.item_text, cats.map { it.label })
        row.addView(column("Catégories", catList), LinearLayout.LayoutParams(dp(205), ViewGroup.LayoutParams.MATCH_PARENT))

        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val search = searchField("Rechercher une chaîne…")
        val info = infoWall(search)
        right.addView(info.root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(176)))
        val grid = GridView(this).apply {
            numColumns = 3
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(8)
            verticalSpacing = dp(8)
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            setDrawSelectorOnTop(false)
            choiceMode = GridView.CHOICE_MODE_SINGLE
            isVerticalScrollBarEnabled = true
            clipToPadding = false
            setPadding(dp(2), dp(6), dp(2), dp(6))
        }
        val adapter = LiveTileAdapter(this, emptyList())
        grid.adapter = adapter
        right.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })
        val epg = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        right.addView(epg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)).apply { topMargin = dp(4) })
        row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(12) })
        liveList = grid

        var cat = cats[0]
        fun refreshList() {
            val q = EpgNorm.norm(search.text.toString())
            var l = catItems(cat, all, index, "live")
            if (q.isNotEmpty()) l = (if (cat.sid == null && cat.special == null) all else l).filter { EpgNorm.norm(it.name).contains(q) }
            liveShown = l
            adapter.items = l
            adapter.notifyDataSetChanged()
            status.text = "${cat.label.substringBefore("  (")} • ${fmt(l.size)} chaîne(s) en direct" +
                if (q.isNotEmpty()) " • recherche « ${search.text} »" else "  •  Tapez un numéro pour zapper • ☰ ou OK maintenu : options"
            if (l.isEmpty()) { info.clear(if (all.isEmpty()) emptyText("live") else "Aucune chaîne."); epgStrip(epg, null) }
            else { info.show(l[0]); epgStrip(epg, l[0]) }
        }
        val catRun = Runnable { refreshList() }
        catList.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val c = cats.getOrNull(pos) ?: return
                if (c == cat) return
                cat = c
                handler.removeCallbacks(catRun); handler.postDelayed(catRun, 220)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        catList.setOnItemClickListener { _, _, pos, _ -> cat = cats[pos]; refreshList(); grid.requestFocus() }
        catList.setOnItemLongClickListener { _, _, pos, _ -> cats[pos].let { c -> if (c.sid != null) groupMenu(c.sid, c.group!!, "live") }; true }
        grid.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                liveShown.getOrNull(pos)?.let { info.show(it); schedulePreview(it); epgStrip(epg, it) }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        grid.setOnItemClickListener { _, _, pos, _ -> liveShown.getOrNull(pos)?.let { play(it, liveShown) } }
        grid.setOnItemLongClickListener { _, _, pos, _ -> liveShown.getOrNull(pos)?.let { itemMenu(it, liveShown, null) }; true }
        search.addTextChangedListener(watcher { handler.removeCallbacks(catRun); handler.postDelayed(catRun, 300) })
        // Flèche gauche dans la première colonne : retour aux catégories (ailleurs : vignette de gauche).
        leftTo(grid, { catList }, { grid.selectedItemPosition < 0 || grid.selectedItemPosition % grid.numColumns == 0 })
        leftTo(catList, { toRail() })
        refreshList()
        if (all.isEmpty()) info.clear(emptyText("live"))
        return row
    }

    /** Haut du mur du direct : grand aperçu à gauche, programme et recherche à droite. */
    private fun infoWall(search: EditText): Info {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_tile)
            setPadding(dp(8), dp(8), dp(14), dp(8))
        }
        ThemeManager.round(root, ThemeManager.cardRadius(this))
        val info = Info(root)
        ThemeManager.round(info.frame, ThemeManager.cardRadius(this))
        info.frame.addView(info.logo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(dp(50), dp(34), dp(50), dp(34))
        })
        if (Prefs.livePreview) {
            previewView = PlayerView(this).apply {
                useController = false; setShutterBackgroundColor(Color.TRANSPARENT); visibility = View.INVISIBLE; isFocusable = false
            }
            info.frame.addView(previewView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else previewView = null
        root.addView(info.frame, LinearLayout.LayoutParams(dp(285), ViewGroup.LayoutParams.MATCH_PARENT).apply { marginEnd = dp(16) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(header("Aperçu"))
        info.name.textSize = 22f
        info.name.maxLines = 1
        texts.addView(info.name)
        texts.addView(info.now)
        texts.addView(info.bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(4); bottomMargin = dp(4) })
        info.desc.maxLines = 2
        texts.addView(info.desc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        texts.addView(info.next)
        texts.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        return info
    }

    /** Bas du mur : la soirée de la chaîne sélectionnée, programme en cours en couleur. */
    private fun epgStrip(box: LinearLayout, ch: Channel?) {
        box.removeAllViews()
        val progs = ch?.let { try { Repo.programmes(it).take(4) } catch (e: Exception) { emptyList() } } ?: emptyList()
        if (ch == null || progs.isEmpty()) {
            box.addView(text(14f, HINT, false).apply {
                text = if (ch == null) "" else "${ch.name} : pas de guide TV pour cette chaîne  •  OK : regarder  •  OK maintenu : ★ favori, options"
                setPadding(dp(6), 0, 0, 0)
            })
            return
        }
        val now = System.currentTimeMillis()
        for ((i, pr) in progs.withIndex()) {
            val on = pr.start <= now && pr.end > now
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(4), dp(12), dp(4))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = ThemeManager.btnRadius(this@TvHomeActivity).coerceAtMost(dp(14).toFloat())
                    setColor(if (on) ThemeManager.accent else 0x24FFFFFF)
                }
            }
            val ink = if (on) 0xFF1B1203.toInt() else Color.WHITE
            cell.addView(text(12f, if (on) ink else HINT, true).apply { text = Ui.hm(pr.start) + if (on) " · en cours" else ""; maxLines = 1 })
            cell.addView(text(14f, ink, on).apply { text = pr.title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            box.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, if (on) 1.4f else 1f).apply { if (i > 0) marginStart = dp(6) })
        }
    }

    /** Panneau de droite : aperçu vidéo, programme en cours et suivant. */
    private inner class Info(val root: LinearLayout) {
        val frame = FrameLayout(this@TvHomeActivity).apply { setBackgroundColor(Color.BLACK) }
        val logo = ImageView(this@TvHomeActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val name = text(19f, Color.WHITE, true)
        val now = text(16f, Color.WHITE, false)
        val bar = ProgressBar(this@TvHomeActivity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val desc = text(14f, HINT, false).apply { maxLines = 6 }
        val next = text(14f, HINT, false)

        fun show(ch: Channel) {
            name.text = ch.name
            val (n, nx) = Repo.nowNext(ch)
            if (n != null) {
                now.text = "${Ui.hm(n.start)} – ${Ui.hm(n.end)}  ${n.title}"
                val t = System.currentTimeMillis()
                bar.progress = (((t - n.start) * 100) / (n.end - n.start).coerceAtLeast(1)).toInt()
                bar.visibility = View.VISIBLE
                desc.text = n.desc
            } else {
                now.text = ch.group
                bar.visibility = View.INVISIBLE
                desc.text = "Pas de guide TV pour cette chaîne."
            }
            next.text = nx?.let { "Ensuite : ${Ui.hm(it.start)}  ${it.title}" } ?: ""
            if (preview == null || previewKey != ch.key) {
                previewView?.visibility = View.INVISIBLE
                logo.visibility = View.VISIBLE
                LetterLogo.into(this@TvHomeActivity, logo, ch)
            }
        }

        fun clear(msg: String) {
            name.text = ""; now.text = ""; next.text = ""; desc.text = msg; bar.visibility = View.INVISIBLE
            logo.setImageResource(R.drawable.ic_tv)
        }
    }

    private fun infoPanel(): Info {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_card)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val info = Info(root)
        info.frame.addView(info.logo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(dp(40), dp(30), dp(40), dp(30))
        })
        if (Prefs.livePreview) {
            previewView = PlayerView(this).apply {
                useController = false; setShutterBackgroundColor(Color.TRANSPARENT); visibility = View.INVISIBLE
            }
            info.frame.addView(previewView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else previewView = null
        root.addView(info.frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(149)))
        root.addView(info.name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        root.addView(info.now)
        root.addView(info.bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(4); bottomMargin = dp(6) })
        root.addView(info.desc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(info.next)
        root.addView(text(12f, HINT, false).apply {
            text = "OK : plein écran   •   Appui long : options"; setPadding(0, dp(6), 0, 0)
        })
        return info
    }

    // ---------- Aperçu vidéo ----------
    private fun schedulePreview(ch: Channel) {
        if (previewView == null || !(if (sec == Sec.HOME) Prefs.heroPreview else Prefs.livePreview)) return
        pendingPreview = ch
        handler.removeCallbacks(previewRun)
        handler.postDelayed(previewRun, 900)
    }

    private fun startPreview() {
        val ch = pendingPreview ?: return
        if (ch.key == previewKey || (sec != Sec.LIVE && sec != Sec.HOME)) return
        if (ch.isVod || ch.url.startsWith("tuner:") || Prefs.isLocked(ch)) { stopPlayerOnly(); return }
        previewKey = ch.key
        lifecycleScope.launch {
            try {
                val url = StreamResolver.resolve(ch)
                if (previewKey != ch.key || (sec != Sec.LIVE && sec != Sec.HOME) || isFinishing) return@launch
                val p = preview ?: PlayerFactory.create(this@TvHomeActivity, preview = true).also { pl ->
                    preview = pl
                    pl.addListener(object : androidx.media3.common.Player.Listener {
                        override fun onRenderedFirstFrame() { previewView?.visibility = View.VISIBLE }
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            previewView?.visibility = View.INVISIBLE
                            status.text = "Aperçu indisponible (${error.errorCodeName}) — OK pour essayer en plein écran"
                        }
                    })
                }
                previewView?.player = p
                // Vitrine de l'accueil : image seule, sans piste son (même les sons envoyés tels quels à l'ampli restent muets).
                p.volume = if (sec == Sec.HOME) 0f else 1f
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, sec == Sec.HOME).build()
                PlayerFactory.play(this@TvHomeActivity, p, url, StreamResolver.userAgent(ch), ch.referer,
                    forceHls = StreamResolver.looksHls(url), headers = StreamResolver.headers(ch))
            } catch (e: Throwable) {
                if (e is OutOfMemoryError) { stopPreview(); com.elarbi.omniiptv.data.CrashLog.record("Aperçu", e) }
                if (previewKey == ch.key) status.text = "Aperçu indisponible : ${e.message}"
            }
        }
    }

    private fun stopPlayerOnly() {
        previewKey = ""
        previewView?.visibility = View.INVISIBLE
        preview?.stop()
    }

    private fun stopPreview() {
        handler.removeCallbacks(previewRun)
        previewKey = ""
        pendingPreview = null
        previewView?.visibility = View.INVISIBLE
        previewView?.player = null
        preview?.release()
        preview = null
    }

    // ======================================================================
    // Films et Séries : catégories | affiches
    // ======================================================================
    private fun buildVod(series: Boolean): View {
        val tab = if (series) "series" else "movies"
        sourceChips(tab)
        val all = tabItems(tab)
        val multi = tabSourceIds(tab).size > 1
        val (groupCats, index) = categories(all, multi)
        val cats = listOf(Cat("Tout  (${fmt(all.size)})"), Cat("★ Favoris", special = "fav")) +
            (if (!series) listOf(Cat("▶ En cours", special = "resume")) else emptyList()) + groupCats

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val catList = listView()
        catList.adapter = ArrayAdapter(this, R.layout.item_text, cats.map { it.label })
        row.addView(column("Catégories", catList), LinearLayout.LayoutParams(dp(260), ViewGroup.LayoutParams.MATCH_PARENT))
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val search = searchField(if (series) "Rechercher une série…" else "Rechercher un film…")
        right.addView(search)
        val grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(160)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(10)
            verticalSpacing = dp(10)
            selector = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_card)
            setDrawSelectorOnTop(true)
            clipToPadding = false
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val adapter = TileAdapter(this, emptyList())
        grid.adapter = adapter
        right.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val empty = text(18f, HINT, false).apply { setPadding(dp(8), dp(30), dp(8), 0) }
        right.addView(empty)
        row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(14) })

        var cat = cats[0]
        var shown: List<Channel> = emptyList()
        fun refresh() {
            val q = EpgNorm.norm(search.text.toString())
            var l = if (cat.special == "resume") Library.resume.values.filter { inTab(tab, it) } else catItems(cat, all, index, tab)
            if (q.isNotEmpty()) l = (if (cat.sid == null && cat.special == null) all else l).filter { EpgNorm.norm(it.name).contains(q) }
            shown = l
            adapter.items = l
            adapter.notifyDataSetChanged()
            empty.visibility = if (l.isEmpty()) View.VISIBLE else View.GONE
            empty.text = if (all.isEmpty()) emptyText(tab) else "Aucun résultat."
            status.text = "${cat.label.substringBefore("  (")} • ${fmt(l.size)} ${if (series) "série(s)" else "film(s)"}" +
                if (q.isNotEmpty()) " • recherche « ${search.text} »" else "  •  Menu ou OK maintenu : options"
        }
        val run = Runnable { refresh() }
        catList.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val c = cats.getOrNull(pos) ?: return
                if (c == cat) return
                cat = c
                handler.removeCallbacks(run); handler.postDelayed(run, 220)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        catList.setOnItemClickListener { _, _, pos, _ -> cat = cats[pos]; refresh(); grid.requestFocus() }
        catList.setOnItemLongClickListener { _, _, pos, _ -> cats[pos].let { c -> if (c.sid != null) groupMenu(c.sid, c.group!!, tab) }; true }
        grid.setOnItemClickListener { _, _, pos, _ -> shown.getOrNull(pos)?.let { play(it, shown) } }
        grid.setOnItemLongClickListener { _, _, pos, _ -> shown.getOrNull(pos)?.let { itemMenu(it, shown, null) }; true }
        search.addTextChangedListener(watcher { handler.removeCallbacks(run); handler.postDelayed(run, 300) })
        leftTo(grid, { catList }) { grid.selectedItemPosition <= 0 || grid.selectedItemPosition % grid.numColumns.coerceAtLeast(1) == 0 }
        leftTo(catList, { toRail() })
        refresh()
        return row
    }

    // ======================================================================
    // Mes listes : plusieurs listes de favoris
    // ======================================================================
    private fun buildFav(): View {
        val lists = FavLists.lists()
        val cur = lists.firstOrNull { it.id == Prefs.favList } ?: lists[0]
        for (l in lists) {
            chip("★ ${l.name}  ${FavLists.count(l.id)}", l.id == cur.id, onLong = { listMenu(l) }) {
                Prefs.favList = l.id; reshow()
            }
        }
        chip("＋ Nouvelle liste", false) {
            askText("Nouvelle liste de favoris", "") { n -> val l = FavLists.create(n); Prefs.favList = l.id; reshow() }
        }
        chip("✎ Gérer « ${cur.name} »", false) { listMenu(cur) }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val items = FavLists.items(cur.id)
        status.text = "« ${cur.name} » • ${items.size} élément(s)  •  Menu ou OK maintenu sur un élément : déplacer, retirer, copier dans une autre liste"
        if (items.isEmpty()) {
            box.addView(text(18f, HINT, false).apply {
                text = "Cette liste est vide.\n\nDans Direct, Films ou Séries, faites un appui long sur une chaîne ou un film, " +
                    "puis « Ajouter à une liste de favoris ». Vous pouvez créer autant de listes que vous voulez " +
                    "(Sport, Enfants, Info, Cinéma…) avec « ＋ Nouvelle liste »."
                setPadding(dp(8), dp(24), dp(8), 0)
            })
            return box
        }
        val list = listView()
        val adapter = ChannelRowAdapter(this, items)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> items.getOrNull(pos)?.let { play(it, items) } }
        list.setOnItemLongClickListener { _, _, pos, _ -> items.getOrNull(pos)?.let { itemMenu(it, items, cur.id) }; true }
        leftTo(list, { toRail() })
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return box
    }

    private fun listMenu(l: FavLists.FavList) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "▶ Lire la liste" to { FavLists.items(l.id).firstOrNull()?.let { play(it, FavLists.items(l.id)) } }
        opts += "📺 Afficher sur l'accueil du téléviseur" to { homeRow("fav", l.id, "Omni · ${l.name}") }
        if (l.id != FavLists.DEFAULT) {
            opts += "✎ Renommer" to { askText("Renommer la liste", l.name) { FavLists.rename(l.id, it); reshow() } }
            opts += "↑ Placer plus haut" to { FavLists.moveList(l.id, -1); reshow() }
            opts += "↓ Placer plus bas" to { FavLists.moveList(l.id, 1); reshow() }
            opts += "🗑 Supprimer la liste" to {
                confirm("Supprimer la liste « ${l.name} » ?") { FavLists.delete(l.id); Prefs.favList = FavLists.DEFAULT; reshow() }
            }
        }
        opts += "🗑 Vider la liste" to {
            confirm("Retirer tous les éléments de « ${l.name} » ?") {
                FavLists.items(l.id).forEach { FavLists.remove(l.id, it.key) }; reshow()
            }
        }
        menu(l.name, opts)
    }

    // ======================================================================
    // Gestion des listes : sources | catégories | chaînes
    // ======================================================================
    private fun buildManager(): View {
        val sources = Repo.sources
        if (sources.isEmpty()) return welcome()
        if (mgrSource == null || sources.none { it.id == mgrSource }) mgrSource = sources[0].id
        val sid = mgrSource!!
        val src = sources.first { it.id == sid }
        chip("↻ Actualiser", false) { refreshSources(listOf(src)) }
        if (src.type == SourceType.M3U || src.type == SourceType.XTREAM || src.type == SourceType.STALKER)
            chip("✎ Modifier le serveur", false) { SourcePicker.edit(this, sid) }
        chip("Outils avancés (logos, guide)", false) {
            startActivity(Intent(this, ChannelManagerActivity::class.java).putExtra("source", sid))
        }
        chip("Réinitialiser", false) {
            confirm("Annuler toutes les personnalisations de « ${src.name} » (noms, ordre, catégories masquées) ?") {
                Edits.reset(sid); invalidate(sid)
            }
        }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        // 1. Sources
        val srcList = listView()
        srcList.adapter = ArrayAdapter(this, R.layout.item_text, sources.map { "${typeIcon(it.type)} ${it.name}" })
        row.addView(column("Sources", srcList), LinearLayout.LayoutParams(dp(220), ViewGroup.LayoutParams.MATCH_PARENT))

        // 2. Catégories (y compris masquées) groupées par section
        val full = fullCache[sid] ?: emptyList()
        val sections = listOf("live" to "📺", "movies" to "🎬", "series" to "🎞")
        data class G(val tab: String, val group: String, val count: Int)
        val groups = ArrayList<G>()
        for ((tab, _) in sections) {
            val idx = LinkedHashMap<String, Int>()
            for (c in full) if (inTab(tab, c)) idx[c.group] = (idx[c.group] ?: 0) + 1
            idx.forEach { (g, n) -> groups += G(tab, g, n) }
        }
        val groupLabels = groups.map { g ->
            val icon = sections.first { it.first == g.tab }.second
            val hidden = if (Edits.isGroupHidden(sid, g.group)) "🚫 " else ""
            val lock = if (g.group in Prefs.lockedGroups) "🔒 " else ""
            val moving = if (movingGroup == g.tab to g.group) "↕ " else ""
            "$moving$icon $hidden$lock${g.group.removePrefix("Films · ").removePrefix("Séries · ")}  (${fmt(g.count)})"
        }
        val grpFilter = searchField("Filtrer les catégories…")
        val grpList = listView()
        var visibleGroups: List<G> = groups
        fun fillGroups() {
            val q = EpgNorm.norm(grpFilter.text.toString())
            val pairs = groups.indices.filter { q.isEmpty() || EpgNorm.norm(groupLabels[it]).contains(q) }
            visibleGroups = pairs.map { groups[it] }
            mgrVisible = visibleGroups.map { it.tab to it.group }
            grpList.adapter = ArrayAdapter(this, R.layout.item_text, pairs.map { groupLabels[it] })
        }
        fillGroups()
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mid.addView(header("Catégories • OK : options"))
        mid.addView(grpFilter)
        mid.addView(grpList, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        row.addView(mid, LinearLayout.LayoutParams(dp(330), ViewGroup.LayoutParams.MATCH_PARENT).apply { marginStart = dp(12) })

        // 3. Chaînes de la catégorie
        val chList = listView()
        var chans: List<Channel> = emptyList()
        fun fillChannels(g: G?) {
            chans = if (g == null) emptyList() else full.filter { it.group == g.group && inTab(g.tab, it) }
            val hiddenKeys = chans.filter { Edits.isHidden(it) }.map { it.key }.toHashSet()
            chList.adapter = ArrayAdapter(this, R.layout.item_text, chans.mapIndexed { i, c ->
                "${i + 1}. ${c.name}" + (if (c.key in hiddenKeys) "  🚫" else "") +
                    (if (FavLists.containing(c.key).isNotEmpty()) "  ★" else "")
            })
            status.text = "${src.name} • ${g?.group ?: "choisissez une catégorie"} • ${chans.size} élément(s)" +
                "  •  🚫 masqué  🔒 verrouillé  ★ dans une liste"
        }
        row.addView(column("Chaînes, films, séries • OK : options", chList),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(12) })

        srcList.setSelection(sources.indexOfFirst { it.id == sid })
        srcList.setOnItemClickListener { _, _, pos, _ -> mgrSource = sources[pos].id; mgrGroup = null; show(Sec.LISTS); focusContent() }
        grpList.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                visibleGroups.getOrNull(pos)?.let { g -> mgrGroup = g.group; fillChannels(g) }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        grpList.setOnItemClickListener { _, _, pos, _ ->
            if (movingGroup != null) return@setOnItemClickListener
            visibleGroups.getOrNull(pos)?.let { g -> mgrGroup = g.group; fillChannels(g); groupMenu(sid, g.group, g.tab) }
        }
        chList.setOnItemClickListener { _, _, pos, _ -> chans.getOrNull(pos)?.let { managerChannelMenu(it, chans) } }
        chList.setOnItemLongClickListener { _, _, pos, _ -> chans.getOrNull(pos)?.let { managerChannelMenu(it, chans) }; true }
        grpFilter.addTextChangedListener(watcher { fillGroups() })
        leftTo(chList, { grpList })
        leftTo(srcList, { toRail() })
        // Catégories : touche gauche → sources ; en mode déplacement, ↑/↓ déplacent la catégorie, OK termine.
        grpList.setOnKeyListener { _, code, ev ->
            val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
            if (ev.action == KeyEvent.ACTION_UP) {
                if (ok && swallowOkUp) { swallowOkUp = false; return@setOnKeyListener true }
                return@setOnKeyListener movingGroup != null
            }
            val mg = movingGroup
            when {
                mg != null -> {
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_UP -> moveGroupInTab(sid, mg.first, mg.second, -1)
                        KeyEvent.KEYCODE_DPAD_DOWN -> moveGroupInTab(sid, mg.first, mg.second, 1)
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK,
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (ok) swallowOkUp = true
                            movingGroup = null
                            mgrGroup = mg.second
                            refreshManager()
                            Ui.toast(this, "Ordre des catégories enregistré")
                        }
                    }
                    true
                }
                code == KeyEvent.KEYCODE_DPAD_LEFT -> { srcList.requestFocus(); true }
                else -> false
            }
        }
        mgrGrpList = grpList
        val mg = movingGroup
        val start = keepGroupIndex?.coerceIn(0, (visibleGroups.size - 1).coerceAtLeast(0))
            ?: (if (mg != null) visibleGroups.indexOfFirst { it.tab == mg.first && it.group == mg.second }
                else visibleGroups.indexOfFirst { it.group == mgrGroup }).coerceAtLeast(0)
        keepGroupIndex = null
        visibleGroups.getOrNull(start)?.let { mgrGroup = it.group; fillChannels(it); grpList.setSelection(start) } ?: fillChannels(null)
        if (mg != null) status.text = "↕ Déplacement de « ${mg.second} » : ↑ / ↓ pour déplacer, OK pour terminer"
        return row
    }

    /** Ordre actuel des catégories d'une source (d'après la liste en mémoire, déjà triée). */
    private fun orderOf(sid: String): List<String> =
        (fullCache[sid] ?: viewCache[sid] ?: emptyList()).asSequence().map { it.group }.distinct().toList()

    /**
     * Déplace une catégorie parmi celles de sa section (Direct, Films ou Séries), sans recalculer toute la liste :
     * l'ordre est enregistré et les listes en mémoire sont simplement retriées.
     */
    private fun moveGroupInTab(sid: String, tab: String, g: String, delta: Int) {
        val inTabOrder = (fullCache[sid] ?: viewCache[sid] ?: emptyList()).asSequence()
            .filter { inTab(tab, it) }.map { it.group }.distinct().toList()
        val i = inTabOrder.indexOf(g)
        if (i < 0) return
        val j = (i + delta).coerceIn(0, inTabOrder.size - 1)
        if (i == j) return
        val global = orderOf(sid).toMutableList()
        val anchor = inTabOrder[j]
        global.remove(g)
        val ai = global.indexOf(anchor)
        if (ai < 0) return
        global.add(if (delta < 0) ai else ai + 1, g)
        Edits.setGroupOrder(sid, global)
        reorderCached(sid, global)
        refreshManager()
    }

    private fun reorderCached(sid: String, order: List<String>) {
        val idx = HashMap<String, Int>(order.size * 2)
        order.forEachIndexed { n, g -> idx[g] = n }
        fullCache[sid]?.let { l -> fullCache[sid] = l.sortedBy { idx[it.group] ?: Int.MAX_VALUE } }
        viewCache[sid]?.let { l -> viewCache[sid] = l.sortedBy { idx[it.group] ?: Int.MAX_VALUE } }
    }

    /** Réaffiche la section sans recharger les listes, en gardant le curseur sur les catégories. */
    private fun refreshManager() {
        builtVersion = Repo.version
        val inGroups = sec == Sec.LISTS
        show(sec)
        if (inGroups) handler.post { mgrGrpList?.requestFocus() } else focusContent()
    }

    /** Réaffiche après une modification ; [sid] : source dont la liste personnalisée a changé. */
    private fun invalidate(sid: String? = null) {
        Repo.bump()
        builtVersion = Repo.version
        if (sid != null) dropCache(sid)
        val f = currentFocus
        show(sec)
        if (f != null && f.parent === rail) railItems[sec]?.requestFocus() else focusContent()
    }

    /** Options d'une catégorie (masquer, renommer, ordre, verrou, favoris). */
    private fun groupMenu(sid: String, g: String, tab: String = "live") {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        val hidden = Edits.isGroupHidden(sid, g)
        opts += (if (hidden) "👁 Afficher la catégorie" else "🚫 Masquer la catégorie") to { Edits.toggleGroupHidden(sid, g); invalidate(sid) }
        opts += "✎ Renommer la catégorie" to {
            askText("Renommer « $g »", g) { n -> Edits.renameGroup(sid, g, n); mgrGroup = n; invalidate(sid) }
        }
        opts += "↕ Déplacer avec les flèches (OK pour terminer)" to {
            movingGroup = tab to g
            mgrSource = sid
            mgrGroup = g
            if (sec != Sec.LISTS) show(Sec.LISTS)
            refreshManager()
        }
        opts += "↑ Monter d'un cran" to { mgrGroup = g; moveGroupInTab(sid, tab, g, -1) }
        opts += "↓ Descendre d'un cran" to { mgrGroup = g; moveGroupInTab(sid, tab, g, 1) }
        // Le curseur reste à la même place : on peut envoyer les catégories voisines l'une après l'autre.
        opts += "⇈ Placer en tête (le curseur reste ici)" to {
            keepGroupIndex = mgrVisible.indexOf(tab to g).takeIf { it >= 0 }
            moveGroupInTab(sid, tab, g, -100_000)
        }
        opts += "⇊ Placer en fin (le curseur reste ici)" to {
            keepGroupIndex = mgrVisible.indexOf(tab to g).takeIf { it >= 0 }
            moveGroupInTab(sid, tab, g, 100_000)
        }
        val locked = g in Prefs.lockedGroups
        opts += (if (locked) "🔓 Déverrouiller (code parental)" else "🔒 Verrouiller (code parental)") to {
            fun go() {
                Prefs.lockedGroups = if (locked) Prefs.lockedGroups - g else Prefs.lockedGroups + g
                if (Prefs.pin.isBlank() && !locked) Ui.toast(this, "Définissez un code dans Réglages > Contrôle parental pour activer le verrou.")
                invalidate()
            }
            if (locked) Ui.askPin(this) { go() } else go()
        }
        opts += "📺 Afficher sur l'accueil du téléviseur" to {
            homeRow("group", sid + "\u0001" + g, "Omni · " + g.removePrefix("Films · ").removePrefix("Séries · "))
        }
        opts += "★ Ajouter toute la catégorie à une liste…" to {
            val items = (try { Edits.view(sid) } catch (e: Exception) { emptyList() }).filter { it.group == g }
            chooseList("Ajouter ${items.size} élément(s) à…") { id -> FavLists.add(id, items); Ui.toast(this, "Ajouté à « ${FavLists.name(id)} »") }
        }
        menu(g, opts)
    }

    private fun managerChannelMenu(ch: Channel, list: List<Channel>) {
        val sid = ch.sourceId
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "▶ Lire" to { play(ch, list.filter { !Edits.isHidden(it) }) }
        opts += "★ Listes de favoris…" to { favDialog(ch) }
        opts += "✎ Renommer" to { askText("Nom affiché", ch.name) { n -> Edits.update(sid, ch.key) { it.name = n }; invalidate(sid) } }
        val hidden = Edits.isHidden(ch)
        opts += (if (hidden) "👁 Afficher" else "🚫 Masquer") to { Edits.update(sid, ch.key) { it.hidden = !hidden }; invalidate(sid) }
        opts += "↑ Monter" to { Edits.moveChannel(sid, ch.key, -1); invalidate(sid) }
        opts += "↓ Descendre" to { Edits.moveChannel(sid, ch.key, 1); invalidate(sid) }
        opts += "⇈ Placer en tête de la catégorie" to { Edits.moveChannel(sid, ch.key, -10_000); invalidate(sid) }
        opts += "➜ Changer de catégorie…" to { moveToGroup(ch) }
        opts += "🖼 Logo (adresse d'image)…" to {
            askText("Adresse du logo", ch.logo) { u -> Edits.update(sid, ch.key) { it.logo = u.ifBlank { null } }; invalidate(sid) }
        }
        opts += "↺ Réinitialiser cet élément" to { Edits.clear(sid, ch.key); invalidate(sid) }
        menu(ch.name, opts)
    }

    private fun moveToGroup(ch: Channel) {
        val groups = (try { Edits.groups(ch.sourceId) } catch (e: Exception) { emptyList() })
        val labels = groups + "＋ Nouvelle catégorie…"
        AlertDialog.Builder(this).setTitle("Déplacer « ${ch.name} » vers")
            .setItems(labels.toTypedArray()) { _, w ->
                if (w == groups.size) askText("Nom de la nouvelle catégorie", "") { n ->
                    Edits.update(ch.sourceId, ch.key) { it.group = n }; invalidate(ch.sourceId)
                } else { Edits.update(ch.sourceId, ch.key) { it.group = groups[w] }; invalidate(ch.sourceId) }
            }.setNegativeButton("Annuler", null).show()
    }

    // ======================================================================
    // Sources : ajouter, modifier, supprimer, actualiser
    // ======================================================================
    private fun buildSources(): View {
        chip("＋ Ajouter une source", false) { addSourceDialog() }
        chip("📋 Ajouter par lots", false) { startActivity(Intent(this, BatchImportActivity::class.java)) }
        chip(if (Repo.sources.any { it.id == TunerSource.ID }) "📺 Actualiser TNT / satellite" else "📺 Chaînes TNT / satellite", false) { importTuner() }
        chip("📲 Recevoir du téléphone", false) { receiveFromPhone() }
        chip("↻ Tout actualiser", false) { refreshAll(onlyShown = false) }
        chip("♻ Libérer de l'espace", false) { freeSpace() }
        chip("📥 Alléger : catégories à télécharger", false) { lightenSources() }
        chip("📶 Tester les sources", false) { startActivity(Intent(this, DiagnosticActivity::class.java).putExtra("mode", "sources")) }
        chip("Dépôts", false) { startActivity(Intent(this, ReposActivity::class.java)) }
        chip("Listes gratuites", false) { startActivity(Intent(this, FreeSearchActivity::class.java)) }
        val sources = Repo.sources
        status.text = "${sources.size} source(s)  •  OK : chaînes en direct  •  ☰ ou OK maintenu : films, séries, actualiser, modifier…"
        lifecycleScope.launch {
            val st = withContext(Dispatchers.IO) { Repo.storage() }
            if (sec == Sec.SOURCES) status.text = "${sources.size} source(s)  •  Stockage : ${st.free / 1048576} Mo libres  •  " +
                "listes ${st.lists / 1048576} Mo, guides TV ${st.guides / 1048576} Mo, images ${st.images / 1048576} Mo"
        }
        if (sources.isEmpty()) return welcome()
        val list = listView()
        list.adapter = object : BaseAdapter() {
            override fun getCount() = sources.size
            override fun getItem(p: Int): Any = sources[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
                val s = sources[p]
                val v = (cv as? LinearLayout) ?: LinearLayout(this@TvHomeActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_item)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    addView(text(19f, Color.WHITE, true))
                    addView(text(14f, HINT, false))
                    addView(text(13f, HINT, false))
                }
                val all = viewCache[s.id]
                val inAll = s.id !in Prefs.hiddenSources
                val liveOnly = s.id in Prefs.liveOnlySources
                (v.getChildAt(0) as TextView).text = "${typeIcon(s.type)}  ${s.name}" +
                    (if (!inAll) "   (hors « Toutes les sources »)" else "") + (if (liveOnly) "   (chaînes seulement)" else "")
                (v.getChildAt(1) as TextView).text = "${s.typeLabel}  •  " + if (all != null)
                    "${fmt(all.count { !it.isVod })} chaînes  •  ${fmt(all.count { it.isMovie })} films  •  ${fmt(all.count { it.isSeries })} séries"
                else "liste enregistrée : ${Repo.listFileSize(s.id) / 1024} Ko (chargée à l'ouverture de Direct, Films ou Séries)"
                val last = Repo.lastRefresh(s.id)
                (v.getChildAt(2) as TextView).text = (if (last > 0) "Mise à jour : " +
                    SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE).format(Date(last)) else "Jamais actualisée") +
                    com.elarbi.omniiptv.data.CatFilter.summary(s.id).let { if (it.isNotBlank()) "  •  📥 $it" else "" } +
                    Repo.lastDiff(s.id).let { if (it.isNotBlank()) "  •  $it" else "" }
                return v
            }
        }
        list.setOnItemClickListener { _, _, pos, _ -> openLive(sources[pos]) }
        list.setOnItemLongClickListener { _, _, pos, _ -> sourceMenu(sources[pos]); true }
        leftTo(list, { toRail() })
        return list
    }

    /** Choisir une source = ses chaînes en direct, tout de suite. */
    private fun openLive(s: Source) {
        Prefs.setTabSource("live", s.id); Repo.activeSourceId = s.id; show(Sec.LIVE); focusContent()
    }

    private fun hasVod(s: Source) = s.type == SourceType.XTREAM || s.type == SourceType.STALKER || s.type == SourceType.M3U

    private fun sourceMenu(s: Source) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "📺 Ouvrir dans Direct" to { Prefs.setTabSource("live", s.id); Repo.activeSourceId = s.id; show(Sec.LIVE); focusContent() }
        if (s.type == SourceType.XTREAM || s.type == SourceType.STALKER || s.type == SourceType.M3U) {
            opts += "🎬 Ouvrir dans Films" to { Prefs.setTabSource("movies", s.id); show(Sec.MOVIES); focusContent() }
            opts += "🎞 Ouvrir dans Séries" to { Prefs.setTabSource("series", s.id); show(Sec.SERIES); focusContent() }
        }
        opts += "↻ Actualiser chaînes et guide TV" to { refreshSources(listOf(s)) }
        opts += "🖼 Chercher les logos manquants (par le nom)" to {
            status.text = "Recherche des logos de « ${s.name} »…"
            lifecycleScope.launch {
                val n = try { com.elarbi.omniiptv.data.LogoFinder.fill(s.id) } catch (e: Exception) { -1 }
                if (n > 0) { Repo.bump(); invalidate(s.id) }
                Ui.toast(this@TvHomeActivity, when { n < 0 -> "Base de logos injoignable : vérifiez la connexion."; n == 0 -> "Aucun nouveau logo trouvé."; else -> "$n logos ajoutés." })
            }
        }
        opts += "✎ Modifier (serveur, identifiants, MAC, nom)" to {
            if (s.type == SourceType.YOUTUBE) startActivity(Intent(this, YoutubeActivity::class.java)) else SourcePicker.edit(this, s.id)
        }
        val inAll = s.id !in Prefs.hiddenSources
        opts += (if (inAll) "Exclure de « Toutes les sources »" else "Inclure dans « Toutes les sources »") to {
            Prefs.hiddenSources = if (inAll) Prefs.hiddenSources + s.id else Prefs.hiddenSources - s.id
            invalidate()
        }
        opts += "🗂 Gérer les catégories et chaînes" to { mgrSource = s.id; mgrGroup = null; show(Sec.LISTS); focusContent() }
        if (CategoryFilterUi.supported(s)) opts += ("📥 Catégories à télécharger (alléger la liste)" +
            com.elarbi.omniiptv.data.CatFilter.summary(s.id).let { if (it.isNotBlank()) " — $it" else "" }) to { chooseCategories(s) }
        if (s.type == SourceType.XTREAM || s.type == SourceType.STALKER || s.type == SourceType.M3U) {
            val liveOnly = s.id in Prefs.liveOnlySources
            opts += (if (liveOnly) "🎬 Charger aussi les films et séries" else "📺 Chaînes seulement (sans films ni séries)") to {
                Prefs.liveOnlySources = if (liveOnly) Prefs.liveOnlySources - s.id else Prefs.liveOnlySources + s.id
                if (!liveOnly) { Repo.clearList(s.id); dropCache(s.id) }
                refreshSources(listOf(s))
            }
        }
        opts += "♻ Vider la liste enregistrée" to {
            confirm("Vider la liste enregistrée de « ${s.name} » ? Elle sera rechargée à la prochaine actualisation.") {
                Repo.clearList(s.id); dropCache(s.id); invalidate()
            }
        }
        if (s.type == SourceType.XTREAM || s.type == SourceType.STALKER || s.type == SourceType.M3U)
            opts += "📶 Tester la source (compte, débit, coupures)" to {
                startActivity(Intent(this, DiagnosticActivity::class.java).putExtra("mode", "source").putExtra("sid", s.id))
            }
        if (s.type == SourceType.STALKER) opts += "🔧 Infos du compte et diagnostic du portail" to { diagnostic(s) }
        opts += "🗑 Supprimer la source" to {
            confirm("Supprimer « ${s.name} » et sa liste enregistrée ?") {
                Repo.removeSource(s.id); Prefs.hiddenSources = Prefs.hiddenSources - s.id; dropCache(s.id); invalidate()
            }
        }
        menu(s.name, opts)
    }

    /** Crée (ou réactive) une rangée sur l'accueil Google TV et demande au téléviseur de l'afficher. */
    private fun homeRow(kind: String, arg: String, name: String) {
        Ui.toast(this, "Création de la rangée « $name »…")
        lifecycleScope.launch {
            val id = withContext(Dispatchers.IO) {
                val ctx = this@TvHomeActivity
                val existing = com.elarbi.omniiptv.home.HomeRows.rows(ctx).firstOrNull { it.kind == kind && it.arg == arg }
                val r = existing?.copy(enabled = true)?.also { com.elarbi.omniiptv.home.HomeRows.update(ctx, it) }
                    ?: com.elarbi.omniiptv.home.HomeRows.add(ctx, kind, arg, name)
                try { com.elarbi.omniiptv.home.HomeScreen.sync(ctx) } catch (_: Throwable) {}
                com.elarbi.omniiptv.home.HomeScreen.ensureChannel(ctx, r.id, r.name, false)
            }
            if (id == null) { Ui.toast(this@TvHomeActivity, "Cet appareil ne gère pas les rangées d'accueil."); return@launch }
            if (!HomeRowUi.requestShow(this@TvHomeActivity, id)) {
                Ui.toast(this@TvHomeActivity, "Rangée créée : ajoutez-la depuis l'accueil (Personnaliser les chaînes > Omni IPTV). " +
                    "Réglages > Écran d'accueil du TV pour la personnaliser.")
            }
        }
    }

    private fun addSourceDialog() {
        val opts = listOf<Pair<String, () -> Unit>>(
            "📡 Portail MAC (Stalker / Ministra)" to { addSource(SourceType.STALKER) },
            "🔑 Compte Xtream Codes" to { addSource(SourceType.XTREAM) },
            "📄 Liste M3U / M3U8 (adresse ou fichier)" to { addSource(SourceType.M3U) },
            "📋 Plusieurs sources à la fois (par lots, avec vérification)" to { startActivity(Intent(this, BatchImportActivity::class.java)) },
            "📲 Depuis le téléphone (sans taper les adresses)" to { receiveFromPhone() },
            "▶ Chaînes YouTube Live" to { startActivity(Intent(this, YoutubeActivity::class.java)) },
            "📺 Chaînes du téléviseur (TNT, satellite, câble)" to { importTuner() },
            "📦 Dépôts (listes en un clic)" to { startActivity(Intent(this, ReposActivity::class.java)) },
            "🌐 Listes gratuites et légales" to { startActivity(Intent(this, FreeSearchActivity::class.java)) }
        )
        menu("Ajouter une source", opts)
    }

    /** Sources envoyées par le téléphone sur le réseau local ; les nouvelles sont chargées aussitôt. */
    private fun receiveFromPhone() {
        TransferUi.receive(this) { fresh ->
            if (fresh.isNotEmpty()) refreshSources(fresh) else invalidate()
        }
    }

    /** Chaînes du tuner du téléviseur (TNT, satellite, câble) : ajout ou actualisation. */
    private fun importTuner() = AppActions.run(this, MainFragment.A_TUNER) { tunerPermission.launch(TunerSource.permissions) }

    private fun addSource(t: SourceType) =
        startActivity(Intent(this, AddSourceActivity::class.java).putExtra("type", t.name))

    /** Catégories à télécharger d'une source : le reste est purgé et n'est plus téléchargé. */
    private fun chooseCategories(s: Source) {
        CategoryFilterUi.open(this, s, { refreshSources(listOf(it)) }) { dropCache(s.id); invalidate(); if (sec == Sec.SOURCES) show(Sec.SOURCES) }
    }

    private fun lightenSources() {
        val l = Repo.sources.filter { CategoryFilterUi.supported(it) }
        when (l.size) {
            0 -> Ui.toast(this, "Aucune source avec des catégories (M3U, Xtream ou portail MAC).")
            1 -> chooseCategories(l[0])
            else -> {
                val labels = l.map { s ->
                    val size = Repo.listFileSize(s.id) / 1048576.0
                    "${typeIcon(s.type)}  ${s.name}   (" + String.format(Locale.FRANCE, "%.1f Mo", size) +
                        com.elarbi.omniiptv.data.CatFilter.summary(s.id).let { if (it.isNotBlank()) " • $it" else "" } + ")"
                }
                AlertDialog.Builder(this).setTitle("📥 Quelle source alléger ?")
                    .setItems(labels.toTypedArray()) { _, w -> chooseCategories(l[w]) }
                    .setNegativeButton("Fermer", null).show()
            }
        }
    }

    private fun refreshSources(list: List<Source>) {
        if (list.isEmpty()) return
        ProgressUi.run(this, if (list.size == 1) "Actualisation de « ${list[0].name} »" else "Actualisation de ${list.size} sources", {
            val out = StringBuilder()
            for (s in list) {
                try { Repo.refresh(s); out.append("${s.name} : ${Repo.lastDiff(s.id)}\n") }
                catch (e: Exception) { out.append("${s.name} : échec — ${e.message}\n") }
            }
            out.toString().trim()
        }) { r ->
            r.onSuccess { msg -> AlertDialog.Builder(this).setTitle("Actualisation terminée").setMessage(msg).setPositiveButton("OK", null).show() }
                .onFailure { e -> Ui.toast(this, "Échec : ${e.message}") }
            HomeSyncWorker.runNow(this)
            invalidate()
        }
    }

    private fun refreshAll(onlyShown: Boolean) {
        val l = Repo.sources.filter {
            it.type == SourceType.M3U || it.type == SourceType.XTREAM || it.type == SourceType.STALKER
        }.filter { !onlyShown || it.id !in Prefs.hiddenSources }
        if (l.isEmpty()) Ui.toast(this, "Aucune source à actualiser.") else refreshSources(l)
    }

    private fun diagnostic(s: Source) {
        Ui.toast(this, "Connexion au portail…")
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                try { com.elarbi.omniiptv.data.StalkerClient(s).diagnostic() } catch (e: Exception) { "Erreur : ${e.message}" }
            }
            AlertDialog.Builder(this@TvHomeActivity).setTitle(s.name).setMessage(text).setPositiveButton("OK", null).show()
        }
    }

    // ======================================================================
    // Lecture et menus communs
    // ======================================================================
    private fun play(ch: Channel, context: List<Channel>) {
        if (ch.isSeries) {
            startActivity(Intent(this, SeriesActivity::class.java).putExtra("key", ch.key)); return
        }
        stopPreview()
        Repo.playContext = context.filter { !it.isSeries }
        startActivity(Intent(this, PlayerActivity::class.java).putExtra("key", ch.key))
    }

    /** Menu d'un élément (appui long) : listes de favoris, à regarder, raccourci, personnalisation. */
    private fun itemMenu(ch: Channel, list: List<Channel>, favListId: String?) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += (if (ch.isSeries) "▶ Ouvrir la série" else "▶ Lire") to { play(ch, list) }
        val inLists = FavLists.containing(ch.key)
        // Ajout rapide dans la dernière liste utilisée : on reste sur place pour enchaîner les ajouts.
        val target = favTarget()
        val inTarget = FavLists.contains(target, ch.key)
        if (favListId != target) opts += (if (inTarget) "☆ Retirer de « ${FavLists.name(target)} »" else "★ Ajouter à « ${FavLists.name(target)} »") to {
            if (inTarget) FavLists.remove(target, ch.key) else FavLists.add(target, listOf(ch))
            Ui.toast(this, if (inTarget) "Retiré de « ${FavLists.name(target)} »" else "« ${ch.name} » ajouté à « ${FavLists.name(target)} »")
            favChanged(favListId)
        }
        opts += "★ Listes de favoris…" + (if (inLists.isNotEmpty()) "  (${inLists.joinToString { it.name }})" else "") to { favDialog(ch, favListId) }
        if (favListId != null) {
            opts += "↑ Monter dans la liste" to { FavLists.move(favListId, ch.key, -1); invalidate() }
            opts += "↓ Descendre dans la liste" to { FavLists.move(favListId, ch.key, 1); invalidate() }
            opts += "⇈ Placer en tête" to { FavLists.move(favListId, ch.key, -10_000); invalidate() }
            opts += "➖ Retirer de « ${FavLists.name(favListId)} »" to { FavLists.remove(favListId, ch.key); invalidate() }
        }
        if (ch.isVod) opts += (if (Library.isWatch(ch.key)) "➖ Retirer de « À regarder »" else "🔖 Ajouter à « À regarder »") to { Library.toggleWatch(ch); invalidate() }
        if (ch.isVod && !ch.isSeries) opts += (if (Library.isWatched(ch.key)) "↺ Marquer comme non vu" else "✓ Marquer comme vu") to {
            Library.setWatched(ch, !Library.isWatched(ch.key)); invalidate()
        }
        if (ch.isSeries && Library.seriesWatched(ch) > 0) opts += "🗑 Effacer les épisodes vus (${Library.seriesWatched(ch)})" to { Library.clearSeries(ch); invalidate() }
        if (Library.resume.containsKey(ch.key)) opts += "➖ Retirer de « Continuer à regarder »" to { Library.finish(ch); invalidate() }
        opts += "📌 Raccourci sur l'écran d'accueil du téléviseur" to {
            if (!com.elarbi.omniiptv.home.Shortcuts.pin(this, ch))
                Ui.toast(this, "Sur ce téléviseur, les favoris et films en cours apparaissent dans la rangée Omni IPTV de l'accueil.")
        }
        if (Repo.sources.any { it.id == ch.sourceId }) {
            opts += "✎ Renommer" to { askText("Nom affiché", ch.name) { n -> Edits.update(ch.sourceId, ch.key) { it.name = n }; invalidate(ch.sourceId) } }
            opts += "🚫 Masquer" to { Edits.update(ch.sourceId, ch.key) { it.hidden = true }; invalidate(ch.sourceId) }
            opts += "🗂 Gérer sa catégorie « ${ch.group} »" to { mgrSource = ch.sourceId; mgrGroup = ch.group; show(Sec.LISTS); focusContent() }
        }
        menu(ch.name, opts)
    }

    /** Liste de favoris de l'ajout rapide : la dernière choisie. */
    private fun favTarget(): String {
        val id = getSharedPreferences("omni_ui", MODE_PRIVATE).getString("favTarget", null)
        return if (id != null && FavLists.lists().any { it.id == id }) id else FavLists.DEFAULT
    }

    private fun setFavTarget(id: String) = getSharedPreferences("omni_ui", MODE_PRIVATE).edit().putString("favTarget", id).apply()

    /**
     * Après un ajout / retrait de favori : on met à jour les étoiles sans reconstruire l'écran, pour rester
     * sur la même chaîne et la même catégorie (enchaîner les ajouts). Seule la liste affichée elle-même
     * (section Mes listes) est reconstruite.
     */
    private fun favChanged(shownList: String?) {
        HomeSyncWorker.runNow(this)
        if (shownList != null || sec == Sec.FAV) { invalidate(); return }
        Repo.bump()
        builtVersion = Repo.version
        fun walk(v: View) {
            when (v) {
                is android.widget.AdapterView<*> -> (v.adapter as? android.widget.BaseAdapter)?.notifyDataSetChanged()
                is RecyclerView -> v.adapter?.notifyDataSetChanged()
                is ViewGroup -> for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(content)
    }

    /** Cocher les listes de favoris qui contiennent l'élément, ou en créer une. */
    private fun favDialog(ch: Channel, shownList: String? = null) {
        val lists = FavLists.lists()
        val checked = BooleanArray(lists.size) { FavLists.contains(lists[it].id, ch.key) }
        AlertDialog.Builder(this).setTitle("« ${ch.name} » dans les listes")
            .setMultiChoiceItems(lists.map { it.name }.toTypedArray(), checked) { _, w, c -> checked[w] = c }
            .setPositiveButton("Enregistrer") { _, _ ->
                lists.forEachIndexed { i, l ->
                    val has = FavLists.contains(l.id, ch.key)
                    if (checked[i] && !has) { FavLists.add(l.id, listOf(ch)); setFavTarget(l.id) }
                    if (!checked[i] && has) FavLists.remove(l.id, ch.key)
                }
                favChanged(shownList)
            }
            .setNeutralButton("＋ Nouvelle liste") { _, _ ->
                askText("Nouvelle liste de favoris", "") { n ->
                    val l = FavLists.create(n); FavLists.add(l.id, listOf(ch)); setFavTarget(l.id)
                    Ui.toast(this, "« ${ch.name} » ajouté à « ${l.name} »"); favChanged(shownList)
                }
            }
            .setNegativeButton("Annuler", null).show()
    }

    private fun chooseList(title: String, done: (String) -> Unit) {
        val lists = FavLists.lists()
        AlertDialog.Builder(this).setTitle(title)
            .setItems((lists.map { "★ ${it.name}" } + "＋ Nouvelle liste…").toTypedArray()) { _, w ->
                if (w == lists.size) askText("Nouvelle liste de favoris", "") { n -> val id = FavLists.create(n).id; done(id); setFavTarget(id); favChanged(null) }
                else { done(lists[w].id); setFavTarget(lists[w].id); favChanged(null) }
            }.setNegativeButton("Annuler", null).show()
    }

    // ======================================================================
    // Petits outils d'interface
    // ======================================================================
    private fun menu(title: String, opts: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(this).setTitle(title)
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Fermer", null).show()
    }

    private fun confirm(msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg)
            .setPositiveButton("Oui") { _, _ -> ok() }
            .setNegativeButton("Non", null).show()
    }

    private fun askText(title: String, initial: String, ok: (String) -> Unit) {
        val e = EditText(this).apply {
            setText(initial); setSelection(initial.length)
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(Color.WHITE)
        }
        AlertDialog.Builder(this).setTitle(title).setView(e)
            .setPositiveButton("OK") { _, _ -> e.text.toString().trim().takeIf { it.isNotEmpty() }?.let(ok) }
            .setNegativeButton("Annuler", null).show()
    }

    /** Touche gauche : remonte d'un niveau (chaînes → catégories → barre latérale). */
    private fun leftTo(v: View, target: () -> View?, atLeftEdge: () -> Boolean = { true }) {
        v.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && ev.action == KeyEvent.ACTION_DOWN && atLeftEdge()) {
                target()?.requestFocus(); true
            } else false
        }
    }

    private fun toRail(): View? = railItems[sec]

    /**
     * Sans souris : la flèche gauche au bord gauche du contenu (premier élément d'une rangée de chaînes,
     * première colonne d'une grille, puce de tête…) revient au menu latéral, sur la section en cours.
     * Les listes qui ont déjà leur propre remontée (chaînes → catégories → menu) ne sont pas concernées.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
            android.util.Log.i("OmniKey", "accueil ${KeyEvent.keyCodeToString(event.keyCode)} (${event.keyCode}) scan=${event.scanCode}")
        if (super.dispatchKeyEvent(event)) return true
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN) return leftToRail()
        return false
    }

    private fun leftToRail(): Boolean {
        if (tabsMode) return false
        val f = currentFocus ?: return false
        if (f.parent === rail || !inside(f, content)) return false
        val next = try { f.focusSearch(View.FOCUS_LEFT) } catch (e: Exception) { null }
        // Un autre élément du contenu à gauche : déplacement normal.
        if (next != null && next !== f && inside(next, content)) return false
        val target = toRail() ?: return false
        target.requestFocus()
        return true
    }

    /** Ouvre le menu d'options de l'élément sélectionné dans le contenu (liste ou vignette). */
    private fun contextMenuOnFocus(): Boolean {
        val f = currentFocus ?: return false
        if (f.parent === rail || !inside(f, content)) return false
        if (f is android.widget.AbsListView) {
            val pos = f.selectedItemPosition
            val v = f.selectedView ?: return false
            if (pos < 0) return false
            return f.onItemLongClickListener?.onItemLongClick(f, v, pos, f.getItemIdAtPosition(pos)) == true
        }
        return f.isLongClickable && f.performLongClick()
    }

    private fun inside(v: View, parent: View): Boolean {
        var p: android.view.ViewParent? = v.parent
        while (p != null) {
            if (p === parent) return true
            p = p.parent
        }
        return false
    }

    private fun listView() = ListView(this).apply {
        divider = null
        dividerHeight = dp(2)
        choiceMode = ListView.CHOICE_MODE_SINGLE
        selector = ContextCompat.getDrawable(this@TvHomeActivity, R.drawable.bg_item)
        isVerticalScrollBarEnabled = true
        itemsCanFocus = false
    }

    private fun header(t: String) = text(13f, ThemeManager.accent, true).apply { text = t.uppercase(); setPadding(dp(4), 0, 0, dp(6)) }

    private fun column(title: String, list: View): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(header(title))
        addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun searchField(hint: String) = EditText(this).apply {
        this.hint = hint
        isSingleLine = true
        textSize = 15f
        setTextColor(Color.WHITE)
        setHintTextColor(HINT)
        backgroundTintList = android.content.res.ColorStateList.valueOf(ThemeManager.accent)
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
    }

    private fun text(size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun watcher(f: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = f()
    }

    private fun emptyText(tab: String) = when {
        Repo.sources.isEmpty() -> "Aucune source. Ouvrez « Sources » dans la barre de gauche pour ajouter un portail MAC, un compte Xtream ou une liste M3U."
        tab == "live" -> "Aucune chaîne pour cette sélection. Choisissez une autre source en haut, ou actualisez-la dans « Sources »."
        else -> "Aucun contenu dans cette section pour cette sélection. Les films et séries viennent des comptes Xtream et des portails MAC."
    }

    private fun fmt(n: Int) = String.format(Locale.FRANCE, "%,d", n).replace(' ', ' ').replace(' ', ' ')

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun darker(c: Int): Int {
        val f = 0.55f
        return Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())
    }

    companion object {
        private const val HINT = 0x99FFFFFF.toInt()
    }
}
