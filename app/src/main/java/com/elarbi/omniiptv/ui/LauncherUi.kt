package com.elarbi.omniiptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import com.elarbi.omniiptv.data.Launcher
import com.elarbi.omniiptv.data.LocalAdb
import com.elarbi.omniiptv.data.TunerSource
import com.elarbi.omniiptv.model.Channel

/** Fenêtres communes du mode « écran d'accueil » (accueil TV et Réglages). */
object LauncherUi {

    /** Activité d'accueil en cours (pour la fermer quand on rend la main au lanceur d'origine). */
    var homeInstance: java.lang.ref.WeakReference<Activity>? = null

    /** Active l'écran d'accueil Omni puis laisse Android demander lequel utiliser. */
    fun makeHome(a: Activity, done: () -> Unit = {}) {
        Launcher.setEnabled(a, true)
        Launcher.asked = true
        AlertDialog.Builder(a).setTitle("Omni IPTV comme écran d'accueil")
            .setMessage(
                "Le téléviseur va demander quelle application utiliser comme écran d'accueil :\n\n" +
                    "   1. choisissez « Omni IPTV » ;\n   2. puis « Toujours ».\n\n" +
                    "Si aucune question n'apparaît, la page Android « Application d'accueil » s'ouvre : choisissez-y Omni IPTV. " +
                    "Sans cette page, ouvrez la fiche du lanceur actuel et touchez « Effacer les valeurs par défaut », puis appuyez sur la touche Accueil.\n\n" +
                    "Pour revenir en arrière : Réglages > Lanceur du téléviseur > Revenir à l'écran d'accueil d'origine."
            )
            .setPositiveButton("Continuer") { _, _ ->
                Launcher.setShowOnHome(true)
                Launcher.openHome(a)
                watch(a, System.currentTimeMillis(), done)
            }
            .setNegativeButton("Annuler") { _, _ -> if (Launcher.canLeave(a)) Launcher.setEnabled(a, false); done() }
            .show()
    }

    /**
     * Après la demande : si l'utilisateur revient sur cet écran sans qu'Omni soit devenue l'écran d'accueil
     * (pas de question du système, ou « Une seule fois »), on propose le réglage Android.
     */
    private fun watch(a: Activity, since: Long, done: () -> Unit) {
        Handler(Looper.getMainLooper()).postDelayed({
            when {
                a.isFinishing -> done()
                Launcher.isDefault(a) -> {
                    done()
                    // L'accueil ouvert comme application devient inutile : une seule interface en mémoire.
                    if (a is TvHomeActivity && a !is HomeLauncherActivity) a.finish()
                }
                a.hasWindowFocus() -> { done(); askSettings(a) }
                System.currentTimeMillis() - since < 180_000L -> watch(a, since, done)
                else -> done()
            }
        }, 2500)
    }

    /**
     * Lanceur imposé par le fabricant : la touche Accueil ouvre Omni grâce au service d'accessibilité,
     * et Omni s'ouvre à l'allumage.
     */
    fun keyModeSetup(a: Activity, done: () -> Unit = {}) {
        if (!Launcher.keyServiceAvailable(a)) { otherVersion(a); done(); return }
        Launcher.setKeyMode(a, true)
        Launcher.setReplaceStock(a, true)
        Launcher.setBootStart(a, true)
        Launcher.setShowOnHome(true)
        Launcher.askedKey = true
        if (Launcher.serviceEnabled(a) || Launcher.enableServiceDirect(a)) {
            Ui.toast(a, "La touche Accueil ouvre maintenant Omni IPTV.")
            done(); return
        }
        AlertDialog.Builder(a).setTitle("Dernière étape : autoriser la touche Accueil")
            .setMessage(
                "Deux façons de faire :\n\n" +
                    "• Automatique (conseillé si le menu du téléviseur n'a pas « Accessibilité ») : Omni règle tout elle-même. " +
                    "Le téléviseur demandera une fois « Autoriser le débogage ? » : cochez « Toujours autoriser » puis OK.\n\n" +
                    "• Page Accessibilité : choisissez « Omni IPTV – touche Accueil », activez-le, confirmez « OK », puis Retour.\n\n" +
                    "Ce service ne lit ni le contenu de l'écran ni ce que vous tapez : il détecte seulement la touche Accueil " +
                    "et l'apparition du lanceur d'origine."
            )
            .setPositiveButton("Automatique") { _, _ -> autoSetup(a, done) }
            .setNeutralButton("Page Accessibilité") { _, _ ->
                if (Launcher.openAccessibilitySettings(a)) done()
                else AlertDialog.Builder(a).setTitle("Page Accessibilité introuvable")
                    .setMessage("Ce téléviseur n'a pas de page Accessibilité. Utilisez la configuration automatique.")
                    .setPositiveButton("Automatique") { _, _ -> autoSetup(a, done) }
                    .setNegativeButton("Fermer") { _, _ -> done() }.show()
            }
            .setNegativeButton("Plus tard") { _, _ -> done() }
            .show()
    }

