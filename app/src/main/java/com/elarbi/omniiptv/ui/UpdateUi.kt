package com.elarbi.omniiptv.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.elarbi.omniiptv.data.SourceTransfer
import com.elarbi.omniiptv.data.Updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Mise à jour d'Omni IPTV : en ligne, depuis un appareil du réseau, un navigateur, un lien ou un fichier. */
object UpdateUi {
    const val REQ_APK = 4723
    private var pending: File? = null
    private var watching = false

    // ---------------- Sources de la mise à jour ----------------

    fun online(a: FragmentActivity) {
        Ui.toast(a, "Recherche de la dernière version…")
        a.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Updates.latest(a) } }
            val t = r.getOrNull()
            val cur = Updates.currentName(a)
            if (t == null) {
                AlertDialog.Builder(a).setTitle("Version en ligne inconnue")
                    .setMessage("Impossible de lire la dernière version publiée (Internet coupé, ou publication sans fiche de version).\n\n" +
                        "Télécharger quand même le dernier fichier publié pour cet appareil ? Il sera vérifié avant l'installation.")
                    .setPositiveButton("Télécharger") { _, _ -> download(a, Updates.LATEST + Updates.apkName(Updates.variant(a))) }
                    .setNegativeButton("Annuler", null).show()
            } else if (t.second > Updates.currentCode(a)) {
                AlertDialog.Builder(a).setTitle("⬆ Omni IPTV ${t.first} disponible")
                    .setMessage("Version installée : $cur\nNouvelle version : ${t.first}\n\nTélécharger et installer maintenant ? Vos sources, listes et réglages sont conservés.")
                    .setPositiveButton("Télécharger et installer") { _, _ -> download(a, t.third) }
                    .setNegativeButton("Plus tard", null).show()
            } else {
                AlertDialog.Builder(a).setTitle("Omni IPTV est à jour")
                    .setMessage("Version installée : $cur\nDernière version publiée : ${t.first}")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    /** Autres téléviseurs ou téléphones du réseau dont l'écran « Réseau » est ouvert. */
    fun fromPeers(a: FragmentActivity) {
        Ui.toast(a, "Recherche des appareils Omni IPTV sur le réseau…")
        a.lifecycleScope.launch {
            val peers = withContext(Dispatchers.IO) { try { Updates.peers(a) } catch (e: Exception) { emptyList() } }
            val cur = Updates.currentCode(a)
            val myVar = Updates.variant(a)
            val labels = peers.map { p ->
                when {
                    !p.shares -> "📺 ${p.name}  (${p.host})\n     ne partage pas l'application (Omni 1.9.0 ou plus ancienne)"
                    else -> "📺 ${p.name}  (${p.host})\n     Omni ${p.versionName} · ${Updates.variantLabel(p.variant)}" + when {
                        p.variant != myVar -> "  ⚠ autre variante"
                        p.versionCode > cur -> "  ✅ plus récente"
                        p.versionCode == cur -> "  (même version)"
                        else -> "  (plus ancienne)"
                    }
                }
            } + "⌨ Saisir l'adresse de l'appareil…"
            AlertDialog.Builder(a)
                .setTitle(if (peers.isEmpty()) "Aucun appareil trouvé : sur l'autre appareil, ouvrez Réglages › Mise à jour › « Écran Réseau »" else "Télécharger la mise à jour depuis…")
                .setItems(labels.toTypedArray()) { _, w ->
                    if (w == peers.size) { askAddress(a); return@setItems }
                    val p = peers[w]
                    if (!p.shares) Ui.toast(a, "Mettez d'abord à jour cet appareil (1.9.1 ou plus récente) pour qu'il partage l'application.")
                    else download(a, "http://${p.host}:${p.port}/apk")
                }
                .setNegativeButton("Annuler", null).show()
        }
    }

    private fun askAddress(a: FragmentActivity) {
        val e = EditText(a).apply {
            hint = "ex. 192.168.1.23:47860"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        AlertDialog.Builder(a).setTitle("Adresse affichée par l'autre appareil").setView(e)
            .setPositiveButton("Télécharger") { _, _ ->
                val t = e.text.toString().trim().removePrefix("http://").trimEnd('/')
                val host = t.substringBefore(':')
                val port = t.substringAfter(':', "${SourceTransfer.PORT}").substringBefore('/').toIntOrNull() ?: SourceTransfer.PORT
                if (host.isBlank()) Ui.toast(a, "Adresse vide") else download(a, "http://$host:$port/apk")
            }
            .setNegativeButton("Annuler", null).show()
    }

    fun fromLink(a: FragmentActivity) {
        val e = EditText(a).apply {
            setText(Updates.LATEST + Updates.apkName(Updates.variant(a)))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setSelection(text.length)
        }
        AlertDialog.Builder(a).setTitle("🔗 Lien du fichier .apk").setView(e)
            .setPositiveButton("Télécharger") { _, _ ->
                var u = e.text.toString().trim()
                if (u.isBlank()) { Ui.toast(a, "Lien vide"); return@setPositiveButton }
                if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
                download(a, com.elarbi.omniiptv.data.Backup.directLink(u))
            }
            .setNegativeButton("Annuler", null).show()
    }

    fun fromFile(a: FragmentActivity, asked: Boolean = false) {
        if (Build.VERSION.SDK_INT < 30 && !asked &&
            a.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            BackupUi.ask(a, arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)) { fromFile(a, true) }
            return
        }
        a.lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) { try { Updates.findApks(a) } catch (e: Exception) { emptyList() } }
            val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE)
            val labels = files.map { "📦 ${it.name}\n     ${it.parent} · ${fmt.format(Date(it.lastModified()))} · ${it.length() / 1048576} Mo" } +
                "📂 Parcourir avec le sélecteur de fichiers…" + "🌐 Envoyer le fichier depuis un téléphone ou un ordinateur…"
            AlertDialog.Builder(a)
                .setTitle(if (files.isEmpty()) "Aucun fichier .apk trouvé (Téléchargements, clés USB)" else "Choisir le fichier .apk")
                .setItems(labels.toTypedArray()) { _, w ->
                    when (w - files.size) {
                        0 -> picker(a)
                        1 -> BackupUi.receive(a)
                        else -> check(a) { Updates.copy(a, files[w].inputStream()) }
                    }
                }
                .setNegativeButton("Annuler", null).show()
        }
    }

    private fun picker(a: FragmentActivity) {
        val intents = listOf(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
            Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        )
        for (i in intents) {
            try {
                @Suppress("DEPRECATION")
                a.startActivityForResult(i, REQ_APK)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        AlertDialog.Builder(a).setTitle("Pas de sélecteur de fichiers")
            .setMessage("Cet appareil n'a pas de sélecteur de fichiers. Envoyez le fichier .apk depuis le navigateur d'un téléphone ou d'un ordinateur.")
            .setPositiveButton("Écran Réseau") { _, _ -> BackupUi.receive(a) }
            .setNegativeButton("Fermer", null).show()
    }

    fun onActivityResult(a: FragmentActivity, requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQ_APK) return false
        val uri = data?.data
        if (resultCode == Activity.RESULT_OK && uri != null) check(a) {
            Updates.copy(a, a.contentResolver.openInputStream(uri) ?: throw IllegalArgumentException("Fichier illisible"))
        }
        return true
    }

    private fun check(a: FragmentActivity, get: () -> Updates.Info) {
        Ui.toast(a, "Vérification du fichier…")
        a.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { get() } }
            r.onSuccess { confirm(a, it) }.onFailure { fail(a, it) }
        }
    }

    private fun download(a: FragmentActivity, url: String) {
        ProgressUi.run(a, "Téléchargement de la mise à jour", { Updates.download(a, url) }) { r ->
            r.onSuccess { confirm(a, it) }.onFailure { fail(a, it) }
        }
    }

    // ---------------- Confirmation et installation ----------------

    fun confirm(a: Activity, i: Updates.Info) {
        if (a.isFinishing) return
        val b = AlertDialog.Builder(a)
        val keep = "\n\nVos sources, listes et réglages sont conservés. Omni IPTV se ferme pendant l'installation ; choisissez ensuite « Ouvrir »."
        when (i.status) {
            Updates.Status.NEWER -> b.setTitle("⬆ Installer Omni IPTV ${i.versionName} ?")
                .setMessage("Version installée : ${i.currentName}\nNouvelle version : ${i.versionName}$keep")
                .setPositiveButton("Installer") { _, _ -> install(a, i.file) }
                .setNegativeButton("Plus tard", null)
            Updates.Status.SAME -> b.setTitle("Version déjà installée")
                .setMessage("Omni IPTV ${i.versionName} est déjà installée sur cet appareil.")
                .setPositiveButton("Fermer", null)
                .setNeutralButton("Réinstaller quand même") { _, _ -> install(a, i.file) }
            Updates.Status.OLDER -> b.setTitle("Version plus ancienne")
                .setMessage("Fichier : Omni IPTV ${i.versionName}\nInstallée : ${i.currentName}\n\n" +
                    "Android n'installe pas une version plus ancienne par-dessus une plus récente. " +
                    "Il faudrait désinstaller Omni IPTV d'abord (faites une sauvegarde avant).")
                .setPositiveButton("OK", null)
            Updates.Status.OTHER_VARIANT -> b.setTitle("Autre variante : ${Updates.variantLabel(i.variant)}")
                .setMessage("Fichier : Omni IPTV ${i.versionName} (${Updates.variantLabel(i.variant)})\n" +
                    "Installée : ${i.currentName} (${Updates.variantLabel(Updates.variant(a))})\n\n" +
                    Updates.variantWarning(Updates.variant(a), i.variant) + keep)
                .setPositiveButton("Installer quand même") { _, _ -> install(a, i.file) }
                .setNegativeButton("Annuler", null)
        }
        b.show()
    }

    fun install(a: Activity, f: File) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(a).setTitle("Autoriser l'installation")
                .setMessage("Android doit autoriser Omni IPTV à installer des applications (une seule fois).\n\n" +
                    "Activez l'autorisation pour Omni IPTV, puis revenez avec la touche Retour : l'installation démarre aussitôt.")
                .setPositiveButton("Ouvrir le réglage") { _, _ ->
                    pending = f
                    watch(a)
                    val opened = listOf(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")),
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
                        Intent(Settings.ACTION_SECURITY_SETTINGS)
                    ).any { i -> try { a.startActivity(i); true } catch (e: Exception) { false } }
                    if (!opened) { pending = null; launch(a, f) }
                }
                .setNegativeButton("Annuler", null).show()
            return
        }
        launch(a, f)
    }

    /** Au retour du réglage d'autorisation, l'installation reprend. */
    private fun watch(a: Activity) {
        if (watching) return
        watching = true
        a.application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(act: Activity) {
                val f = pending ?: return
                pending = null
                if (Build.VERSION.SDK_INT < 26 || act.packageManager.canRequestPackageInstalls()) launch(act, f)
                else Ui.toast(act, "Installation non autorisée : la mise à jour n'a pas été installée.")
            }
            override fun onActivityCreated(act: Activity, b: Bundle?) {}
            override fun onActivityStarted(act: Activity) {}
            override fun onActivityPaused(act: Activity) {}
            override fun onActivityStopped(act: Activity) {}
            override fun onActivitySaveInstanceState(act: Activity, b: Bundle) {}
            override fun onActivityDestroyed(act: Activity) {}
        })
    }

    private fun launch(a: Activity, f: File) {
        if (!f.exists()) { Ui.toast(a, "Fichier de mise à jour effacé : recommencez."); return }
        val uri = try { FileProvider.getUriForFile(a, "${a.packageName}.files", f) } catch (e: Exception) {
            fail(a, e); return
        }
        @Suppress("DEPRECATION")
        val actions = listOf(Intent.ACTION_INSTALL_PACKAGE, Intent.ACTION_VIEW)
        for (act in actions) {
            try {
                a.startActivity(
                    Intent(act).setDataAndType(uri, Updates.MIME)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        AlertDialog.Builder(a).setTitle("Installation impossible ici")
            .setMessage("Cet appareil n'a pas d'installateur d'applications accessible. Installez le fichier .apk avec un gestionnaire de fichiers ou par clé USB.")
            .setPositiveButton("OK", null).show()
    }

    private fun fail(a: Activity, e: Throwable) {
        if (a.isFinishing) return
        AlertDialog.Builder(a).setTitle("Mise à jour impossible").setMessage(e.message ?: e.toString())
            .setPositiveButton("OK", null).show()
    }
}
