package com.elarbi.omnilive

import android.os.Handler
import android.os.Looper

/**
 * Omni Scripts — automatisation des animations, inspirée des scripts et déclencheurs de vMix.
 *
 * Une action par ligne, « # » pour un commentaire. Les textes avec espaces se mettent entre guillemets.
 *
 *   scene "Jeu + caméra"        change de scène (avec la transition Omni)
 *   disposition duo            plein-jeu | jeu-camera | presentateur | ecran-geant | duo | pause
 *   transition rideau          balayage | rideau | logo | flash | glitch
 *   nom 1                      affiche la personne n°1 de l'émission
 *   nom "Nom" "Fonction"       affiche un nom libre
 *   titre "Texte"              titre d'info avec effet flash
 *   banniere "Texte"
 *   bandeau "Info 1 | Info 2"  remplit le bandeau défilant (et l'affiche)
 *   cta "Abonne-toi !"
 *   afficher <élément> / masquer <élément>
 *       logo, direct, horloge, banniere, titre-emission, nom, titre, bandeau, cta, compte, pause, cadres, tout
 *   compte 5                   compte à rebours de 5 minutes
 *   decor talk                 news | talk | podcast | gaming | sport | culture | minimal | fete
 *   couleurs bleu              rouge | bleu | or | vert | violet | tiktok | blanc
 *   source "Webcam" on|off     affiche/masque une source OBS de la scène active
 *   muet "Micro" on|off        coupe/rétablit un son OBS
 *   volume "Micro" 80          volume en %
 *   attendre 8                 pause de 8 secondes (décimales acceptées)
 *   lancer "Autre script"      exécute un autre script
 *   donnees                    recharge la source de données (Google Sheet / CSV)
 *   suivant                    passe au segment suivant du programme (À suivre)
 *   page suivante / page precedente   diaporama (PowerPoint, PDF, dossier) dans Omni Studio
 *   boucle                     recommence le script depuis le début
 */
class ScriptEngine(private val host: Host) {

