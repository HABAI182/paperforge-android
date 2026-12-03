package cn.paperforge.app.ui

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.ImageAnalysis

/**
 * The exposure time and autofocus state of the last preview frames, for [cn.paperforge.app.model.LiveFrameGate].
 * The camera session reports them per frame; nothing is requested or changed, so the preview's timing is untouched.
 */
internal class LiveFrameResults {
    class Frame(val exposureMs: Float?, val focusing: Boolean)

    private val times = LongArray(SIZE)
    private val exposures = FloatArray(SIZE) { Float.NaN }
    private val scanning = BooleanArray(SIZE)
    private var next = 0
    private var count = 0

    @Synchronized
    fun record(timestampNs: Long, exposureNs: Long?, afState: Int?) {
        times[next] = timestampNs
        exposures[next] = exposureNs?.let { it / 1_000_000f } ?: Float.NaN
        scanning[next] =
            afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN ||
                afState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN
        next = (next + 1) % SIZE
        if (count < SIZE) count++
    }

    /** The frame with this sensor time, or else the latest reported. */
    @Synchronized
    fun at(timestampNs: Long): Frame? {
        if (count == 0) return null
        var pick = (next - 1 + SIZE) % SIZE
        for (k in 0 until count) if (times[k] == timestampNs) pick = k
        return Frame(exposures[pick].takeIf { it.isFinite() && it > 0f }, scanning[pick])
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun attach(builder: ImageAnalysis.Builder): ImageAnalysis.Builder {
        Camera2Interop.Extender(builder)
            .setSessionCaptureCallback(
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult,
                    ) {
                        val time = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
                        record(time, result.get(CaptureResult.SENSOR_EXPOSURE_TIME), result.get(CaptureResult.CONTROL_AF_STATE))
                    }
                }
            )
        return builder
    }

    private companion object {
        const val SIZE = 16
    }
}
