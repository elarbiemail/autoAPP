package com.elarbi.omniiptv.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.elarbi.omniiptv.data.Backup
import com.elarbi.omniiptv.data.Http
import com.elarbi.omniiptv.data.Repo
import com.elarbi.omniiptv.data.SourceTransfer
import com.elarbi.omniiptv.home.HomeSyncWorker
import com.elarbi.omniiptv.model.Source
import com.elarbi.omniiptv.model.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sauvegarde et restauration : export dans Téléchargements, envoi d'un fichier depuis le navigateur
 * d'un téléphone ou d'un ordinateur (page web servie par le téléviseur), lien en ligne, fichier de l'appareil,
 * envoi depuis l'application du téléphone. Restaurer peut tout remplacer (puis redémarrer) ou seulement ajouter.
 */
object BackupUi {
    const val REQ_FILE = 4721
    const val REQ_PERM = 4722
    private var pending: (() -> Unit)? = null
    private const val MAX_BYTES = 40 * 1024 * 1024

    // ---------------- Export ----------------

    fun export(a: FragmentActivity, asked: Boolean = false) {
        if (Build.VERSION.SDK_INT < 29 && !asked &&
            a.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            ask(a, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE)) { export(a, true) }
            return
        }
        Ui.toast(a, "Création de la sauvegarde…")
        a.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Backup.export(a) } }
            r.onSuccess { where ->
                AlertDialog.Builder(a).setTitle("💾 Sauvegarde enregistrée")
                    .setMessage(
                        "Fichier : $where\n\n" +
                            "Contenu : sources et comptes, listes de favoris, chaînes modifiées, réglages, thème, contrôle parental, " +
                            "reprises de lecture, rappels, chaînes YouTube.\n\n" +
                            "Pour la garder hors du téléviseur : « Récupérer depuis un navigateur », puis ouvrez l'adresse affichée " +
                            "sur un téléphone ou un ordinateur.\n\n" +
                            "Le fichier contient vos identifiants : ne le publiez pas."
                    )
                    .setPositiveButton("OK", null)
                    .setNeutralButton("Récupérer depuis un navigateur") { _, _ -> receive(a) }
                    .show()
            }.onFailure { error(a, "Sauvegarde impossible", it) }
        }
    }

    // ---------------- Réception (page web et téléphone) ----------------

    /** Ouvre la réception : page web http://adresse:47860 et envoi depuis l'application du téléphone. */
    fun receive(a: FragmentActivity, onSources: (() -> Unit)? = null) {
        val code = (1000..9999).random().toString()
        var dlg: AlertDialog? = null
        val rcv = SourceTransfer.Receiver(a, code, { summary ->
            a.runOnUiThread {
                dlg?.dismiss()
                AlertDialog.Builder(a).setTitle("Sources reçues").setMessage(summary).setPositiveButton("OK", null).show()
                onSources?.invoke()
            }
        }, { p ->
            a.runOnUiThread {
                dlg?.dismiss()
                if (!a.isFinishing) confirm(a, p) { onSources?.invoke() }
            }
        }, { u ->
            a.runOnUiThread {
                dlg?.dismiss()
                UpdateUi.confirm(a, u)
            }
        })
        try { rcv.start() } catch (e: Exception) { Ui.toast(a, "Réception impossible : ${e.message}"); return }
        val ip = SourceTransfer.localAddress()
        val d = { v: Int -> Ui.dp(a, v) }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(d(24), d(8), d(24), d(4)) }
        fun line(t: String, size: Float = 15f, color: Int = 0xCCFFFFFF.toInt(), top: Int = 10) = TextView(a).apply {
            text = t; textSize = size; setTextColor(color); setPadding(0, d(top), 0, 0)
        }
        if (ip == null) {
            box.addView(line("⚠ Réseau introuvable : connectez le téléviseur au Wi-Fi ou au câble, puis rouvrez cet écran.", 16f, Color.WHITE, 0))
        } else {
            box.addView(line("1. Sur un téléphone ou un ordinateur connecté au même réseau, ouvrez le navigateur à l'adresse :", 16f, Color.WHITE, 0))
            box.addView(TextView(a).apply {
                text = "http://$ip:${rcv.port}"
                textSize = 26f; setTypeface(typeface, Typeface.BOLD); setTextColor(ThemeManager.accent); gravity = Gravity.CENTER
                setPadding(0, d(8), 0, d(4))
            })
            box.addView(line("2. Saisissez ce code sur la page, puis envoyez une sauvegarde ou une mise à jour (.apk) :", 16f, Color.WHITE))
        }
        box.addView(TextView(a).apply {
            text = code.toCharArray().joinToString("  ")
            textSize = 40f; setTypeface(typeface, Typeface.BOLD); setTextColor(ThemeManager.accent); gravity = Gravity.CENTER
        })
        box.addView(line(
            "La page permet aussi de télécharger la sauvegarde et l'application de cet appareil.\n" +
                "Les autres appareils Omni IPTV du réseau peuvent y prendre cette version : Réglages › Mise à jour › « Depuis un autre appareil du réseau ».\n" +
                "Gardez cet écran ouvert pendant l'envoi.",
            13f, 0x99FFFFFF.toInt()
        ))
        dlg = AlertDialog.Builder(a).setTitle("📡 Réseau : sauvegarde et mise à jour")
            .setView(android.widget.ScrollView(a).apply { addView(box) })
            .setNegativeButton("Fermer", null)
            .setOnDismissListener { rcv.stop() }
            .show()
    }

    // ---------------- Lien en ligne ----------------

    fun fromLink(a: FragmentActivity) {
        val e = EditText(a).apply {
            hint = "https://…  (Google Drive, Dropbox, Pastebin, GitHub…)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0)
            addView(TextView(a).apply {
                text = "Google Drive : partagez le fichier en « Tous les utilisateurs disposant du lien ». " +
                    "Les liens de partage Drive, Dropbox, Pastebin et GitHub sont convertis automatiquement."
                textSize = 13f; setTextColor(0x99FFFFFF.toInt())
            })
            addView(e)
        }
        AlertDialog.Builder(a).setTitle("🔗 Restaurer depuis un lien").setView(box)
            .setPositiveButton("Télécharger") { _, _ ->
                val u = e.text.toString().trim()
                if (u.isBlank()) { Ui.toast(a, "Lien vide"); return@setPositiveButton }
                Ui.toast(a, "Téléchargement de la sauvegarde…")
                a.lifecycleScope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { Backup.inspect(Http.get(Backup.directLink(u))) } }
                    r.onSuccess { confirm(a, it) }.onFailure { error(a, "Restauration impossible", it) }
                }
            }
            .setNegativeButton("Annuler", null).show()
        e.requestFocus()
    }

    // ---------------- Fichier de l'appareil ----------------

    fun fromFile(a: FragmentActivity, asked: Boolean = false) {
        if (Build.VERSION.SDK_INT < 30 && !asked &&
            a.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            ask(a, arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)) { fromFile(a, true) }
            return
        }
        a.lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) { try { Backup.findFiles(a) } catch (e: Exception) { emptyList() } }
            val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE)
            val labels = files.map { "📄 ${it.name}\n     ${fmt.format(Date(it.lastModified()))} · ${(it.length() / 1024).coerceAtLeast(1)} Ko" } +
                "📂 Parcourir avec le sélecteur de fichiers…" + "⌨ Saisir le chemin du fichier…" + "🌐 Envoyer le fichier depuis un téléphone ou un ordinateur…"
            AlertDialog.Builder(a)
                .setTitle(if (files.isEmpty()) "Aucune sauvegarde trouvée dans Téléchargements" else "Choisir la sauvegarde")
                .setItems(labels.toTypedArray()) { _, w ->
                    when (w - files.size) {
                        0 -> picker(a)
                        1 -> askPath(a)
                        2 -> receive(a)
                        else -> readAndConfirm(a) { files[w].readText() }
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
                a.startActivityForResult(i, REQ_FILE)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        AlertDialog.Builder(a).setTitle("Pas de sélecteur de fichiers")
            .setMessage(
                "Cet appareil n'a pas de sélecteur de fichiers.\n\n" +
                    "Le plus simple : envoyez le fichier depuis le navigateur d'un téléphone ou d'un ordinateur."
            )
            .setPositiveButton("Envoyer depuis un navigateur") { _, _ -> receive(a) }
            .setNegativeButton("Fermer", null).show()
    }

    private fun askPath(a: FragmentActivity) {
        val e = EditText(a).apply {
            @Suppress("DEPRECATION")
            setText(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS).absolutePath + "/")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setSelection(text.length)
        }
        AlertDialog.Builder(a).setTitle("Chemin du fichier de sauvegarde").setView(e)
            .setPositiveButton("Ouvrir") { _, _ ->
                val f = File(e.text.toString().trim())
                readAndConfirm(a) {
                    if (!f.exists()) throw IllegalArgumentException("Fichier introuvable : ${f.absolutePath}")
                    if (f.length() > MAX_BYTES) throw IllegalArgumentException("Fichier trop gros.")
                    f.readText()
                }
            }
            .setNegativeButton("Annuler", null).show()
    }

    /** Résultat du sélecteur de fichiers ; renvoie vrai si la demande venait d'ici. */
    fun onActivityResult(a: FragmentActivity, requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQ_FILE) return false
        val uri = data?.data
        if (resultCode == Activity.RESULT_OK && uri != null) readAndConfirm(a) { readUri(a, uri) }
        return true
    }

    fun readUri(a: Activity, uri: Uri): String {
        val input = a.contentResolver.openInputStream(uri) ?: throw IllegalArgumentException("Fichier illisible")
        return input.use {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(65536)
            while (true) {
                val n = it.read(buf); if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_BYTES) throw IllegalArgumentException("Fichier trop gros (40 Mo au plus).")
            }
            String(out.toByteArray(), Charsets.UTF_8)
        }
    }

    private fun readAndConfirm(a: FragmentActivity, read: () -> String) {
        a.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Backup.inspect(read()) } }
            r.onSuccess { confirm(a, it) }.onFailure { error(a, "Restauration impossible", it) }
        }
    }

    // ---------------- Autorisations ----------------

    fun ask(a: FragmentActivity, perms: Array<String>, then: () -> Unit) {
        pending = then
        a.requestPermissions(perms, REQ_PERM)
    }

    /** Réponse à la demande d'accès au stockage : l'action continue dans tous les cas. */
    fun onPermissions(requestCode: Int): Boolean {
        if (requestCode != REQ_PERM) return false
        val p = pending; pending = null
        p?.invoke()
        return true
    }

    // ---------------- Confirmation et restauration ----------------

    /** Demande quoi faire de la sauvegarde reçue ; [onClose] est appelé si rien n'impose de redémarrer. */
    fun confirm(a: FragmentActivity, p: Backup.Parsed, onClose: () -> Unit = {}) {
        if (a.isFinishing) return
        val b = AlertDialog.Builder(a).setTitle("Restaurer : ${p.title} ?")
        if (p.kind == Backup.Kind.FULL) {
            b.setMessage(
                p.detail + "\n\n" +
                    "• Tout remplacer : les sources, listes, réglages et reprises de cet appareil sont remplacés par ceux de la sauvegarde, " +
                    "puis Omni IPTV redémarre. L'état actuel est gardé (« Annuler la dernière restauration »).\n" +
                    "• Ajouter : garde tout et ajoute seulement les sources, listes de favoris et chaînes YouTube."
            )
                .setPositiveButton("Tout remplacer") { _, _ -> restoreAll(a, p) }
                .setNeutralButton("Ajouter") { _, _ -> merge(a, p, onClose) }
        } else {
            b.setMessage(p.detail + "\n\nLes sources et listes sont ajoutées à celles de cet appareil (rien n'est supprimé).")
                .setPositiveButton("Ajouter") { _, _ -> merge(a, p, onClose) }
        }
        b.setNegativeButton("Annuler") { _, _ -> onClose() }
            .setOnCancelListener { onClose() }
            .show()
    }

    private fun restoreAll(a: Activity, p: Backup.Parsed) {
        try {
            // Verrou sur Repo : rien ne doit réécrire les anciennes sources entre la restauration et le redémarrage.
            synchronized(Repo) {
                Backup.restoreAll(a, p.o)
                restart(a)
            }
        } catch (e: Exception) {
            AlertDialog.Builder(a).setTitle("Restauration impossible").setMessage(e.message ?: e.toString())
                .setPositiveButton("OK", null).show()
        }
    }

    private fun merge(a: FragmentActivity, p: Backup.Parsed, onClose: () -> Unit) {
        val before = Repo.sources.map { it.id }.toSet()
        val summary = try { Backup.merge(p) } catch (e: Exception) { error(a, "Ajout impossible", e); onClose(); return }
        val fresh = Repo.sources.filter { it.id !in before && iptv(it) }
        HomeSyncWorker.runNow(a)
        val b = AlertDialog.Builder(a).setTitle("Sauvegarde ajoutée")
            .setMessage(summary + if (fresh.isNotEmpty()) "\n\nCharger maintenant les chaînes des nouvelles sources ?" else "")
        if (fresh.isNotEmpty()) {
            b.setPositiveButton("Charger") { _, _ -> load(a, fresh, onClose) }
                .setNegativeButton("Plus tard") { _, _ -> onClose() }
        } else b.setPositiveButton("OK") { _, _ -> onClose() }
        b.setOnCancelListener { onClose() }.show()
    }

    /** Relance complète de l'application (nouveau processus) pour relire la configuration restaurée. */
    fun restart(a: Activity) {
        a.startActivity(
            Intent(a, RestartActivity::class.java)
                .putExtra("pid", android.os.Process.myPid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        Runtime.getRuntime().exit(0)
    }

    fun undo(a: FragmentActivity) {
        val at = Backup.undoAvailable(a)
        if (at == 0L) { Ui.toast(a, "Aucune restauration à annuler."); return }
        AlertDialog.Builder(a).setTitle("↩ Annuler la dernière restauration ?")
            .setMessage(
                "Omni IPTV revient à l'état d'avant la restauration du " +
                    SimpleDateFormat("dd/MM/yyyy à HH:mm", Locale.FRANCE).format(Date(at)) + ", puis redémarre."
            )
            .setPositiveButton("Revenir en arrière") { _, _ ->
                a.lifecycleScope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { Backup.inspect(Backup.undoText(a)) } }
                    r.onSuccess { restoreAll(a, it) }.onFailure { error(a, "Retour impossible", it) }
                }
            }
            .setNegativeButton("Annuler", null).show()
    }

    // ---------------- Après le redémarrage ----------------

    /** Au premier écran après une restauration : résumé et chargement des chaînes manquantes. */
    fun afterRestore(a: FragmentActivity, done: () -> Unit) {
        val prefs = a.getSharedPreferences("restore", android.content.Context.MODE_PRIVATE)
        val summary = prefs.getString("summary", null) ?: return
        prefs.edit().remove("summary").apply()
        HomeSyncWorker.runNow(a)
        val need = Repo.sources.filter { iptv(it) && Repo.listFileSize(it.id) == 0L }
        val b = AlertDialog.Builder(a).setTitle("✅ Sauvegarde restaurée")
            .setMessage(summary + if (need.isNotEmpty()) "\n\nLes chaînes de ${need.size} source(s) ne sont pas encore sur cet appareil. Les charger maintenant ?" else "")
        if (need.isNotEmpty()) {
            b.setPositiveButton("Charger les chaînes") { _, _ -> load(a, need, done) }
                .setNegativeButton("Plus tard", null)
        } else b.setPositiveButton("OK", null)
        b.show()
    }

    private fun iptv(s: Source) = s.type == SourceType.M3U || s.type == SourceType.XTREAM || s.type == SourceType.STALKER

    private fun load(a: FragmentActivity, list: List<Source>, done: () -> Unit) {
        ProgressUi.run(a, "Chargement des chaînes", {
            list.map { s ->
                try { Repo.refresh(s); "${s.name} : ${Repo.lastDiff(s.id)}" } catch (e: Exception) { "${s.name} : échec (${e.message})" }
            }
        }) { r ->
            r.onSuccess { AlertDialog.Builder(a).setTitle("Chargement terminé").setMessage(it.joinToString("\n")).setPositiveButton("OK", null).show() }
                .onFailure { Ui.toast(a, "Échec : ${it.message}") }
            HomeSyncWorker.runNow(a)
            done()
        }
    }

    private fun error(a: Activity, title: String, e: Throwable) {
        if (a.isFinishing) return
        AlertDialog.Builder(a).setTitle(title).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
    }
}

/** Processus séparé, éphémère : termine l'ancien processus puis rouvre Omni IPTV avec la configuration restaurée. */
class RestartActivity : Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        val pid = intent.getIntExtra("pid", -1)
        if (pid > 0 && pid != android.os.Process.myPid()) android.os.Process.killProcess(pid)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
        Runtime.getRuntime().exit(0)
    }
}

/** « Ouvrir avec Omni IPTV » / « Partager » d'un fichier de sauvegarde (.json) depuis un gestionnaire de fichiers ou une messagerie. */
class RestoreActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        val uri = intent?.data ?: intent?.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (uri == null) { finish(); return }
        if (savedInstanceState != null) return
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Backup.inspect(BackupUi.readUri(this@RestoreActivity, uri)) } }
            r.onSuccess { BackupUi.confirm(this@RestoreActivity, it) { finish() } }
                .onFailure {
                    AlertDialog.Builder(this@RestoreActivity).setTitle("Fichier non reconnu").setMessage(it.message ?: it.toString())
                        .setPositiveButton("OK") { _, _ -> finish() }
                        .setOnCancelListener { finish() }.show()
                }
        }
    }
}