    /**
     * Configuration automatique par le débogage du téléviseur (ADB local) : autorise Omni à activer
     * son service d'accessibilité, l'active, et propose Omni comme écran d'accueil d'Android.
     */
    fun autoSetup(a: Activity, done: () -> Unit = {}) {
        if (!Launcher.keyServiceAvailable(a)) { otherVersion(a); done(); return }
        Launcher.setKeyMode(a, true)
        Launcher.setReplaceStock(a, true)
        Launcher.setBootStart(a, true)
        Launcher.setShowOnHome(true)
        Launcher.setEnabled(a, true)
        val dlg = AlertDialog.Builder(a).setTitle("Configuration automatique")
            .setMessage("Connexion au débogage du téléviseur…")
            .setCancelable(false).create()
        dlg.show()
        val me = a.packageName
        val cmds = listOf(
            "pm grant $me android.permission.WRITE_SECURE_SETTINGS",
            "settings put secure enabled_accessibility_services '${Launcher.servicesWithOmni(a)}'",
            "settings put secure accessibility_enabled 1",
            "pm set-home-activity $me/${Launcher.ALIAS} || cmd package set-home-activity $me/${Launcher.ALIAS}"
        )
        Thread {
            val err: String? = try {
                LocalAdb.run(a, cmds) {
                    a.runOnUiThread {
                        dlg.setMessage("Le téléviseur affiche « Autoriser le débogage ? » :\n\n" +
                            "   1. cochez « Toujours autoriser depuis cet ordinateur » ;\n   2. choisissez « OK ».\n\nVous avez 2 minutes.")
                    }
                }
                null
            } catch (e: LocalAdb.Closed) {
                "Le débogage réseau (ADB) de ce téléviseur est fermé.\n\nIl s'active souvent dans les options pour les développeurs : " +
                    "Paramètres > Produits (ou À propos), appuyez 7 fois sur « Version » ou « Numéro de build », puis activez " +
                    "« Débogage USB » / « Débogage réseau » dans les options pour les développeurs. Relancez ensuite la configuration automatique."
            } catch (e: LocalAdb.Refused) {
                "L'autorisation a été refusée sur le téléviseur. Relancez et choisissez « OK » (avec « Toujours autoriser »)."
            } catch (e: java.net.SocketTimeoutException) {
                "Pas de réponse du téléviseur : l'autorisation n'a pas été donnée à temps. Relancez la configuration automatique."
            } catch (e: Throwable) {
                "Échec : ${e.message ?: e.javaClass.simpleName}"
            }
            a.runOnUiThread {
                try { dlg.dismiss() } catch (_: Exception) {}
                if (a.isFinishing) return@runOnUiThread
                val svc = Launcher.serviceEnabled(a) || Launcher.enableServiceDirect(a)
                val home = Launcher.isDefault(a)
                val msg = if (err != null) err else buildString {
                    append(if (svc) "✅ Touche Accueil : Omni IPTV.\n" else "⚠ Le service « touche Accueil » n'a pas pu être activé.\n")
                    append(if (home) "✅ Omni IPTV est l'écran d'accueil d'Android.\n" else "ℹ Le téléviseur garde son lanceur ; la touche Accueil passe quand même par Omni.\n")
                    append("\nAppuyez sur la touche Accueil (maison) de la télécommande pour essayer.")
                }
                AlertDialog.Builder(a).setTitle(if (err == null) "Configuration terminée" else "Configuration impossible")
                    .setMessage(msg)
                    .apply { if (err != null && err.contains("développeurs")) setNeutralButton("Paramètres du téléviseur") { _, _ -> Launcher.openSystemSettings(a) } }
                    .setPositiveButton("OK") { _, _ -> done() }
                    .show()
            }
        }.start()
    }

