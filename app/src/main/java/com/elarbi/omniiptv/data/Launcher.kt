package com.elarbi.omniiptv.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

/**
 * Omni IPTV comme écran d'accueil (lanceur) : applications installées, favorites, masquées,
 * et bascule de l'écran d'accueil du téléviseur (activable / désactivable à tout moment).
 */
object Launcher {
    data class App(val pkg: String, val activity: String, val label: String, val leanback: Boolean)

    /** Point d'entrée « écran d'accueil » (désactivé tant que l'utilisateur ne l'a pas choisi). */
    const val ALIAS = "com.elarbi.omniiptv.ui.HomeLauncherActivity"

    private val prefs get() = Repo.app.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    /** Téléviseur sans écran d'accueil Google TV / Android TV : Omni IPTV peut le remplacer. */
    fun suggested(ctx: Context): Boolean =
        !isEnabled(ctx) && !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    /**
     * Sécurité : si Omni IPTV, écran d'accueil, plante 3 fois en 3 minutes, l'écran d'accueil d'origine
     * reprend la main (sinon le téléviseur relancerait l'application en boucle).
     */
    fun crashGuard(ctx: Context) {
        try {
            val p = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val recent = (p.getString("crashes", "") ?: "").split(',').mapNotNull { it.toLongOrNull() }
                .filter { now - it < 3 * 60_000L } + now
            p.edit().putString("crashes", recent.joinToString(",")).commit()
            // Lanceur d'origine en veille (débogage sans fil) : Omni reste l'accueil, sinon il n'y en aurait plus aucun.
            if (recent.size >= 3 && isEnabled(ctx) && otherHomes(ctx).isNotEmpty()) {
                p.edit().putBoolean("autoDisabled", true).putString("crashes", "").commit()
                ctx.packageManager.setComponentEnabledSetting(
                    ComponentName(ctx.packageName, ALIAS), PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
        } catch (_: Throwable) {}
    }

    /** Écran d'accueil retiré automatiquement après des plantages (message affiché une fois). */
    fun takeAutoDisabled(): Boolean {
        val v = prefs.getBoolean("autoDisabled", false)
        if (v) prefs.edit().putBoolean("autoDisabled", false).apply()
        return v
    }

    // ---------------- Applications ----------------
    /** Applications lançables (version TV si elle existe), triées par nom ; Omni IPTV exclue. */
    fun apps(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val out = LinkedHashMap<String, App>()
        for ((cat, lb) in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER to true, Intent.CATEGORY_LAUNCHER to false)) {
            val found = try { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0) } catch (e: Exception) { emptyList() }
            for (ri in found) {
                val ai = ri.activityInfo ?: continue
                if (ai.packageName == ctx.packageName || out.containsKey(ai.packageName)) continue
                out[ai.packageName] = App(ai.packageName, ai.name, ri.loadLabel(pm)?.toString() ?: ai.packageName, lb)
            }
        }
        return out.values.sortedBy { it.label.lowercase() }
    }

