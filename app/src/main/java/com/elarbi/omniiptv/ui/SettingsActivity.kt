package com.elarbi.omniiptv.ui

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import androidx.core.content.ContextCompat
import com.elarbi.omniiptv.player.PlayerFactory
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.elarbi.omniiptv.data.Backup
import com.elarbi.omniiptv.data.Edits
import com.elarbi.omniiptv.data.Launcher
import com.elarbi.omniiptv.data.Prefs
import com.elarbi.omniiptv.data.Reminders
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.data.TunerSource
import com.elarbi.omniiptv.model.SourceType

/**
 * Réglages en deux volets, comme les réglages d'Android TV :
 * à gauche les rubriques, à droite les options de la rubrique (titre + valeur actuelle).
 */
class SettingsActivity : FragmentActivity() {
    private lateinit var box: LinearLayout
    private lateinit var cats: ListView
    private lateinit var paneTitle: TextView
    private lateinit var scroll: ScrollView
    private lateinit var leftPane: LinearLayout
    private lateinit var rightPane: LinearLayout
    /** Écran étroit (téléphone) : rubriques puis options, l'un après l'autre. */
    private var narrow = false
    private var cat = 0

    /** Rubriques des réglages (le clavier n'existe que dans la version « TV sans Google »). */
    private val sections: List<Pair<String, () -> Unit>> by lazy {
        val imeHere = try {
            packageManager.getServiceInfo(android.content.ComponentName(packageName, "com.elarbi.omniiptv.ime.OmniKeyboardService"), 0); true
        } catch (e: Exception) { false }
        buildList {
            add("🔌  Sources" to { sources() })
            add("🗂  Listes et guide TV" to { lists() })
            add("🎬  Lecture et décodage" to { playback() })
            add("🖥  Affichage et démarrage" to { display() })
            add("🏠  Écran d'accueil du TV" to { homeScreen() })
            add("🚀  Lanceur du téléviseur" to { launcher() })
            if (imeHere) add("⌨  Clavier (arabe, français…)" to { keyboard() })
            add("🎨  Thème" to { theme() })
            add("🔒  Contrôle parental" to { parental() })
            add("⏰  Rappels" to { reminders() })
            add("🔄  Mise à jour" to { updates() })
            add("💾  Sauvegarde et aide" to { backupHelp() })
        }
    }
    private val categories get() = sections.map { it.first }