    interface Host {
        fun scene(name: String)
        fun layout(key: String)
        fun sting(type: String)
        fun person(index: Int)
        fun lower(name: String, role: String)
        fun text(key: String, value: String)
        fun visible(element: String, on: Boolean)
        fun countdown(minutes: Double)
        fun decor(key: String)
        fun theme(key: String)
        fun source(name: String, on: Boolean)
        fun mute(name: String, on: Boolean)
        fun volume(name: String, percent: Int)
        fun reloadData()
        fun nextSegment()
        fun page(delta: Int)
        fun scriptByName(name: String): String?
        fun log(msg: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val running = mutableMapOf<String, Runner>()

    fun isRunning(name: String) = running.containsKey(name)

    fun run(name: String, source: String, onEnd: () -> Unit = {}) {
        stop(name)
        val r = Runner(name, parse(source), onEnd)
        running[name] = r
        r.step()
    }

    fun stop(name: String) {
        running.remove(name)?.cancel()
    }

    fun stopAll() = running.keys.toList().forEach { stop(it) }

    /** Vérifie un script et renvoie la liste des erreurs (ligne : message). */
    fun check(source: String): List<String> =
        parse(source).mapNotNull { l -> l.error?.let { "Ligne ${l.number} : $it" } }

    // ------------------------------------------------------------------ Analyse

    class Line(val number: Int, val cmd: String, val args: List<String>, val error: String? = null)

    private val known = setOf("scene", "disposition", "transition", "nom", "titre", "banniere", "bandeau", "cta",
        "afficher", "masquer", "compte", "decor", "couleurs", "source", "muet", "volume", "attendre",
        "lancer", "donnees", "suivant", "boucle", "page")

    fun parse(source: String): List<Line> = source.lines().mapIndexedNotNull { i, raw ->
        val line = raw.substringBefore('#').trim()
        if (line.isEmpty()) return@mapIndexedNotNull null
        val tokens = tokenize(line)
        val cmd = normalize(tokens.first())
        val args = tokens.drop(1)
        val err = when {
            cmd !in known -> "commande inconnue « ${tokens.first()} »"
            cmd in setOf("scene", "disposition", "transition", "titre", "banniere", "bandeau", "cta",
                "afficher", "masquer", "compte", "decor", "couleurs", "attendre", "lancer") && args.isEmpty() ->
                "il manque une valeur après « ${tokens.first()} »"
            cmd in setOf("compte", "attendre") && args[0].replace(',', '.').toDoubleOrNull() == null ->
                "« ${args[0]} » n'est pas un nombre"
            cmd in setOf("source", "muet") && args.size < 2 -> "écrire : ${tokens.first()} \"Nom\" on|off"
            cmd == "volume" && (args.size < 2 || args[1].toIntOrNull() == null) -> "écrire : volume \"Nom\" 80"
            else -> null
        }
        Line(i + 1, cmd, args, err)
    }

    private fun tokenize(s: String): List<String> {
        val out = mutableListOf<String>()
        val re = Regex("\"([^\"]*)\"|«\\s*([^»]*?)\\s*»|(\\S+)")
        re.findAll(s).forEach { m -> out += m.groups[1]?.value ?: m.groups[2]?.value ?: m.groups[3]!!.value }
        return out
    }

    companion object {
        /** minuscules sans accents : « Bannière » → « banniere » */
        fun normalize(s: String): String = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")

        fun onOff(s: String?) = normalize(s ?: "on") in setOf("on", "oui", "1", "vrai", "actif", "afficher")
    }

    // ------------------------------------------------------------------ Exécution

    private inner class Runner(val name: String, val lines: List<Line>, val onEnd: () -> Unit) {
        var pc = 0
        var cancelled = false
        private var depth = 0

        fun cancel() { cancelled = true; main.removeCallbacksAndMessages(this) }

        fun step() {
            while (!cancelled) {
                if (pc >= lines.size) { finish(); return }
                val l = lines[pc++]
                if (l.error != null) { host.log("« $name » ligne ${l.number} ignorée : ${l.error}"); continue }
                val a = l.args
                try {
                    when (l.cmd) {
                        "attendre" -> {
                            val ms = (a[0].replace(',', '.').toDouble() * 1000).toLong()
                            main.postAtTime({ step() }, this, android.os.SystemClock.uptimeMillis() + ms)
                            return
                        }
                        "boucle" -> { pc = 0; main.postAtTime({ step() }, this, android.os.SystemClock.uptimeMillis() + 50); return }
                        "scene" -> host.scene(a[0])
                        "disposition" -> host.layout(normalize(a[0]))
                        "transition" -> host.sting(stingKey(a[0]))
                        "nom" -> {
                            val n = a.getOrNull(0)?.toIntOrNull()
                            if (n != null && a.size == 1) host.person(n - 1) else host.lower(a.getOrElse(0) { "" }, a.getOrElse(1) { "" })
                        }
                        "titre" -> host.text("headline", a[0])
                        "banniere" -> host.text("banner", a[0])
                        "bandeau" -> host.text("ticker", a.joinToString(" ").replace("|", "\n"))
                        "cta" -> if (normalize(a[0]) in setOf("on", "off")) host.visible("cta", onOff(a[0])) else host.text("cta", a[0])
                        "afficher" -> host.visible(normalize(a[0]), true)
                        "masquer" -> host.visible(normalize(a[0]), false)
                        "compte" -> host.countdown(a[0].replace(',', '.').toDouble())
                        "decor" -> host.decor(normalize(a[0]))
                        "couleurs" -> host.theme(normalize(a[0]))
                        "source" -> host.source(a[0], onOff(a[1]))
                        "muet" -> host.mute(a[0], onOff(a[1]))
                        "volume" -> host.volume(a[0], a[1].toInt().coerceIn(0, 100))
                        "donnees" -> host.reloadData()
                        "suivant" -> host.nextSegment()
                        "page" -> host.page(if (normalize(a.getOrElse(0) { "suivante" }).startsWith("prec")) -1 else 1)
                        "lancer" -> {
                            val other = host.scriptByName(a[0])
                            if (other == null) host.log("Script « ${a[0]} » introuvable")
                            else if (depth < 5 && a[0] != name) {
                                depth++
                                // Le script appelé s'exécute à part ; celui-ci continue.
                                run(a[0], other)
                            }
                        }
                    }
                } catch (e: Exception) {
                    host.log("« $name » ligne ${l.number} : ${e.message}")
                }
            }
        }

        private fun finish() {
            if (running[name] === this) running.remove(name)
            onEnd()
        }
    }

    private fun stingKey(s: String) = when (normalize(s)) {
        "balayage", "wipe" -> "wipe"; "rideau" -> "rideau"; "logo" -> "logo"
        "flash" -> "flash"; "glitch" -> "glitch"; else -> "wipe"
    }
}
