package com.elarbi.omnilive

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Habillage du live : décors, dispositions, textes, animations et transitions.
 * L'état est servi à OBS par [SetsServer] ; OBS l'affiche via deux sources navigateur
 * (« Omni Décor » tout en bas, « Omni Habillage » tout en haut).
 */
class SetsController(
    private val act: Activity,
    private val obs: ObsClient,
    private val currentScene: () -> String,
) : ScriptEngine.Host {
    private val sp = act.getSharedPreferences("omnisets", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var state: JSONObject = runCatching { JSONObject(sp.getString("state", "") ?: "") }
        .getOrElse { defaults() }

    val server = SetsServer(act) { synchronized(this) { state.put("now", System.currentTimeMillis()).toString() } }

    private var camSource = sp.getString("cam", "") ?: ""
    private var gameSource = sp.getString("game", "") ?: ""
    private var omniSting = sp.getString("sting", "wipe") ?: "wipe"
    private var canvasW = 1920.0
    private var canvasH = 1080.0

    private val gameCap = GameCapture(act, obs, currentScene) { src ->
        gameSource = src; sp.edit().putString("game", src).apply()
    }

    private var setsBox: LinearLayout? = null
    private var transBox: LinearLayout? = null

    // ------------------------------------------------------------------ État

    private fun defaults() = JSONObject()
        .put("decor", "news").put("decorImage", "/builtin/news.jpg").put("theme", "rouge").put("logo", "OMNI LIVE")
        .put("name", "").put("role", "").put("banner", "").put("title", "").put("titleTag", "PODCAST")
        .put("headline", "").put("headlineTag", "FLASH INFO").put("ticker", "").put("tickerTag", "INFOS")
        .put("tickerSpeed", 22).put("cta", "Abonne-toi !").put("pauseTitle", "On revient tout de suite")
        .put("pauseText", "").put("showFrames", true).put("frames", JSONArray()).put("decorFx", false)
        .put("show", JSONObject().put("logo", true).put("live", true).put("clock", true))

    private fun show() = state.optJSONObject("show") ?: JSONObject().also { state.put("show", it) }

    private fun update(block: JSONObject.() -> Unit) {
        synchronized(this) { state.block() }
        sp.edit().putString("state", state.toString()).apply()
    }

    private fun str(k: String) = state.optString(k, "")
    private fun shown(k: String) = show().optBoolean(k, false)
    private fun setShown(k: String, on: Boolean) = update { show().put(k, on) }

    // ------------------------------------------------------------------ OBS

    fun onObsConnected() {
        obs.request("GetVideoSettings") { v ->
            if (v.ok) {
                canvasW = v.data.optDouble("baseWidth", 1920.0)
                canvasH = v.data.optDouble("baseHeight", 1080.0)
            }
            refreshUrls()
        }
        loadTransitions()
        act.runOnUiThread { buildSets() }
    }

    private fun url(layer: String) = SetsServer.localIp()?.let { "http://$it:${SetsServer.PORT}/sets.html?layer=$layer" }

    /** L'adresse du téléphone peut changer : on remet à jour les sources navigateur. */
    private fun refreshUrls() {
        for ((name, layer) in listOf(BG to "bg", FG to "fg")) {
            val u = url(layer) ?: return
            obs.request("GetInputSettings", JSONObject().put("inputName", name)) { r ->
                if (r.ok && r.data.optJSONObject("inputSettings")?.optString("url") != u) {
                    obs.request("SetInputSettings", JSONObject().put("inputName", name)
                        .put("inputSettings", JSONObject().put("url", u)))
                }
            }
        }
    }

    /** Crée (si besoin) les deux sources navigateur et les place dans la scène active. */
    private fun install() {
        val scene = currentScene()
        val ip = SetsServer.localIp()
        if (ip == null || scene.isEmpty()) { toast("Wi-Fi ou scène introuvable"); return }
        obs.request("GetVideoSettings") { v ->
            canvasW = v.data.optDouble("baseWidth", canvasW)
            canvasH = v.data.optDouble("baseHeight", canvasH)
            installLayer(scene, BG, "bg", bottom = true)
            installLayer(scene, FG, "fg", bottom = false)
            toast("Habillage installé dans « $scene »")
        }
    }

    private fun installLayer(scene: String, name: String, layer: String, bottom: Boolean) {
        val settings = JSONObject().put("url", url(layer)).put("width", canvasW.toInt())
            .put("height", canvasH.toInt()).put("css", "").put("shutdown", false)
            .put("restart_when_active", false).put("fps_custom", true).put("fps", 30)
        obs.request("GetInputSettings", JSONObject().put("inputName", name)) { r ->
            if (!r.ok) {
                obs.request("CreateInput", JSONObject().put("sceneName", scene).put("inputName", name)
                    .put("inputKind", "browser_source").put("inputSettings", settings)
                    .put("sceneItemEnabled", true)) { c ->
                    if (c.ok) order(scene, c.data.optInt("sceneItemId"), bottom)
                    else toast("OBS : ${c.comment}")
                }
            } else {
                obs.request("SetInputSettings", JSONObject().put("inputName", name).put("inputSettings", settings))
                obs.request("GetSceneItemId", JSONObject().put("sceneName", scene).put("sourceName", name)) { g ->
                    if (g.ok) order(scene, g.data.optInt("sceneItemId"), bottom)
                    else obs.request("CreateSceneItem", JSONObject().put("sceneName", scene)
                        .put("sourceName", name).put("sceneItemEnabled", true)) { c ->
                        if (c.ok) order(scene, c.data.optInt("sceneItemId"), bottom)
                    }
                }
            }
        }
    }

    private fun order(scene: String, id: Int, bottom: Boolean) {
        obs.request("GetSceneItemList", JSONObject().put("sceneName", scene)) { l ->
            val n = l.data.optJSONArray("sceneItems")?.length() ?: 1
            obs.request("SetSceneItemIndex", JSONObject().put("sceneName", scene)
                .put("sceneItemId", id).put("sceneItemIndex", if (bottom) 0 else n - 1))
            obs.request("SetSceneItemTransform", JSONObject().put("sceneName", scene).put("sceneItemId", id)
                .put("sceneItemTransform", JSONObject().put("positionX", 0).put("positionY", 0)
                    .put("alignment", 5).put("boundsType", "OBS_BOUNDS_STRETCH")
                    .put("boundsWidth", canvasW).put("boundsHeight", canvasH).put("boundsAlignment", 0)))
        }
    }

    // ------------------------------------------------------------------ Transitions

    /** Change de scène en jouant la transition animée Omni (si choisie). */
    fun switchScene(name: String) {
        if (omniSting == "none") {
            obs.request("SetCurrentProgramScene", JSONObject().put("sceneName", name)); return
        }
        playSting()
        main.postDelayed({
            obs.request("SetCurrentProgramScene", JSONObject().put("sceneName", name))
        }, 480)
    }

    private fun playSting(type: String = omniSting) =
        update { put("sting", JSONObject().put("id", System.currentTimeMillis()).put("type", type)) }

    fun bindTransitions(box: LinearLayout) { transBox = box; buildTransitions(null) }

    private fun loadTransitions() {
        obs.request("GetSceneTransitionList") { r ->
            if (r.ok) act.runOnUiThread { buildTransitions(r.data) }
        }
    }

    private fun buildTransitions(data: JSONObject?) {
        val box = transBox ?: return
        box.removeAllViews()
        val stings = listOf("none" to "Aucune", "wipe" to "Balayage", "rideau" to "Rideau",
            "logo" to "Logo", "flash" to "Flash", "glitch" to "Glitch")
        box.addView(Ui.dropdown(act, "Transition animée Omni (au changement de scène)",
            stings.map { it.second }, stings.indexOfFirst { it.first == omniSting }.coerceAtLeast(0)) {
            omniSting = stings[it].first
            sp.edit().putString("sting", omniSting).apply()
        })
        box.addView(Ui.button(act, "Jouer la transition maintenant") {
            playSting(if (omniSting == "none") "wipe" else omniSting)
        })
        if (data == null) {
            box.addView(Ui.label(act, "Connectez OBS pour ses transitions.", true)); return
        }
        val arr = data.optJSONArray("transitions") ?: JSONArray()
        val names = (0 until arr.length()).map { arr.getJSONObject(it).optString("transitionName") }
        val cur = data.optString("currentSceneTransitionName")
        if (names.isNotEmpty()) box.addView(Ui.dropdown(act, "Transition OBS", names, names.indexOf(cur)) {
            obs.request("SetCurrentSceneTransition", JSONObject().put("transitionName", names[it]))
        })
        val dur = data.optInt("currentSceneTransitionDuration", 300).toFloat()
        box.addView(Ui.slider(act, "Durée de la transition OBS", 50f, 3000f, dur.coerceIn(50f, 3000f), step = 50f,
            format = { "%.0f ms".format(it) }) {
            obs.request("SetCurrentSceneTransitionDuration", JSONObject().put("transitionDuration", it.toInt()))
        })
        box.addView(Ui.label(act, "Conseil : avec une transition Omni, réglez la transition OBS sur « Coupure » ou un fondu court.", true))
    }

    // ------------------------------------------------------------------ Panneau « Sets »

    fun bindSets(box: LinearLayout) { setsBox = box; buildSets() }

    private val decors = listOf("news" to "Journal TV", "talk" to "Talk-show", "podcast" to "Podcast",
        "gaming" to "Gaming", "sport" to "Sport", "culture" to "Culture / éducation",
        "minimal" to "Studio minimaliste", "fete" to "Soirée / fête", "none" to "Aucun décor")
    private val themes = listOf("rouge", "bleu", "or", "vert", "violet", "tiktok", "blanc")
    /** Animations à effets jouées par Omni Studio par-dessus l'image. */
    val effects = listOf(
        "lion" to "🦁 Lion qui rugit", "dragon" to "🐉 Dragon", "cheval" to "🐎 Cheval au galop", "chat" to "🐱 Chat qui miaule",
        "voiture" to "🏎 Voiture", "train" to "🚄 Train", "fusee" to "🚀 Fusée", "pluie" to "🌧 Pluie et éclairs",
        "arbre" to "🌳 Arbre qui pousse", "fleurs" to "🌸 Fleurs", "cube" to "🎲 Logo qui tournoie", "feux" to "🎆 Feux d'artifice",
        "coeurs" to "💖 Cœurs", "etoiles" to "🌠 Étoiles filantes", "neige" to "❄️ Neige", "ballons" to "🎈 Ballons",
        "pieces" to "🪙 Pièces d'or", "papillons" to "🦋 Papillons", "bulles" to "🫧 Bulles", "arcenciel" to "🌈 Arc-en-ciel",
        "soleil" to "☀️ Lever de soleil", "trophee" to "🏆 Trophée", "vague" to "🌊 Vague", "aigle" to "🦅 Aigle",
        "eclairs" to "⚡️ Orage électrique")

    /** Émoticônes géants. */
    val emojis = listOf("😂", "❤️", "🔥", "👍", "😮", "🎉", "😎", "🥳", "👏", "💯", "😍", "🤯", "😭", "🙏", "💪", "👀")

    fun emojiButtons(box: LinearLayout) {
        emojis.chunked(4).forEach { row ->
            box.addView(Ui.buttonRow(act, *row.map { e -> Ui.button(act, e) { playFx("emoji:$e") }.apply { textSize = 24f } }.toTypedArray()))
        }
    }

    fun playFx(key: String) = obs.request("OmniPlayEffect", JSONObject().put("type", key))

    /** Grille de boutons d'animations (2 par ligne). */
    fun effectButtons(box: LinearLayout) {
        effects.chunked(2).forEach { row ->
            box.addView(Ui.buttonRow(act, *row.map { (k, t) -> Ui.button(act, t) { playFx(k) } }.toTypedArray()))
        }
    }

    /** Motifs décoratifs autour des titres (même liste qu'Omni Studio). */
    private val motifs = listOf(
        "" to "Aucun", "lignes" to "Lignes élégantes", "coins" to "Coins / crochets", "etoiles" to "Étoiles scintillantes",
        "vagues" to "Vague animée", "neon" to "Néon lumineux", "zellige" to "Zellige (étoiles à 8 branches)",
        "arabesque" to "Arabesque / frise", "geometrique" to "Géométrique (chevrons)", "gaming" to "Gaming (pixels)",
        "confettis" to "Confettis", "ruban" to "Ruban", "points" to "Points lumineux", "eclairs" to "Éclairs")

    /** Décors photo intégrés à l'APK (créés avec Canva), dans assets/decors. */
    private val photoDecors: List<Pair<String, String>> by lazy {
        val names = mapOf("news" to "Journal TV", "talk" to "Talk-show", "podcast" to "Podcast",
            "gaming" to "Gaming", "sport" to "Sport", "culture" to "Culture / éducation",
            "minimal" to "Studio minimaliste", "fete" to "Soirée / fête")
        (act.assets.list("decors") ?: emptyArray()).sorted().map { f ->
            "/builtin/$f" to (names[f.substringBefore('.')] ?: f.substringBefore('.'))
        }
    }

    private fun importedDecors(): List<File> =
        server.decorDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()

    fun buildSets() {
        val box = setsBox ?: return
        box.removeAllViews()

        box.addView(Ui.button(act, "Installer l'habillage dans la scène active", tonal = false) { install() })
        box.addView(Ui.switch(act, "Tout masquer (habillage)", state.optBoolean("hidden")) { on ->
            update { put("hidden", on) }
        })

        buildShow(box)

        // --- Décor
        box.addView(Ui.subTitle(act, "Décor"))
        val imported = importedDecors()
        // Ordre : décors photo (Canva) · décors animés · images importées
        val labels = photoDecors.map { "Photo : " + it.second } + decors.map { "Animé : " + it.second } +
            imported.map { "Mon image : " + it.nameWithoutExtension }
        val img = str("decorImage")
        val sel = when {
            img.startsWith("/builtin/") -> photoDecors.indexOfFirst { it.first == img }
            img.isNotEmpty() -> photoDecors.size + decors.size + imported.indexOfFirst { "/decor/${it.name}" == img }
            else -> photoDecors.size + decors.indexOfFirst { it.first == str("decor") }
        }
        box.addView(Ui.dropdown(act, "Plateau", labels, sel.coerceAtLeast(0)) { i ->
            val nP = photoDecors.size
            when {
                i < nP -> {
                    val key = photoDecors[i].first.substringAfterLast('/').substringBefore('.')
                    update { put("decorImage", photoDecors[i].first); if (key in decors.map { it.first }) put("decor", key) }
                    saveShow { put("decorImage", photoDecors[i].first) }
                    recommended(str("decor"))
                }
                i < nP + decors.size -> {
                    val d = decors[i - nP].first
                    update { put("decor", d); put("decorImage", "") }
                    saveShow { put("decor", d); put("decorImage", "") }
                    recommended(d)
                }
                else -> {
                    val f = "/decor/${imported[i - nP - decors.size].name}"
                    update { put("decorImage", f) }; saveShow { put("decorImage", f) }
                }
            }
            buildSets()
        })
        box.addView(Ui.dropdown(act, "Couleurs", themes.map { it.replaceFirstChar(Char::uppercase) },
            themes.indexOf(str("theme")).coerceAtLeast(0)) {
            update { put("theme", themes[it]) }; saveShow { put("theme", themes[it]) }
        })
        box.addView(Ui.dropdown(act, "Motif décoratif des titres", motifs.map { it.second },
            motifs.indexOfFirst { it.first == str("motif") }.coerceAtLeast(0)) {
            update { put("motif", motifs[it].first) }; saveShow { put("motif", motifs[it].first) }
        })
        box.addView(Ui.subTitle(act, "Animations"))
        effectButtons(box)
        box.addView(Ui.buttonRow(act,
            Ui.button(act, "Importer un décor") { pickDecor?.invoke() },
            Ui.button(act, "Retirer l'image") {
                importedDecors().firstOrNull { "/decor/${it.name}" == str("decorImage") }?.delete()
                update { put("decorImage", "") }; buildSets()
            }))
        box.addView(Ui.label(act, "Importez une image 16:9 ou 9:16 créée sur Canva ou par un graphiste (JPG/PNG).", true))
        if (img.isNotEmpty()) box.addView(Ui.switch(act, "Animer la lumière sur l'image", state.optBoolean("decorFx")) {
            update { put("decorFx", it) }
        })

        // --- Disposition
        box.addView(Ui.subTitle(act, "Disposition (scène active)"))
        sourcePickers(box)
        box.addView(Ui.dropdown(act, "🎮 Capturer un jeu (compatible anti-triche Roblox)",
            listOf("Choisir un jeu…") + gameCap.games.map { it.title }, 0) { i ->
            if (i > 0) gameCap.add(gameCap.games[i - 1])
        })
        box.addView(Ui.label(act, "Crée dans OBS la capture d'application macOS (image + son du jeu seul). Lancez le jeu sur le Mac avant.", true))
        val row = { a: Layout, b: Layout ->
            Ui.buttonRow(act, Ui.button(act, a.title) { applyLayout(a) }, Ui.button(act, b.title) { applyLayout(b) })
        }
        box.addView(row(Layout.GAME, Layout.GAME_CAM))
        box.addView(row(Layout.PRESENTER, Layout.BIG_SCREEN))
        box.addView(row(Layout.DUO, Layout.PAUSE))
        box.addView(Ui.switch(act, "Cadres lumineux autour des sources", state.optBoolean("showFrames", true)) {
            update { put("showFrames", it) }
        })

        // --- Éléments
        box.addView(Ui.subTitle(act, "Éléments à l'écran"))
        box.addView(Ui.switch(act, "Badge « EN DIRECT »", shown("live")) { setShown("live", it) })
        box.addView(Ui.switch(act, "Horloge", shown("clock")) { setShown("clock", it) })
        textToggle(box, "Bannière du haut", "banner", "banner")
        textToggle(box, "Titre d'info", "headline", "headline", extraKey = "headlineTag", extraTitle = "Étiquette")
        box.addView(Ui.button(act, "⚡ FLASH INFO (animation)") {
            update { show().put("headline", true); put("flashId", System.currentTimeMillis()) }
        })
        textToggle(box, "Bandeau défilant (séparez avec |)", "ticker", "ticker", extraKey = "tickerTag", extraTitle = "Étiquette",
            transform = { it.replace("|", "\n") }, display = { it.replace("\n", " | ") },
            onSaved = { t -> saveShow { put("ticker", t) } })
        box.addView(Ui.slider(act, "Vitesse du bandeau", 8f, 60f, state.optDouble("tickerSpeed", 22.0).toFloat(),
            step = 1f, format = { "%.0f s par passage".format(it) }) { v -> update { put("tickerSpeed", v.toInt()) } })
        textToggle(box, "Appel à l'action", "cta", "cta")

        // --- Compte à rebours et pause
        box.addView(Ui.subTitle(act, "Compte à rebours et pause"))
        box.addView(Ui.switch(act, "Afficher le compte à rebours", shown("countdown")) { setShown("countdown", it) })
        val minutes = listOf(1, 3, 5, 10)
        box.addView(Ui.buttonRow(act, *minutes.map { m ->
            Ui.button(act, "$m min") {
                update { put("countEnd", System.currentTimeMillis() + m * 60_000L); show().put("countdown", true) }
            }
        }.toTypedArray()))
        textToggle(box, "Écran de pause", "pause", "pauseTitle", extraKey = "pauseText", extraTitle = "Texte")

        buildScripts(box)
        buildData(box)
        buildProgramme(box)
        Ui.foldSections(box)
    }

    // ------------------------------------------------------------------ Émissions

    /** Bibliothèque d'émissions : nom, titre, présentateurs/invités, rubriques, bandeau, décor, couleurs. */
    private var shows: JSONArray = runCatching { JSONArray(sp.getString("shows", "") ?: "") }
        .getOrElse { JSONArray() }.let { if (it.length() == 0) JSONArray().put(newShow("OMNI LIVE")) else it }
    private var showIdx = sp.getInt("showIdx", 0).coerceIn(0, shows.length() - 1)
    private var shownPerson = -1

    private fun newShow(name: String) = JSONObject().put("name", name).put("title", "")
        .put("titleTag", "ÉMISSION").put("ticker", "")
        .put("people", JSONArray().put(JSONObject().put("name", "").put("role", "").put("kind", "Présentateur")))
        .put("titles", JSONArray())

    private fun cur(): JSONObject = shows.getJSONObject(showIdx)
    private fun people(): JSONArray = cur().optJSONArray("people") ?: JSONArray().also { cur().put("people", it) }
    private fun titles(): JSONArray = cur().optJSONArray("titles") ?: JSONArray().also { cur().put("titles", it) }

    private fun saveShow(block: JSONObject.() -> Unit = {}) {
        cur().block()
        sp.edit().putString("shows", shows.toString()).putInt("showIdx", showIdx).apply()
    }

    /** Charge l'émission choisie dans l'habillage. */
    private fun loadShow(i: Int) {
        showIdx = i
        shownPerson = -1
        val c = cur()
        update {
            put("logo", c.optString("name")); put("title", c.optString("title"))
            put("titleTag", c.optString("titleTag", "ÉMISSION")); put("ticker", c.optString("ticker"))
            c.optString("theme").takeIf { it.isNotEmpty() }?.let { put("theme", it) }
            if (c.has("motif")) put("motif", c.optString("motif"))
            c.optString("decor").takeIf { it.isNotEmpty() }?.let { put("decor", it) }
            if (c.has("decorImage")) put("decorImage", c.optString("decorImage"))
            show().put("lower", false)
        }
        saveShow()
        buildSets()
    }

    private fun buildShow(box: LinearLayout) {
        box.addView(Ui.subTitle(act, "Émission"))
        val names = (0 until shows.length()).map { shows.getJSONObject(it).optString("name").ifBlank { "Sans nom" } }
        box.addView(Ui.dropdown(act, "Émission en cours", names, showIdx) { loadShow(it) })
        box.addView(Ui.buttonRow(act,
            Ui.button(act, "+ Nouvelle") {
                shows.put(newShow("Nouvelle émission")); loadShow(shows.length() - 1)
            },
            Ui.button(act, "Dupliquer") {
                shows.put(JSONObject(cur().toString()).put("name", cur().optString("name") + " (copie)"))
                loadShow(shows.length() - 1)
            },
            Ui.button(act, "Supprimer") {
                if (shows.length() <= 1) { toast("Il faut garder au moins une émission"); return@button }
                android.app.AlertDialog.Builder(act)
                    .setTitle("Supprimer « ${cur().optString("name")} » ?")
                    .setPositiveButton("Supprimer") { _, _ -> shows.remove(showIdx); loadShow(0) }
                    .setNegativeButton("Annuler", null).show()
            }))

        box.addView(Ui.field(act, "Nom de l'émission (affiché en logo)", cur().optString("name"), false) { t ->
            saveShow { put("name", t) }; update { put("logo", t); show().put("logo", t.isNotEmpty()) }
        })
        box.addView(Ui.switch(act, "Afficher le nom de l'émission", shown("logo")) { setShown("logo", it) })
        box.addView(Ui.field(act, "Titre de l'épisode / du sujet", cur().optString("title"), false) { t ->
            saveShow { put("title", t) }; update { put("title", t); show().put("title", t.isNotEmpty()) }
        })
        box.addView(Ui.field(act, "Étiquette du titre (ex. PODCAST · ÉPISODE 3)", cur().optString("titleTag"), false) { t ->
            saveShow { put("titleTag", t) }; update { put("titleTag", t) }
        })
        box.addView(Ui.switch(act, "Afficher le titre", shown("title")) { setShown("title", it) })

        // --- Présentateurs et invités
        box.addView(Ui.subTitle(act, "Présentateurs et invités"))
        val ppl = people()
        for (i in 0 until ppl.length()) box.addView(personRow(i, ppl.getJSONObject(i)))
        box.addView(Ui.buttonRow(act,
            Ui.button(act, "+ Présentateur") { addPerson("Présentateur") },
            Ui.button(act, "+ Invité") { addPerson("Invité") }))
        box.addView(Ui.button(act, "Masquer le nom affiché") { shownPerson = -1; setShown("lower", false) })

        // --- Rubriques et titres prêts à afficher
        box.addView(Ui.subTitle(act, "Titres et rubriques"))
        val tl = titles()
        for (i in 0 until tl.length()) box.addView(titleRow(i, tl.optString(i)))
        box.addView(Ui.button(act, "+ Ajouter un titre") {
            saveShow { titles().put("") }; buildSets()
        })
    }

    private fun addPerson(kind: String) {
        saveShow { people().put(JSONObject().put("name", "").put("role", "").put("kind", kind)) }
        buildSets()
    }

    private fun personRow(i: Int, p: JSONObject): android.view.View {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 10, 0, 6) }
        val kind = p.optString("kind", "Présentateur")
        col.addView(Ui.label(act, (if (i == shownPerson) "▶ " else "") + kind, true))
        col.addView(Ui.edit(act, "Nom et prénom", p.optString("name")) { t ->
            saveShow { people().optJSONObject(i)?.put("name", t) }
            if (i == shownPerson) update { put("name", t) }
        })
        col.addView(Ui.edit(act, "Fonction (ex. Professeur de français)", p.optString("role")) { t ->
            saveShow { people().optJSONObject(i)?.put("role", t) }
            if (i == shownPerson) people().optJSONObject(i)?.let { pp -> update { put("role", roleText(pp)) } }
        })
        col.addView(Ui.buttonRow(act,
            Ui.button(act, "Afficher", tonal = false) { showPerson(i) },
            Ui.button(act, if (kind == "Invité") "→ Présentateur" else "→ Invité") {
                saveShow { people().getJSONObject(i).put("kind", if (kind == "Invité") "Présentateur" else "Invité") }
                buildSets()
            },
            Ui.button(act, "✕") {
                saveShow { people().remove(i) }
                if (shownPerson == i) { shownPerson = -1; setShown("lower", false) }
                else if (shownPerson > i) shownPerson--
                buildSets()
            }))
        return col
    }

    private fun roleText(p: JSONObject) = p.optString("role").ifBlank { p.optString("kind") }

    private fun showPerson(i: Int) {
        val p = people().optJSONObject(i) ?: return
        if (p.optString("name").isBlank()) { toast("Saisissez d'abord le nom"); return }
        shownPerson = i
        update { put("name", p.optString("name")); put("role", roleText(p)); show().put("lower", true) }
        buildSets()
    }

    private fun titleRow(i: Int, text: String): android.view.View {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 8, 0, 4) }
        col.addView(Ui.edit(act, "Titre ${i + 1}", text) { t -> saveShow { if (i < titles().length()) titles().put(i, t) } })
        col.addView(Ui.buttonRow(act,
            Ui.button(act, "Titre d'info", tonal = false) {
                val t = titles().optString(i)
                update { put("headline", t); show().put("headline", t.isNotEmpty()); put("flashId", System.currentTimeMillis()) }
            },
            Ui.button(act, "Bannière") {
                val t = titles().optString(i)
                update { put("banner", t); show().put("banner", t.isNotEmpty()) }
            },
            Ui.button(act, "✕") { saveShow { titles().remove(i) }; buildSets() }))
        return col
    }

    /** Interrupteur + champ(s) texte pour un élément d'habillage. */
    private fun textToggle(
        box: LinearLayout, title: String, showKey: String, key: String,
        extraKey: String? = null, extraTitle: String = "",
        transform: (String) -> String = { it }, display: (String) -> String = { it },
        onSaved: (String) -> Unit = {},
    ) {
        box.addView(Ui.switch(act, title, shown(showKey)) { setShown(showKey, it) })
        box.addView(Ui.field(act, "Texte", display(str(key)), false) { t ->
            update { put(key, transform(t)); show().put(showKey, true) }
            onSaved(transform(t))
        })
        if (extraKey != null) box.addView(Ui.field(act, extraTitle, str(extraKey), false) { t ->
            update { put(extraKey, t) }
        })
    }

    /** Active les éléments typiques du plateau choisi. */
    private fun recommended(decor: String) = update {
        val s = show()
        listOf("banner", "title", "lower", "headline", "ticker", "cta", "pause", "countdown").forEach { s.put(it, false) }
        s.put("logo", true)
        when (decor) {
            "news" -> { s.put("live", true); s.put("clock", true); s.put("headline", headline()); s.put("ticker", ticker()) }
            "talk", "culture" -> { s.put("live", true); s.put("lower", optString("name").isNotEmpty()) }
            "podcast" -> { s.put("title", true); if (optString("title").isEmpty()) put("title", "Mon podcast") }
            "gaming" -> { s.put("live", true); s.put("cta", true) }
            "sport" -> { s.put("live", true); s.put("clock", true); s.put("ticker", ticker()) }
            "fete" -> { s.put("banner", optString("banner").isNotEmpty()); s.put("cta", true) }
        }
    }
    private fun JSONObject.headline() = optString("headline").isNotEmpty()
    private fun JSONObject.ticker() = optString("ticker").isNotEmpty()

    var pickDecor: (() -> Unit)? = null

    /** Copie une image choisie (Canva, galerie…) dans les décors du téléphone. */
    fun importDecor(uri: Uri) {
        val ext = act.contentResolver.getType(uri)?.substringAfter('/')?.let { if (it == "jpeg") "jpg" else it } ?: "jpg"
        val f = File(server.decorDir, "decor_${System.currentTimeMillis()}.$ext")
        try {
            act.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { i.copyTo(it) } }
            update { put("decorImage", "/decor/${f.name}") }
            buildSets()
        } catch (e: Exception) { toast("Import impossible : ${e.message}") }
    }

    // ------------------------------------------------------------------ Dispositions

    /** Rectangle : x, y, largeur en fraction du canevas ; hauteur déduite d'un format 16:9. */
    class Slot(val x: Double, val y: Double, val w: Double)
    class Variant(val cam: Slot?, val game: Slot?)

    enum class Layout(val title: String, val land: Variant, val port: Variant, val pause: Boolean = false) {
        GAME("Plein jeu", Variant(null, Slot(0.0, 0.0, 1.0)), Variant(null, Slot(0.0, 0.34, 1.0))),
        GAME_CAM("Jeu + caméra", Variant(Slot(0.72, 0.62, 0.25), Slot(0.0, 0.0, 1.0)),
            Variant(Slot(0.2, 0.62, 0.6), Slot(0.0, 0.18, 1.0))),
        PRESENTER("Présentateur", Variant(Slot(0.2, 0.14, 0.6), null), Variant(Slot(0.04, 0.3, 0.92), null)),
        BIG_SCREEN("Écran géant", Variant(Slot(0.69, 0.33, 0.28), Slot(0.04, 0.16, 0.62)),
            Variant(Slot(0.45, 0.6, 0.5), Slot(0.04, 0.2, 0.92))),
        DUO("Duo / interview", Variant(Slot(0.03, 0.24, 0.46), Slot(0.51, 0.24, 0.46)),
            Variant(Slot(0.04, 0.12, 0.92), Slot(0.04, 0.55, 0.92))),
        PAUSE("Pause", Variant(null, null), Variant(null, null), pause = true),
    }

    private fun sourcePickers(box: LinearLayout) {
        obs.request("GetInputList") { r ->
            if (!r.ok) return@request
            val arr = r.data.optJSONArray("inputs") ?: JSONArray()
            val inputs = (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { it.optString("inputName") !in listOf(BG, FG) }
            val names = inputs.map { it.optString("inputName") }
            fun guess(pred: (String) -> Boolean) = inputs.firstOrNull { pred(it.optString("inputKind")) }?.optString("inputName") ?: ""
            if (camSource !in names) camSource = guess { k -> listOf("avcapture", "av_capture", "dshow", "v4l2").any { k.contains(it) } }
            if (gameSource !in names) gameSource = guess { k -> listOf("screen_capture", "display_capture", "window_capture", "game_capture").any { k.contains(it) } }
            act.runOnUiThread {
                val opts = listOf("(aucune)") + names
                val camView = Ui.dropdown(act, "Source caméra", opts, names.indexOf(camSource) + 1) {
                    camSource = if (it == 0) "" else names[it - 1]; sp.edit().putString("cam", camSource).apply()
                }
                val gameView = Ui.dropdown(act, "Source jeu / écran", opts, names.indexOf(gameSource) + 1) {
                    gameSource = if (it == 0) "" else names[it - 1]; sp.edit().putString("game", gameSource).apply()
                }
                // On insère les sélecteurs juste après le titre « Disposition ».
                val idx = (0 until box.childCount).firstOrNull {
                    (box.getChildAt(it) as? android.widget.TextView)?.text?.startsWith("Disposition") == true
                } ?: return@runOnUiThread
                box.addView(camView, idx + 1)
                box.addView(gameView, idx + 2)
            }
        }
    }

    private fun applyLayout(l: Layout) {
        val portrait = canvasH > canvasW
        val v = if (portrait) l.port else l.land
        val frames = JSONArray()
        val scene = currentScene()
        fun rect(s: Slot): DoubleArray {
            val w = s.w * canvasW
            val h = w * 9 / 16
            return doubleArrayOf(s.x * canvasW, s.y * canvasH, w, h)
        }
        fun placeSource(src: String, slot: Slot?, label: String) {
            if (src.isEmpty()) return
            obs.request("GetSceneItemId", JSONObject().put("sceneName", scene).put("sourceName", src)) { g ->
                if (!g.ok) { toast("« $src » n'est pas dans la scène « $scene »"); return@request }
                val id = g.data.optInt("sceneItemId")
                obs.request("SetSceneItemEnabled", JSONObject().put("sceneName", scene)
                    .put("sceneItemId", id).put("sceneItemEnabled", slot != null))
                if (slot == null) return@request
                val r = rect(slot)
                obs.request("GetSceneItemTransform", JSONObject().put("sceneName", scene).put("sceneItemId", id)) { t ->
                    val sx = if ((t.data.optJSONObject("sceneItemTransform")?.optDouble("scaleX", 1.0) ?: 1.0) < 0) -1.0 else 1.0
                    obs.request("SetSceneItemTransform", JSONObject().put("sceneName", scene).put("sceneItemId", id)
                        .put("sceneItemTransform", JSONObject()
                            .put("alignment", 0).put("boundsAlignment", 0).put("boundsType", "OBS_BOUNDS_SCALE_INNER")
                            .put("positionX", r[0] + r[2] / 2).put("positionY", r[1] + r[3] / 2)
                            .put("boundsWidth", r[2]).put("boundsHeight", r[3])
                            .put("scaleX", sx).put("scaleY", 1.0).put("rotation", 0)))
                }
            }
        }
        // Les cadres ne sont dessinés que si la source n'occupe pas tout l'écran.
        val camLabel = (0 until people().length()).map { people().getJSONObject(it).optString("name") }
            .firstOrNull { it.isNotBlank() } ?: ""
        for ((slot, label) in listOf(v.cam to camLabel, v.game to "")) {
            if (slot == null || slot.w >= 1.0) continue
            val r = rect(slot)
            frames.put(JSONObject().put("x", r[0] / canvasW).put("y", r[1] / canvasH)
                .put("w", r[2] / canvasW).put("h", r[3] / canvasH).put("label", label))
        }
        placeSource(camSource, v.cam, "Caméra")
        placeSource(gameSource, v.game, "Jeu")
        update { put("frames", frames); show().put("pause", l.pause) }
        if (camSource.isEmpty() && gameSource.isEmpty()) toast("Choisissez la source caméra et la source jeu")
    }


    // ------------------------------------------------------------------ Omni Scripts

    val engine = ScriptEngine(this)
    private var scripts: JSONArray = runCatching { JSONArray(sp.getString("scripts", "") ?: "") }
        .getOrElse { JSONArray() }.let { if (it.length() == 0) exampleScripts() else it }
    private val everyTimers = mutableMapOf<String, Runnable>()
    private var countdownFired = 0L

    private fun saveScripts() = sp.edit().putString("scripts", scripts.toString()).apply()

    private fun script(name: String, trigger: String, param: String, code: String) = JSONObject()
        .put("name", name).put("trigger", trigger).put("param", param).put("code", code)

    private fun exampleScripts() = JSONArray()
        .put(script("Intro de l'émission", "manuel", "", """
            # Ouverture : logo, transition, présentateur, puis titre
            transition logo
            attendre 1
            disposition presentateur
            afficher logo
            afficher direct
            attendre 1.5
            nom 1
            attendre 8
            masquer nom
            afficher titre-emission
        """.trimIndent()))
        .put(script("Rappel abonnement", "minutes", "10", """
            cta "Abonne-toi pour ne rien rater !"
            attendre 12
            masquer cta
        """.trimIndent()))
        .put(script("Flash info", "manuel", "", """
            transition flash
            titre "Dernière minute"
            attendre 15
            masquer titre
        """.trimIndent()))
        .put(script("Pause 5 minutes", "manuel", "", """
            transition rideau
            disposition pause
            compte 5
        """.trimIndent()))
        .put(script("Retour de pause", "compte", "", """
            transition balayage
            masquer pause
            masquer compte
            disposition jeu-camera
        """.trimIndent()))

    private val triggerNames = listOf("manuel" to "Bouton seulement", "scene" to "À l'entrée dans une scène",
        "live" to "Au début de la sortie OBS", "minutes" to "Toutes les N minutes", "compte" to "À la fin du compte à rebours")

    private fun buildScripts(box: LinearLayout) {
        box.addView(Ui.subTitle(act, "Omni Scripts (automatisation)"))
        box.addView(Ui.label(act, "Une action par ligne. Exemples : nom 1 · attendre 8 · titre \"Texte\" · disposition duo · transition rideau · compte 5. Liste complète dans le guide.", true))
        for (i in 0 until scripts.length()) box.addView(scriptRow(i))
        box.addView(Ui.buttonRow(act,
            Ui.button(act, "+ Nouveau script") {
                scripts.put(script("Script ${scripts.length() + 1}", "manuel", "", "# Écrivez vos actions ici\n"))
                saveScripts(); refreshTriggers(); buildSets()
            },
            Ui.button(act, "■ Tout arrêter") { engine.stopAll(); buildSets() }))
    }

    private fun scriptRow(i: Int): android.view.View {
        val sc = scripts.getJSONObject(i)
        val name = sc.optString("name")
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 12, 0, 6) }
        col.addView(Ui.edit(act, "Nom du script", name) { t ->
            val old = scripts.optJSONObject(i)?.optString("name") ?: return@edit
            engine.stop(old); scripts.optJSONObject(i)?.put("name", t); saveScripts(); refreshTriggers()
        })
        val trig = sc.optString("trigger", "manuel")
        col.addView(Ui.dropdown(act, "Déclencheur", triggerNames.map { it.second },
            triggerNames.indexOfFirst { it.first == trig }.coerceAtLeast(0)) { k ->
            scripts.optJSONObject(i)?.put("trigger", triggerNames[k].first); saveScripts(); refreshTriggers(); buildSets()
        })
        if (trig == "scene" || trig == "minutes") {
            col.addView(Ui.edit(act, if (trig == "scene") "Nom de la scène" else "Toutes les … minutes",
                sc.optString("param"), numeric = trig == "minutes") { t ->
                scripts.optJSONObject(i)?.put("param", t); saveScripts(); refreshTriggers()
            })
        }
        val editor = android.widget.EditText(act).apply {
            setText(sc.optString("code"))
            setTextColor(act.getColor(R.color.text))
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            minLines = 4
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnFocusChangeListener { v, has ->
                if (!has) { scripts.optJSONObject(i)?.put("code", (v as android.widget.EditText).text.toString()); saveScripts() }
            }
        }
        col.addView(editor)
        val running = engine.isRunning(name)
        col.addView(Ui.buttonRow(act,
            Ui.button(act, if (running) "■ Arrêter" else "▶ Lancer", tonal = false) {
                val codeNow = editor.text.toString()
                scripts.optJSONObject(i)?.put("code", codeNow); saveScripts()
                if (engine.isRunning(name)) engine.stop(name)
                else {
                    val errs = engine.check(codeNow)
                    if (errs.isNotEmpty()) toast(errs.take(3).joinToString("\n"))
                    engine.run(name, codeNow) { act.runOnUiThread { buildSets() } }
                }
                buildSets()
            },
            Ui.button(act, "Vérifier") {
                val errs = engine.check(editor.text.toString())
                toast(if (errs.isEmpty()) "Aucune erreur" else errs.joinToString("\n"))
            },
            Ui.button(act, "✕") {
                engine.stop(name); scripts.remove(i); saveScripts(); refreshTriggers(); buildSets()
            }))
        return col
    }

    /** Noms des scripts (boutons de la télécommande). */
    fun scriptNames(): List<String> =
        (0 until scripts.length()).map { scripts.getJSONObject(it).optString("name") }.filter { it.isNotBlank() }

    /** Habillage entièrement masqué ? */
    fun isHidden(): Boolean = state.optBoolean("hidden")
    fun setHidden(on: Boolean) { update { put("hidden", on) }; buildSets() }

    /** Lance un script par son nom (bouton, déclencheur ou commande « lancer »). */
    fun runScript(name: String) {
        val code = scriptByName(name) ?: return
        engine.run(name, code) { act.runOnUiThread { if (setsBox?.isShown == true) buildSets() } }
    }

    private fun scriptsWith(trigger: String) =
        (0 until scripts.length()).map { scripts.getJSONObject(it) }.filter { it.optString("trigger") == trigger }

    /** (Re)programme les déclencheurs « toutes les N minutes » et la surveillance du compte à rebours. */
    fun refreshTriggers() {
        everyTimers.values.forEach { main.removeCallbacks(it) }
        everyTimers.clear()
        scriptsWith("minutes").forEach { sc ->
            val min = sc.optString("param").replace(',', '.').toDoubleOrNull() ?: return@forEach
            if (min <= 0) return@forEach
            val name = sc.optString("name")
            val ms = (min * 60_000).toLong()
            val r = object : Runnable {
                override fun run() { runScript(name); main.postDelayed(this, ms) }
            }
            everyTimers[name] = r
            main.postDelayed(r, ms)
        }
        main.removeCallbacks(countdownWatch)
        main.postDelayed(countdownWatch, 1000)
    }

    private val countdownWatch = object : Runnable {
        override fun run() {
            val end = state.optLong("countEnd", 0L)
            if (end > 0 && System.currentTimeMillis() >= end && countdownFired != end) {
                countdownFired = end
                scriptsWith("compte").forEach { runScript(it.optString("name")) }
            }
            main.postDelayed(this, 1000)
        }
    }

    /** Événements OBS relayés par l'écran principal : déclencheurs « scène » et « live ». */
    fun onObsEvent(type: String, data: JSONObject) {
        when (type) {
            "CurrentProgramSceneChanged" -> {
                val sc = ScriptEngine.normalize(data.optString("sceneName"))
                scriptsWith("scene").filter { ScriptEngine.normalize(it.optString("param")) == sc }
                    .forEach { runScript(it.optString("name")) }
            }
            "StreamStateChanged" -> if (data.optString("outputState") == "OBS_WEBSOCKET_OUTPUT_STARTED")
                scriptsWith("live").forEach { runScript(it.optString("name")) }
        }
    }

    // --- ScriptEngine.Host

    override fun scene(name: String) = switchScene(name)
    override fun sting(type: String) = playSting(type)
    override fun layout(key: String) {
        val l = when (key.replace(" ", "-").replace("+", "")) {
            "plein-jeu", "jeu" -> Layout.GAME
            "jeu-camera", "jeu--camera", "jeucamera" -> Layout.GAME_CAM
            "presentateur" -> Layout.PRESENTER
            "ecran-geant", "ecran" -> Layout.BIG_SCREEN
            "duo", "interview" -> Layout.DUO
            "pause" -> Layout.PAUSE
            else -> { log("Disposition inconnue : $key"); return }
        }
        act.runOnUiThread { applyLayout(l) }
    }
    override fun person(index: Int) = act.runOnUiThread { showPerson(index) }
    override fun lower(name: String, role: String) =
        update { put("name", name); put("role", role); show().put("lower", name.isNotEmpty()) }
    override fun text(key: String, value: String) = update {
        put(key, value)
        val vis = when (key) { "headline" -> "headline"; "banner" -> "banner"; "ticker" -> "ticker"; "cta" -> "cta"; else -> key }
        show().put(vis, value.isNotEmpty())
        if (key == "headline") put("flashId", System.currentTimeMillis())
    }
    override fun visible(element: String, on: Boolean) {
        val key = when (element) {
            "logo" -> "logo"; "direct", "live" -> "live"; "horloge" -> "clock"; "banniere" -> "banner"
            "titre-emission", "emission" -> "title"; "nom" -> "lower"; "titre", "info" -> "headline"
            "bandeau" -> "ticker"; "cta", "abonnement" -> "cta"; "compte" -> "countdown"; "pause" -> "pause"
            "cadres" -> { update { put("showFrames", on) }; return }
            "tout", "habillage" -> { update { put("hidden", !on) }; return }
            else -> { log("Élément inconnu : $element"); return }
        }
        setShown(key, on)
    }
    override fun countdown(minutes: Double) =
        update { put("countEnd", System.currentTimeMillis() + (minutes * 60_000).toLong()); show().put("countdown", true) }
    override fun decor(key: String) = update {
        put("decor", key)
        val photo = "/builtin/$key.jpg"
        put("decorImage", if (photoDecors.any { it.first == photo }) photo else "")
    }
    override fun theme(key: String) = update { put("theme", key) }
    override fun source(name: String, on: Boolean) {
        val scene = currentScene()
        obs.request("GetSceneItemId", JSONObject().put("sceneName", scene).put("sourceName", name)) { r ->
            if (r.ok) obs.request("SetSceneItemEnabled", JSONObject().put("sceneName", scene)
                .put("sceneItemId", r.data.optInt("sceneItemId")).put("sceneItemEnabled", on))
            else log("Source « $name » absente de « $scene »")
        }
    }
    override fun mute(name: String, on: Boolean) {
        obs.request("SetInputMute", JSONObject().put("inputName", name).put("inputMuted", on))
    }
    override fun volume(name: String, percent: Int) {
        val v = percent / 100.0
        obs.request("SetInputVolume", JSONObject().put("inputName", name).put("inputVolumeMul", v * v * v))
    }
    override fun reloadData() = loadData()
    override fun nextSegment() = act.runOnUiThread { advanceProgramme() }
    override fun page(delta: Int) = obs.request(if (delta < 0) "OmniPreviousPage" else "OmniNextPage")
    override fun scriptByName(name: String): String? {
        val n = ScriptEngine.normalize(name)
        return (0 until scripts.length()).map { scripts.getJSONObject(it) }
            .firstOrNull { ScriptEngine.normalize(it.optString("name")) == n }?.optString("code")
    }
    override fun log(msg: String) = toast(msg)

    // ------------------------------------------------------------------ Source de données (Google Sheets / CSV)

    /**
     * Lignes CSV : type,texte[,texte2]
     *   titre,Résultats du concours
     *   bandeau,Bienvenue sur le live
     *   nom,Elarbi El Adlouni,Présentateur
     *   banniere,Grand tournoi ce soir
     * Google Sheets : Fichier › Partager › Publier sur le web › format CSV, puis copier le lien.
     */
    private fun buildData(box: LinearLayout) {
        box.addView(Ui.subTitle(act, "Source de données (Google Sheets / CSV)"))
        box.addView(Ui.field(act, "Lien CSV publié", sp.getString("dataUrl", "") ?: "", false) { t ->
            sp.edit().putString("dataUrl", t.trim()).apply()
        })
        box.addView(Ui.label(act, "Colonnes : type, texte, texte 2. Types : titre, bandeau, nom, banniere, cta. Les titres et noms remplacent ceux de l'émission.", true))
        box.addView(Ui.button(act, "Charger les données maintenant") { loadData() })
    }

    private fun loadData() {
        val url = sp.getString("dataUrl", "")?.trim().orEmpty()
        if (url.isEmpty()) { toast("Indiquez d'abord le lien CSV"); return }
        kotlin.concurrent.thread(isDaemon = true) {
            try {
                val text = java.net.URL(url).openStream().use { it.readBytes().toString(Charsets.UTF_8) }
                val rows = parseCsv(text)
                act.runOnUiThread { applyData(rows) }
            } catch (e: Exception) { toast("Données inaccessibles : ${e.message}") }
        }
    }

    private fun parseCsv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>(); val cell = StringBuilder(); var q = false; var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                q && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
                c == '"' -> q = !q
                !q && (c == ',' || c == ';') -> { row.add(cell.toString().trim()); cell.clear() }
                !q && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(cell.toString().trim()); cell.clear()
                    if (row.any { it.isNotEmpty() }) rows.add(row)
                    row = mutableListOf()
                }
                else -> cell.append(c)
            }
            i++
        }
        row.add(cell.toString().trim()); if (row.any { it.isNotEmpty() }) rows.add(row)
        return rows
    }

    private fun applyData(rows: List<List<String>>) {
        val titlesArr = JSONArray(); val peopleArr = JSONArray(); val ticker = mutableListOf<String>()
        rows.forEach { r ->
            val type = ScriptEngine.normalize(r.getOrElse(0) { "" })
            val a = r.getOrElse(1) { "" }; val b = r.getOrElse(2) { "" }
            when (type) {
                "titre", "title" -> titlesArr.put(a)
                "bandeau", "ticker" -> ticker += a
                "nom", "name", "presentateur", "invite" -> peopleArr.put(JSONObject().put("name", a).put("role", b)
                    .put("kind", if (type == "invite") "Invité" else "Présentateur"))
                "banniere", "banner" -> update { put("banner", a) }
                "cta" -> update { put("cta", a) }
            }
        }
        saveShow {
            if (titlesArr.length() > 0) put("titles", titlesArr)
            if (peopleArr.length() > 0) put("people", peopleArr)
            if (ticker.isNotEmpty()) put("ticker", ticker.joinToString("\n"))
        }
        if (ticker.isNotEmpty()) update { put("ticker", ticker.joinToString("\n")) }
        toast("Données chargées : ${titlesArr.length()} titres, ${peopleArr.length()} noms, ${ticker.size} infos")
        buildSets()
    }

    // ------------------------------------------------------------------ Programme (À l'antenne / À suivre)

    private fun programme(): List<Pair<String, Double>> = (sp.getString("programme", "") ?: "").lines()
        .map { it.trim() }.filter { it.isNotEmpty() }
        .map { l -> l.substringBefore('|').trim() to (l.substringAfter('|', "").trim().replace(',', '.').toDoubleOrNull() ?: 0.0) }

    private var segment = sp.getInt("segment", -1)
    private val autoNext = Runnable { advanceProgramme() }

    private fun buildProgramme(box: LinearLayout) {
        box.addView(Ui.subTitle(act, "Programme (À l'antenne / À suivre)"))
        box.addView(Ui.label(act, "Un segment par ligne : Titre | durée en minutes (facultative). La bannière affiche « À SUIVRE », le titre de l'émission le segment en cours.", true))
        val et = android.widget.EditText(act).apply {
            setText(sp.getString("programme", "Ouverture | 2\nPartie 1 : le jeu | 20\nQuestions du public | 10\nConclusion"))
            setTextColor(act.getColor(R.color.text)); textSize = 13f; minLines = 3
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setOnFocusChangeListener { v, has -> if (!has) sp.edit().putString("programme", (v as android.widget.EditText).text.toString()).apply() }
        }
        box.addView(et)
        val p = programme()
        if (segment in p.indices) box.addView(Ui.label(act, "À l'antenne : ${p[segment].first}" +
            (p.getOrNull(segment + 1)?.let { "  ·  À suivre : ${it.first}" } ?: "")))
        box.addView(Ui.buttonRow(act,
            Ui.button(act, if (segment < 0) "▶ Démarrer" else "Segment suivant ⏭", tonal = false) {
                sp.edit().putString("programme", et.text.toString()).apply(); advanceProgramme()
            },
            Ui.button(act, "Réinitialiser") {
                main.removeCallbacks(autoNext); segment = -1; sp.edit().putInt("segment", -1).apply()
                update { show().put("banner", false) }; buildSets()
            }))
    }

    private fun advanceProgramme() {
        val p = programme()
        main.removeCallbacks(autoNext)
        segment++
        if (segment !in p.indices) {
            segment = -1; sp.edit().putInt("segment", -1).apply()
            update { show().put("banner", false) }; buildSets(); return
        }
        sp.edit().putInt("segment", segment).apply()
        val (title, minutes) = p[segment]
        val next = p.getOrNull(segment + 1)?.first
        update {
            put("title", title); show().put("title", true)
            if (next != null) { put("banner", "À SUIVRE : $next"); show().put("banner", true) } else show().put("banner", false)
        }
        if (minutes > 0) main.postDelayed(autoNext, (minutes * 60_000).toLong())
        buildSets()
    }

    private fun toast(msg: String) = act.runOnUiThread { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show() }

    companion object {
        const val BG = "Omni Décor"
        const val FG = "Omni Habillage"
    }
}
