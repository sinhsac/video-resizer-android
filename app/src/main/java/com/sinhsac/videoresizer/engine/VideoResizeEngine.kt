package com.sinhsac.videoresizer.engine

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.util.DimensionCalculator
import com.sinhsac.videoresizer.util.VideoSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ResizeResult(
    val outputFile: File,
    val finalWidth: Int,
    val finalHeight: Int,
    val actualOutputBytes: Long
)

class VideoResizeEngine(private val context: Context) {

    companion object {
        private const val TAG = "VideoResizeEngine"
        private const val PROGRESS_POLL_MS = 250L
    }

    /**
     * Resizes a single video to [targetWidth] x [targetHeight] using [resizeMode],
     * writing to [outputFile]. Automatically retries at safer hardware resolutions
     * if the device codec rejects the highest resolution, avoiding crashes.
     */
    suspend fun resizeVideo(
        sourceUri: Uri,
        outputFile: File,
        targetWidth: Int,
        targetHeight: Int,
        resizeMode: ResizeMode,
        targetVideoBitrateBps: Int = 0,
        onProgress: (Int) -> Unit
    ): ResizeResult {
        val attempts = buildAttemptSizes(VideoSize(targetWidth, targetHeight))
        var lastError: Throwable? = null

        for ((index, size) in attempts.withIndex()) {
            try {
                if (outputFile.exists()) {
                    outputFile.delete()
                }
                outputFile.parentFile?.mkdirs()

                // Only request explicit bitrate on first attempt; on fallback let codec pick freely
                val requestedBitrate = if (index == 0 && targetVideoBitrateBps > 0) {
                    targetVideoBitrateBps
                } else {
                    0
                }

                runSingleTransform(
                    sourceUri = sourceUri,
                    outputPath = outputFile.absolutePath,
                    width = size.width,
                    height = size.height,
                    resizeMode = resizeMode,
                    requestedBitrateBps = requestedBitrate,
                    onProgress = onProgress
                )

                val actualBytes = outputFile.length()
                if (!outputFile.exists() || actualBytes <= 0L) {
                    throw IllegalStateException("File đầu ra rỗng sau khi xử lý")
                }

                return ResizeResult(
                    outputFile = outputFile,
                    finalWidth = size.width,
                    finalHeight = size.height,
                    actualOutputBytes = actualBytes
                )
            } catch (ce: CancellationException) {
                if (outputFile.exists()) outputFile.delete()
                throw ce
            } catch (t: Throwable) {
                lastError = t
                Log.w(
                    TAG,
                    "Transform attempt ${index + 1}/${attempts.size} (${size.width}x${size.height}) failed: ${t.message}",
                    t
                )
                if (outputFile.exists()) outputFile.delete()
            }
        }

        throw lastError ?: IllegalStateException("Không thể resize video")
    }

    private fun buildAttemptSizes(primary: VideoSize): List<VideoSize> {
        val list = mutableListOf(primary)
        val longEdge = maxOf(primary.width, primary.height)
        if (longEdge > 1920) {
            list.add(DimensionCalculator.scaleDownToMaxEdge(primary, 1920, 2))
        }
        if (longEdge > 1280) {
            list.add(DimensionCalculator.scaleDownToMaxEdge(primary, 1280, 2))
        }
        return list.distinct()
    }

    @OptIn(UnstableApi::class)
    private suspend fun runSingleTransform(
        sourceUri: Uri,
        outputPath: String,
        width: Int,
        height: Int,
        resizeMode: ResizeMode,
        requestedBitrateBps: Int,
        onProgress: (Int) -> Unit
    ) = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val mainHandler = Handler(Looper.getMainLooper())
            val finished = AtomicBoolean(false)
            val progressHolder = ProgressHolder()
            var transformer: Transformer? = null
            var pollRunnable: Runnable? = null

            fun stopPolling() {
                pollRunnable?.let { mainHandler.removeCallbacks(it) }
                pollRunnable = null
            }

            try {
                val layout = when (resizeMode) {
                    ResizeMode.STRETCH -> Presentation.LAYOUT_STRETCH_TO_FIT
                    ResizeMode.FIT -> Presentation.LAYOUT_SCALE_TO_FIT
                    ResizeMode.CROP -> Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                }

                val presentation = Presentation.createForWidthAndHeight(width, height, layout)
                val effects = Effects(
                    /* audioProcessors = */ emptyList(),
                    /* videoEffects = */ listOf(presentation)
                )

                val editedMediaItem = EditedMediaItem.Builder(MediaItem.fromUri(sourceUri))
                    .setEffects(effects)
                    .build()

                val encoderFactoryBuilder = DefaultEncoderFactory.Builder(context)
                    .setEnableFallback(true)

                if (requestedBitrateBps > 0) {
                    val videoSettings = VideoEncoderSettings.Builder()
                        .setBitrate(requestedBitrateBps)
                        .build()
                    encoderFactoryBuilder.setRequestedVideoEncoderSettings(videoSettings)
                }

                val encoderFactory = encoderFactoryBuilder.build()

                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (finished.compareAndSet(false, true)) {
                            stopPolling()
                            try {
                                onProgress(100)
                            } catch (_: Throwable) {
                            }
                            if (continuation.isActive) {
                                continuation.resume(Unit)
                            }
                        }
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        if (finished.compareAndSet(false, true)) {
                            stopPolling()
                            if (continuation.isActive) {
                                continuation.resumeWithException(exportException)
                            }
                        }
                    }
                }

                val builtTransformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setEncoderFactory(encoderFactory)
                    .addListener(listener)
                    .build()

                transformer = builtTransformer

                val poller = object : Runnable {
                    override fun run() {
                        if (finished.get()) return
                        try {
                            val state = builtTransformer.getProgress(progressHolder)
                            if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                                val pct = progressHolder.progress.coerceIn(0, 99)
                                onProgress(pct)
                            }
                        } catch (_: Throwable) {
                        }
                        if (!finished.get()) {
                            mainHandler.postDelayed(this, PROGRESS_POLL_MS)
                        }
                    }
                }
                pollRunnable = poller

                continuation.invokeOnCancellation {
                    if (finished.compareAndSet(false, true)) {
                        mainHandler.post {
                            stopPolling()
                            try {
                                transformer?.cancel()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }

                builtTransformer.start(editedMediaItem, outputPath)
                mainHandler.postDelayed(poller, PROGRESS_POLL_MS)
            } catch (t: Throwable) {
                if (finished.compareAndSet(false, true)) {
                    stopPolling()
                    try {
                        transformer?.cancel()
                    } catch (_: Throwable) {
                    }
                    if (continuation.isActive) {
                        continuation.resumeWithException(t)
                    }
                }
            }
        }
    }
}