    private val startViews = listOf(
        "home" to "Accueil", "live" to "Direct", "movies" to "Films", "series" to "Séries",
        "fav" to "Mes listes", "guide" to "Guide TV", "multi" to "Multi-écran"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = { v: Int -> Ui.dp(this, v) }
        narrow = resources.configuration.screenWidthDp < 720
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            if (narrow) setPadding(d(14), d(14), d(14), d(10)) else setPadding(d(28), d(22), d(28), d(16))
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        leftPane = left
        left.addView(TextView(this).apply { text = "⚙ Réglages"; textSize = 28f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) })
        left.addView(TextView(this).apply {
            text = "Omni IPTV ${try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }}"
            setTextColor(HINT); setPadding(0, d(2), 0, d(14))
        })
        cats = ListView(this).apply {
            divider = null
            dividerHeight = d(3)
            selector = ContextCompat.getDrawable(this@SettingsActivity, com.elarbi.omniiptv.R.drawable.bg_item)
            choiceMode = ListView.CHOICE_MODE_SINGLE
            adapter = ArrayAdapter(this@SettingsActivity, com.elarbi.omniiptv.R.layout.item_text, categories)
        }
        left.addView(cats, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(left, if (narrow) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            else LinearLayout.LayoutParams(d(310), ViewGroup.LayoutParams.MATCH_PARENT))

        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(if (narrow) 0 else d(30), 0, 0, 0) }
        rightPane = right
        if (narrow) right.visibility = View.GONE
        paneTitle = TextView(this).apply { textSize = 22f; setTextColor(ThemeManager.accent); setTypeface(typeface, Typeface.BOLD); setPadding(0, d(6), 0, d(10)) }
        right.addView(paneTitle)
        scroll = ScrollView(this)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, d(8), d(20)) }
        scroll.addView(box)
        right.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        setContentView(root)

        cat = intent.getIntExtra("cat", 0).coerceIn(0, categories.size - 1)
        cats.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (!narrow && pos != cat) { cat = pos; render() }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        cats.setOnItemClickListener { _, _, pos, _ ->
            cat = pos; render()
            if (narrow) { leftPane.visibility = View.GONE; rightPane.visibility = View.VISIBLE; scroll.scrollTo(0, 0) }
            box.getChildAt(0)?.let { if (!it.isFocusable) box.getChildAt(1) else it }?.requestFocus()
        }
        if (narrow) paneTitle.setOnClickListener { showCategories() }
        cats.setItemChecked(cat, true)
        cats.setSelection(cat)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    @Deprecated("Sélecteur de fichiers de sauvegarde")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        if (BackupUi.onActivityResult(this, requestCode, resultCode, data)) return
        if (UpdateUi.onActivityResult(this, requestCode, resultCode, data)) return
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
    }

    @Deprecated("Accès au stockage pour les sauvegardes")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (BackupUi.onPermissions(requestCode)) return
        @Suppress("DEPRECATION") super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    private fun showCategories() {
        rightPane.visibility = View.GONE
        leftPane.visibility = View.VISIBLE
        cats.requestFocus()
    }

    @Deprecated("Retour : des options vers les rubriques sur téléphone")
    override fun onBackPressed() {
        if (narrow && rightPane.visibility == View.VISIBLE) { showCategories(); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ---------------- Lignes d'options ----------------
    private fun row(title: String, value: String, action: () -> Unit) {
        val d = { v: Int -> Ui.dp(this, v) }
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isClickable = true
            background = ContextCompat.getDrawable(this@SettingsActivity, com.elarbi.omniiptv.R.drawable.bg_item)
            setPadding(d(16), d(11), d(16), d(11))
            addView(TextView(this@SettingsActivity).apply { text = title; textSize = 18f; setTextColor(Color.WHITE) })
            if (value.isNotBlank()) addView(TextView(this@SettingsActivity).apply { text = value; textSize = 14f; setTextColor(HINT) })
            setOnClickListener {
                val idx = box.indexOfChild(this)
                action()
                if (!isFinishing) { render(); box.getChildAt(idx)?.requestFocus() }
            }
        }
        box.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = d(4) })
    }

    private fun toggle(title: String, value: Boolean, desc: String = "", set: (Boolean) -> Unit) =
        row(title, (if (value) "✅ Activé" else "⬜ Désactivé") + if (desc.isNotBlank()) "  —  $desc" else "") { set(!value) }

    private fun choice(title: String, options: List<Pair<String, String>>, current: String, set: (String) -> Unit) {
        val label = options.firstOrNull { it.first == current }?.second ?: options.first().second
        row(title, label) {
            val i = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
            AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(options.map { it.second }.toTypedArray(), i) { dlg, w -> set(options[w].first); dlg.dismiss(); render() }
                .setNegativeButton("Annuler", null).show()
        }
    }

    private fun link(title: String, desc: String = "", action: () -> Unit) = row("$title  ›", desc, action)

    private fun note(t: String) = box.addView(TextView(this).apply {
        text = t; textSize = 14f; setTextColor(HINT); setPadding(Ui.dp(this@SettingsActivity, 4), Ui.dp(this@SettingsActivity, 4), 0, Ui.dp(this@SettingsActivity, 8))
    })

    private fun go(cls: Class<*>) = startActivity(android.content.Intent(this, cls))

    private fun hub(section: String) = AppActions.openTvHome(this, section)

    private fun add(t: SourceType) = startActivity(android.content.Intent(this, AddSourceActivity::class.java).putExtra("type", t.name))

    /** Action exécutée par l'accueil de l'application (actualisation, rangées, tuner…). */
    private fun main(id: Int) = AppActions.run(this, id) { tunerPermission.launch(TunerSource.permissions) }

    private val tunerPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> AppActions.loadTuner(this) }

    // ---------------- Rubriques ----------------
    private fun render() {
        box.removeAllViews()
        paneTitle.text = (if (narrow) "‹  " else "") + categories[cat].substringAfter("  ")
        sections.getOrNull(cat)?.second?.invoke()
    }

    /** Clavier Omni : langue de saisie (arabe, français, anglais) indépendante de la langue de l'interface. */
    private fun keyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val enabled = try { imm.enabledInputMethodList.any { it.packageName == packageName } } catch (e: Exception) { false }
        val current = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val inUse = current.startsWith("$packageName/")
        note(when {
            inUse -> "Le Clavier Omni est le clavier du téléviseur. Touche 🌐 du clavier : langue de saisie suivante " +
                "(العربية, Français, English). La langue de l'interface du téléviseur et d'Omni ne change pas."
            enabled -> "Le Clavier Omni est activé mais pas encore choisi : utilisez « Choisir le Clavier Omni »."
            else -> "Pour écrire en arabe (ou en français / anglais) sans changer la langue du téléviseur, activez le Clavier Omni, " +
                "puis choisissez-le. Il fonctionne dans Omni et dans les autres applications."
        })
        if (!enabled) link("1. Activer le Clavier Omni", "Langue et saisie > Clavier > cocher « Clavier Omni »") {
            try {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
            } catch (e: Exception) { Launcher.openSystemSettings(this) }
        }
        if (!inUse) link((if (enabled) "" else "2. ") + "Choisir le Clavier Omni", "Fenêtre Android « Changer de clavier »") {
            try { imm.showInputMethodPicker() } catch (e: Exception) { Ui.toast(this, "Choisissez le clavier dans Langue et saisie.") }
        }
        val names = com.elarbi.omniiptv.ime.Layouts.NAMES
        val active = com.elarbi.omniiptv.ime.KPrefs.langs(this)
        link("Langues de saisie", active.joinToString(" • ") { names[it] ?: it }) {
            val codes = names.keys.toList()
            val checked = BooleanArray(codes.size) { codes[it] in active }
            AlertDialog.Builder(this).setTitle("Langues de la touche 🌐")
                .setMultiChoiceItems(codes.map { names[it] ?: it }.toTypedArray(), checked) { _, w, c -> checked[w] = c }
                .setPositiveButton("OK") { _, _ ->
                    val keep = codes.filterIndexed { i, _ -> checked[i] }
                    com.elarbi.omniiptv.ime.KPrefs.setLangs(this, keep.ifEmpty { listOf("fr") })
                    render()
                }
                .setNegativeButton("Annuler", null).show()
        }
        choice("Langue à l'ouverture du clavier", active.map { it to (names[it] ?: it) }, com.elarbi.omniiptv.ime.KPrefs.lang(this)) {
            com.elarbi.omniiptv.ime.KPrefs.setLang(this, it)
        }
        toggle("Clavier latin pour adresses, e-mails et mots de passe", com.elarbi.omniiptv.ime.KPrefs.latinForUrls(this),
            "Même si l'arabe est choisi") { com.elarbi.omniiptv.ime.KPrefs.setLatinForUrls(this, it) }
        link("Essayer le clavier", "Zone de saisie de test") {
            val e = android.widget.EditText(this).apply { hint = "Écrivez ici…"; setSingleLine(false); minLines = 2 }
            AlertDialog.Builder(this).setTitle("Essai du clavier").setView(e).setPositiveButton("Fermer", null).show()
            e.requestFocus()
        }
        note("Télécommande : flèches pour choisir une touche, OK pour taper (maintenir OK sur ⌫ pour effacer vite), " +
            "Retour pour fermer le clavier. Touche ?123 : chiffres et symboles, ◀ ▶ pour déplacer le curseur.")
    }

    /** Omni IPTV comme écran d'accueil du téléviseur (téléviseurs Android sans Google TV). */
    private fun launcher() {
        val on = Launcher.isEnabled(this)
        val def = Launcher.defaultHome(this)
        val isDefault = def == packageName
        note(when {
            on && isDefault -> "Omni IPTV est l'écran d'accueil de ce téléviseur : la touche Accueil (maison) de la télécommande y revient, " +
                "avec vos chaînes, vos applications et les entrées du téléviseur."
            on -> "Omni IPTV est proposée comme écran d'accueil, mais l'écran d'accueil actuel est « ${Launcher.label(this, def)} »."
            else -> "Omni IPTV peut remplacer l'écran d'accueil du téléviseur (utile sur les téléviseurs Android sans Google TV) : " +
                "chaînes, films, applications et entrées HDMI / AV au même endroit."
        })
        if (!(on && isDefault)) link("🏠 Utiliser Omni IPTV comme écran d'accueil", "Le téléviseur demande lequel utiliser : choisissez Omni IPTV puis « Toujours »") {
            LauncherUi.makeHome(this) { if (!isFinishing) render() }
        }
        if (on && !isDefault) link("Ouvrir le réglage « Application d'accueil »", "Si le téléviseur ne pose pas la question") {
            if (!Launcher.openHomeSettings(this)) {
                if (def != null && def != "android") Launcher.openAppDetails(this, def) else Launcher.openSystemSettings(this)
                Ui.toast(this, "Touchez « Effacer les valeurs par défaut », puis la touche Accueil.")
            }
        }
        if (com.elarbi.omniiptv.data.WirelessAdb.supported && AppActions.isTv(this)) {
            if (!(on && isDefault)) link("🏠 Devenir l'écran d'accueil avec le débogage sans fil",
                "Android 11+ / Google TV : code d'association saisi sur un téléphone, rien à installer sur un ordinateur") {
                LauncherUi.wirelessSelf(this) { if (!isFinishing) render() }
            }
            if (com.elarbi.omniiptv.data.LauncherAdb.stockDisabled(this) || (on && isDefault)) link("↩ Rétablir le lanceur d'origine du téléviseur",
                if (com.elarbi.omniiptv.data.LauncherAdb.stockDisabled(this)) "Le lanceur Google TV est en veille : il est réactivé" else "Omni cesse d'être l'écran d'accueil") {
                LauncherUi.wirelessUndo(this) { if (!isFinishing) render() }
            }
        }
        if (com.elarbi.omniiptv.data.WirelessAdb.supported && !AppActions.isTv(this)) {
            link("📺 Faire d'Omni IPTV l'écran d'accueil d'un téléviseur", "Depuis ce téléphone, avec le code « Débogage sans fil » du téléviseur") {
                LauncherUi.wirelessRemote(this)
            }
        }
        val key = Launcher.keyMode(this)
        val svc = Launcher.serviceEnabled(this)
        if (!(on && isDefault) && !Launcher.keyServiceAvailable(this)) {
            note("Si le téléviseur refuse de changer d'écran d'accueil : la touche Accueil → Omni n'existe que dans la version " +
                "« TV sans Google » (Play Protect la bloque sur les appareils Google).")
        }
        if (!(on && isDefault) && Launcher.keyServiceAvailable(this)) {
            note("Si le téléviseur impose son lanceur (aucune question, ou Omni n'apparaît pas dans la liste) : " +
                "Omni peut prendre la touche Accueil grâce au service d'accessibilité « Omni IPTV – touche Accueil ».")
            toggle("Touche Accueil → Omni IPTV", key, when {
                !key -> "Désactivé"
                svc -> "Actif : la touche maison ouvre Omni"
                else -> "À autoriser : voir la ligne suivante"
            }) { v ->
                if (v) LauncherUi.keyModeSetup(this) { if (!isFinishing) render() }
                else Launcher.setKeyMode(this, false)
            }
            if (key && !svc) link("Autoriser « Omni IPTV – touche Accueil »", "Accessibilité > Omni IPTV – touche Accueil > Activer") {
                if (!Launcher.enableServiceDirect(this) && !Launcher.openAccessibilitySettings(this))
                    Ui.toast(this, "Pas de page Accessibilité sur ce téléviseur : utilisez la configuration automatique.")
            }
            if (!svc || !isDefault) link("⚡ Configuration automatique", "Sans passer par les menus : touche Accueil et écran d'accueil (débogage du téléviseur)") {
                LauncherUi.autoSetup(this) { if (!isFinishing) render() }
            }
            if (key) toggle("Remplacer le lanceur d'origine quand il apparaît", Launcher.replaceStock(this),
                "Au retour d'une application et à l'allumage") { Launcher.setReplaceStock(this, it) }
            toggle("Ouvrir Omni IPTV à l'allumage du téléviseur", Launcher.bootStart(this), "Après un redémarrage complet") {
                Launcher.setBootStart(this, it)
            }
        }
        if (on || key) link("↩ Revenir à l'écran d'accueil d'origine", "La touche Accueil ouvrira de nouveau le lanceur du téléviseur") { LauncherUi.leaveHome(this) }
        link("🎮 Touches de la télécommande", "Touches de couleur, INFO, ●, Guide… : leur action pendant une chaîne et à l'accueil") { RemoteKeysUi.open(this) }
        if (on) toggle("Touche Accueil pendant une chaîne : barre par-dessus l'image", Prefs.homeDock,
            "Raccourcis et chaînes récentes sans couper la chaîne ; un 2e appui ouvre l'accueil complet") { Prefs.homeDock = it }
        toggle("Applications et téléviseur sur l'Accueil d'Omni", Launcher.showOnHome(this), "Rangées « Applications » et « Téléviseur »") {
            Launcher.setShowOnHome(it)
        }
        link("Application TV (HDMI, AV, antenne)", if (Launcher.tvApp.isEmpty()) "Automatique" else Launcher.label(this, Launcher.tvApp)) {
            LauncherUi.chooseTvApp(this) { render() }
        }
        link("Entrées du téléviseur", "HDMI, AV, antenne, écran d'accueil d'origine") {
            LauncherUi.inputs(this) { ch ->
                Repo.playContext = listOf(ch)
                startActivity(android.content.Intent(this, PlayerActivity::class.java).putExtra("key", ch.key))
            }
        }
        val hidden = Launcher.hidden
        if (hidden.isNotEmpty()) link("Applications masquées (${hidden.size})", "Les afficher de nouveau") {
            val list = hidden.toList()
            val names = list.map { Launcher.label(this, it) }
            val keep = BooleanArray(list.size) { true }
            AlertDialog.Builder(this).setTitle("Décochez pour afficher de nouveau")
                .setMultiChoiceItems(names.toTypedArray(), keep) { _, w, c -> keep[w] = c }
                .setPositiveButton("OK") { _, _ -> Launcher.hidden = list.filterIndexed { i, _ -> keep[i] }.toSet(); render() }
                .setNegativeButton("Annuler", null).show()
        }
        link("Paramètres Android du téléviseur", "Wi-Fi, son, image, date, applications") { Launcher.openSystemSettings(this) }
        note("Sécurité : si Omni IPTV s'arrêtait 3 fois de suite en quelques minutes, l'écran d'accueil d'origine reprend automatiquement la main.")
    }

    private fun sources() {
        note("${Repo.sources.size} source(s) : ${Repo.sources.joinToString { it.name }.ifBlank { "aucune" }}")
        link("Gérer les sources", "Ajouter, modifier, supprimer, actualiser, inclure dans « Toutes les sources »") { hub("SOURCES") }
        link("＋ Portail MAC (Stalker / Ministra)") { add(SourceType.STALKER) }
        link("＋ Compte Xtream Codes") { add(SourceType.XTREAM) }
        link("＋ Liste M3U / M3U8") { add(SourceType.M3U) }
        link("✎ Modifier un serveur", "Adresse, identifiants, adresse MAC, modèle de boîtier") { SourcePicker.editOne(this) }
        link("📺 Envoyer mes sources vers le téléviseur", "Depuis ce téléphone, sur le même réseau Wi-Fi (code affiché par le téléviseur)") { TransferUi.send(this) }
        link("📲 Recevoir des sources d'un autre appareil", "Le téléviseur affiche un code ; le téléphone envoie ses sources") { TransferUi.receive(this) { render() } }
        link("Chaînes YouTube Live") { go(YoutubeActivity::class.java) }
        link("Chaînes du téléviseur", "TNT, satellite, câble enregistrées sur le téléviseur") { main(MainFragment.A_TUNER) }
        link("Entrées du téléviseur", "HDMI, antenne, satellite…") { tvInputs() }
        link("Dépôts", "Installer des listes en un clic") { go(ReposActivity::class.java) }
        link("Listes gratuites et légales") { go(FreeSearchActivity::class.java) }
    }

    private fun lists() {
        link("Gestion des listes", "Catégories et chaînes de chaque source : masquer, renommer, ordonner, verrouiller") { hub("LISTS") }
        link("Mes listes de favoris", "Plusieurs listes avec des noms personnalisés") { hub("FAV") }
        link("Outils avancés", "Logos et identifiants de guide TV chaîne par chaîne") { go(ChannelManagerActivity::class.java) }
        link("Guides TV (EPG)", "Guide automatique de chaque source et guides supplémentaires") { go(EpgActivity::class.java) }
        choice("Actualisation automatique des listes",
            listOf("0" to "Jamais (liste enregistrée conservée)", "1" to "Chaque jour", "3" to "Tous les 3 jours", "7" to "Chaque semaine"),
            Prefs.autoRefreshDays.toString()) { Prefs.autoRefreshDays = it.toInt() }
        toggle("Actualiser la source au démarrage", Prefs.refreshOnStart) { Prefs.refreshOnStart = it }
        link("Actualiser la source affichée", "Chaînes et guide TV") { main(MainFragment.A_REFRESH) }
        link("Réinitialiser les personnalisations de la source affichée") {
            Repo.activeSourceId?.let { Edits.reset(it) }
            Ui.toast(this, "Personnalisations réinitialisées")
        }
    }

    private fun playback() {
        link("💬 Sous-titres en ligne (OpenSubtitles)",
            if (com.elarbi.omniiptv.data.Subtitles.configured) "Clé API enregistrée • langues : ${com.elarbi.omniiptv.data.Subtitles.languages}"
            else "Clé API gratuite à saisir pour rechercher des sous-titres") { SubtitleUi.configure(this) { render() } }
        note(PlayerFactory.describe(this))
        choice("Mémoire tampon", listOf(
            "auto" to "Automatique — recommandé (la mémoire suit la résolution : SD, HD, 4K)",
            "low" to "Zapping rapide : démarre après 0,5 s, tampon 3–15 s",
            "normal" to "Équilibré : démarre après 1 s, tampon 10–40 s",
            "high" to "Connexion instable : démarre après 2 s, tampon 25–90 s",
            "max" to "Connexion très instable : démarre après 3 s, tampon 50–180 s"
        ), Prefs.buffer) { Prefs.buffer = it }
        choice("Décodage", listOf(
            "auto" to "Automatique : matériel, avec secours logiciel (FFmpeg) si le téléviseur ne sait pas lire le son",
            "hw" to "Matériel seulement (le plus économe)",
            "sw" to "Son décodé par FFmpeg en priorité (AC3, E-AC3, DTS, MP2 : à essayer si pas de son)"
        ), Prefs.decoder) { Prefs.decoder = it }
        choice("Résolution maximale", listOf(
            "0" to "Sans limite", "2160" to "4K (2160p)", "1080" to "Full HD (1080p)", "720" to "HD (720p) — appareils modestes",
            "576" to "SD (576p) — connexion faible"
        ), Prefs.maxHeight.toString()) { Prefs.maxHeight = it.toInt() }
        choice("Langue audio préférée", listOf(
            "" to "Langue du téléviseur", "fr" to "Français", "ar" to "Arabe", "en" to "Anglais", "es" to "Espagnol",
            "de" to "Allemand", "it" to "Italien", "tr" to "Turc", "pt" to "Portugais"
        ), Prefs.audioLang) { Prefs.audioLang = it }
        toggle("Mode tunnel", Prefs.tunneling, "image confiée au téléviseur, plus fluide sur certains modèles") { Prefs.tunneling = it }
        toggle("Reconnexion automatique en cas de coupure", Prefs.autoReconnect) { Prefs.autoReconnect = it }
        choice("Format d'image par défaut", listOf("0" to "Adapter", "1" to "Zoom (remplir l'écran)", "2" to "Étirer"),
            Prefs.aspect.toString()) { Prefs.aspect = it.toInt() }
        link("🎮 Touches de la télécommande", "Touches de couleur, INFO, ●, Guide… pendant une chaîne") { RemoteKeysUi.open(this) }
        toggle("Aperçu vidéo dans Direct", Prefs.livePreview, "la chaîne sélectionnée joue dans le panneau de droite") { Prefs.livePreview = it }
        toggle("Aperçu vidéo dans la vitrine de l'accueil", Prefs.heroPreview, "la dernière chaîne (ou celle sélectionnée) joue sans le son en haut de l'accueil") { Prefs.heroPreview = it }
        toggle("Heure dans le bandeau du lecteur", Prefs.showClock) { Prefs.showClock = it }
        note("Les changements s'appliquent à la prochaine chaîne ouverte.")
    }

    private fun display() {
        toggle("Onglets en haut (comme les grands téléviseurs)", Prefs.navTabs,
            "Pour vous, Direct, Films, Séries… en haut de l'écran ; sinon la barre latérale à gauche") { Prefs.navTabs = it; restartForTheme() }
        row("🌙 Écran de veille", (if (com.elarbi.omniiptv.data.Screensaver.isActive(this)) "Omni (actif)" else "celui du téléviseur") +
            " — images IA, heure, programmes des favoris") { LookUi.screensaver(this) { render() } }
        val uiLabels = listOf("auto" to "Automatique", "tv" to "Téléviseur", "phone" to "Téléphone / tablette")
        choice("Interface", uiLabels, Prefs.uiMode) {
            Prefs.uiMode = it
            startActivity(android.content.Intent(this, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        val sv = when (Prefs.startView) { "rows" -> "home"; "list", "grid" -> "live"; else -> Prefs.startView }
        choice("À l'ouverture de l'application", startViews, sv) { Prefs.startView = it }
        toggle("Lancer la dernière chaîne regardée", Prefs.autoPlayLast) { Prefs.autoPlayLast = it }
        link("Guide TV en grille") { go(GuideActivity::class.java) }
        link("Multi-écran (4 chaînes)") { go(MultiViewActivity::class.java) }
    }

    private fun homeScreen() {
        val HS = com.elarbi.omniiptv.home.HomeScreen
        val HR = com.elarbi.omniiptv.home.HomeRows
        note("Rangées d'Omni IPTV sur l'accueil du téléviseur. Google TV n'affiche qu'une rangée par application " +
            "(dans « Vos applications », Omni IPTV doit être parmi les premières) : le contenu des autres rangées est alors " +
            "regroupé dans la première. Sur Android TV classique, chaque rangée peut être affichée séparément.")
        note("Rangée principale : " + HomeRowUi.state(this))
        link("📺 Afficher la rangée Omni IPTV sur l'accueil", "Crée la rangée et demande au téléviseur de l'afficher") { HomeRowUi.show(this, false) }
        link("♻ Recréer la rangée", "Si elle reste invisible : rangées supprimées puis recréées, la première redevient celle par défaut") {
            HomeRowUi.show(this, true)
        }
        val merged = HS.mergedRows(this)
        val rows = HR.rows(this)
        for ((n, r) in rows.withIndex()) {
            val state = when {
                !r.enabled -> "désactivée"
                n == 0 -> "rangée principale" + HS.firstCount(this).let { c -> if (c >= 0) " ($c éléments publiés)" else "" } +
                    if (HS.isBrowsable(this, r.id) == false) " — pas encore affichée par le téléviseur" else ""
                r.id in merged -> "regroupée dans « ${rows.first().name} » (le téléviseur ne l'affiche pas)"
                HS.isBrowsable(this, r.id) == true -> "affichée sur l'accueil"
                else -> "en attente d'affichage"
            }
            row((if (r.enabled) "✅  " else "⬜  ") + r.name,
                "${HR.kindLabel(r)}  •  ${r.max} éléments  •  $state") { homeRowMenu(r) }
        }
        choice("Rangées non affichées par le téléviseur", listOf(
            "auto" to "Regroupées dans la première (automatique)", "on" to "Toujours tout regrouper dans la première",
            "off" to "Jamais (chaque rangée séparée)"
        ), HR.mergeMode(this)) { HR.setMergeMode(this, it); syncHome() }
        link("＋ Ajouter une rangée sur l'accueil") {
            chooseHomeContent { kind, arg, name ->
                val r = com.elarbi.omniiptv.home.HomeRows.add(this, kind, arg, name)
                syncHome(showRow = r)
            }
        }
        link("Mettre à jour l'accueil maintenant") { syncHome() }
        link("Publier les chaînes dans l'onglet Direct", "Chaînes et programmes dans l'onglet Direct de Google TV") { main(MainFragment.A_LIVE_TAB) }
        if (com.elarbi.omniiptv.home.HomeScreen.disabled(this)) {
            link("Réactiver les rangées de l'accueil", "Elles ont été retirées avec « Tout retirer »") {
                com.elarbi.omniiptv.home.HomeScreen.setEnabled(this, true); syncHome()
            }
        }
        link("♻ Tout retirer du téléviseur (avant désinstallation)",
            "Rangées de l'accueil, « Continuer à regarder », onglet Direct et raccourcis d'Omni IPTV") { removeAllFromTv() }
    }

    private fun removeAllFromTv() {
        AlertDialog.Builder(this).setTitle("Tout retirer du téléviseur ?")
            .setMessage("Les rangées d'Omni IPTV sur l'accueil, « Continuer à regarder », les chaînes de l'onglet Direct et les raccourcis " +
                "seront supprimés. Faites-le avant de désinstaller l'application : certains téléviseurs les gardent sinon en mémoire.\n\n" +
                "Vos sources, listes et favoris dans l'application ne sont pas touchés.")
            .setPositiveButton("Tout retirer") { _, _ ->
                lifecycleScope.launch {
                    val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.elarbi.omniiptv.home.HomeScreen.removeAll(this@SettingsActivity)
                    }
                    Ui.toast(this@SettingsActivity, "$n élément(s) retiré(s) du téléviseur. Si l'accueil en affiche encore, " +
                        "redémarrez le téléviseur.")
                    render()
                }
            }
            .setNegativeButton("Annuler", null).show()
    }

    /** Met à jour l'accueil ; si demandé, propose d'y afficher la rangée (le téléviseur demande confirmation). */
    private fun syncHome(showRow: com.elarbi.omniiptv.home.HomeRows.Row? = null) {
        Ui.toast(this, "Mise à jour de l'accueil du téléviseur…")
        lifecycleScope.launch {
            val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try { com.elarbi.omniiptv.home.HomeScreen.sync(this@SettingsActivity) } catch (_: Throwable) {}
                showRow?.let { r -> com.elarbi.omniiptv.home.HomeScreen.ensureChannel(this@SettingsActivity, r.id, r.name, false) }
            }
            if (showRow != null) {
                if (id == null) Ui.toast(this@SettingsActivity, "Cet appareil ne gère pas les rangées d'accueil.")
                else if (!HomeRowUi.requestShow(this@SettingsActivity, id))
                    Ui.toast(this@SettingsActivity, "Ajoutez la rangée depuis l'accueil : Personnaliser les chaînes > Omni IPTV.")
            }
            render()
        }
    }

    private fun homeRowMenu(r: com.elarbi.omniiptv.home.HomeRows.Row) {
        val H = com.elarbi.omniiptv.home.HomeRows
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "✎ Renommer" to {
            val e = EditText(this).apply { setText(r.name); setTextColor(Color.WHITE) }
            AlertDialog.Builder(this).setTitle("Nom de la rangée").setView(e)
                .setPositiveButton("OK") { _, _ -> e.text.toString().trim().takeIf { it.isNotEmpty() }?.let { H.update(this, r.copy(name = it.take(40))); syncHome() } }
                .setNegativeButton("Annuler", null).show()
        }
        opts += "🧩 Contenu : ${H.kindLabel(r)}" to { chooseHomeContent { k, a, _ -> H.update(this, r.copy(kind = k, arg = a)); syncHome() } }
        opts += "Nombre d'éléments : ${r.max}" to {
            val n = listOf(10, 20, 30, 40, 60)
            AlertDialog.Builder(this).setTitle("Nombre d'éléments")
                .setSingleChoiceItems(n.map { "$it" }.toTypedArray(), n.indexOf(r.max)) { d, w -> d.dismiss(); H.update(this, r.copy(max = n[w])); syncHome() }
                .show()
        }
        opts += "Présentation : " + (if (r.style == "channel") "nom et logo de la chaîne" else "programme en cours (vignette composée)") to {
            H.update(this, r.copy(style = if (r.style == "channel") "program" else "channel")); syncHome()
        }
        opts += (if (r.enabled) "⬜ Retirer de l'accueil" else "✅ Afficher sur l'accueil") to {
            val n = r.copy(enabled = !r.enabled); H.update(this, n); syncHome(showRow = if (n.enabled) n else null)
        }
        if (r.enabled) opts += "📌 Demander l'affichage sur l'accueil" to { syncHome(showRow = r) }
        opts += "↑ Monter" to { H.move(this, r.id, -1); render() }
        opts += "↓ Descendre" to { H.move(this, r.id, 1); render() }
        opts += "🗑 Supprimer la rangée" to {
            lifecycleScope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { H.remove(this@SettingsActivity, r.id) }
                render()
            }
        }
        AlertDialog.Builder(this).setTitle(r.name)
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Fermer", null).show()
    }

    /** Choix du contenu d'une rangée : listes de favoris, reprise, récentes, en ce moment, catégorie d'une source. */
    private fun chooseHomeContent(done: (String, String, String) -> Unit) {
        val choices = ArrayList<Triple<String, String, String>>()   // kind, arg, nom proposé
        choices += Triple("main", "", "Omni IPTV")
        com.elarbi.omniiptv.data.FavLists.lists().forEach { choices += Triple("fav", it.id, "Omni · ${it.name}") }
        choices += Triple("resume", "", "Omni · Continuer à regarder")
        choices += Triple("watch", "", "Omni · À regarder")
        choices += Triple("recent", "", "Omni · Récentes")
        choices += Triple("now", "", "Omni · En ce moment")
        val labels = listOf("Mélange : reprise, favoris, à regarder") +
            com.elarbi.omniiptv.data.FavLists.lists().map { "★ Liste « ${it.name} »" } +
            listOf("▶ Continuer à regarder", "À regarder", "🕘 Regardées récemment", "📺 En ce moment (programmes en cours)", "🗂 Une catégorie d'une source…")
        AlertDialog.Builder(this).setTitle("Contenu de la rangée")
            .setItems(labels.toTypedArray()) { _, w ->
                if (w < choices.size) { val c = choices[w]; done(c.first, c.second, c.third); return@setItems }
                val srcs = Repo.sources.filter { it.type != SourceType.YOUTUBE }
                if (srcs.isEmpty()) return@setItems
                AlertDialog.Builder(this).setTitle("Source")
                    .setItems(srcs.map { it.name }.toTypedArray()) { _, i ->
                        val src = srcs[i]
                        Ui.toast(this, "Lecture des catégories…")
                        lifecycleScope.launch {
                            val groups = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                try { Edits.groups(src.id) } catch (e: Throwable) { emptyList() }
                            }
                            if (groups.isEmpty()) { Ui.toast(this@SettingsActivity, "Aucune catégorie : actualisez d'abord la source."); return@launch }
                            AlertDialog.Builder(this@SettingsActivity).setTitle("Catégorie de ${src.name}")
                                .setItems(groups.toTypedArray()) { _, g ->
                                    done("group", src.id + "\u0001" + groups[g], "Omni · " + groups[g].removePrefix("Films · ").removePrefix("Séries · "))
                                }.show()
                        }
                    }.show()
            }.show()
    }

    private fun theme() {
        val preset = ThemeManager.presets.firstOrNull { it.second == Prefs.themeBg && it.third == Prefs.themeAccent }?.first ?: "personnalisé"
        row("Thème prêt à l'emploi", preset) { themePresets() }
        row("Couleur de fond", ThemeManager.bg().label) { themePick(true) }
        row("Couleur d'accent", ThemeManager.accentDef().label) { themePick(false) }
        row("Forme des cartes, boutons et listes", ThemeManager.shape().label) {
            val l = ThemeManager.shapes
            AlertDialog.Builder(this).setTitle("Forme des éléments")
                .setSingleChoiceItems(l.map { it.label }.toTypedArray(), l.indexOf(ThemeManager.shape())) { d, w ->
                    d.dismiss()
                    Prefs.themeShape = l[w].id
                    restartForTheme()
                }.setNegativeButton("Annuler", null).show()
        }
        row("🖼 Fonds d'écran générés par IA", "${com.elarbi.omniiptv.data.Wallpapers.list(this).size} image(s)" +
            (if (Prefs.homeWallpaper) " — fond de l'accueil activé" else "") + " — écran de veille et fond de l'accueil") { LookUi.wallpapers(this) { render() } }
        row("🧩 Habillage des menus", Skins.label() + " — forme de la barre, du bandeau et de la bande des chaînes sur l'image") { LookUi.skins(this) { render() } }
        row("🌙 Écran de veille", (if (com.elarbi.omniiptv.data.Screensaver.isActive(this)) "Omni (actif)" else "celui du téléviseur") +
            " — images, heure, programmes des favoris") { LookUi.screensaver(this) { render() } }
        val g = ThemeManager.glassLevels
        row("Transparence des menus", (g.firstOrNull { it.first == Prefs.glass }?.second ?: "Translucides") +
            " — bande des chaînes, bandeau, barre et fenêtres posés sur l'image") {
            AlertDialog.Builder(this).setTitle("Transparence des menus")
                .setSingleChoiceItems(g.map { it.second }.toTypedArray(), g.indexOfFirst { it.first == Prefs.glass }.coerceAtLeast(0)) { d, w ->
                    d.dismiss()
                    Prefs.glass = g[w].first
                    restartForTheme()
                }.setNegativeButton("Annuler", null).show()
        }
    }

    private fun parental() {
        row(if (Prefs.pin.isBlank()) "Définir un code parental" else "Changer ou supprimer le code parental",
            if (Prefs.pin.isBlank()) "Aucun code" else "Code défini") { pinDialog() }
        toggle("Masquer les catégories pour adultes", Prefs.hideAdult) { Prefs.hideAdult = it; Repo.bump() }
        row("Groupes verrouillés", "${Prefs.lockedGroups.size} groupe(s) — les groupes adultes le sont d'office avec un code") { lockGroups() }
    }

    private fun reminders() {
        val rem = Reminders.list()
        if (rem.isEmpty()) note("Aucun rappel. Programmez-en depuis le Guide TV (OK sur un programme à venir).")
        rem.sortedBy { it.start }.forEach { r ->
            row("⏰ ${Ui.hm(r.start)} — ${r.title}", "${r.channelName} • OK pour annuler") { Reminders.toggle(this, r) }
        }
    }

    private fun updates() {
        note("Version installée : ${com.elarbi.omniiptv.data.Updates.currentName(this)} — " +
            com.elarbi.omniiptv.data.Updates.variantLabel(com.elarbi.omniiptv.data.Updates.variant(this)))
        link("📡 Depuis un autre appareil du réseau", "Téléviseur ou téléphone Omni IPTV qui affiche l'écran Réseau") { UpdateUi.fromPeers(this) }
        link("🌐 Écran Réseau : recevoir le fichier .apk ou partager cette version",
            "Adresse web et code affichés : envoyez le .apk depuis le navigateur d'un téléphone ou d'un ordinateur") { BackupUi.receive(this) { render() } }
        link("🔄 Rechercher la dernière version en ligne", "Télécharge et installe la version publiée pour cet appareil") { UpdateUi.online(this) }
        link("🔗 Depuis un lien", "Adresse d'un fichier .apk") { UpdateUi.fromLink(this) }
        link("📂 Depuis un fichier", "Clé USB, Téléchargements, sélecteur de fichiers") { UpdateUi.fromFile(this) }
        note("Chaque fichier est vérifié (Omni IPTV, même signature, version, variante) avant l'installation. Sources, listes et réglages sont conservés.")
    }

    private fun backupHelp() {
        note("Sauvegarde : sources et comptes, listes de favoris, chaînes modifiées, réglages, thème, contrôle parental, reprises de lecture, rappels.")
        link("💾 Exporter une sauvegarde complète", "Fichier dans Téléchargements (contient vos identifiants)") { BackupUi.export(this) }
        link("🌐 Recevoir une sauvegarde depuis un téléphone ou un ordinateur",
            "Le téléviseur affiche une adresse web et un code : choisissez le fichier dans le navigateur, il arrive ici") { BackupUi.receive(this) { render() } }
        link("🔗 Restaurer depuis un lien", "Google Drive, Dropbox, Pastebin, GitHub ou toute adresse en ligne") { BackupUi.fromLink(this) }
        link("📂 Restaurer depuis un fichier de l'appareil", "Téléchargements, clé USB, sélecteur de fichiers") { BackupUi.fromFile(this) }
        link("📤 Envoyer la sauvegarde complète vers le téléviseur",
            "Depuis cet appareil, sur le même réseau (le téléviseur affiche « Recevoir une sauvegarde »)") { TransferUi.send(this, full = true) }
        Backup.undoAvailable(this).takeIf { it > 0 }?.let { at ->
            link("↩ Annuler la dernière restauration",
                "Revenir à l'état du " + java.text.SimpleDateFormat("dd/MM/yyyy à HH:mm", java.util.Locale.FRANCE).format(java.util.Date(at))) { BackupUi.undo(this) }
        }
        link("📶 Tester les sources et le débit", "Serveur, compte, connexions, débit réel d'une chaîne, coupures, Internet") {
            startActivity(android.content.Intent(this, DiagnosticActivity::class.java).putExtra("mode", "sources"))
        }
        link("🧾 Journal des arrêts du streaming", "Arrêts, relances et erreurs constatés pendant vos lectures") {
            startActivity(android.content.Intent(this, DiagnosticActivity::class.java).putExtra("mode", "log"))
        }
        link("Raccourcis de la télécommande et mode d'emploi") { main(MainFragment.A_ABOUT) }
        link("♻ Avant de désinstaller : tout retirer du téléviseur", "Rangées de l'accueil, onglet Direct, raccourcis") { removeAllFromTv() }
        val journal = com.elarbi.omniiptv.data.CrashLog.journal()
        link("Journal des erreurs", if (journal.isBlank()) "Aucune erreur enregistrée" else "${journal.lines().count { it.startsWith("===") }} erreur(s) enregistrée(s) — à photographier pour la correction") {
            val tv = TextView(this).apply {
                text = journal.ifBlank { "Aucune erreur enregistrée." }.takeLast(12_000)
                textSize = 11f; setTextColor(Color.WHITE); setPadding(Ui.dp(this@SettingsActivity, 14), 0, Ui.dp(this@SettingsActivity, 14), 0)
            }
            AlertDialog.Builder(this).setTitle("Journal des erreurs")
                .setView(ScrollView(this).apply { addView(tv) })
                .setPositiveButton("Fermer", null)
                .setNeutralButton("Effacer") { _, _ -> com.elarbi.omniiptv.data.CrashLog.clear(); render() }
                .show()
        }
        note(com.elarbi.omniiptv.data.CrashLog.device())
    }

    /** Liste des entrées du téléviseur : HDMI affiché dans l'application, tuner via l'application TV. */
    private fun tvInputs() {
        val inputs = TunerSource.inputs(this)
        if (inputs.isEmpty()) { Ui.toast(this, "Aucune entrée TV détectée sur cet appareil."); return }
        val labels = inputs.map { "${it.label}  ·  ${it.kind}" } + "Ouvrir l'application TV du téléviseur"
        AlertDialog.Builder(this).setTitle("Entrées du téléviseur")
            .setItems(labels.toTypedArray()) { _, w ->
                if (w == inputs.size) { if (!TunerSource.openTvApp(this)) Ui.toast(this, "Application TV introuvable."); return@setItems }
                val i = inputs[w]
                if (i.passthrough) {
                    val ch = TunerSource.inputChannel(i)
                    com.elarbi.omniiptv.data.Repo.playContext = listOf(ch)
                    startActivity(android.content.Intent(this, PlayerActivity::class.java).putExtra("key", ch.key))
                } else {
                    AlertDialog.Builder(this).setTitle(i.label)
                        .setMessage(
                            "Android réserve l'image du tuner intégré (TNT, satellite, câble) à l'application TV du téléviseur : " +
                                "une application tierce ne peut pas l'afficher elle-même.\n\n" +
                                "Omni IPTV peut lister ces chaînes avec leurs programmes (« Chaînes du téléviseur ») et basculer " +
                                "sur la chaîne choisie dans l'application TV."
                        )
                        .setPositiveButton("Ouvrir l'application TV") { _, _ -> TunerSource.openTvApp(this) }
                        .setNegativeButton("Fermer", null).show()
                }
            }.show()
    }

    private fun restartForTheme() {
        Ui.toast(this, "Thème appliqué")
        startActivity(android.content.Intent(this, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        startActivity(android.content.Intent(this, SettingsActivity::class.java))
        com.elarbi.omniiptv.home.HomeSyncWorker.runNow(this)
    }

    private fun themePresets() {
        val p = ThemeManager.presets
        val labels = p.map { (name, bg, ac) ->
            "$name — ${ThemeManager.backgrounds.first { it.id == bg }.label} / ${ThemeManager.accents.first { it.id == ac }.label}"
        }
        AlertDialog.Builder(this).setTitle("Thèmes")
            .setItems(labels.toTypedArray()) { _, w ->
                Prefs.themeBg = p[w].second
                Prefs.themeAccent = p[w].third
                restartForTheme()
            }.show()
    }

    private fun themePick(background: Boolean) {
        val labels = if (background) ThemeManager.backgrounds.map { it.label } else ThemeManager.accents.map { it.label }
        val adapter = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val v = super.getView(position, convertView, parent) as TextView
                val color = if (background) ThemeManager.backgrounds[position].brand else ThemeManager.accents[position].color
                val dot = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(color)
                    setStroke(2, 0x66FFFFFF.toInt())
                    setSize(Ui.dp(this@SettingsActivity, 22), Ui.dp(this@SettingsActivity, 22))
                }
                v.setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null)
                v.compoundDrawablePadding = Ui.dp(this@SettingsActivity, 14)
                return v
            }
        }
        AlertDialog.Builder(this).setTitle(if (background) "Couleur de fond" else "Couleur d'accent")
            .setAdapter(adapter) { _, w ->
                if (background) Prefs.themeBg = ThemeManager.backgrounds[w].id else Prefs.themeAccent = ThemeManager.accents[w].id
                restartForTheme()
            }.show()
    }

    private fun pinDialog() {
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "Nouveau code (vide = supprimer)"
            setTextColor(0xFFFFFFFF.toInt())
        }
        val doApply = {
            AlertDialog.Builder(this).setTitle("Code parental").setView(e)
                .setPositiveButton("Enregistrer") { _, _ ->
                    Prefs.pin = e.text.toString().trim()
                    Prefs.unlocked = false
                    Ui.toast(this, if (Prefs.pin.isBlank()) "Code supprimé" else "Code enregistré")
                    render()
                }
                .setNegativeButton("Annuler", null).show()
            Unit
        }
        if (Prefs.pin.isBlank()) doApply() else Ui.askPin(this) { doApply() }
    }

    private fun lockGroups() {
        val src = Repo.activeSource() ?: run { Ui.toast(this, "Aucune source"); return }
        val groups = Edits.groups(src.id)
        val locked = Prefs.lockedGroups.toMutableSet()
        val checked = BooleanArray(groups.size) { groups[it] in locked }
        val go = {
            AlertDialog.Builder(this).setTitle("Groupes à verrouiller")
                .setMultiChoiceItems(groups.toTypedArray(), checked) { _, w, on -> if (on) locked.add(groups[w]) else locked.remove(groups[w]) }
                .setPositiveButton("Enregistrer") { _, _ ->
                    Prefs.lockedGroups = locked
                    if (Prefs.pin.isBlank()) Ui.toast(this, "Pensez à définir un code parental")
                    render()
                }
                .setNegativeButton("Annuler", null).show()
            Unit
        }
        if (Prefs.pin.isBlank()) go() else Ui.askPin(this) { go() }
    }

    companion object {
        private const val HINT = 0x99FFFFFF.toInt()
    }
}
