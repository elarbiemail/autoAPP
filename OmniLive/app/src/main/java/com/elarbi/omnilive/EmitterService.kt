package com.elarbi.omnilive

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import com.haishinkit.media.MediaMixer
import com.haishinkit.media.source.AudioRecordSource
import com.haishinkit.media.source.Camera2Source
import com.haishinkit.media.source.MediaProjectionSource
import com.haishinkit.rtmp.RtmpStreamSessionFactory
import com.haishinkit.srt.SrtStreamSessionFactory
import com.haishinkit.stream.StreamSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Émetteur Omni Live : envoie la caméra du téléphone ou l'écran de l'appareil (téléphone ou TV
 * Google TV / Android TV) vers le Mac (Omni Studio) ou vers un autre téléphone.
 * Bibliothèque : HaishinKit.kt (BSD-3).
 */
class EmitterService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mixer: MediaMixer? = null
    private var session: StreamSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val source = intent?.getStringExtra(EXTRA_SOURCE) ?: SOURCE_BACK
        val url = intent?.getStringExtra(EXTRA_URL) ?: return START_NOT_STICKY
        val withMic = intent.getBooleanExtra(EXTRA_MIC, true)
        val bitRate = intent.getIntExtra(EXTRA_BITRATE, 4_000_000)
        startForegroundNow(source)
        running = true
        status = "Démarrage…"

        StreamSession.Builder.registerFactory(RtmpStreamSessionFactory)
        StreamSession.Builder.registerFactory(SrtStreamSessionFactory)
        scope.launch {
            try {
                val s = StreamSession.Builder(applicationContext, Uri.parse(url)).setMode(StreamSession.Mode.PUBLISH).build()
                val m = MediaMixer(applicationContext).apply { registerOutput(s.stream) }
                session = s; mixer = m
                s.stream.audioSetting.sampleRate = 48_000
                if (withMic) m.attachAudio(0, AudioRecordSource(applicationContext).apply { sampleRate = 48_000 })
                val (w, h) = if (source == SOURCE_SCREEN) {
                    val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_PROJECTION, Intent::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_PROJECTION)
                    val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val projection = data?.let { pm.getMediaProjection(Activity.RESULT_OK, it) }
                        ?: throw IllegalStateException("Autorisation de capture d'écran refusée")
                    val src = MediaProjectionSource(applicationContext, projection)
                    m.attachVideo(0, src).getOrThrow()
                    src.videoSize.width to src.videoSize.height
                } else {
                    val id = cameraId(applicationContext, front = source == SOURCE_FRONT)
                    m.attachVideo(0, Camera2Source(applicationContext, id)).getOrThrow()
                    1280 to 720
                }
                val (vw, vh) = fit(w, h, 1920)
                m.screen.frame = Rect(0, 0, vw, vh)
                s.stream.videoSetting.width = vw
                s.stream.videoSetting.height = vh
                s.stream.videoSetting.bitRate = bitRate
                s.stream.videoSetting.frameRate = 30
                m.startRunning()
                status = if (url.contains("mode=listener")) "En attente d'un récepteur…" else "Connexion…"
                s.connect().onSuccess { status = "● En direct" }.onFailure { status = "Erreur : ${it.message}" }
            } catch (e: Exception) {
                status = "Erreur : ${e.message}"
            }
        }
        return START_NOT_STICKY
    }

    private fun fit(w: Int, h: Int, max: Int): Pair<Int, Int> {
        val scale = minOf(1.0, max.toDouble() / maxOf(w, h))
        return ((w * scale).toInt() / 2 * 2) to ((h * scale).toInt() / 2 * 2)
    }

    private fun startForegroundNow(source: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Émission Omni Live", NotificationManager.IMPORTANCE_LOW))
        }
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Omni Live émet").setContentText(if (source == SOURCE_SCREEN) "Écran partagé" else "Caméra partagée")
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) {
            val type = if (source == SOURCE_SCREEN) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            startForeground(1, n, type or (if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0))
        } else startForeground(1, n)
    }

    override fun onDestroy() {
        running = false
        status = "Arrêté"
        val s = session; val m = mixer
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { s?.close() }
            runCatching { m?.attachAudio(0, null); m?.attachVideo(0, null); m?.stopRunning(); m?.dispose() }
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SOURCE = "source"
        const val EXTRA_URL = "url"
        const val EXTRA_MIC = "mic"
        const val EXTRA_BITRATE = "bitrate"
        const val EXTRA_PROJECTION = "projection"
        const val SOURCE_BACK = "back"
        const val SOURCE_FRONT = "front"
        const val SOURCE_SCREEN = "screen"
        private const val CHANNEL = "omni_emit"

        @Volatile var running = false
        @Volatile var status = ""

        fun cameraId(ctx: Context, front: Boolean): String {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val wanted = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            return cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted }
                ?: cm.cameraIdList.firstOrNull() ?: "0"
        }
    }
}
