package com.elarbi.omnilive

import android.app.Activity
import android.widget.Toast
import org.json.JSONObject

/**
 * Ajoute dans OBS (Mac) une capture de jeu compatible anti-triche.
 *
 * Roblox (Hyperion) bloque la « Capture de jeu » par injection. On utilise donc
 * la capture d'application de macOS (ScreenCaptureKit, source « screen_capture »)
 * et la capture audio d'application (« sck_audio_capture »), qui ne touchent pas au jeu.
 */
class GameCapture(
    private val act: Activity,
    private val obs: ObsClient,
    private val currentScene: () -> String,
    private val onGameSource: (String) -> Unit,
) {
    class Game(val title: String, val match: List<String>)

    val games = listOf(
        Game("Roblox", listOf("roblox")),
        Game("Minecraft", listOf("minecraft", "java")),
        Game("Fortnite", listOf("fortnite")),
        Game("Autre jeu (choisir dans OBS)", emptyList()),
    )

    fun add(game: Game) {
        val scene = currentScene()
        if (scene.isEmpty()) { toast("Aucune scène active dans OBS"); return }
        val video = "${game.title.substringBefore(" (")} (image)"
        val audio = "${game.title.substringBefore(" (")} (son)"

        // 1. Image : capture d'application (type 2), curseur visible, OBS masqué
        create(scene, video, "screen_capture",
            JSONObject().put("type", 2).put("show_cursor", true).put("hide_obs", true)) { ok ->
            if (!ok) return@create
            onGameSource(video)
            pickApp(video, game) { found ->
                if (!found) {
                    // Jeu non lancé : repli sur la capture de l'écran entier
                    set(video, JSONObject().put("type", 0))
                    toast("${game.title} n'est pas ouvert sur le Mac : capture de l'écran entier en attendant. Relancez l'assistant une fois le jeu ouvert.")
                } else toast("${game.title} capturé (image)")
            }
        }
        // 2. Son : capture audio de l'application seule
        create(scene, audio, "sck_audio_capture", JSONObject().put("type", 1)) { ok ->
            if (ok) pickApp(audio, game) { }
        }
    }

    /** Crée la source, ou la réutilise et l'ajoute à la scène si elle existe déjà. */
    private fun create(scene: String, name: String, kind: String, settings: JSONObject, done: (Boolean) -> Unit) {
        obs.request("GetInputSettings", JSONObject().put("inputName", name)) { r ->
            if (r.ok) {
                obs.request("GetSceneItemId", JSONObject().put("sceneName", scene).put("sourceName", name)) { g ->
                    if (g.ok) done(true)
                    else obs.request("CreateSceneItem", JSONObject().put("sceneName", scene)
                        .put("sourceName", name)) { c -> done(c.ok) }
                }
            } else {
                obs.request("CreateInput", JSONObject().put("sceneName", scene).put("inputName", name)
                    .put("inputKind", kind).put("inputSettings", settings).put("sceneItemEnabled", true)) { c ->
                    if (!c.ok) toast("OBS : ${c.comment ?: "création impossible"} (OBS 30+ et macOS 13+ requis)")
                    done(c.ok)
                }
            }
        }
    }

    /** Cherche l'application du jeu dans la liste proposée par OBS et la sélectionne. */
    private fun pickApp(input: String, game: Game, done: (Boolean) -> Unit) {
        if (game.match.isEmpty()) {
            obs.request("OpenInputPropertiesDialog", JSONObject().put("inputName", input))
            done(true); return
        }
        obs.request("GetInputPropertiesListPropertyItems",
            JSONObject().put("inputName", input).put("propertyName", "application")) { r ->
            val items = r.data.optJSONArray("propertyItems")
            var value: Any? = null
            if (items != null) for (i in 0 until items.length()) {
                val o = items.getJSONObject(i)
                val hay = (o.optString("itemName") + " " + o.optString("itemValue")).lowercase()
                if (game.match.any { hay.contains(it) }) { value = o.opt("itemValue"); break }
            }
            if (value != null) set(input, JSONObject().put("type", if (input.endsWith("(son)")) 1 else 2).put("application", value))
            done(value != null)
        }
    }

    private fun set(input: String, s: JSONObject) {
        obs.request("SetInputSettings", JSONObject().put("inputName", input).put("inputSettings", s).put("overlay", true))
    }

    private fun toast(m: String) = act.runOnUiThread { Toast.makeText(act, m, Toast.LENGTH_LONG).show() }
}
