package com.elarbi.omniiptv.home

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.elarbi.omniiptv.data.Launcher

/**
 * « Omni IPTV – touche Accueil » : pour les téléviseurs dont le fabricant impose son lanceur
 * (Android refuse de changer d'écran d'accueil).
 *  - la touche Accueil (maison) de la télécommande ouvre Omni IPTV ;
 *  - quand l'écran d'accueil d'origine apparaît (retour d'une application, allumage), Omni le remplace.
 * Le service ne lit ni le contenu de l'écran ni la saisie : seulement la touche Accueil et le nom
 * de l'application au premier plan.
 */
class HomeKeyService : AccessibilityService() {
    private var homes: Map<String, Set<String>> = emptyMap()
    private var homesAt = 0L
    private val redirects = ArrayDeque<Long>()
    private var pausedUntil = 0L

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        if (!Launcher.keyMode(this)) return false
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            if (!goHome()) return false
        }
        return true
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null || e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        val cls = e.className?.toString() ?: return
        if (pkg == packageName) return
        val stock = stockHomes()
        if (pkg in stock) {
            if (!Launcher.keyMode(this) || !Launcher.replaceStock(this) || Launcher.stockAllowed) return
            // Seulement l'écran d'accueil lui-même (pas ses menus ni ses fenêtres de source).
            if (stock[pkg]?.contains(cls) != true) return
            val now = SystemClock.elapsedRealtime()
            if (now < pausedUntil) return
            while (redirects.isNotEmpty() && now - redirects.first() > 20_000L) redirects.removeFirst()
            if (redirects.isNotEmpty() && now - redirects.last() < 2_000L) return
            // Le lanceur d'origine revient sans cesse : on le laisse 2 minutes (pas de va-et-vient).
            if (redirects.size >= 4) { pausedUntil = now + 120_000L; redirects.clear(); return }
            redirects.addLast(now)
            goHome()
        } else if (pkg != "com.android.systemui" && pkg != "android" && isActivity(pkg, cls)) {
            // Une autre application s'ouvre : au prochain retour au lanceur d'origine, Omni reprend la main.
            Launcher.stockAllowed = false
        }
    }

    override fun onInterrupt() {}

    private fun goHome(): Boolean {
        Launcher.stockAllowed = false
        // Omni est aussi l'écran d'accueil d'Android : on ouvre celui-ci (une seule interface).
        if (Launcher.isSystemHome(this) && Launcher.openOwnHome(this)) return true
        return Launcher.openKeyHome(this, null, true)
    }

    /** Écrans d'accueil installés autres qu'Omni : paquet → activité d'accueil (et sa cible si c'est un alias). */
    private fun stockHomes(): Map<String, Set<String>> {
        val now = SystemClock.elapsedRealtime()
        if (homes.isEmpty() || now - homesAt > 300_000L) {
            val keep = Launcher.otherHomes(this).map { it.pkg }.toSet()
            val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            val found = try { packageManager.queryIntentActivities(intent, 0) } catch (e: Exception) { emptyList() }
            val map = HashMap<String, MutableSet<String>>()
            for (ri in found) {
                val ai = ri.activityInfo ?: continue
                if (ai.packageName !in keep) continue
                val set = map.getOrPut(ai.packageName) { HashSet() }
                set += ai.name
                ai.targetActivity?.let { set += it }
            }
            homes = map
            homesAt = now
        }
        return homes
    }

    private fun isActivity(pkg: String, cls: String): Boolean = try {
        packageManager.getActivityInfo(ComponentName(pkg, cls), 0); true
    } catch (e: Exception) { false }
}
