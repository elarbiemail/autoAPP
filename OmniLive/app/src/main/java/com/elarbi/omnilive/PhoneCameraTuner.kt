package com.elarbi.omnilive

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.view.View
import android.widget.LinearLayout
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.view.PreviewView
import kotlin.math.exp
import kotlin.math.ln

/**
 * Réglages complets de la caméra du téléphone. Seules les options que le
 * capteur annonce (CameraCharacteristics) sont affichées.
 */
@OptIn(ExperimentalCamera2Interop::class)
class PhoneCameraTuner(
    private val ctx: Context,
    private val box: LinearLayout,
    private val preview: PreviewView,
    private val onError: (String) -> Unit,
) {
    private var camera: Camera? = null

    // État des options Camera2 (null = automatique / par défaut)
    private var awb: Int? = null
    private var effect: Int? = null
    private var stab: Int? = null
    private var antibanding: Int? = null
    private var noise: Int? = null
    private var edge: Int? = null
    private var aeLock = false
    private var awbLock = false
    private var manualFocus = false
    private var focusDist = 0f
    private var manualExposure = false
    private var iso = 100
    private var expNs = 16_666_666L
    private var mirror = false

    fun attach(cam: Camera) {
        camera = cam
        awb = null; effect = null; stab = null; antibanding = null; noise = null; edge = null
        aeLock = false; awbLock = false; manualFocus = false; manualExposure = false
        build()
    }

    fun detach() {
        camera = null
        box.removeAllViews()
        box.addView(Ui.label(ctx, "Activez la bulle caméra pour voir ses réglages.", true))
    }

    private fun <T> ch(key: CameraCharacteristics.Key<T>): T? =
        camera?.let { Camera2CameraInfo.from(it.cameraInfo).getCameraCharacteristic(key) }

    private fun build() {
        val cam = camera ?: return
        box.removeAllViews()
        val info = cam.cameraInfo
        val ctrl = cam.cameraControl

        // --- Cadrage
        box.addView(Ui.subTitle(ctx, "Cadrage"))
        val zoom = info.zoomState.value
        box.addView(Ui.slider(ctx, "Zoom", 0f, 1f, zoom?.linearZoom ?: 0f, live = true,
            format = { v ->
                val z = info.zoomState.value
                if (z == null) "%.0f %%".format(v * 100)
                else "x%.1f".format(z.minZoomRatio + (z.maxZoomRatio - z.minZoomRatio) * v)
            }) { ctrl.setLinearZoom(it) })
        box.addView(Ui.switch(ctx, "Miroir de l'image", mirror) {
            mirror = it
            preview.scaleX = if (it) -1f else 1f
        })

        // --- Exposition
        box.addView(Ui.subTitle(ctx, "Exposition"))
        val es = info.exposureState
        if (es.isExposureCompensationSupported) {
            val r = es.exposureCompensationRange
            val stepEv = es.exposureCompensationStep.toFloat()
            box.addView(Ui.slider(ctx, "Compensation", r.lower.toFloat(), r.upper.toFloat(),
                es.exposureCompensationIndex.toFloat(), step = 1f,
                format = { "%+.1f EV".format(it * stepEv) }) {
                ctrl.setExposureCompensationIndex(it.toInt())
            })
        }
        if (ch(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true)
            box.addView(Ui.switch(ctx, "Verrouiller l'exposition", aeLock) { aeLock = it; apply() })

        val caps = ch(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val isoRange = ch(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val expRange = ch(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps && isoRange != null && expRange != null) {
            val manualBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            iso = iso.coerceIn(isoRange.lower, isoRange.upper)
            // Au-delà de 1/30 s la vidéo saccade : on plafonne.
            val expMax = minOf(expRange.upper, 33_333_333L)
            val expMin = expRange.lower
            expNs = expNs.coerceIn(expMin, expMax)
            manualBox.addView(Ui.slider(ctx, "ISO", isoRange.lower.toFloat(), isoRange.upper.toFloat(),
                iso.toFloat(), step = 0f, format = { "%.0f".format(it) }) { iso = it.toInt(); apply() })
            // Curseur logarithmique pour la vitesse d'obturation
            val lo = ln(expMin.toDouble()).toFloat()
            val hi = ln(expMax.toDouble()).toFloat()
            manualBox.addView(Ui.slider(ctx, "Obturation", lo, hi, ln(expNs.toDouble()).toFloat(),
                format = { "1/%.0f s".format(1e9 / exp(it.toDouble())) }) {
                expNs = exp(it.toDouble()).toLong(); apply()
            })
            manualBox.visibility = if (manualExposure) View.VISIBLE else View.GONE
            box.addView(Ui.switch(ctx, "Exposition manuelle (ISO, obturation)", manualExposure) {
                manualExposure = it
                manualBox.visibility = if (it) View.VISIBLE else View.GONE
                apply()
            })
            box.addView(manualBox)
        }

        modeDropdown("Anti-scintillement", CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES,
            mapOf(0 to "Désactivé", 1 to "50 Hz (Maroc, Europe)", 2 to "60 Hz", 3 to "Automatique"),
            antibanding) { antibanding = it }

        // --- Lumière
        if (info.hasFlashUnit()) {
            box.addView(Ui.subTitle(ctx, "Lumière"))
            box.addView(Ui.switch(ctx, "Lampe (torche)", info.torchState.value == 1) { ctrl.enableTorch(it) })
        }

        // --- Mise au point
        box.addView(Ui.subTitle(ctx, "Mise au point"))
        box.addView(Ui.button(ctx, "Refaire la mise au point au centre") {
            val p = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(.5f, .5f)
            ctrl.startFocusAndMetering(FocusMeteringAction.Builder(p).build())
        })
        val minFocus = ch(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        if (minFocus > 0f) {
            val focusSlider = Ui.slider(ctx, "Distance (∞ → proche)", 0f, minFocus, focusDist,
                format = { if (it <= 0.01f) "infini" else "%.0f cm".format(100f / it) }) {
                focusDist = it; apply()
            }
            focusSlider.visibility = if (manualFocus) View.VISIBLE else View.GONE
            box.addView(Ui.switch(ctx, "Mise au point manuelle", manualFocus) {
                manualFocus = it
                focusSlider.visibility = if (it) View.VISIBLE else View.GONE
                apply()
            })
            box.addView(focusSlider)
        }

        // --- Couleurs
        box.addView(Ui.subTitle(ctx, "Couleurs"))
        modeDropdown("Balance des blancs", CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES,
            mapOf(1 to "Automatique", 2 to "Incandescent", 3 to "Fluorescent", 4 to "Fluorescent chaud",
                5 to "Lumière du jour", 6 to "Nuageux", 7 to "Crépuscule", 8 to "Ombre"),
            awb) { awb = it }
        if (ch(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true)
            box.addView(Ui.switch(ctx, "Verrouiller la balance des blancs", awbLock) { awbLock = it; apply() })
        modeDropdown("Effet", CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS,
            mapOf(0 to "Aucun", 1 to "Noir et blanc", 2 to "Négatif", 3 to "Solarisation", 4 to "Sépia",
                5 to "Postérisation", 6 to "Tableau blanc", 7 to "Tableau noir", 8 to "Aqua"),
            effect) { effect = it }

        // --- Qualité
        box.addView(Ui.subTitle(ctx, "Qualité"))
        modeDropdown("Stabilisation", CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES,
            mapOf(0 to "Désactivée", 1 to "Activée", 2 to "Aperçu stabilisé"), stab) { stab = it }
        modeDropdown("Réduction du bruit", CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
            mapOf(0 to "Désactivée", 1 to "Rapide", 2 to "Haute qualité", 3 to "Minimale", 4 to "Zéro obturation"),
            noise) { noise = it }
        modeDropdown("Netteté des contours", CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
            mapOf(0 to "Désactivée", 1 to "Rapide", 2 to "Haute qualité", 3 to "Zéro obturation"),
            edge) { edge = it }

        box.addView(Ui.button(ctx, "Tout remettre en automatique") { attach(cam) ; apply() })
    }

    private fun modeDropdown(
        title: String, key: CameraCharacteristics.Key<IntArray>, names: Map<Int, String>,
        current: Int?, set: (Int?) -> Unit,
    ) {
        val modes = ch(key)?.filter { names.containsKey(it) } ?: return
        if (modes.size < 2) return
        val labels = listOf("Par défaut") + modes.map { names.getValue(it) }
        val sel = current?.let { modes.indexOf(it) + 1 } ?: 0
        box.addView(Ui.dropdown(ctx, title, labels, sel) { i ->
            set(if (i == 0) null else modes[i - 1]); apply()
        })
    }

    /** Recompose toutes les options Camera2 (setCaptureRequestOptions remplace l'ensemble). */
    private fun apply() {
        val cam = camera ?: return
        val o = CaptureRequestOptions.Builder()
        awb?.let { o.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, it) }
        effect?.let { o.setCaptureRequestOption(CaptureRequest.CONTROL_EFFECT_MODE, it) }
        stab?.let { o.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, it) }
        antibanding?.let { o.setCaptureRequestOption(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, it) }
        noise?.let { o.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, it) }
        edge?.let { o.setCaptureRequestOption(CaptureRequest.EDGE_MODE, it) }
        if (aeLock) o.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
        if (awbLock) o.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
        if (manualExposure) {
            o.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            o.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
            o.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
            o.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(expNs, 33_333_333L))
        }
        if (manualFocus) {
            o.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            o.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, focusDist)
        }
        try {
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(o.build())
        } catch (e: Exception) {
            onError("Réglage refusé par la caméra : ${e.message}")
        }
    }
}
