package app.medley.android

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import app.medley.engine.Face
import app.medley.engine.Label
import app.medley.engine.NRect
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/** Google's bundled on-device models: they work offline from the first launch. */
class MlKitVision(private val context: Context) {
    private val ready by lazy { runCatching { MlKitContext.initializeIfNeeded(context) }.onFailure { Log.w("Medley", "ML Kit unavailable", it) }.isSuccess }

    // Created on first use, not at app start.
    private val faceDetector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.07f).build())
    }
    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.55f).build()) }

    suspend fun faces(b: Bitmap): List<Face> = run("faces") {
        faceDetector.process(InputImage.fromBitmap(b, 0)).await().map {
            val r = it.boundingBox
            Face(NRect(r.left.toFloat() / b.width, r.top.toFloat() / b.height, r.right.toFloat() / b.width, r.bottom.toFloat() / b.height).clamped(),
                it.smilingProbability, listOfNotNull(it.leftEyeOpenProbability, it.rightEyeOpenProbability).minOrNull())
        }
    }

    suspend fun labels(b: Bitmap): List<Label> = run("labels") {
        labeler.process(InputImage.fromBitmap(b, 0)).await().map { Label(it.text, it.confidence) }
    }

    /** Without these models the app still works from pixel measurements alone. */
    private suspend fun <T> run(what: String, block: suspend () -> List<T>): List<T> = if (!ready) emptyList() else
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Medley", "No $what: ${e.message}"); emptyList() }
}
