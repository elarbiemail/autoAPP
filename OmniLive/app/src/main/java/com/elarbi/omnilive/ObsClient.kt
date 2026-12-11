package com.elarbi.omnilive

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Client minimal du protocole obs-websocket v5 (intégré à OBS Studio 28+).
 * Les rappels arrivent sur le thread réseau : l'appelant repasse sur le thread UI.
 */
class ObsClient(private val listener: Listener) {

    interface Listener {
        fun onStateChanged(state: State, message: String? = null)
        fun onEvent(type: String, data: JSONObject)
    }

    enum class State { DISCONNECTED, CONNECTING, CONNECTED, AUTH_FAILED }

    class Result(val ok: Boolean, val code: Int, val comment: String?, val data: JSONObject)

    private val http = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()
    private var socket: WebSocket? = null
    private var password: String = ""
    private val pending = ConcurrentHashMap<String, (Result) -> Unit>()

    @Volatile var state: State = State.DISCONNECTED
        private set

    fun connect(host: String, port: Int, password: String) = connectUrl("ws://$host:$port", password)

    /** Connexion par adresse complète (ws:// en réseau local, wss:// par Internet). */
    fun connectUrl(url: String, password: String) {
        disconnect()
        this.password = password
        setState(State.CONNECTING)
        val req = Request.Builder().url(url).build()
        socket = http.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, text)

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                // 4009 = authentification refusée (obs-websocket v5)
                if (code == 4009) setState(State.AUTH_FAILED, "Mot de passe OBS incorrect")
                else setState(State.DISCONNECTED, reason.ifBlank { "Connexion fermée ($code)" })
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (state != State.AUTH_FAILED) setState(State.DISCONNECTED, t.message ?: "Erreur réseau")
            }
        })
    }

    fun disconnect() {
        socket?.close(1000, null)
        socket = null
        pending.clear()
        if (state != State.DISCONNECTED) setState(State.DISCONNECTED)
    }

    fun request(type: String, data: JSONObject? = null, callback: ((Result) -> Unit)? = null) {
        val ws = socket ?: return
        if (state != State.CONNECTED) return
        val id = UUID.randomUUID().toString()
        if (callback != null) pending[id] = callback
        val d = JSONObject().put("requestType", type).put("requestId", id)
        if (data != null) d.put("requestData", data)
        ws.send(JSONObject().put("op", OP_REQUEST).put("d", d).toString())
    }

    private fun handle(ws: WebSocket, text: String) {
        val msg = try { JSONObject(text) } catch (e: Exception) { return }
        val d = msg.optJSONObject("d") ?: JSONObject()
        when (msg.optInt("op", -1)) {
            OP_HELLO -> {
                val identify = JSONObject().put("rpcVersion", 1)
                    .put("eventSubscriptions", EVENTS)
                d.optJSONObject("authentication")?.let { auth ->
                    identify.put("authentication",
                        authString(password, auth.getString("salt"), auth.getString("challenge")))
                }
                ws.send(JSONObject().put("op", OP_IDENTIFY).put("d", identify).toString())
            }
            OP_IDENTIFIED -> setState(State.CONNECTED)
            OP_EVENT -> listener.onEvent(d.optString("eventType"), d.optJSONObject("eventData") ?: JSONObject())
            OP_RESPONSE -> {
                val cb = pending.remove(d.optString("requestId")) ?: return
                val st = d.optJSONObject("requestStatus") ?: JSONObject()
                cb(Result(st.optBoolean("result"), st.optInt("code"),
                    st.optString("comment", null), d.optJSONObject("responseData") ?: JSONObject()))
            }
        }
    }

    private fun setState(s: State, message: String? = null) {
        state = s
        listener.onStateChanged(s, message)
    }

    companion object {
        const val OP_HELLO = 0
        const val OP_IDENTIFY = 1
        const val OP_IDENTIFIED = 2
        const val OP_EVENT = 5
        const val OP_REQUEST = 6
        const val OP_RESPONSE = 7

        // General(1) | Config(2) | Scenes(4) | Inputs(8) | Transitions(16) | Filters(32)
        // | Outputs(64) | SceneItems(128) | MediaInputs(256) | Vendors(512) | Ui(1024)
        const val EVENTS = 1 or 4 or 8 or 64 or 128

        /** base64(sha256( base64(sha256(password + salt)) + challenge )) */
        fun authString(password: String, salt: String, challenge: String): String {
            val enc = Base64.getEncoder()
            val secret = enc.encodeToString(sha256(password + salt))
            return enc.encodeToString(sha256(secret + challenge))
        }

        private fun sha256(s: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
    }
}
