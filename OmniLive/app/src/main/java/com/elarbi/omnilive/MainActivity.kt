package com.elarbi.omnilive

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.text.InputType
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.elarbi.omnilive.databinding.ActivityMainBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import org.json.JSONObject
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import kotlin.math.cbrt
import kotlin.math.log10
import kotlin.math.max

class MainActivity : AppCompatActivity(), ObsClient.Listener {

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: Prefs
    private val ui = Handler(Looper.getMainLooper())

    // Lecteur
    private var libVlc: LibVLC? = null
    private var player: MediaPlayer? = null
    private var userStopped = false

    // OBS
    private val obs = ObsClient(this)
    private var resumed = false
    private var stopDiscovery: () -> Unit = {}
    private var currentScene = ""
    private var streamActive = false
    private var recordActive = false
    /** Connecté à Omni Studio (et non à OBS Studio) : commandes en plus (modèles, destinations…). */
    private var isOmni = false
    private var sceneNames: List<String> = emptyList()
    private var favScenes: Set<String> = emptySet()
    /** Scènes d'usage direct : les favorites, ou toutes s'il n'y en a aucune. */
    private val directScenes get() = sceneNames.filter { it in favScenes }.ifEmpty { sceneNames }
    private val pages by lazy { listOf(b.pageRemote, b.pageLive, b.pageScenes, b.pageSources, b.pageSets) }
    private val navIds by lazy { listOf(R.id.nav_remote, R.id.nav_live, R.id.nav_scenes, R.id.nav_sources, R.id.nav_sets) }
    private val refreshDest = object : Runnable {
        override fun run() {
            if (b.panel.visibility == View.VISIBLE && b.pageLive.visibility == View.VISIBLE) loadDestinations()
            ui.postDelayed(this, 3000)
        }
    }
    private val audioRows = mutableMapOf<String, AudioRow>()
    private val itemSwitches = mutableMapOf<Int, MaterialSwitch>()
    private var syncing = false

    private class AudioRow(val mute: MaterialButton, val slider: Slider, val label: TextView) {
        var dragging = false
    }

    // Caméra du téléphone
    private var cameraProvider: ProcessCameraProvider? = null
    private lateinit var tuner: PhoneCameraTuner
    private lateinit var editor: ObsSourceEditor
    private lateinit var sets: SetsController

    private val hidePanel = Runnable { setPanel(false) }
    private val retryVideo = Runnable { startVideo() }
    private val retryObs = Runnable { connectObs() }

