package com.sinhsac.videoresizer.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.sinhsac.videoresizer.R
import com.sinhsac.videoresizer.VideoResizerApp
import com.sinhsac.videoresizer.data.AppDatabase
import com.sinhsac.videoresizer.data.ProcessedVideoEntity
import com.sinhsac.videoresizer.engine.BatchProgress
import com.sinhsac.videoresizer.engine.BatchQueueManager
import com.sinhsac.videoresizer.engine.VideoResizeEngine
import com.sinhsac.videoresizer.model.QueueStatus
import com.sinhsac.videoresizer.ui.MainActivity
import com.sinhsac.videoresizer.util.CodecCapabilitiesUtil
import com.sinhsac.videoresizer.util.FileHashUtil
import com.sinhsac.videoresizer.util.FileSizeEstimator
import com.sinhsac.videoresizer.util.FormatUtil
import com.sinhsac.videoresizer.util.OutputStorageUtil
import com.sinhsac.videoresizer.util.VideoMetadataUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class VideoResizeService : LifecycleService() {

    companion object {
        private const val TAG = "VideoResizeService"
        const val ACTION_START = "com.sinhsac.videoresizer.action.START"
        const val ACTION_CANCEL = "com.sinhsac.videoresizer.action.CANCEL"

        private const val NOTIFICATION_ID_PROGRESS = 1001
        private const val NOTIFICATION_ID_DONE = 1002

        fun startBatch(context: Context) {
            val intent = Intent(context, VideoResizeService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancelBatch(context: Context) {
            val intent = Intent(context, VideoResizeService::class.java).apply {
                action = ACTION_CANCEL
            }
            try {
                context.startService(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed sending cancel intent", t)
            }
        }
    }

    private var batchJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val resizeEngine by lazy { VideoResizeEngine(applicationContext) }
    private val dao by lazy { AppDatabase.getInstance(applicationContext).processedVideoDao() }

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled error in VideoResizeService", throwable)
        BatchQueueManager.updateProgress { it.copy(isRunning = false) }
        releaseWakeLock()
        stopForegroundSafely()
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        BatchQueueManager.initFromPreferences(applicationContext)
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelCurrentBatch()
            }
            ACTION_START, null -> {
                startForegroundSafely(buildProgressNotification("Đang chuẩn bị...", 0, 0, 0))
                if (batchJob?.isActive != true) {
                    launchBatchProcessing()
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15 (API 35) safety: if dataSync foreground service ever reaches OS timeout,
     * stop gracefully instead of throwing RemoteServiceException.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout reached; stopping gracefully")
        cancelCurrentBatch()
    }

    override fun onDestroy() {
        batchJob?.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun cancelCurrentBatch() {
        batchJob?.cancel()
        batchJob = null

        val items = BatchQueueManager.items.value
        items.forEach { item ->
            if (item.status == QueueStatus.HASHING || item.status == QueueStatus.PROCESSING) {
                BatchQueueManager.updateItem(item.id) {
                    it.copy(
                        status = QueueStatus.CANCELLED,
                        statusMessage = "Đã hủy bởi người dùng"
                    )
                }
            }
        }

        BatchQueueManager.updateProgress { it.copy(isRunning = false) }
        releaseWakeLock()
        stopForegroundSafely()
        stopSelf()
    }

    private fun launchBatchProcessing() {
        BatchQueueManager.resetRetryableToPending()

        val targetSpec = BatchQueueManager.targetSpec.value
        val mode = BatchQueueManager.selectedMode.value
        val skipDuplicates = BatchQueueManager.skipDuplicates.value
        val customOutputUri = BatchQueueManager.outputFolderUri.value
        val customOutputLabel = BatchQueueManager.outputFolderLabel.value

        val workItems = BatchQueueManager.items.value.filter { it.status == QueueStatus.PENDING }
        if (workItems.isEmpty()) {
            stopForegroundSafely()
            stopSelf()
            return
        }

        acquireWakeLock()

        BatchQueueManager.updateProgress {
            BatchProgress(
                isRunning = true,
                totalCount = workItems.size,
                completedCount = 0,
                skippedCount = 0,
                failedCount = 0,
                currentFileName = workItems.first().fileName,
                currentPercent = 0
            )
        }

        batchJob = lifecycleScope.launch(Dispatchers.IO + exceptionHandler) {
            var completed = 0
            var skipped = 0
            var failed = 0
            val total = workItems.size

            try {
                for ((index, item) in workItems.withIndex()) {
                    val stepNumber = index + 1
                    var tempFile: File? = null

                    try {
                        // Step 1: Stream-compute SHA-256 hash
                        BatchQueueManager.updateItem(item.id) {
                            it.copy(
                                status = QueueStatus.HASHING,
                                progressPercent = 0,
                                statusMessage = "Đang tính mã SHA-256..."
                            )
                        }
                        BatchQueueManager.updateProgress {
                            it.copy(currentFileName = item.fileName, currentPercent = 0)
                        }
                        notifyProgress(
                            title = "Đang kiểm tra Hash ($stepNumber/$total)",
                            text = item.fileName,
                            percent = 0,
                            indeterminate = true
                        )

                        val hash = FileHashUtil.sha256(applicationContext, item.sourceUri)
                        BatchQueueManager.updateItem(item.id) {
                            it.copy(sourceHash = hash)
                        }

                        // Step 2: Check Room database to avoid re-processing identical file + config
                        if (skipDuplicates) {
                            val existing = dao.findProcessed(hash, targetSpec.storageId, mode.id)
                            if (existing != null) {
                                val outputStillExists = VideoMetadataUtil.uriExists(
                                    applicationContext,
                                    existing.outputUri
                                )
                                if (outputStillExists) {
                                    skipped++
                                    val existingSize = if (existing.outputSizeBytes > 0L) {
                                        existing.outputSizeBytes
                                    } else {
                                        VideoMetadataUtil.getUriFileSize(
                                            applicationContext,
                                            existing.outputUri
                                        )
                                    }
                                    BatchQueueManager.updateItem(item.id) {
                                        it.copy(
                                            targetWidth = existing.targetWidth,
                                            targetHeight = existing.targetHeight,
                                            actualOutputBytes = existingSize.takeIf { s -> s > 0L },
                                            status = QueueStatus.SKIPPED,
                                            progressPercent = 100,
                                            outputUri = existing.outputUri,
                                            outputFileName = existing.outputFileName,
                                            statusMessage = "Đã xử lý trước đó (Hash: ${FormatUtil.shortHash(hash)}) — Bỏ qua"
                                        )
                                    }
                                    BatchQueueManager.updateProgress {
                                        it.copy(skippedCount = skipped)
                                    }
                                    continue
                                }
                            }
                        }

                        // Step 3: Validate disk space
                        if (!OutputStorageUtil.hasEnoughFreeSpace(applicationContext, item.sizeBytes)) {
                            throw IllegalStateException("Bộ nhớ máy không đủ dung lượng trống để xuất video")
                        }

                        // Step 4: Compute safe target resolution & estimate
                        val safeTarget = CodecCapabilitiesUtil.calculateSafeTargetSize(
                            displayWidth = item.sourceWidth,
                            displayHeight = item.sourceHeight,
                            targetSpec = targetSpec,
                            mode = mode
                        )
                        val estimate = FileSizeEstimator.estimate(
                            sourceSizeBytes = item.sizeBytes,
                            sourceBitrateBps = item.sourceBitrateBps,
                            durationMs = item.durationMs,
                            sourceWidth = item.sourceWidth,
                            sourceHeight = item.sourceHeight,
                            targetWidth = safeTarget.width,
                            targetHeight = safeTarget.height
                        )

                        BatchQueueManager.updateItem(item.id) {
                            it.copy(
                                targetWidth = safeTarget.width,
                                targetHeight = safeTarget.height,
                                targetVideoBitrateBps = estimate.targetVideoBitrateBps,
                                estimatedOutputBytes = estimate.estimatedBytes,
                                status = QueueStatus.PROCESSING,
                                progressPercent = 0,
                                statusMessage = "Đang resize ${safeTarget.width}×${safeTarget.height}..."
                            )
                        }

                        tempFile = File(
                            OutputStorageUtil.getTempDir(applicationContext),
                            "tmp_${System.currentTimeMillis()}_${index}.mp4"
                        )

                        var lastNotifiedPct = -1
                        val resizeResult = resizeEngine.resizeVideo(
                            sourceUri = item.sourceUri,
                            outputFile = tempFile,
                            targetWidth = safeTarget.width,
                            targetHeight = safeTarget.height,
                            resizeMode = mode,
                            targetVideoBitrateBps = estimate.targetVideoBitrateBps,
                            onProgress = { pct ->
                                BatchQueueManager.updateItem(item.id) {
                                    it.copy(
                                        progressPercent = pct,
                                        statusMessage = "Đang resize ${safeTarget.width}×${safeTarget.height} ($pct%)"
                                    )
                                }
                                BatchQueueManager.updateProgress {
                                    it.copy(currentPercent = pct)
                                }
                                if (pct != lastNotifiedPct && (pct == 0 || pct == 100 || pct - lastNotifiedPct >= 3)) {
                                    lastNotifiedPct = pct
                                    notifyProgress(
                                        title = "Đang resize ($stepNumber/$total) - $pct%",
                                        text = item.fileName,
                                        percent = pct,
                                        indeterminate = false
                                    )
                                }
                            }
                        )

                        // Step 5: Export to custom output folder (if configured) or default Gallery
                        val desiredName = FormatUtil.buildOutputFileName(
                            sourceName = item.fileName,
                            targetStorageId = targetSpec.storageId,
                            modeId = mode.id
                        )
                        val saved = OutputStorageUtil.saveVideo(
                            context = applicationContext,
                            tempFile = resizeResult.outputFile,
                            desiredFileName = desiredName,
                            customOutputTreeUri = customOutputUri,
                            customFolderLabel = customOutputLabel
                        )

                        // Step 6: Persist SHA-256 + metadata + exact output size to Room DB
                        dao.upsert(
                            ProcessedVideoEntity(
                                sourceHash = hash,
                                sourceFileName = item.fileName,
                                sourceSizeBytes = item.sizeBytes,
                                sourceWidth = item.sourceWidth,
                                sourceHeight = item.sourceHeight,
                                targetAspectRatioId = targetSpec.storageId,
                                resizeMode = mode.id,
                                targetWidth = resizeResult.finalWidth,
                                targetHeight = resizeResult.finalHeight,
                                outputFileName = saved.displayName,
                                outputUri = saved.uriString,
                                outputSizeBytes = resizeResult.actualOutputBytes,
                                durationMs = item.durationMs,
                                processedAt = System.currentTimeMillis()
                            )
                        )

                        completed++
                        val savedNote = if (saved.usedFallback) {
                            "Đã lưu dự phòng: ${saved.locationLabel}/${saved.displayName}"
                        } else {
                            "Đã lưu: ${saved.locationLabel}/${saved.displayName}"
                        }
                        BatchQueueManager.updateItem(item.id) {
                            it.copy(
                                targetWidth = resizeResult.finalWidth,
                                targetHeight = resizeResult.finalHeight,
                                actualOutputBytes = resizeResult.actualOutputBytes,
                                status = QueueStatus.DONE,
                                progressPercent = 100,
                                outputUri = saved.uriString,
                                outputFileName = saved.displayName,
                                statusMessage = savedNote
                            )
                        }
                        BatchQueueManager.updateProgress {
                            it.copy(completedCount = completed)
                        }
                    } catch (ce: CancellationException) {
                        BatchQueueManager.updateItem(item.id) {
                            it.copy(
                                status = QueueStatus.CANCELLED,
                                statusMessage = "Đã hủy"
                            )
                        }
                        throw ce
                    } catch (t: Throwable) {
                        failed++
                        Log.e(TAG, "Failed resizing ${item.fileName}", t)
                        val friendlyMsg = mapFriendlyError(t)
                        BatchQueueManager.updateItem(item.id) {
                            it.copy(
                                status = QueueStatus.FAILED,
                                statusMessage = "Lỗi: $friendlyMsg"
                            )
                        }
                        BatchQueueManager.updateProgress {
                            it.copy(failedCount = failed)
                        }
                    } finally {
                        try {
                            tempFile?.delete()
                        } catch (_: Throwable) {
                        }
                    }
                }

                notifyFinished(completed, skipped, failed)
            } finally {
                withContext(Dispatchers.Main.immediate) {
                    BatchQueueManager.updateProgress { it.copy(isRunning = false) }
                    releaseWakeLock()
                    stopForegroundSafely()
                    stopSelf()
                }
            }
        }
    }

    private fun mapFriendlyError(t: Throwable): String {
        val raw = t.message?.trim().orEmpty()
        return when {
            raw.contains("ENOSPC", ignoreCase = true) || raw.contains("space", ignoreCase = true) ->
                "Không đủ dung lượng bộ nhớ trống"
            raw.contains("Permission", ignoreCase = true) || raw.contains("Security", ignoreCase = true) ->
                "Không có quyền truy cập file video này"
            raw.isNotBlank() -> raw.take(120)
            else -> t.javaClass.simpleName
        }
    }

    private fun startForegroundSafely(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID_PROGRESS,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID_PROGRESS, notification)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed", t)
        }
    }

    private fun stopForegroundSafely() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
    }

    private fun notifyProgress(title: String, text: String, percent: Int, indeterminate: Boolean) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val n = buildProgressNotification(
                title = title,
                percent = percent,
                max = 100,
                indeterminateFlag = if (indeterminate) 1 else 0,
                subtitle = text
            )
            nm.notify(NOTIFICATION_ID_PROGRESS, n)
        } catch (_: Throwable) {
        }
    }

    private fun buildProgressNotification(
        title: String,
        percent: Int,
        max: Int,
        indeterminateFlag: Int,
        subtitle: String = ""
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VideoResizeService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, VideoResizerApp.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .setProgress(max, percent, indeterminateFlag == 1)
            .addAction(0, "Dừng", cancelIntent)
            .build()
    }

    private fun notifyFinished(completed: Int, skipped: Int, failed: Int) {
        try {
            val openIntent = PendingIntent.getActivity(
                this,
                2,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val summary = "Thành công: $completed • Bỏ qua (Hash): $skipped • Lỗi: $failed"
            val notification = NotificationCompat.Builder(this, VideoResizerApp.CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Resize video hoàn tất")
                .setContentText(summary)
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .build()

            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID_DONE, notification)
        } catch (_: Throwable) {
        }
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VideoResizer::BatchResize").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L) // Max 1 hour safety cap
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to acquire WakeLock", t)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        } finally {
            wakeLock = null
        }
    }
}
