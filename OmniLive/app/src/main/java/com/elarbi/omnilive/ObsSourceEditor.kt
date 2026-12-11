package com.elarbi.omnilive

import android.app.Activity
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Réglage à distance d'une source OBS (webcam du Mac, capture, etc.) :
 * tous ses paramètres, couleurs, fond vert, placement, miroir, recadrage.
 */
class ObsSourceEditor(
    private val act: Activity,
    private val obs: ObsClient,
    private val box: LinearLayout,
    private val currentScene: () -> String,
) {
    private var source = ""
    private val detail = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }

    private fun ui(block: () -> Unit) = act.runOnUiThread(block)

    fun clear() = ui {
        box.removeAllViews()
        box.addView(Ui.label(act, "Connectez OBS pour régler ses sources.", true))
    }

    fun load() {
        obs.request("GetInputList") { r ->
            if (!r.ok) return@request
            val arr = r.data.optJSONArray("inputs") ?: JSONArray()
            val inputs = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                o.optString("inputName") to o.optString("inputKind")
            }
            ui {
                box.removeAllViews()
                if (inputs.isEmpty()) {
                    box.addView(Ui.label(act, "Aucune source dans OBS.", true)); return@ui
                }
                var sel = inputs.indexOfFirst { it.first == source }
                if (sel < 0) sel = inputs.indexOfFirst { isCamera(it.second) }.coerceAtLeast(0)
                box.addView(Ui.dropdown(act, "Source à régler", inputs.map { "${it.first}  (${kindName(it.second)})" }, sel) {
                    openSource(inputs[it].first)
                })
                box.addView(detail)
                openSource(inputs[sel].first)
            }
        }
    }

    private fun isCamera(kind: String) =
        listOf("avcapture", "av_capture", "dshow_input", "v4l2_input").any { kind.contains(it) }

    private fun kindName(kind: String) = when {
        isCamera(kind) -> "caméra"
        kind.contains("browser") -> "page web"
        kind.contains("screen_capture") || kind.contains("display_capture") -> "écran"
        kind.contains("window") -> "fenêtre"
        kind.contains("game") -> "jeu"
        kind.contains("coreaudio") || kind.contains("audio") -> "audio"
        kind.contains("image") -> "image"
        kind.contains("ffmpeg") || kind.contains("vlc") -> "média"
        kind.contains("text") -> "texte"
        else -> kind
    }

    private fun openSource(name: String) {
        source = name
        ui { detail.removeAllViews(); detail.addView(Ui.label(act, "Chargement…", true)) }
        obs.request("GetInputSettings", JSONObject().put("inputName", name)) { s ->
            if (!s.ok || name != source) return@request
            val kind = s.data.optString("inputKind")
            val settings = s.data.optJSONObject("inputSettings") ?: JSONObject()
            obs.request("GetInputDefaultSettings", JSONObject().put("inputKind", kind)) { d ->
                val defaults = d.data.optJSONObject("defaultInputSettings") ?: JSONObject()
                buildEditor(name, settings, defaults)
            }
        }
    }

    // ------------------------------------------------------------------ Paramètres

    private fun buildEditor(name: String, settings: JSONObject, defaults: JSONObject) {
        val keys = (defaults.keys().asSequence() + settings.keys().asSequence()).toSortedSet()
        val scalarKeys = keys.filter {
            val v = if (settings.has(it)) settings.opt(it) else defaults.opt(it)
            v is Boolean || v is Number || v is String
        }
        // On sonde chaque paramètre pour savoir s'il propose une liste de choix.
        val lists = mutableMapOf<String, List<Pair<String, Any>>>()
        var remaining = scalarKeys.count { (if (settings.has(it)) settings.opt(it) else defaults.opt(it)) !is Boolean }
        fun done() = ui { render(name, scalarKeys, settings, defaults, lists) }
        if (remaining == 0) { done(); return }
        scalarKeys.forEach { key ->
            val v = if (settings.has(key)) settings.opt(key) else defaults.opt(key)
            if (v is Boolean) return@forEach
            obs.request("GetInputPropertiesListPropertyItems",
                JSONObject().put("inputName", name).put("propertyName", key)) { r ->
                val items = r.data.optJSONArray("propertyItems")
                if (r.ok && items != null && items.length() > 0) {
                    synchronized(lists) {
                        lists[key] = (0 until items.length()).map {
                            val o = items.getJSONObject(it)
                            o.optString("itemName") to o.opt("itemValue")
                        }
                    }
                }
                synchronized(lists) { remaining-- ; if (remaining == 0) done() }
            }
        }
    }

    private fun render(
        name: String, keys: List<String>, settings: JSONObject, defaults: JSONObject,
        lists: Map<String, List<Pair<String, Any>>>,
    ) {
        if (name != source) return
        detail.removeAllViews()

        detail.addView(Ui.subTitle(act, "Paramètres de la source"))
        detail.addView(Ui.buttonRow(act,
            Ui.button(act, "Propriétés dans OBS") {
                obs.request("OpenInputPropertiesDialog", JSONObject().put("inputName", name))
            },
            Ui.button(act, "Filtres dans OBS") {
                obs.request("OpenInputFiltersDialog", JSONObject().put("inputName", name))
            }))
        if (keys.isEmpty()) detail.addView(Ui.label(act, "Aucun paramètre exposé.", true))
        keys.forEach { key ->
            val v = if (settings.has(key)) settings.opt(key) else defaults.opt(key)
            val title = prettyKey(key)
            val list = lists[key]
            when {
                list != null -> {
                    val sel = list.indexOfFirst { it.second.toString() == v.toString() }
                    val labels = list.map { it.first.ifBlank { it.second.toString() } }
                    detail.addView(Ui.dropdown(act, title, labels, sel) { i ->
                        set(name, key, list[i].second, reload = true)
                    })
                }
                v is Boolean -> detail.addView(Ui.switch(act, title, v) { set(name, key, it) })
                v is Number -> detail.addView(Ui.field(act, title, fmtNum(v), true) { txt ->
                    val n: Any? = if (v is Int || v is Long) txt.toLongOrNull() else txt.toDoubleOrNull()
                    if (n != null) set(name, key, n)
                })
                v is String -> detail.addView(Ui.field(act, title, v, false) { set(name, key, it) })
            }
        }

        renderImage(name)
        renderPlacement(name)
    }

    private fun prettyKey(k: String) = k.replace('_', ' ').replaceFirstChar { it.uppercase() }
    private fun fmtNum(n: Number) =
        if (n is Double && n % 1.0 == 0.0) n.toLong().toString() else n.toString()

    private fun set(name: String, key: String, value: Any, reload: Boolean = false) {
        obs.request("SetInputSettings", JSONObject().put("inputName", name)
            .put("inputSettings", JSONObject().put(key, value)).put("overlay", true)) {
            // Un changement d'appareil modifie les résolutions proposées : on recharge.
            if (reload && name == source) act.window.decorView.postDelayed({ openSource(name) }, 700)
        }
    }

    // ------------------------------------------------------------------ Image (filtres)

    private fun renderImage(name: String) {
        val imgBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        detail.addView(Ui.subTitle(act, "Image : couleurs et fond vert"))
        detail.addView(imgBox)
        obs.request("GetSourceFilterList", JSONObject().put("sourceName", name)) { r ->
            val arr = r.data.optJSONArray("filters") ?: JSONArray()
            val filters = (0 until arr.length()).map { arr.getJSONObject(it) }
            ui {
                if (name != source) return@ui
                imgBox.removeAllViews()
                filterControls(imgBox, name, filters, "color_filter_v2", COLOR_FILTER, "Correction des couleurs",
                    listOf(
                        Param("brightness", "Luminosité", -1f, 1f, 0f),
                        Param("contrast", "Contraste", -4f, 4f, 0f),
                        Param("saturation", "Saturation", -1f, 5f, 0f),
                        Param("gamma", "Gamma", -3f, 3f, 0f),
                        Param("hue_shift", "Teinte", -180f, 180f, 0f),
                        Param("opacity", "Opacité", 0f, 1f, 1f),
                    ))
                filterControls(imgBox, name, filters, "chroma_key_filter_v2", CHROMA_FILTER, "Fond vert (incrustation)",
                    listOf(
                        Param("similarity", "Similarité", 1f, 1000f, 400f),
                        Param("smoothness", "Douceur", 1f, 1000f, 80f),
                        Param("spill", "Réduction du débordement", 1f, 1000f, 100f),
                    ))
                filterControls(imgBox, name, filters, "sharpness_filter_v2", SHARP_FILTER, "Netteté",
                    listOf(Param("sharpness", "Netteté", 0f, 1f, 0.08f)))
            }
        }
    }

    private class Param(val key: String, val title: String, val min: Float, val max: Float, val def: Float)

    private fun filterControls(
        parent: LinearLayout, source: String, filters: List<JSONObject>,
        kind: String, filterName: String, title: String, params: List<Param>,
    ) {
        val existing = filters.firstOrNull { it.optString("filterKind") == kind }
        if (existing == null) {
            parent.addView(Ui.button(act, "Ajouter : $title") {
                obs.request("CreateSourceFilter", JSONObject().put("sourceName", source)
                    .put("filterName", filterName).put("filterKind", kind)
                    .put("filterSettings", JSONObject())) { ui { renderAgain() } }
            })
            return
        }
        val fName = existing.optString("filterName")
        val fs = existing.optJSONObject("filterSettings") ?: JSONObject()
        parent.addView(Ui.switch(act, title, existing.optBoolean("filterEnabled", true)) { on ->
            obs.request("SetSourceFilterEnabled", JSONObject().put("sourceName", source)
                .put("filterName", fName).put("filterEnabled", on))
        })
        if (kind == "chroma_key_filter_v2") {
            val colors = listOf("green" to "Vert", "blue" to "Bleu", "magenta" to "Magenta")
            val cur = colors.indexOfFirst { it.first == fs.optString("key_color_type", "green") }
            parent.addView(Ui.dropdown(act, "Couleur du fond", colors.map { it.second }, cur.coerceAtLeast(0)) {
                setFilter(source, fName, "key_color_type", colors[it].first)
            })
        }
        params.forEach { p ->
            val v = fs.optDouble(p.key, p.def.toDouble()).toFloat()
            parent.addView(Ui.slider(act, p.title, p.min, p.max, v, live = true) {
                setFilter(source, fName, p.key, it.toDouble())
            })
        }
    }

    private fun setFilter(source: String, filter: String, key: String, value: Any) {
        obs.request("SetSourceFilterSettings", JSONObject().put("sourceName", source)
            .put("filterName", filter).put("filterSettings", JSONObject().put(key, value)).put("overlay", true))
    }

    private fun renderAgain() = openSource(source)

    // ------------------------------------------------------------------ Placement dans la scène

    private fun renderPlacement(name: String) {
        detail.addView(Ui.subTitle(act, "Placement dans la scène active"))
        val b = { label: String, slot: Slot -> Ui.button(act, label) { place(name, slot) } }
        detail.addView(Ui.buttonRow(act, b("Plein écran", Slot.FULL), b("Centre", Slot.CENTER)))
        detail.addView(Ui.buttonRow(act, b("↖ Coin", Slot.TL), b("↗ Coin", Slot.TR)))
        detail.addView(Ui.buttonRow(act, b("↙ Coin", Slot.BL), b("↘ Coin", Slot.BR)))
        detail.addView(Ui.buttonRow(act, b("Moitié gauche", Slot.LEFT), b("Moitié droite", Slot.RIGHT)))
        detail.addView(Ui.buttonRow(act,
            Ui.button(act, "Miroir ⇋") { mirror(name) },
            Ui.button(act, "Rotation +90°") { rotate(name) }))
        detail.addView(Ui.slider(act, "Taille des coins", 0.15f, 0.5f, pipScale, format = { "%.0f %%".format(it * 100) }) {
            pipScale = it
        })
        listOf("cropLeft" to "Rogner à gauche", "cropRight" to "Rogner à droite",
            "cropTop" to "Rogner en haut", "cropBottom" to "Rogner en bas").forEach { (k, t) ->
            detail.addView(Ui.slider(act, t, 0f, 600f, 0f, step = 2f, format = { "%.0f px".format(it) }) { v ->
                withItem(name) { scene, id, _ ->
                    setTransform(scene, id, JSONObject().put(k, v.toInt()))
                }
            })
        }
    }

    enum class Slot { FULL, CENTER, TL, TR, BL, BR, LEFT, RIGHT }
    private var pipScale = 0.3f

    private fun withItem(name: String, block: (String, Int, JSONObject) -> Unit) {
        val scene = currentScene()
        obs.request("GetSceneItemId", JSONObject().put("sceneName", scene).put("sourceName", name)) { r ->
            if (!r.ok) {
                ui { android.widget.Toast.makeText(act, "« $name » n'est pas dans la scène « $scene »", android.widget.Toast.LENGTH_SHORT).show() }
                return@request
            }
            val id = r.data.optInt("sceneItemId")
            obs.request("GetSceneItemTransform", JSONObject().put("sceneName", scene).put("sceneItemId", id)) { t ->
                block(scene, id, t.data.optJSONObject("sceneItemTransform") ?: JSONObject())
            }
        }
    }

    private fun setTransform(scene: String, id: Int, tr: JSONObject) {
        obs.request("SetSceneItemTransform", JSONObject().put("sceneName", scene)
            .put("sceneItemId", id).put("sceneItemTransform", tr))
    }

    private fun place(name: String, slot: Slot) {
        obs.request("GetVideoSettings") { v ->
            val w = v.data.optDouble("baseWidth", 1920.0)
            val h = v.data.optDouble("baseHeight", 1080.0)
            withItem(name) { scene, id, cur ->
                val m = w * 0.03
                val pw = w * pipScale
                val ph = pw * 9 / 16
                val (cx, cy, bw, bh) = when (slot) {
                    Slot.FULL -> listOf(w / 2, h / 2, w, h)
                    Slot.CENTER -> listOf(w / 2, h / 2, w * 0.6, h * 0.6)
                    Slot.TL -> listOf(m + pw / 2, m + ph / 2, pw, ph)
                    Slot.TR -> listOf(w - m - pw / 2, m + ph / 2, pw, ph)
                    Slot.BL -> listOf(m + pw / 2, h - m - ph / 2, pw, ph)
                    Slot.BR -> listOf(w - m - pw / 2, h - m - ph / 2, pw, ph)
                    Slot.LEFT -> listOf(w / 4, h / 2, w / 2, h)
                    Slot.RIGHT -> listOf(w * 3 / 4, h / 2, w / 2, h)
                }
                val sx = if (cur.optDouble("scaleX", 1.0) < 0) -1.0 else 1.0
                setTransform(scene, id, JSONObject()
                    .put("alignment", 0).put("boundsAlignment", 0)
                    .put("boundsType", "OBS_BOUNDS_SCALE_INNER")
                    .put("boundsWidth", bw).put("boundsHeight", bh)
                    .put("positionX", cx).put("positionY", cy)
                    .put("scaleX", sx).put("scaleY", 1.0))
            }
        }
    }

    /** Miroir horizontal autour du centre de la source (on la recentre d'abord). */
    private fun mirror(name: String) = withItem(name) { scene, id, cur ->
        val tr = centered(cur)
        tr.put("scaleX", -cur.optDouble("scaleX", 1.0))
        setTransform(scene, id, tr)
    }

    private fun rotate(name: String) = withItem(name) { scene, id, cur ->
        val tr = centered(cur)
        tr.put("rotation", (cur.optDouble("rotation", 0.0) + 90.0) % 360.0)
        setTransform(scene, id, tr)
    }

    /** Ancre la source sur son centre pour que miroir et rotation ne la déplacent pas. */
    private fun centered(cur: JSONObject): JSONObject {
        val tr = JSONObject()
        if (cur.optInt("alignment", 5) == 0) return tr
        val w = kotlin.math.abs(cur.optDouble("width", 0.0))
        val h = kotlin.math.abs(cur.optDouble("height", 0.0))
        val al = cur.optInt("alignment", 5)
        val x = cur.optDouble("positionX") + when {
            al and 1 != 0 -> w / 2; al and 2 != 0 -> -w / 2; else -> 0.0 }
        val y = cur.optDouble("positionY") + when {
            al and 4 != 0 -> h / 2; al and 8 != 0 -> -h / 2; else -> 0.0 }
        return tr.put("alignment", 0).put("positionX", x).put("positionY", y)
    }

    companion object {
        const val COLOR_FILTER = "Omni – Couleurs"
        const val CHROMA_FILTER = "Omni – Fond vert"
        const val SHARP_FILTER = "Omni – Netteté"
    }
}