    private val settingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            restartAll()
        }
    private val decorPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) sets.importDecor(uri)
        }
    /** Rescanner le QR d'Omni Studio à tout moment (adresse, mot de passe, port vidéo). */
    private val qrScan = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        val text = r.contents ?: return@registerForActivityResult
        val name = Pairing.applyQr(this, text)
        Toast.makeText(this, if (name != null) "Appairé avec $name" else "Ce QR code ne vient pas d'Omni Studio", Toast.LENGTH_LONG).show()
        if (name != null) restartAll()
    }

    private fun scanQr() {
        qrScan.launch(com.journeyapps.barcodescanner.ScanOptions()
            .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
            .setPrompt("Omni Studio › Réglages › Téléphone : scannez le QR de droite")
            .setBeepEnabled(false).setOrientationLocked(false))
    }

    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) showBubble(true) else b.swBubble.isChecked = false
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = Prefs(this)
        goFullscreen()
        tuner = PhoneCameraTuner(this, b.phoneCamBox, b.bubblePreview) { toastStatus(it) }
        editor = ObsSourceEditor(this, obs, b.srcBox) { currentScene }
        sets = SetsController(this, obs) { currentScene }
        sets.pickDecor = { decorPicker.launch(arrayOf("image/*")) }
        sets.server.start()
        sets.bindSets(b.setsBox)
        sets.bindTransitions(b.transBox)
        sets.refreshTriggers()
        tuner.detach()
        editor.clear()
        setupGestures()
        setupPanel()
        setupTabs()
        setupBubble()
        buildTikTokHelp()
        buildRemote()
        buildSceneTools()
        buildSourceTools()
        layoutPanel()
        if (prefs.remoteMode) applyRemoteMode(true)
        ui.post(refreshDest)
        handlePairLink(intent)
        if (!prefs.configured) {
            settingsLauncher.launch(Intent(this, SettingsActivity::class.java))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePairLink(intent)
    }

    /** omnilive://pair?d=<JSON en base64url> : appairage automatique avec Omni Studio. */
    private fun handlePairLink(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "omnilive" || data.host != "pair") return
        val d = data.getQueryParameter("d") ?: return
        val json = runCatching { String(android.util.Base64.decode(d, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)) }.getOrNull() ?: return
        val name = Pairing.applyQr(this, json)
        android.widget.Toast.makeText(this, if (name != null) "Appairé avec $name" else "Lien d'appairage invalide", android.widget.Toast.LENGTH_LONG).show()
        if (name != null) restartAll()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        stopDiscovery = Pairing.discover(this) { host ->
            ui.post { toastStatus("Mac retrouvé : $host"); restartAll() }
        }
        goFullscreen()
        if (prefs.configured) {
            if (player?.isPlaying != true && !prefs.remoteMode) startVideo()
            if (obs.state == ObsClient.State.DISCONNECTED) connectObs()
        }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        stopDiscovery()
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
        obs.disconnect()
        releaseVideo()
        sets.server.stop()
        sets.engine.stopAll()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layoutPanel()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goFullscreen()
    }

    private fun goFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, b.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun restartAll() {
        lanFailures = 0; netFailures = 0
        if (::b.isInitialized) buildTikTokHelp()
        releaseVideo()
        obs.disconnect()
        if (prefs.configured) {
            if (!prefs.remoteMode) startVideo()
            connectObs()
        } else {
            showStatus("Ouvrez les réglages pour indiquer l'adresse du Mac", false)
        }
    }

    // ---------------------------------------------------------------- Vidéo

    private fun startVideo() {
        ui.removeCallbacks(retryVideo)
        releaseVideo()
        userStopped = false
        val caching = prefs.caching
        val vlc = LibVLC(this, arrayListOf(
            "--network-caching=$caching",
            "--live-caching=$caching",
            "--clock-jitter=0",
            "--clock-synchro=0",
            "--audio-time-stretch",
        ))
        val mp = MediaPlayer(vlc)
        mp.attachViews(b.video, null, false, false)
        applyScale(mp)
        mp.setEventListener { ev ->
            when (ev.type) {
                MediaPlayer.Event.Playing -> ui.post { b.statusBox.visibility = View.GONE }
                MediaPlayer.Event.EndReached,
                MediaPlayer.Event.EncounteredError,
                MediaPlayer.Event.Stopped -> if (!userStopped) ui.post { scheduleVideoRetry() }
            }
        }
        val media = Media(vlc, Uri.parse(prefs.streamUrl)).apply {
            setHWDecoderEnabled(true, false)
            addOption(":network-caching=" + (if (prefs.viaInternet) maxOf(caching, 1500) else caching))
            if (prefs.streamUrl.startsWith("rtsp")) addOption(":rtsp-tcp")
        }
        mp.media = media
        media.release()
        libVlc = vlc
        player = mp
        showStatus((if (prefs.omniStudio) "En attente du jeu (Omni Studio)…" else "En attente du flux OBS…") + "\n${prefs.streamUrl}", true)
        mp.play()
    }

    private fun scheduleVideoRetry() {
        showStatus("Flux interrompu, nouvelle tentative…\n${prefs.streamUrl}", true)
        ui.removeCallbacks(retryVideo)
        ui.postDelayed(retryVideo, 2000)
    }

    private fun releaseVideo() {
        userStopped = true
        ui.removeCallbacks(retryVideo)
        player?.let {
            it.setEventListener(null)
            it.stop()
            it.detachViews()
            it.release()
        }
        libVlc?.release()
        player = null
        libVlc = null
    }

    private fun applyScale(mp: MediaPlayer? = player) {
        mp?.videoScale = if (prefs.fill) MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
        else MediaPlayer.ScaleType.SURFACE_BEST_FIT
    }

    private fun showStatus(text: String, busy: Boolean) {
        b.statusBox.visibility = View.VISIBLE
        b.statusText.text = text
        b.statusSpinner.visibility = if (busy) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- Gestes et panneau

    // ---------------------------------------------------------------- Mode contrôle (souris du Mac)

    /** Le toucher sur l'image pilote la souris du Mac : tap = clic, double tap = double clic,
     *  appui long = clic droit, glisser = déplacer, deux doigts = défiler, pincer = zoom. */
    private var controlMode = false
    private var lastMove = 0L
    private var lastZoom = 0L
    private var pinch = 1f
    private var warnedControl = false
    private lateinit var controlFab: MaterialButton

    /** Point touché → coordonnées normalisées dans l'image diffusée (0…1), ou null hors image. */
    private fun canvasPoint(x: Float, y: Float): Pair<Double, Double>? {
        val W = b.video.width.toFloat(); val H = b.video.height.toFloat()
        if (W <= 0 || H <= 0) return null
        val t = player?.currentVideoTrack
        var vw = (t?.width ?: 0).toFloat(); var vh = (t?.height ?: 0).toFloat()
        if (vw <= 0 || vh <= 0) { vw = W; vh = H }
        val sc = if (prefs.fill) maxOf(W / vw, H / vh) else minOf(W / vw, H / vh)
        val dw = vw * sc; val dh = vh * sc
        val cx = (x - (W - dw) / 2) / dw; val cy = (y - (H - dh) / 2) / dh
        if (cx !in 0f..1f || cy !in 0f..1f) return null
        return cx.toDouble() to cy.toDouble()
    }

    private fun pointer(action: String, x: Float, y: Float, dy: Float = 0f) {
        val p = canvasPoint(x, y) ?: return
        obs.request("OmniPointer", JSONObject().put("x", p.first).put("y", p.second).put("action", action).put("dy", dy.toDouble())
                .put("target", if (prefs.controlScreen) "screen" else "window")) { r ->
            if (!r.ok && !warnedControl) {
                warnedControl = true
                ui.post { Toast.makeText(this, "Mac : " + (r.comment ?: "contrôle refusé"), Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun setControlMode(on: Boolean) {
        if (on && !isOmni) { Toast.makeText(this, "Le mode contrôle fonctionne avec Omni Studio", Toast.LENGTH_LONG).show(); return }
        controlMode = on
        warnedControl = false
        controlFab.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            setPanel(false)
            Toast.makeText(this, "Mode contrôle : touchez le jeu. Bouton ☰ pour revenir au panneau.", Toast.LENGTH_LONG).show()
        }
        remoteControlSwitch?.let { if (it.isChecked != on) it.isChecked = on }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onLongPress(e: MotionEvent) {
                if (controlMode) pointer("right", e.x, e.y) else setPanel(true)
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (controlMode) pointer("click", e.x, e.y)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (controlMode) pointer("double", e.x, e.y)
                return true
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!controlMode && b.panel.visibility == View.VISIBLE) setPanel(false)
                return false
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (!controlMode) return false
                val now = System.currentTimeMillis()
                if (now - lastMove < 33) return true
                lastMove = now
                if (e2.pointerCount >= 2) pointer("scroll", e2.getX(0), e2.getY(0), dy * 2)
                else pointer("move", e2.x, e2.y)
                return true
            }
        })
        val scale = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: android.view.ScaleGestureDetector): Boolean { pinch = 1f; return controlMode }
            override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                pinch *= d.scaleFactor
                val now = System.currentTimeMillis()
                if (now - lastZoom > 80 && kotlin.math.abs(pinch - 1f) > 0.03f) {
                    lastZoom = now
                    canvasPoint(d.focusX, d.focusY)?.let { p ->
                        obs.request("OmniZoomAt", JSONObject().put("x", p.first).put("y", p.second).put("factor", pinch.toDouble()))
                    }
                    pinch = 1f
                }
                return true
            }
        })
        b.touchLayer.setOnTouchListener { _, ev ->
            if (controlMode) scale.onTouchEvent(ev)
            detector.onTouchEvent(ev)
        }
        // Bouton ☰ : revenir au panneau en mode contrôle (l'appui long sert au clic droit)
        controlFab = MaterialButton(this).apply {
            text = "☰"
            textSize = 18f
            visibility = View.GONE
            alpha = 0.8f
            setOnClickListener { setPanel(true) }
            setOnLongClickListener {
                prefs.controlScreen = !prefs.controlScreen; warnedControl = false
                Toast.makeText(this@MainActivity, if (prefs.controlScreen) "Contrôle : écran entier du Mac" else "Contrôle : fenêtre capturée", Toast.LENGTH_SHORT).show()
                true
            }
        }
        val d = resources.displayMetrics.density
        b.root.addView(controlFab, FrameLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt(), Gravity.TOP or Gravity.END).apply {
            topMargin = (12 * d).toInt(); marginEnd = (12 * d).toInt()
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (b.panel.visibility == View.VISIBLE) bumpPanelTimer()
        return super.dispatchTouchEvent(ev)
    }

    private fun bumpPanelTimer() {
        ui.removeCallbacks(hidePanel)
        if (!prefs.remoteMode) ui.postDelayed(hidePanel, 30_000)
    }

    private fun setPanel(show: Boolean) {
        if (show) {
            b.panel.visibility = View.VISIBLE
            b.panel.translationX = b.panel.width.toFloat().takeIf { it > 0 } ?: 400f
            b.panel.animate().translationX(0f).setDuration(180).start()
            bumpPanelTimer()
            if (obs.state == ObsClient.State.CONNECTED) refreshObs()
        } else {
            if (prefs.remoteMode) return
            ui.removeCallbacks(hidePanel)
            b.panel.animate().translationX(b.panel.width.toFloat()).setDuration(150)
                .withEndAction { b.panel.visibility = View.GONE }.start()
        }
    }

    private fun setupPanel() {
        b.btnClose.setOnClickListener { setPanel(false) }
        b.btnEmit.setOnClickListener { startActivity(Intent(this, EmitActivity::class.java)) }
        b.btnServices.setOnClickListener { startActivity(Intent(this, ServicesActivity::class.java)) }
        b.btnSettings.setOnClickListener {
            setPanel(false)
            settingsLauncher.launch(Intent(this, SettingsActivity::class.java))
        }
        b.swFill.isChecked = prefs.fill
        b.swFill.setOnCheckedChangeListener { _, on -> prefs.fill = on; applyScale() }
        b.btnReloadVideo.setOnClickListener { startVideo() }
        b.btnStream.setOnClickListener { toggleStream() }
        b.btnRecord.setOnClickListener { toggleRecord() }
        b.swBubble.setOnCheckedChangeListener { _, on ->
            if (!on) showBubble(false)
            else if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) showBubble(true)
            else cameraPermission.launch(Manifest.permission.CAMERA)
        }
        b.btnFlip.setOnClickListener {
            prefs.frontCamera = !prefs.frontCamera
            if (b.bubble.visibility == View.VISIBLE) bindCamera()
        }
        b.btnSize.setOnClickListener {
            prefs.bubbleSize = (prefs.bubbleSize + 1) % 3
            applyBubbleSize()
        }
        applyBubbleSize()
        renderObsStatus(null)
    }

    private fun toastStatus(msg: String) {
        b.obsStatus.text = msg
        b.obsStatus.setTextColor(getColor(R.color.warn))
    }

    // ---------------------------------------------------------------- Bulle caméra

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubble() {
        var dx = 0f
        var dy = 0f
        b.bubble.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = v.x - ev.rawX; dy = v.y - ev.rawY }
                MotionEvent.ACTION_MOVE -> {
                    val parent = v.parent as View
                    v.x = (ev.rawX + dx).coerceIn(0f, (parent.width - v.width).toFloat())
                    v.y = (ev.rawY + dy).coerceIn(0f, (parent.height - v.height).toFloat())
                }
            }
            true
        }
    }

    private fun applyBubbleSize() {
        val w = intArrayOf(100, 140, 200)[prefs.bubbleSize]
        val d = resources.displayMetrics.density
        b.bubble.layoutParams = (b.bubble.layoutParams as FrameLayout.LayoutParams).apply {
            width = (w * d).toInt()
            height = (w * 4 / 3 * d).toInt()
        }
        b.btnSize.text = "Taille : " + arrayOf("S", "M", "L")[prefs.bubbleSize]
    }

    private fun showBubble(show: Boolean) {
        if (show) {
            b.bubble.visibility = View.VISIBLE
            bindCamera()
        } else {
            b.bubble.visibility = View.GONE
            cameraProvider?.unbindAll()
            tuner.detach()
        }
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(b.bubblePreview.surfaceProvider)
            }
            var selector = if (prefs.frontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
            else CameraSelector.DEFAULT_BACK_CAMERA
            if (!provider.hasCamera(selector)) {
                selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                    CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            }
            provider.unbindAll()
            try {
                tuner.attach(provider.bindToLifecycle(this, selector, preview))
            } catch (e: Exception) {
                toastStatus("Caméra indisponible : ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------------------------------------------------------------- OBS

    /** Échecs successifs en réseau local (mode automatique → bascule sur Internet). */
    private var lanFailures = 0
    private var netFailures = 0

    private fun onLocalNetwork(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun connectObs() {
        ui.removeCallbacks(retryObs)
        val host = prefs.host
        if (host.isEmpty() && !prefs.remoteReady) return
        val internet = prefs.remoteReady && when (prefs.netMode) {
            1 -> false
            2 -> true
            else -> host.isEmpty() || !onLocalNetwork() || lanFailures >= 2
        }
        if (internet != prefs.viaInternet) {
            prefs.viaInternet = internet
            if (prefs.omniStudio) startVideo()
        }
        if (internet) obs.connectUrl(prefs.remoteControl, prefs.password)
        else obs.connect(host, prefs.wsPort, prefs.password)
    }

    override fun onStateChanged(state: ObsClient.State, message: String?) {
        ui.post {
            renderObsStatus(message)
            when (state) {
                ObsClient.State.CONNECTED -> {
                    if (prefs.viaInternet) netFailures = 0 else lanFailures = 0
                    obs.request("GetVersion") { r ->
                        val omni = r.ok && r.data.optString("obsVersion").contains("Omni", ignoreCase = true)
                        ui.post { isOmni = omni; onBackendKnown() }
                    }
                    refreshObs()
                    sets.onObsConnected()
                }
                ObsClient.State.DISCONNECTED -> {
                    clearObsLists()
                    // Mode automatique : après 2 échecs en local on passe par Internet,
                    // et de temps en temps on retente le réseau local.
                    if (prefs.viaInternet) { if (++netFailures >= 4) { netFailures = 0; lanFailures = 0 } } else lanFailures++
                    if (resumed && (prefs.host.isNotEmpty() || prefs.remoteReady)) {
                        ui.removeCallbacks(retryObs)
                        ui.postDelayed(retryObs, 3000)
                    }
                }
                ObsClient.State.AUTH_FAILED -> clearObsLists()
                else -> {}
            }
        }
    }

    private fun renderObsStatus(message: String?) {
        val (text, color) = when (obs.state) {
            ObsClient.State.CONNECTED -> ("● " + (if (isOmni) "Omni Studio" else "OBS") + " connecté " +
                (if (prefs.viaInternet) "(🌍 par Internet)" else "(${prefs.host})")) to R.color.ok
            ObsClient.State.CONNECTING -> "● Connexion à OBS…" to R.color.warn
            ObsClient.State.AUTH_FAILED -> "● Mot de passe OBS refusé — vérifiez les réglages" to R.color.err
            ObsClient.State.DISCONNECTED ->
                ("● OBS non connecté" + (message?.let { " : $it" } ?: "")) to R.color.err
        }
        b.obsStatus.text = text
        b.obsStatus.setTextColor(getColor(color))
        val connected = obs.state == ObsClient.State.CONNECTED
        b.btnStream.isEnabled = connected
        b.btnRecord.isEnabled = connected
    }

    private fun clearObsLists() {
        editor.clear()
        b.scenesBox.removeAllViews()
        b.itemsBox.removeAllViews()
        b.audioBox.removeAllViews()
        audioRows.clear()
        itemSwitches.clear()
    }

    private fun refreshObs() {
        loadScenes()
        loadAudio()
        editor.load()
        obs.request("GetStreamStatus") { r ->
            if (r.ok) ui.post { setStreamActive(r.data.optBoolean("outputActive")) }
        }
        obs.request("GetRecordStatus") { r ->
            if (r.ok) ui.post { setRecordActive(r.data.optBoolean("outputActive")) }
        }
        loadDestinations()
    }

    private fun setStreamActive(active: Boolean) {
        streamActive = active
        b.btnStream.text = if (active) "Arrêter le direct du Mac" else "Démarrer le direct du Mac"
        b.btnStream.backgroundTintList = ColorStateList.valueOf(
            getColor(if (active) R.color.err else R.color.accent))
        remoteLive?.text = if (active) "■ Arrêter le direct" else "● Démarrer le direct"
        remoteLive?.backgroundTintList = ColorStateList.valueOf(getColor(if (active) R.color.err else R.color.accent))
        chip(b.liveChip, active)
    }

    private fun setRecordActive(active: Boolean) {
        recordActive = active
        b.btnRecord.text = if (active) "■ Arrêter l'enregistrement" else "● Démarrer l'enregistrement"
        remoteRec?.text = if (active) "■ Arrêter REC" else "● REC"
        remoteRec?.backgroundTintList = ColorStateList.valueOf(getColor(if (active) R.color.err else R.color.card))
        chip(b.recChip, active)
    }

    private fun chip(v: TextView, on: Boolean) {
        v.setTextColor(getColor(if (on) R.color.err else R.color.muted))
        v.text = (if (on) "● " else "") + (if (v === b.liveChip) "DIRECT" else "REC")
    }

    private fun loadScenes() {
        obs.request("GetSceneList") { r ->
            if (!r.ok) return@request
            val arr = r.data.optJSONArray("scenes") ?: return@request
            // OBS renvoie les scènes de bas en haut : on remet l'ordre de l'interface.
            val names = (arr.length() - 1 downTo 0).map { arr.getJSONObject(it).optString("sceneName") }
            val favs = (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.optBoolean("omniFavorite") }.map { it.optString("sceneName") }.toSet()
            val current = r.data.optString("currentProgramSceneName")
            ui.post {
                currentScene = current
                sceneNames = names
                favScenes = favs
                b.scenesBox.removeAllViews()
                if (isOmni) {
                    b.scenesBox.addView(Ui.switch(this, "★ Favorites seulement", prefs.onlyFavScenes) { prefs.onlyFavScenes = it; loadScenes() })
                    if (favs.isEmpty()) b.scenesBox.addView(hint("Touchez ☆ pour garder une scène en favori."))
                }
                val list = if (isOmni && prefs.onlyFavScenes) directScenes else names
                list.forEach { name ->
                    val btn = MaterialButton(this).apply {
                        text = name
                        isAllCaps = false
                        tag = name
                        minHeight = Ui.dp(this@MainActivity, 52)
                        setOnClickListener { sets.switchScene(name) }
                    }
                    val star = MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
                        text = if (name in favs) "★" else "☆"
                        textSize = 18f
                        visibility = if (isOmni) View.VISIBLE else View.GONE
                        setOnClickListener {
                            obs.request("OmniSetSceneFavorite", JSONObject().put("sceneName", name).put("favorite", name !in favs)) { ui.post { loadScenes() } }
                        }
                    }
                    val more = MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
                        text = "⋮"
                        setOnClickListener { sceneMenu(it, name) }
                    }
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        addView(star)
                        addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(more)
                    }
                    b.scenesBox.addView(row)
                }
                highlightScene()
                buildRemoteScenes()
                loadItems()
            }
        }
    }

    private fun highlightScene() {
        fun paint(btn: MaterialButton) {
            btn.backgroundTintList = ColorStateList.valueOf(getColor(if (btn.tag == currentScene) R.color.accent else R.color.card))
        }
        for (i in 0 until b.scenesBox.childCount) {
            ((b.scenesBox.getChildAt(i) as? LinearLayout)?.getChildAt(1) as? MaterialButton)?.let(::paint)
        }
        remoteSceneButtons.forEach(::paint)
    }

    private fun loadItems() {
        val scene = currentScene
        if (scene.isEmpty()) return
        obs.request("GetSceneItemList", JSONObject().put("sceneName", scene)) { r ->
            if (!r.ok || scene != currentScene) return@request
            val arr = r.data.optJSONArray("sceneItems") ?: return@request
            val items = (arr.length() - 1 downTo 0).map {
                val o = arr.getJSONObject(it)
                Item(o.optInt("sceneItemId"), o.optString("sourceName"), o.optBoolean("sceneItemEnabled"), o.optInt("sceneItemIndex"))
            }
            ui.post {
                b.itemsBox.removeAllViews()
                itemSwitches.clear()
                if (items.isEmpty()) b.itemsBox.addView(hint("Aucune source dans cette scène : « + Ajouter une source »"))
                items.forEach { it -> b.itemsBox.addView(itemRow(scene, it)) }
            }
        }
    }

    private data class Item(val id: Int, val name: String, val enabled: Boolean, val index: Int)

    private fun itemRow(scene: String, it: Item): View {
        val sw = MaterialSwitch(this).apply {
            text = it.name
            setTextColor(getColor(R.color.text))
            isChecked = it.enabled
            setOnCheckedChangeListener { _, on ->
                if (syncing) return@setOnCheckedChangeListener
                obs.request("SetSceneItemEnabled", JSONObject()
                    .put("sceneName", scene).put("sceneItemId", it.id).put("sceneItemEnabled", on))
            }
        }
        itemSwitches[it.id] = sw
        fun small(t: String, action: (View) -> Unit) =
            MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
                text = t; setOnClickListener(action)
            }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sw, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(small("▲") { _ -> moveItem(scene, it, +1) })
            addView(small("▼") { _ -> moveItem(scene, it, -1) })
            addView(small("⋮") { v -> itemMenu(v, scene, it) })
        }
    }

    private fun moveItem(scene: String, it: Item, delta: Int) {
        obs.request("SetSceneItemIndex", JSONObject().put("sceneName", scene)
            .put("sceneItemId", it.id).put("sceneItemIndex", (it.index + delta).coerceAtLeast(0))) { _ -> ui.post { loadItems() } }
    }

    private fun itemMenu(anchor: View, scene: String, it: Item) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Retirer de cette scène")
        m.menu.add(0, 2, 1, "Supprimer la source partout")
        m.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> obs.request("RemoveSceneItem", JSONObject().put("sceneName", scene).put("sceneItemId", it.id)) { r -> done(r, "Retirée"); ui.post { loadItems() } }
                2 -> confirm("Supprimer « ${it.name} » de toutes les scènes ?") {
                    obs.request("RemoveInput", JSONObject().put("inputName", it.name)) { r -> done(r, "Source supprimée"); ui.post { loadItems(); loadAudio() } }
                }
            }
            true
        }
        m.show()
    }

    private fun loadAudio() {
        obs.request("GetInputList") { r ->
            if (!r.ok) return@request
            val arr = r.data.optJSONArray("inputs") ?: return@request
            val names = (0 until arr.length()).map { arr.getJSONObject(it).optString("inputName") }
            ui.post {
                b.audioBox.removeAllViews()
                audioRows.clear()
            }
            // Une source est audio si OBS accepte GetInputMute pour elle.
            names.forEach { name ->
                obs.request("GetInputMute", JSONObject().put("inputName", name)) { m ->
                    if (!m.ok) return@request
                    val muted = m.data.optBoolean("inputMuted")
                    obs.request("GetInputVolume", JSONObject().put("inputName", name)) { v ->
                        val mul = if (v.ok) v.data.optDouble("inputVolumeMul", 1.0) else 1.0
                        ui.post { addAudioRow(name, muted, mul) }
                    }
                }
            }
        }
    }

    private fun addAudioRow(name: String, muted: Boolean, mul: Double) {
        if (audioRows.containsKey(name)) return
        val label = TextView(this).apply {
            setTextColor(getColor(R.color.text))
            textSize = 14f
        }
        val mute = MaterialButton(this, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
            setOnClickListener {
                obs.request("ToggleInputMute", JSONObject().put("inputName", name))
            }
        }
        val slider = Slider(this).apply {
            valueFrom = 0f
            valueTo = 1f
            value = cbrt(mul.coerceIn(0.0, 1.0)).toFloat()
            setLabelFormatter { dbText(it) }
        }
        val row = AudioRow(mute, slider, label)
        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(s: Slider) { row.dragging = true }
            override fun onStopTrackingTouch(s: Slider) { row.dragging = false }
        })
        slider.addOnChangeListener { _, v, fromUser ->
            label.text = "$name  ·  ${dbText(v)}"
            if (fromUser) {
                val m = v.toDouble() * v * v
                obs.request("SetInputVolume", JSONObject().put("inputName", name).put("inputVolumeMul", m))
            }
        }
        label.text = "$name  ·  ${dbText(slider.value)}"
        setMuteLook(mute, muted)

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(mute)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 8)
            addView(top)
            addView(slider)
        }
        audioRows[name] = row
        b.audioBox.addView(box)
    }

    private fun setMuteLook(btn: MaterialButton, muted: Boolean) {
        btn.text = if (muted) "Coupé" else "Actif"
        btn.setTextColor(getColor(if (muted) R.color.err else R.color.ok))
    }

    private fun dbText(slider: Float): String {
        val m = slider.toDouble() * slider * slider
        return if (m <= 0.00001) "-∞ dB" else String.format("%.1f dB", 20 * log10(max(m, 1e-5)))
    }

    private fun hint(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(getColor(R.color.muted))
        textSize = 13f
    }

    override fun onEvent(type: String, data: JSONObject) {
        ui.post { sets.onObsEvent(type, data) }
        ui.post {
            when (type) {
                "CurrentProgramSceneChanged" -> {
                    currentScene = data.optString("sceneName")
                    highlightScene()
                    loadItems()
                }
                "SceneListChanged", "SceneNameChanged" -> loadScenes()
                "SceneItemEnableStateChanged" -> {
                    if (data.optString("sceneName") == currentScene) {
                        itemSwitches[data.optInt("sceneItemId")]?.let {
                            syncing = true
                            it.isChecked = data.optBoolean("sceneItemEnabled")
                            syncing = false
                        }
                    }
                }
                "SceneItemCreated", "SceneItemRemoved", "SceneItemListReindexed" -> {
                    if (data.optString("sceneName") == currentScene) loadItems()
                }
                "InputMuteStateChanged" ->
                    audioRows[data.optString("inputName")]?.let {
                        setMuteLook(it.mute, data.optBoolean("inputMuted"))
                    }
                "InputVolumeChanged" ->
                    audioRows[data.optString("inputName")]?.let {
                        if (!it.dragging) it.slider.value =
                            cbrt(data.optDouble("inputVolumeMul", 1.0).coerceIn(0.0, 1.0)).toFloat()
                    }
                "InputCreated", "InputRemoved", "InputNameChanged" -> loadAudio()
                "StreamStateChanged" -> setStreamActive(data.optBoolean("outputActive"))
                "RecordStateChanged" -> setRecordActive(data.optBoolean("outputActive"))
            }
        }
    }

    // ================================================================ Onglets

    private fun setupTabs() {
        pages.forEach { (it.getChildAt(0) as? ViewGroup)?.let { g -> Ui.foldSections(g) } }
        b.nav.setOnItemSelectedListener { mi ->
            val i = navIds.indexOf(mi.itemId).coerceAtLeast(0)
            showPage(i)
            true
        }
        val last = prefs.lastTab.coerceIn(0, 4)
        b.nav.selectedItemId = navIds[last]
        showPage(last)
    }

    private fun showPage(i: Int) {
        pages.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
        prefs.lastTab = i
        if (i == 1) loadDestinations()
        if (i == 0) buildRemoteScripts()
    }

    /** Panneau : tout l'écran en portrait ou en mode télécommande, 420 dp à droite sinon. */
    private fun layoutPanel() {
        val dm = resources.displayMetrics
        val portrait = dm.heightPixels > dm.widthPixels
        val full = portrait || prefs.remoteMode
        b.panel.layoutParams = (b.panel.layoutParams as FrameLayout.LayoutParams).apply {
            width = if (full) ViewGroup.LayoutParams.MATCH_PARENT else (420 * dm.density).toInt()
        }
        b.panel.requestLayout()
    }

    // ---------------------------------------------------------------- Télécommande

    private var remoteLive: MaterialButton? = null
    private var remoteControlSwitch: MaterialSwitch? = null

    /** Adresse IPv4 Wi-Fi du téléphone (pour que le Mac s'y connecte avec scrcpy). */
    private fun localIp(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is java.net.Inet4Address }?.hostAddress
    }.getOrNull()
    private var remoteRec: MaterialButton? = null
    private val remoteSceneButtons = mutableListOf<MaterialButton>()
    private lateinit var remoteScenesBox: LinearLayout
    private lateinit var remoteScriptsBox: LinearLayout
    private lateinit var remoteDeckRow: View

    private fun bigButton(text: String, color: Int, onClick: () -> Unit) = MaterialButton(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 16f
        minHeight = (64 * resources.displayMetrics.density).toInt()
        backgroundTintList = ColorStateList.valueOf(getColor(color))
        setOnClickListener { onClick() }
    }

    private fun pair(a: View, c: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 12 })
        addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun buildRemote() {
        val box = b.remoteBox
        box.removeAllViews()
        box.addView(Ui.subTitle(this, "Direct"))
        remoteLive = bigButton("● Démarrer le direct", R.color.accent) { toggleStream() }
        remoteRec = bigButton("● REC", R.color.card) { toggleRecord() }
        box.addView(pair(remoteLive!!, remoteRec!!))

        box.addView(Ui.subTitle(this, "Scènes"))
        remoteScenesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(remoteScenesBox)

        box.addView(Ui.subTitle(this, "Contrôle du Mac"))
        val ctrl = Ui.switch(this, "🖱 Toucher l'image = souris du Mac", controlMode) { setControlMode(it) }
        remoteControlSwitch = ctrl
        box.addView(ctrl)
        box.addView(Ui.dropdown(this, "Zone pilotée",
            listOf("La fenêtre capturée (le jeu)", "L'écran entier du Mac"),
            if (prefs.controlScreen) 1 else 0) { prefs.controlScreen = it == 1; warnedControl = false })

        remoteDeckRow = pair(
            bigButton("◀ Page", R.color.card) { obs.request("OmniPreviousPage") },
            bigButton("Page ▶", R.color.card) { obs.request("OmniNextPage") })
        box.addView(Ui.fold(this, "Émoticônes géants 😂") { sets.emojiButtons(this) })
        box.addView(Ui.fold(this, "Animations (lion, voiture, pluie…)") { sets.effectButtons(this) })
        box.addView(Ui.fold(this, "Plus d'actions") {
            addView(Ui.button(this@MainActivity, "📸 Capture d'écran du Mac") { screenshot() })
            addView(Ui.button(this@MainActivity, "🔍 Annuler le zoom") {
                obs.request("OmniZoomReset", JSONObject().put("x", 0.5).put("y", 0.5))
            })
            addView(Ui.button(this@MainActivity, "📱 Afficher ce téléphone sur le Mac") {
                obs.request("OmniPhoneControl", JSONObject().put("address", localIp() ?: "")) { r ->
                    done(r, "Le Mac ouvre la fenêtre « Écran du téléphone »")
                }
            })
            addView(Ui.subTitle(this@MainActivity, "Diaporama"))
            addView(remoteDeckRow)
            addView(Ui.switch(this@MainActivity, "Masquer tout l'habillage", sets.isHidden()) { sets.setHidden(it) })
            addView(Ui.subTitle(this@MainActivity, "Scripts"))
            remoteScriptsBox = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(remoteScriptsBox)
        })
        box.addView(Ui.buttonRow(this,
            Ui.button(this, "❓ Aide") { startActivity(Intent(this, HelpActivity::class.java)) },
            Ui.button(this, "ℹ︎ À propos") { startActivity(Intent(this, HelpActivity::class.java).putExtra("anchor", "apropos")) }))
        box.addView(Ui.fold(this, "Aide des gestes") {
            addView(Ui.label(this@MainActivity, "Toucher = clic\nDouble toucher = double clic\nAppui long = clic droit\nGlisser = déplacer\nDeux doigts = défiler\nPincer = zoom\nAppui long sur ☰ = changer de zone pilotée", true))
        })
        buildRemoteScripts()

        b.swRemote.isChecked = prefs.remoteMode
        b.swRemote.setOnCheckedChangeListener { _, on -> applyRemoteMode(on) }
    }

    private fun buildRemoteScenes() {
        if (!::remoteScenesBox.isInitialized) return
        remoteScenesBox.removeAllViews()
        remoteSceneButtons.clear()
        if (sceneNames.isEmpty()) { remoteScenesBox.addView(hint("Connectez le Mac pour voir les scènes")); return }
        directScenes.chunked(2).forEach { row ->
            val l = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEachIndexed { i, name ->
                val btn = bigButton(name, R.color.card) { sets.switchScene(name) }.apply { tag = name }
                remoteSceneButtons += btn
                l.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i == 0) marginEnd = 12 })
            }
            if (row.size == 1) l.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            remoteScenesBox.addView(l)
        }
        highlightScene()
    }

    private fun buildRemoteScripts() {
        if (!::remoteScriptsBox.isInitialized) return
        remoteScriptsBox.removeAllViews()
        val names = sets.scriptNames()
        if (names.isEmpty()) remoteScriptsBox.addView(hint("Aucun script (onglet Habillage › Scripts)"))
        names.chunked(2).forEach { row ->
            val btns = row.map { n -> Ui.button(this, "▶ $n") { sets.runScript(n) } }
            remoteScriptsBox.addView(if (btns.size == 2) pair(btns[0], btns[1]) else btns[0])
        }
    }

    private fun applyRemoteMode(on: Boolean) {
        prefs.remoteMode = on
        layoutPanel()
        if (on) {
            releaseVideo()
            b.statusBox.visibility = View.GONE
            b.panel.visibility = View.VISIBLE
            b.panel.translationX = 0f
            ui.removeCallbacks(hidePanel)
        } else {
            startVideo()
            bumpPanelTimer()
        }
    }

    private fun toggleStream() {
        obs.request(if (streamActive) "StopStream" else "StartStream") { r ->
            if (!r.ok) ui.post { toastStatus("Mac : ${r.comment ?: "erreur ${r.code}"}") }
        }
    }

    private fun toggleRecord() {
        obs.request(if (recordActive) "StopRecord" else "StartRecord") { r ->
            if (!r.ok) ui.post { toastStatus("Enregistrement : ${r.comment ?: "erreur ${r.code}"}") }
        }
    }

    private fun screenshot() {
        obs.request("SaveSourceScreenshot", JSONObject().put("sourceName", currentScene).put("imageFormat", "png")
            .put("imageFilePath", "")) { r -> done(r, "Capture enregistrée sur le Mac") }
    }

    // ---------------------------------------------------------------- Diffusion

    private fun buildTikTokHelp() {
        val box = b.tiktokBox
        box.removeAllViews()
        val tiktok = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go")
            .firstOrNull { packageManager.getLaunchIntentForPackage(it) != null }
        box.addView(Ui.label(this, "Dans TikTok : + › LIVE › Jeu mobile, puis revenez ici : le jeu s'affiche en plein écran.", true))
        box.addView(Ui.button(this, if (tiktok != null) "Ouvrir TikTok" else "TikTok n'est pas installé", tonal = false) {
            tiktok?.let { p -> packageManager.getLaunchIntentForPackage(p)?.let { startActivity(it) } }
        }.apply { isEnabled = tiktok != null })
        box.addView(Ui.button(this, "📷 Scanner le QR du Mac") { scanQr() })
    }

    private fun loadDestinations() {
        if (obs.state != ObsClient.State.CONNECTED) {
            b.destBox.removeAllViews()
            b.destBox.addView(hint("Connectez le Mac pour voir ses destinations."))
            return
        }
        if (!isOmni) {
            b.destBox.removeAllViews()
            b.destBox.addView(hint("Avec OBS Studio, les destinations se règlent dans OBS (Paramètres › Stream)."))
            return
        }
        obs.request("OmniGetDestinations") { r ->
            if (!r.ok) return@request
            val arr = r.data.optJSONArray("destinations") ?: return@request
            val link = r.data.optString("watchLink")
            ui.post {
                b.destBox.removeAllViews()
                b.destBox.addView(Ui.label(this, "Destinations du Mac", true))
                for (i in 0 until arr.length()) {
                    val d = arr.getJSONObject(i)
                    val id = d.optString("id")
                    val title = d.optString("name").ifEmpty { d.optString("kindTitle") }
                    b.destBox.addView(Ui.switch(this, title, d.optBoolean("enabled")) { on ->
                        obs.request("OmniSetDestinationEnabled", JSONObject().put("id", id).put("enabled", on)) { _ -> ui.post { loadDestinations() } }
                    })
                    b.destBox.addView(Ui.label(this, "    " + d.optString("status"), true))
                }
                if (link.isNotEmpty()) {
                    b.destBox.addView(Ui.label(this, "Lien pour regarder : $link", true))
                    b.destBox.addView(Ui.button(this, "Partager le lien") {
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), "Partager"))
                    })
                }
            }
        }
    }

    // ---------------------------------------------------------------- Scènes

    private fun buildSceneTools() {
        b.sceneTools.removeAllViews()
        b.sceneTools.addView(Ui.button(this, "+ Nouvelle scène", tonal = false) { newSceneFromTemplate() })
    }

    private fun newScene() {
        ask("Nouvelle scène", "Nom de la scène", "") { name ->
            obs.request("CreateScene", JSONObject().put("sceneName", name)) { r ->
                done(r, "Scène « $name » créée")
                if (isOmni) obs.request("OmniSetSceneFavorite", JSONObject().put("sceneName", name).put("favorite", true)) { ui.post { loadScenes() } }
                else ui.post { loadScenes() }
            }
        }
    }

    /** Nouvelle scène : vide ou préconfigurée (modèles d'Omni Studio). Elle devient favorite. */
    private fun newSceneFromTemplate() {
        if (!isOmni) { newScene(); return }
        obs.request("OmniGetSceneTemplates") { r ->
            val arr = r.data.optJSONArray("templates")
            val list = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
            ui.post {
                val labels = listOf("➕ Scène vide…") + list.map { (if (it.optBoolean("builtIn")) "" else "★ ") + it.optString("name") }
                MaterialAlertDialogBuilder(this).setTitle("Nouvelle scène")
                    .setItems(labels.toTypedArray()) { _, i ->
                        if (i == 0) { newScene(); return@setItems }
                        val t = list[i - 1]
                        obs.request("OmniCreateSceneFromTemplate", JSONObject().put("templateId", t.optString("id"))) { res ->
                            done(res, "Scène créée")
                            val made = res.data.optString("sceneName").ifEmpty { t.optString("name") }
                            obs.request("OmniSetSceneFavorite", JSONObject().put("sceneName", made).put("favorite", true)) { ui.post { loadScenes() } }
                        }
                    }.setNegativeButton("Annuler", null).show()
            }
        }
    }

    private fun sceneMenu(anchor: View, name: String) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Afficher à l'antenne")
        m.menu.add(0, 2, 1, "Renommer")
        if (isOmni) {
            m.menu.add(0, 3, 2, "Dupliquer")
            m.menu.add(0, 4, 3, "Enregistrer comme modèle")
        }
        m.menu.add(0, 5, 4, "Supprimer")
        m.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> sets.switchScene(name)
                2 -> ask("Renommer la scène", "Nouveau nom", name) { nn ->
                    obs.request("SetSceneName", JSONObject().put("sceneName", name).put("newSceneName", nn)) { r -> done(r, "Renommée"); ui.post { loadScenes() } }
                }
                3 -> obs.request("OmniDuplicateScene", JSONObject().put("sceneName", name)) { r -> done(r, "Scène dupliquée"); ui.post { loadScenes() } }
                4 -> ask("Enregistrer comme modèle", "Nom du modèle", name) { tn ->
                    obs.request("OmniSaveSceneAsTemplate", JSONObject().put("sceneName", name).put("templateName", tn)) { r -> done(r, "Modèle enregistré") }
                }
                5 -> confirm("Supprimer la scène « $name » ?") {
                    obs.request("RemoveScene", JSONObject().put("sceneName", name)) { r -> done(r, "Scène supprimée"); ui.post { loadScenes() } }
                }
            }
            true
        }
        m.show()
    }

    // ---------------------------------------------------------------- Sources

    private fun buildSourceTools() {
        b.sourceTools.removeAllViews()
        b.sourceTools.addView(Ui.button(this, "+ Ajouter une source", tonal = false) { addSource() })
    }

    private data class Kind(val id: String, val title: String)

    private val omniKinds = listOf(
        Kind("game", "🎮 Jeu / application / écran du Mac (Roblox…)"),
        Kind("camera", "📷 Caméra du Mac"),
        Kind("phoneCamera", "📱 Caméra d'un téléphone Android"),
        Kind("tv", "📺 Télévision Android / Google TV"),
        Kind("network", "🌐 Caméra réseau / flux (RTSP, SRT, HLS)"),
        Kind("document", "📄 Document (PowerPoint, PDF, Word, Excel)"),
        Kind("folder", "🖼 Diaporama d'un dossier d'images"),
        Kind("image", "🖼 Image"),
        Kind("decor", "🎭 Décor de plateau"),
        Kind("text", "🔤 Texte"),
        Kind("aiText", "🤖 Zone de texte IA (sous-titres automatiques…)"),
        Kind("media", "🎬 Vidéo"),
        Kind("color", "🎨 Couleur unie"),
        Kind("microphone", "🎙 Micro (USB, Bluetooth, carte son…)"),
        Kind("audio", "🎵 Fichier audio (musique, jingle)"),
        Kind("model3d", "🧊 Modèle 3D qui tourne (USDZ, OBJ…)"),
    )
    private val obsKinds = listOf(
        Kind("screen_capture", "🎮 Capture d'écran / fenêtre / application"),
        Kind("macos-avcapture", "📷 Caméra"),
        Kind("image_source", "🖼 Image"),
        Kind("text_ft2_source_v2", "🔤 Texte"),
        Kind("browser_source", "🌐 Page web"),
        Kind("ffmpeg_source", "🎬 Vidéo ou flux réseau"),
        Kind("color_source_v3", "🎨 Couleur unie"),
        Kind("existing", "↺ Source existante…"),
    )

    private fun addSource() {
        if (obs.state != ObsClient.State.CONNECTED || currentScene.isEmpty()) {
            Toast.makeText(this, "Connectez d'abord le Mac", Toast.LENGTH_SHORT).show(); return
        }
        val kinds = if (isOmni) omniKinds else obsKinds
        MaterialAlertDialogBuilder(this).setTitle("Ajouter à « $currentScene »")
            .setItems(kinds.map { it.title }.toTypedArray()) { _, i ->
                if (isOmni) addOmniSource(kinds[i]) else addObsSource(kinds[i])
            }.setNegativeButton("Annuler", null).show()
    }

    private fun addOmniSource(k: Kind) {
        val req = JSONObject().put("kind", k.id)
        fun send() = obs.request("OmniAddSource", req) { r -> done(r, "Source ajoutée"); ui.post { loadItems(); loadAudio() } }
        when (k.id) {
            "game" -> obs.request("OmniGetCaptureTargets") { r ->
                val arr = r.data.optJSONArray("targets")
                val list = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
                ui.post {
                    if (list.isEmpty()) {
                        Toast.makeText(this, "Aucune fenêtre trouvée (autorisez l'enregistrement d'écran sur le Mac)", Toast.LENGTH_LONG).show()
                        return@post
                    }
                    MaterialAlertDialogBuilder(this).setTitle("Que capturer ?")
                        .setItems(list.map { it.optString("title") }.toTypedArray()) { _, i ->
                            req.put("target", list[i].optString("id")).put("name", list[i].optString("title").substringBefore(" —").take(40))
                            send()
                        }.setNegativeButton("Annuler", null).show()
                }
            }
            "network" -> chooseScan(k) { ask("Caméra réseau / flux", "Adresse (rtsp://, srt://, https://…m3u8)", "rtsp://") { u -> req.put("url", u); send() } }
            "text" -> ask("Texte", "Texte à afficher", "") { t -> req.put("text", t).put("name", t.take(24)); send() }
            "tv" -> chooseScan(k) { ask("Télévision Android", "Adresse IP de la TV (vide = émetteur Omni Live)", "") { a -> req.put("tvAddress", a); send() } }
            "decor" -> {
                val decors = arrayOf("news", "talk", "podcast", "gaming", "sport", "culture", "minimal", "fete")
                MaterialAlertDialogBuilder(this).setTitle("Décor").setItems(decors) { _, i -> req.put("decor", decors[i]); send() }
                    .setNegativeButton("Annuler", null).show()
            }
            "microphone" -> obs.request("OmniGetAudioDevices") { r ->
                val arr = r.data.optJSONArray("devices")
                val list = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
                ui.post {
                    if (list.isEmpty()) { req.put("name", "Micro"); send(); return@post }
                    MaterialAlertDialogBuilder(this).setTitle("Quel micro ?")
                        .setItems(list.map { it.optString("name") }.toTypedArray()) { _, i ->
                            req.put("deviceID", list[i].optString("id")).put("name", list[i].optString("name").take(30)); send()
                        }.setNegativeButton("Annuler", null).show()
                }
            }
            "aiText" -> {
                val modes = arrayOf("captions" to "Sous-titres en direct", "summary" to "Points clés (résumé IA)", "prompt" to "Texte généré par l'IA")
                MaterialAlertDialogBuilder(this).setTitle("Zone de texte IA").setItems(modes.map { it.second }.toTypedArray()) { _, i ->
                    req.put("target", modes[i].first)
                    if (modes[i].first == "prompt") ask("Consigne pour l'IA", "Ex. : un titre accrocheur pour mon live", "") { p -> req.put("url", p); send() }
                    else send()
                }.setNegativeButton("Annuler", null).show()
            }
            "document", "folder", "image", "media", "audio", "model3d" -> {
                send()
                Toast.makeText(this, "Choisissez le fichier dans l'inspecteur d'Omni Studio sur le Mac", Toast.LENGTH_LONG).show()
            }
            else -> send()
        }
    }

    /** TV ou caméra : rechercher sur le réseau du Mac, ou saisir l'adresse à la main. */
    private fun chooseScan(k: Kind, manual: () -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(k.title)
            .setItems(arrayOf("🔍 Rechercher sur le réseau", "✏️ Saisir l'adresse")) { _, i -> if (i == 0) scanNetwork() else manual() }
            .setNegativeButton("Annuler", null).show()
    }

    /** Le Mac balaie le réseau local (TV Android, caméras IP, IP Webcam…) ; on ajoute l'appareil choisi. */
    private fun scanNetwork() {
        val wait = MaterialAlertDialogBuilder(this).setTitle("Recherche sur le réseau…")
            .setMessage("Le Mac cherche les télévisions et caméras (environ 10 secondes).").setCancelable(true).show()
        obs.request("OmniScanNetwork") { r ->
            val arr = r.data.optJSONArray("devices")
            val list = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
            ui.post {
                wait.dismiss()
                if (list.isEmpty()) {
                    MaterialAlertDialogBuilder(this).setTitle("Rien trouvé")
                        .setMessage(r.data.optString("message").ifEmpty { "Aucune source vidéo trouvée sur le réseau." })
                        .setPositiveButton("OK", null).show()
                    return@post
                }
                val labels = list.map { d ->
                    val name = d.optString("name").let { if (it.isEmpty()) d.optString("host") else it + " — " + d.optString("host") }
                    d.optString("title") + "\n" + name
                }
                dvrBrands = r.data.optJSONArray("dvrBrands")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                MaterialAlertDialogBuilder(this).setTitle("Appareils trouvés")
                    .setItems(labels.toTypedArray()) { _, i -> addFound(list[i]) }
                    .setNegativeButton("Fermer", null).show()
            }
        }
    }

    private var dvrBrands: List<String> = emptyList()

    /** Enregistreur DVR/NVR : marque → nombre de canaux → identifiants ; le Mac ajoute une caméra par canal (mosaïque). */
    private fun addDvr(d: JSONObject) {
        if (dvrBrands.isEmpty()) { Toast.makeText(this, "Mettez à jour Omni Studio", Toast.LENGTH_LONG).show(); return }
        MaterialAlertDialogBuilder(this).setTitle("Marque de l'enregistreur")
            .setItems(dvrBrands.toTypedArray()) { _, brand ->
                ask("Nombre de canaux", "Caméras à ajouter (1 à 32)", "4") { n ->
                    ask("Identifiant", "Identifiant de l'enregistreur", "admin") { user ->
                        ask("Mot de passe", "Mot de passe de l'enregistreur", "", secret = true, allowEmpty = true) { pw ->
                            val req = JSONObject().put("host", d.optString("host")).put("port", d.optInt("port", 554))
                                .put("brand", brand).put("channels", n.trim().toIntOrNull() ?: 4).put("firstChannel", 1)
                                .put("user", user).put("password", pw).put("main", false).put("mosaic", true)
                            obs.request("OmniAddDvr", req) { r -> done(r, "Caméras ajoutées en mosaïque"); ui.post { loadItems(); loadAudio() } }
                        }
                    }
                }
            }.setNegativeButton("Annuler", null).show()
    }

    private fun addFound(d: JSONObject) {
        val kind = d.optString("sourceKind")
        if (kind.isEmpty()) {
            MaterialAlertDialogBuilder(this).setTitle(d.optString("title")).setMessage(d.optString("detail"))
                .setPositiveButton("OK", null).show(); return
        }
        val req = JSONObject().put("kind", kind)
        if (d.optString("name").isNotEmpty()) req.put("name", d.optString("name").take(30))
        fun send() = obs.request("OmniAddSource", req) { r -> done(r, "Source ajoutée"); ui.post { loadItems(); loadAudio() } }
        if (kind == "tv") { req.put("tvAddress", d.optString("host")); send() }
        else if (d.optString("kind") == "rtsp") {
            MaterialAlertDialogBuilder(this).setTitle(d.optString("host"))
                .setItems(arrayOf("📷 Une caméra", "🗄 Enregistreur DVR / NVR (plusieurs canaux)")) { _, i ->
                    if (i == 1) addDvr(d)
                    else ask("Adresse du flux", "Complétez le chemin et, si besoin, identifiant:motdepasse@", d.optString("url")) { u -> req.put("url", u); send() }
                }.setNegativeButton("Annuler", null).show()
        }
        else ask("Adresse du flux", "Complétez le chemin et, si besoin, identifiant:motdepasse@", d.optString("url")) { u -> req.put("url", u); send() }
    }

    private fun addObsSource(k: Kind) {
        if (k.id == "existing") {
            obs.request("GetInputList") { r ->
                val arr = r.data.optJSONArray("inputs") ?: return@request
                val names = (0 until arr.length()).map { arr.getJSONObject(it).optString("inputName") }
                ui.post {
                    MaterialAlertDialogBuilder(this).setTitle("Source existante").setItems(names.toTypedArray()) { _, i ->
                        obs.request("CreateSceneItem", JSONObject().put("sceneName", currentScene).put("sourceName", names[i])) { res ->
                            done(res, "Source ajoutée"); ui.post { loadItems() }
                        }
                    }.setNegativeButton("Annuler", null).show()
                }
            }
            return
        }
        ask(k.title, "Nom de la source", k.title.substringAfter(" ")) { name ->
            val settings = JSONObject()
            fun create() = obs.request("CreateInput", JSONObject().put("sceneName", currentScene).put("inputName", name)
                .put("inputKind", k.id).put("inputSettings", settings).put("sceneItemEnabled", true)) { r ->
                done(r, "Source ajoutée"); ui.post { loadItems(); loadAudio() }
            }
            when (k.id) {
                "text_ft2_source_v2" -> ask("Texte", "Texte à afficher", name) { t -> settings.put("text", t); create() }
                "browser_source" -> ask("Page web", "Adresse", "https://") { u -> settings.put("url", u); create() }
                "ffmpeg_source" -> ask("Flux réseau", "Adresse (rtsp://, srt://, http://…)", "rtsp://") { u ->
                    settings.put("is_local_file", false).put("input", u); create()
                }
                else -> create()
            }
        }
    }

    // ---------------------------------------------------------------- Dialogues

    private fun ask(title: String, hint: String, value: String, secret: Boolean = false, allowEmpty: Boolean = false, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(value); this.hint = hint
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_CLASS_TEXT
            setSelection(value.length)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(et) }
        MaterialAlertDialogBuilder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> et.text.toString().trim().takeIf { allowEmpty || it.isNotEmpty() }?.let(onOk) }
            .setNegativeButton("Annuler", null).show()
        et.requestFocus()
    }

    private fun confirm(question: String, onYes: () -> Unit) {
        MaterialAlertDialogBuilder(this).setMessage(question)
            .setPositiveButton("Oui") { _, _ -> onYes() }.setNegativeButton("Non", null).show()
    }

    private fun done(r: ObsClient.Result, okText: String) {
        ui.post {
            if (r.ok) Toast.makeText(this, okText, Toast.LENGTH_SHORT).show()
            else Toast.makeText(this, "Mac : " + (r.comment ?: "erreur ${r.code}"), Toast.LENGTH_LONG).show()
        }
    }

    /** Une fois qu'on sait si l'on parle à Omni Studio ou à OBS : adapte les écrans. */
    private fun onBackendKnown() {
        renderObsStatus(null)
        remoteDeckRow.visibility = if (isOmni) View.VISIBLE else View.GONE
        loadDestinations()
    }
}