    /** Empreinte de la liste des applications (pour savoir s'il faut la relire : installation, suppression). */
    fun signature(ctx: Context): Int {
        val pm = ctx.packageManager
        val names = ArrayList<String>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            try { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0).mapTo(names) { it.activityInfo.packageName } }
            catch (_: Exception) {}
        }
        return names.sorted().hashCode()
    }

    /** Bannière (applications TV) ou icône. */
    fun icon(ctx: Context, a: App): Drawable? {
        val pm = ctx.packageManager
        val cn = ComponentName(a.pkg, a.activity)
        return try {
            (if (a.leanback) pm.getActivityBanner(cn) ?: pm.getApplicationBanner(a.pkg) else null) ?: pm.getActivityIcon(cn)
        } catch (e: Exception) {
            try { pm.getApplicationIcon(a.pkg) } catch (e2: Exception) { null }
        }
    }

    fun launch(ctx: Context, a: App): Boolean = try {
        ctx.startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(if (a.leanback) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(a.pkg, a.activity))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        )
        true
    } catch (e: Exception) {
        try { ctx.packageManager.getLaunchIntentForPackage(a.pkg)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } ?: false }
        catch (e2: Exception) { false }
    }

    var favorites: List<String>
        get() = prefs.getString("fav", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("fav", v.joinToString("\n")).apply()

    var hidden: Set<String>
        get() = prefs.getStringSet("hidden", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("hidden", v).apply()

    fun isFavorite(pkg: String) = pkg in favorites

    fun toggleFavorite(pkg: String) {
        favorites = if (isFavorite(pkg)) favorites - pkg else favorites + pkg
    }

    fun moveFavorite(pkg: String, delta: Int) {
        val l = favorites.toMutableList()
        val i = l.indexOf(pkg)
        val j = (i + delta).coerceIn(0, l.size - 1)
        if (i < 0 || i == j) return
        l.add(j, l.removeAt(i))
        favorites = l
    }

    fun toggleHidden(pkg: String) {
        hidden = if (pkg in hidden) hidden - pkg else hidden + pkg
    }

    /** Application choisie pour la télévision et les entrées HDMI / AV (vide = automatique). */
    var tvApp: String
        get() = prefs.getString("tvApp", "") ?: ""
        set(v) = prefs.edit().putString("tvApp", v).apply()

    /** Applications du téléviseur sur l'Accueil d'Omni (par défaut : quand Omni est le lanceur). */
    fun showOnHome(ctx: Context): Boolean = prefs.getBoolean("showApps", isEnabled(ctx) || keyMode(ctx))
    fun setShowOnHome(on: Boolean) = prefs.edit().putBoolean("showApps", on).apply()

    /** Proposition d'importer les chaînes TNT / satellite du téléviseur déjà faite. */
    var askedTuner: Boolean
        get() = prefs.getBoolean("askedTuner", false)
        set(v) = prefs.edit().putBoolean("askedTuner", v).apply()

    /** Proposition « configuration automatique » déjà faite. */
    var askedAuto: Boolean
        get() = prefs.getBoolean("askedAuto", false)
        set(v) = prefs.edit().putBoolean("askedAuto", v).apply()

    /** Proposition « touche Accueil » déjà faite. */
    var askedKey: Boolean
        get() = prefs.getBoolean("askedKey", false)
        set(v) = prefs.edit().putBoolean("askedKey", v).apply()

    /** Question « utiliser comme écran d'accueil ? » déjà posée. */
    var asked: Boolean
        get() = prefs.getBoolean("asked", false)
        set(v) = prefs.edit().putBoolean("asked", v).apply()

    // ---------------- Lanceur imposé par le fabricant : touche Accueil ----------------
    private fun p(ctx: Context) = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    /**
     * Service « touche Accueil » présent dans cette variante. Absent de la version Google TV : Play Protect
     * bloque l'installation hors Play Store des applications qui déclarent un service d'accessibilité.
     */
    @Volatile private var keyAvail: Boolean? = null
    fun keyServiceAvailable(ctx: Context): Boolean {
        keyAvail?.let { return it }
        val v = try {
            ctx.packageManager.getServiceInfo(ComponentName(ctx.packageName, KEY_SERVICE), 0); true
        } catch (e: Exception) { false }
        keyAvail = v
        return v
    }

    /** Touche Accueil → Omni (service d'accessibilité), quand Android refuse de changer d'écran d'accueil. */
    fun keyMode(ctx: Context) = p(ctx).getBoolean("keyMode", false) && keyServiceAvailable(ctx)
    fun setKeyMode(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("keyMode", on).apply()

    /** Le lanceur d'origine est remplacé par Omni quand il apparaît (retour d'une application, allumage). */
    fun replaceStock(ctx: Context) = p(ctx).getBoolean("replace", true)
    fun setReplaceStock(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("replace", on).apply()

    /** Omni s'ouvre à l'allumage du téléviseur. */
    fun bootStart(ctx: Context) = p(ctx).getBoolean("boot", false)
    fun setBootStart(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("boot", on).apply()

    /** Lanceur d'origine ouvert volontairement depuis Omni : on le laisse tranquille jusqu'à la prochaine application. */
    @Volatile var stockAllowed = false

    const val KEY_SERVICE = "com.elarbi.omniiptv.home.HomeKeyService"
    private const val KEY_HOME = "com.elarbi.omniiptv.ui.HomeKeyActivity"

    /** Service « Omni IPTV – touche Accueil » activé dans Accessibilité. */
    fun serviceEnabled(ctx: Context): Boolean = try {
        val on = android.provider.Settings.Secure.getInt(ctx.contentResolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
        val list = android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        on && list.split(':').any { it.equals("${ctx.packageName}/$KEY_SERVICE", true) || it.equals("${ctx.packageName}/.home.HomeKeyService", true) }
    } catch (e: Exception) { false }

    /**
     * Page Android « Accessibilité ». Beaucoup de téléviseurs la cachent de leur menu : on essaie aussi
     * les réglages Android d'origine. Faux si aucune n'existe (→ configuration automatique).
     */
    fun openAccessibilitySettings(ctx: Context): Boolean {
        val pm = ctx.packageManager
        val tries = listOf(
            Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent().setClassName("com.android.settings", "com.android.settings.Settings\$AccessibilitySettingsActivity"),
            Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.accessibility.AccessibilityActivity")
        )
        for (i in tries) {
            if (pm.resolveActivity(i, 0) == null) continue
            try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: Exception) {}
        }
        return false
    }

    /** Autorisation « réglages sécurisés » accordée (par la configuration automatique). */
    fun canWriteSecure(ctx: Context) =
        ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    /** Liste des services d'accessibilité avec celui d'Omni ajouté. */
    fun servicesWithOmni(ctx: Context): String {
        val cur = android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val me = "${ctx.packageName}/$KEY_SERVICE"
        return (cur.split(':').filter { it.isNotBlank() && it != "null" && !it.equals(me, true) } + me).joinToString(":")
    }

    /** Active le service directement (si l'autorisation a été accordée). */
    fun enableServiceDirect(ctx: Context): Boolean {
        if (!canWriteSecure(ctx)) return false
        return try {
            val cr = ctx.contentResolver
            android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, servicesWithOmni(ctx))
            android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (e: Exception) { false }
    }

    /** Omni vraiment écran d'accueil d'Android (touche maison gérée par le système). */
    fun isSystemHome(ctx: Context) = isEnabled(ctx) && isDefault(ctx)

    /** Ouvre l'accueil d'Omni « touche Accueil » (sa propre tâche, comme un lanceur). */
    fun openKeyHome(ctx: Context, section: String? = null, homeKey: Boolean = false): Boolean = try {
        ctx.startActivity(Intent().setClassName(ctx.packageName, KEY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            .putExtra("homeKey", homeKey)
            .apply { if (section != null) putExtra("section", section) })
        true
    } catch (e: Exception) { false }

    // ---------------- Écran d'accueil du téléviseur ----------------
    fun isEnabled(ctx: Context): Boolean =
        ctx.packageManager.getComponentEnabledSetting(ComponentName(ctx.packageName, ALIAS)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.packageManager.setComponentEnabledSetting(
            ComponentName(ctx.packageName, ALIAS),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
        if (!prefs.contains("showApps")) setShowOnHome(on)
    }

    private fun homeIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    /** Paquet de l'écran d'accueil par défaut (« android » = aucun choix enregistré). */
    fun defaultHome(ctx: Context): String? =
        ctx.packageManager.resolveActivity(homeIntent(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

    fun isDefault(ctx: Context) = defaultHome(ctx) == ctx.packageName

    fun label(ctx: Context, pkg: String?): String = try {
        if (pkg == null || pkg == "android") "aucun choix enregistré"
        else ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg ?: "?" }

    /** Ouvre l'écran d'accueil : le téléviseur demande lequel utiliser s'il y a un nouveau choix. */
    fun openHome(ctx: Context) = try {
        ctx.startActivity(homeIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    /** Revient à l'accueil d'Omni (écran d'accueil du téléviseur), éventuellement sur une section. */
    fun openOwnHome(ctx: Context, section: String? = null) = try {
        ctx.startActivity(homeIntent().setPackage(ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { if (section != null) putExtra("section", section) })
        true
    } catch (e: Exception) { false }

    /** Réglage Android « Application d'accueil » (Android 5+ ; absent sur certains téléviseurs). */
    fun openHomeSettings(ctx: Context): Boolean = try {
        val i = Intent(android.provider.Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (ctx.packageManager.resolveActivity(i, 0) == null) false else { ctx.startActivity(i); true }
    } catch (e: Exception) { false }

    /** Autres écrans d'accueil installés (le lanceur d'origine du téléviseur, avec ses entrées HDMI / AV). */
    fun otherHomes(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val list = try { pm.queryIntentActivities(homeIntent(), 0) } catch (e: Exception) { emptyList() }
        return list.mapNotNull { ri ->
            val ai = ri.activityInfo ?: return@mapNotNull null
            if (ai.packageName == ctx.packageName || ai.name.contains("FallbackHome") ||
                ai.packageName.contains("provision") || ai.packageName == "com.android.settings") null
            else App(ai.packageName, ai.name, ri.loadLabel(pm)?.toString() ?: ai.packageName, false)
        }.distinctBy { it.pkg }
    }

    /** Un autre écran d'accueil existe (sinon, retirer celui d'Omni laisserait le téléviseur sans accueil). */
    fun canLeave(ctx: Context) = otherHomes(ctx).isNotEmpty()

    fun launchHome(ctx: Context, a: App): Boolean = try {
        stockAllowed = true
        ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setComponent(ComponentName(a.pkg, a.activity)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) { false }

    /** Application TV du téléviseur (choisie par l'utilisateur, sinon détectée). */
    fun openTv(ctx: Context): Boolean {
        val pkg = tvApp
        if (pkg.isNotEmpty()) {
            val i = ctx.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: ctx.packageManager.getLaunchIntentForPackage(pkg)
            if (i != null) try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: Exception) {}
        }
        return TunerSource.openTvApp(ctx)
    }

    /** Applications qui ressemblent à l'application TV du fabricant (entrées HDMI / AV, tuner). */
    fun tvLike(apps: List<App>): List<App> = apps.filter { a ->
        val n = (a.pkg + " " + a.label).lowercase()
        Regex("(^|[^a-z])(tv|tvplayer|livetv|source|input|dtv|atv|hdmi|tuner|mstar|mtk|cvte|realtek)").containsMatchIn(n)
    }
    /** Fiche de l'application d'accueil actuelle (pour « Effacer les valeurs par défaut »). */
    fun openAppDetails(ctx: Context, pkg: String) = try {
        ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    fun uninstall(ctx: Context, pkg: String) = try {
        @Suppress("DEPRECATION")
        ctx.startActivity(Intent(Intent.ACTION_UNINSTALL_PACKAGE, android.net.Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    /** Paramètres du téléviseur (réglages Android, version TV ou du fabricant). */
    fun openSystemSettings(ctx: Context, action: String = android.provider.Settings.ACTION_SETTINGS): Boolean {
        val tries = listOf(
            Intent(action),
            ctx.packageManager.getLeanbackLaunchIntentForPackage("com.android.tv.settings"),
            ctx.packageManager.getLaunchIntentForPackage("com.android.settings")
        )
        for (i in tries) {
            if (i == null) continue
            try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: Exception) {}
        }
        return false
    }
}