    // ---------------- Débogage sans fil (Android 11+, Google TV) ----------------

    /**
     * Sur le téléviseur : écran « Réseau » ouvert, la page web reçoit le code d'association du débogage sans fil
     * (la fenêtre du téléviseur qui l'affiche doit rester ouverte, d'où la saisie sur un téléphone).
     */
    fun wirelessSelf(a: androidx.fragment.app.FragmentActivity, done: () -> Unit = {}) {
        if (!com.elarbi.omniiptv.data.WirelessAdb.supported) {
            AlertDialog.Builder(a).setTitle("Débogage sans fil indisponible")
                .setMessage("Le débogage sans fil existe à partir d'Android 11. Sur ce téléviseur, utilisez la configuration automatique ou le choix de l'application d'accueil.")
                .setPositiveButton("OK", null).show()
            return
        }
        val code = (1000..9999).random().toString()
        var dlg: AlertDialog? = null
        val rcv = com.elarbi.omniiptv.data.SourceTransfer.Receiver(a, code, { _ -> }, null, null) { r ->
            a.runOnUiThread {
                if (r.homeIsOmni) { Launcher.setShowOnHome(true); Launcher.setBootStart(a, true) }
                dlg?.dismiss()
                AlertDialog.Builder(a).setTitle(if (r.homeIsOmni) "✅ Omni IPTV est l'écran d'accueil" else "Configuration")
                    .setMessage(r.text + if (r.homeIsOmni) "\n\nVous pouvez désactiver le débogage sans fil : Omni le rallume elle-même si un retour en arrière est demandé." else "")
                    .setPositiveButton("OK") { _, _ -> done() }.show()
            }
        }
        try { rcv.start() } catch (e: Exception) { Ui.toast(a, "Réception impossible : ${e.message}"); return }
        val ip = com.elarbi.omniiptv.data.SourceTransfer.localAddress()
        val msg = if (ip == null) "⚠ Réseau introuvable : connectez le téléviseur au Wi-Fi (le débogage sans fil en a besoin)." else
            "1. Sur un téléphone ou un ordinateur du même Wi-Fi, ouvrez dans le navigateur :\n\n      http://$ip:${rcv.port}\n\n" +
                "2. Sur le téléviseur : Paramètres › Système › Options pour les développeurs › Débogage sans fil (activé) › " +
                "« Associer l'appareil avec un code d'association ». Laissez cette fenêtre ouverte.\n\n" +
                "3. Sur la page, rubrique « Écran d'accueil », saisissez le code à 6 chiffres et le port affichés par le téléviseur, " +
                "puis « Associer et faire d'Omni l'accueil ».\n\n" +
                "Quelques secondes plus tard, la touche Accueil ouvre Omni IPTV. Gardez cet écran ouvert pendant ce temps " +
                "(vous pouvez aller dans les Paramètres, Omni attend en arrière-plan)."
        dlg = AlertDialog.Builder(a).setTitle("🏠 Devenir l'écran d'accueil (débogage sans fil)")
            .setMessage(msg)
            .setPositiveButton("Ouvrir les options pour les développeurs") { _, _ ->
                try { a.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                catch (e: Exception) { Launcher.openSystemSettings(a) }
            }
            .setNegativeButton("Fermer", null)
            .setOnDismissListener { rcv.stop() }
            .create()
        // Le bouton « Ouvrir » ne doit pas fermer la fenêtre (le serveur doit rester actif).
        dlg.setOnShowListener {
            dlg?.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                try { a.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                catch (e: Exception) { Launcher.openSystemSettings(a) }
            }
        }
        dlg.show()
    }

    /** Sur le téléviseur, déjà associé : rétablit le lanceur d'origine (Omni rallume le débogage sans fil si elle peut). */
    fun wirelessUndo(a: Activity, done: () -> Unit = {}) {
        // Jamais d'écran bloqué : bouton Annuler et délai maximal, puis la marche à suivre à la main.
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        fun result(ok: Boolean, text: String) {
            if (!finished.compareAndSet(false, true)) return
            handler.post {
                if (a.isFinishing) return@post
                AlertDialog.Builder(a).setTitle(if (ok) "Lanceur d'origine rétabli" else "Retour impossible pour l'instant")
                    .setMessage(text + if (!ok) "\n\n" + MANUAL_UNDO else "")
                    .setPositiveButton("OK") { _, _ -> done() }
                    .apply { if (!ok) setNeutralButton("Paramètres du téléviseur") { _, _ -> Launcher.openSystemSettings(a) } }
                    .show()
            }
        }
        val dlg = AlertDialog.Builder(a).setTitle("Rétablir le lanceur d'origine")
            .setMessage("Connexion au débogage sans fil… (30 secondes au plus)")
            .setCancelable(false)
            .setNegativeButton("Annuler") { _, _ ->
                com.elarbi.omniiptv.data.WirelessAdb.disconnect()
                result(false, "Opération annulée.")
            }
            .create()
        dlg.show()
        handler.postDelayed({
            if (!finished.get()) {
                try { dlg.dismiss() } catch (_: Exception) {}
                com.elarbi.omniiptv.data.WirelessAdb.disconnect()
                result(false, "Le débogage sans fil ne répond pas.")
            }
        }, 30_000)
        Thread {
            val r = try { com.elarbi.omniiptv.data.LauncherAdb.reconnectAndRun(a) { c -> com.elarbi.omniiptv.data.LauncherAdb.undo(c, local = true) } }
            catch (e: Throwable) { com.elarbi.omniiptv.data.LauncherAdb.Report(false, false, listOf("Erreur : ${e.message}")) }
            handler.post { try { dlg.dismiss() } catch (_: Exception) {} }
            result(r.ok, r.text)
        }.start()
    }

    /** Retour au lanceur d'origine sans débogage : par les Paramètres Android du téléviseur. */
    const val MANUAL_UNDO = "Sans débogage sans fil : touche Réglages (roue dentée) de la télécommande › Applications › " +
        "Afficher toutes les applications › Applications système › « Google TV Home » (ou le lanceur du téléviseur) › Activer. " +
        "Ou depuis le Mac : double-clic sur « Retour-accueil-Google-TV.command »."

    /**
     * Depuis un téléphone : le téléviseur affiche le code d'association, on le saisit ici ;
     * le téléphone configure alors Omni IPTV comme écran d'accueil du téléviseur.
     */
    fun wirelessRemote(a: Activity) {
        val ctx = a
        fun field(hint: String, digits: Boolean) = android.widget.EditText(ctx).apply {
            this.hint = hint
            isSingleLine = true
            inputType = if (digits) android.text.InputType.TYPE_CLASS_NUMBER else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val host = field("Adresse du téléviseur et port d'association (ex. 192.168.100.43:34479)", false)
        val code = field("Code d'association (6 chiffres)", true)
        val conn = field("Port de connexion (facultatif, écran « Débogage sans fil »)", true)
        val strong = android.widget.CheckBox(ctx).apply { text = "Si le téléviseur impose son lanceur, le mettre en veille (réversible)"; isChecked = true }
        val box = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 8), Ui.dp(ctx, 20), 0)
            addView(android.widget.TextView(ctx).apply {
                text = "Sur le téléviseur : Options pour les développeurs › Débogage sans fil › « Associer l'appareil avec un code d'association ». " +
                    "Recopiez ici ce qu'il affiche (Omni IPTV doit être installée sur le téléviseur)."
                textSize = 13f
            })
            addView(host); addView(code); addView(conn); addView(strong)
        }
        AlertDialog.Builder(a).setTitle("📺 Omni IPTV, écran d'accueil d'un téléviseur").setView(box)
            .setPositiveButton("Configurer") { _, _ -> remoteRun(a, host.text.toString(), code.text.toString(), conn.text.toString(), if (strong.isChecked) "strong" else "soft") }
            .setNeutralButton("Rétablir l'original") { _, _ -> remoteRun(a, host.text.toString(), code.text.toString(), conn.text.toString(), "undo") }
            .setNegativeButton("Annuler", null).show()
    }

    private fun remoteRun(a: Activity, hostPort: String, code: String, conn: String, mode: String) {
        val t = hostPort.trim().removePrefix("http://").trimEnd('/')
        val host = t.substringBefore(':')
        val pairPort = t.substringAfter(':', "").toIntOrNull() ?: 0
        if (host.isBlank()) { Ui.toast(a, "Adresse du téléviseur manquante"); return }
        if (code.isNotBlank() && pairPort == 0) { Ui.toast(a, "Ajoutez le port d'association après l'adresse (deux-points)"); return }
        val dlg = AlertDialog.Builder(a).setTitle("Configuration du téléviseur").setMessage("Association et connexion…").setCancelable(false).create()
        dlg.show()
        Thread {
            val action: (android.content.Context) -> com.elarbi.omniiptv.data.LauncherAdb.Report = when (mode) {
                "undo" -> { c -> com.elarbi.omniiptv.data.LauncherAdb.undo(c, local = false) }
                "soft" -> { c -> com.elarbi.omniiptv.data.LauncherAdb.setup(c, false, local = false) }
                else -> { c -> com.elarbi.omniiptv.data.LauncherAdb.setup(c, true, local = false) }
            }
            val r = try {
                com.elarbi.omniiptv.data.LauncherAdb.remotePairAndRun(a, host, pairPort, code.filter { it.isDigit() }, conn.filter { it.isDigit() }.toIntOrNull(), action)
            } catch (e: Throwable) { com.elarbi.omniiptv.data.LauncherAdb.Report(false, false, listOf("Erreur : ${e.message}")) }
            a.runOnUiThread {
                try { dlg.dismiss() } catch (_: Exception) {}
                if (a.isFinishing) return@runOnUiThread
                AlertDialog.Builder(a).setTitle(if (r.homeIsOmni) "✅ Omni IPTV est l'accueil du téléviseur" else "Résultat")
                    .setMessage(r.text).setPositiveButton("OK", null).show()
            }
        }.start()
    }

    /** Version Google TV : pas de touche Accueil (bloquée par Play Protect hors Play Store). */
    fun otherVersion(a: Activity) {
        AlertDialog.Builder(a).setTitle("Touche Accueil non disponible")
            .setMessage("Cette version d'Omni IPTV est faite pour Google TV et les appareils avec Google Play : Play Protect " +
                "refuse l'installation hors Play Store des applications qui prennent la touche Accueil.\n\n" +
                "Sur un téléviseur Android sans Google qui impose son lanceur (comme le Denvel), installez la version " +
                "« TV sans Google » d'Omni IPTV : elle contient cette fonction.")
            .setPositiveButton("OK", null).show()
    }

    private fun askSettings(a: Activity) {
        val cur = Launcher.defaultHome(a)
        AlertDialog.Builder(a).setTitle("Choisir l'écran d'accueil")
            .setMessage(
                "L'écran d'accueil actuel reste « ${Launcher.label(a, cur)} ».\n\n" +
                    "Ouvrez le réglage ci-dessous et choisissez Omni IPTV, puis appuyez sur la touche Accueil (maison) de la télécommande."
            )
            .setPositiveButton("Application d'accueil") { _, _ ->
                if (!Launcher.openHomeSettings(a)) {
                    if (cur != null && cur != "android") Launcher.openAppDetails(a, cur)
                    else Launcher.openSystemSettings(a)
                    Ui.toast(a, "Touchez « Effacer les valeurs par défaut », puis la touche Accueil.")
                }
            }
            .setNeutralButton("Autre méthode") { _, _ -> keyModeSetup(a) }
            .setNegativeButton("Fermer", null).show()
    }

    /** Rend la main au lanceur d'origine du téléviseur. */
    fun leaveHome(a: Activity) {
        // Lanceur du téléviseur en veille : retirer Omni laisserait un écran vide. On le réactive d'abord.
        if (!Launcher.canLeave(a)) {
            AlertDialog.Builder(a).setTitle("Omni IPTV est le seul écran d'accueil")
                .setMessage("Le lanceur d'origine du téléviseur est en veille. Pour y revenir, il faut d'abord le réactiver " +
                    "par le débogage sans fil (Omni s'en charge si elle a déjà été associée).")
                .setPositiveButton("Réactiver le lanceur d'origine") { _, _ -> wirelessUndo(a) }
                .setNegativeButton("Annuler", null).show()
            return
        }
        AlertDialog.Builder(a).setTitle("Revenir à l'écran d'accueil d'origine ?")
            .setMessage("La touche Accueil (maison) ouvrira de nouveau le lanceur du téléviseur. Omni IPTV reste installée et s'ouvre depuis la liste des applications.")
            .setPositiveButton("Revenir") { _, _ ->
                Launcher.setEnabled(a, false)
                Launcher.setKeyMode(a, false)
                Launcher.setBootStart(a, false)
                Launcher.setShowOnHome(false)
                homeInstance?.get()?.let { if (it !== a) it.finish() }
                Launcher.openHome(a)
                if (a is HomeLauncherActivity) a.finish()
            }
            .setNegativeButton("Annuler", null).show()
    }

    /** Choix de l'application TV du fabricant (celle qui affiche HDMI, AV, antenne…). */
    fun chooseTvApp(a: Activity, done: () -> Unit = {}) {
        val apps = Launcher.apps(a)
        val likely = Launcher.tvLike(apps)
        val ordered = likely + (apps - likely.toSet())
        val labels = listOf("Automatique (détection)") + ordered.map { (if (it in likely) "📺 " else "") + it.label }
        val cur = ordered.indexOfFirst { it.pkg == Launcher.tvApp }.let { if (it < 0) 0 else it + 1 }
        AlertDialog.Builder(a).setTitle("Application TV (entrées HDMI, AV, antenne)")
            .setSingleChoiceItems(labels.toTypedArray(), cur) { d, w ->
                Launcher.tvApp = if (w == 0) "" else ordered[w - 1].pkg
                d.dismiss(); done()
            }
            .setNegativeButton("Annuler", null).show()
    }

    /** Touche « Source » / « Input » : entrées du téléviseur, application TV, lanceur d'origine. */
    fun inputs(a: Activity, play: (Channel) -> Unit) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        for (i in TunerSource.inputs(a)) {
            opts += "${i.label}  ·  ${i.kind}" to { openInput(a, i, play) }
        }
        opts += "📺 Application TV du téléviseur" to { openTv(a) }
        for (h in Launcher.otherHomes(a)) opts += "🏠 ${h.label} (écran d'accueil d'origine)" to {
            if (!Launcher.launchHome(a, h)) Ui.toast(a, "Impossible d'ouvrir ${h.label}.")
        }
        opts += "⚙ Paramètres du téléviseur" to { Launcher.openSystemSettings(a); Unit }
        AlertDialog.Builder(a).setTitle("Entrées et sources du téléviseur")
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Fermer", null).show()
    }

    fun openInput(a: Activity, i: TunerSource.Input, play: (Channel) -> Unit) {
        if (i.passthrough) play(TunerSource.inputChannel(i))
        else AlertDialog.Builder(a).setTitle(i.label)
            .setMessage("Android réserve l'image de cette source à l'application TV du téléviseur. Omni IPTV l'ouvre pour vous.")
            .setPositiveButton("Ouvrir l'application TV") { _, _ -> openTv(a) }
            .setNegativeButton("Fermer", null).show()
    }

    /** Ouvre l'application TV ; si elle est introuvable, propose de la choisir. */
    fun openTv(a: Activity) {
        if (Launcher.openTv(a)) return
        AlertDialog.Builder(a).setTitle("Application TV introuvable")
            .setMessage("Choisissez l'application qui affiche les entrées HDMI, AV et l'antenne sur ce téléviseur (souvent « TV », « Live TV » ou « TvPlayer »). " +
                "Vous pouvez aussi ouvrir l'écran d'accueil d'origine, qui donne accès à ces entrées.")
            .setPositiveButton("Choisir") { _, _ -> chooseTvApp(a) { Launcher.openTv(a) } }
            .setNeutralButton("Accueil d'origine") { _, _ ->
                Launcher.otherHomes(a).firstOrNull()?.let { Launcher.launchHome(a, it) } ?: Ui.toast(a, "Aucun autre écran d'accueil trouvé.")
            }
            .setNegativeButton("Fermer", null).show()
    }
}
