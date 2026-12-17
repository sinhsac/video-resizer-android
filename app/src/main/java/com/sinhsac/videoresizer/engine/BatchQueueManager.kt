package com.sinhsac.videoresizer.engine

import android.content.Context
import android.net.Uri
import com.sinhsac.videoresizer.model.AspectRatioPreset
import com.sinhsac.videoresizer.model.QueueStatus
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.model.TargetSpec
import com.sinhsac.videoresizer.model.VideoQueueItem
import com.sinhsac.videoresizer.util.AppPreferences
import com.sinhsac.videoresizer.util.CodecCapabilitiesUtil
import com.sinhsac.videoresizer.util.FileSizeEstimator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class BatchProgress(
    val isRunning: Boolean = false,
    val totalCount: Int = 0,
    val completedCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0,
    val currentFileName: String = "",
    val currentPercent: Int = 0
)

/**
 * Process-wide reactive queue & configuration state shared safely between
 * MainActivity and VideoResizeService across configuration changes and background runs.
 */
object BatchQueueManager {

    @Volatile
    private var initialized = false

    private val _items = MutableStateFlow<List<VideoQueueItem>>(emptyList())
    val items: StateFlow<List<VideoQueueItem>> = _items.asStateFlow()

    private val _targetSpec = MutableStateFlow<TargetSpec>(TargetSpec.Preset(AspectRatioPreset.RATIO_16_9))
    val targetSpec: StateFlow<TargetSpec> = _targetSpec.asStateFlow()

    private val _selectedMode = MutableStateFlow(ResizeMode.STRETCH)
    val selectedMode: StateFlow<ResizeMode> = _selectedMode.asStateFlow()

    private val _skipDuplicates = MutableStateFlow(true)
    val skipDuplicates: StateFlow<Boolean> = _skipDuplicates.asStateFlow()

    private val _outputFolderUri = MutableStateFlow<String?>(null)
    val outputFolderUri: StateFlow<String?> = _outputFolderUri.asStateFlow()

    private val _outputFolderLabel = MutableStateFlow<String?>(null)
    val outputFolderLabel: StateFlow<String?> = _outputFolderLabel.asStateFlow()

    private val _progress = MutableStateFlow(BatchProgress())
    val progress: StateFlow<BatchProgress> = _progress.asStateFlow()

    fun initFromPreferences(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            _targetSpec.value = AppPreferences.getTargetSpec(context)
            _selectedMode.value = AppPreferences.getResizeMode(context)
            _skipDuplicates.value = AppPreferences.getSkipDuplicates(context)
            _outputFolderUri.value = AppPreferences.getOutputFolderUri(context)
            _outputFolderLabel.value = AppPreferences.getOutputFolderLabel(context)
            initialized = true
        }
    }

    fun setTargetSpec(context: Context, spec: TargetSpec) {
        if (_progress.value.isRunning) return
        _targetSpec.value = spec
        AppPreferences.saveTargetSpec(context, spec)
        recalculateAllTargets()
    }

    fun setResizeMode(context: Context, mode: ResizeMode) {
        if (_progress.value.isRunning) return
        _selectedMode.value = mode
        AppPreferences.saveResizeMode(context, mode)
        recalculateAllTargets()
    }

    fun setSkipDuplicates(context: Context, enabled: Boolean) {
        if (_progress.value.isRunning) return
        _skipDuplicates.value = enabled
        AppPreferences.saveSkipDuplicates(context, enabled)
    }

    fun setOutputFolder(context: Context, treeUri: String?, label: String?) {
        if (_progress.value.isRunning) return
        _outputFolderUri.value = treeUri
        _outputFolderLabel.value = label
        AppPreferences.saveOutputFolder(context, treeUri, label)
    }

    fun addItems(newItems: List<VideoQueueItem>): Int {
        if (newItems.isEmpty()) return 0
        var addedCount = 0
        _items.update { current ->
            val existingUris = current.mapTo(HashSet<Uri>()) { it.sourceUri }
            val filtered = newItems.filter { item ->
                existingUris.add(item.sourceUri)
            }
            addedCount = filtered.size
            current + filtered
        }
        return addedCount
    }

    fun removeItem(itemId: String) {
        if (_progress.value.isRunning) return
        _items.update { list -> list.filterNot { it.id == itemId } }
    }

    fun clearAll() {
        if (_progress.value.isRunning) return
        _items.value = emptyList()
        _progress.value = BatchProgress()
    }

    fun resetRetryableToPending() {
        val spec = _targetSpec.value
        val mode = _selectedMode.value
        _items.update { list ->
            list.map { item ->
                if (item.status == QueueStatus.FAILED || item.status == QueueStatus.CANCELLED) {
                    recomputeItemEstimate(item, spec, mode)
                } else {
                    item
                }
            }
        }
    }

    fun updateItem(itemId: String, transform: (VideoQueueItem) -> VideoQueueItem) {
        _items.update { list ->
            list.map { item -> if (item.id == itemId) transform(item) else item }
        }
    }

    fun updateProgress(transform: (BatchProgress) -> BatchProgress) {
        _progress.update(transform)
    }

    fun pendingOrRetryableCount(): Int {
        return _items.value.count {
            it.status == QueueStatus.PENDING ||
                it.status == QueueStatus.FAILED ||
                it.status == QueueStatus.CANCELLED
        }
    }

    private fun recalculateAllTargets() {
        val spec = _targetSpec.value
        val mode = _selectedMode.value
        _items.update { list ->
            list.map { item ->
                if (item.status == QueueStatus.PENDING ||
                    item.status == QueueStatus.FAILED ||
                    item.status == QueueStatus.CANCELLED ||
                    item.status == QueueStatus.SKIPPED
                ) {
                    recomputeItemEstimate(item, spec, mode)
                } else {
                    item
                }
            }
        }
    }

    private fun recomputeItemEstimate(
        item: VideoQueueItem,
        spec: TargetSpec,
        mode: ResizeMode
    ): VideoQueueItem {
        val target = CodecCapabilitiesUtil.calculateSafeTargetSize(
            displayWidth = item.sourceWidth,
            displayHeight = item.sourceHeight,
            targetSpec = spec,
            mode = mode
        )
        val estimate = FileSizeEstimator.estimate(
            sourceSizeBytes = item.sizeBytes,
            sourceBitrateBps = item.sourceBitrateBps,
            durationMs = item.durationMs,
            sourceWidth = item.sourceWidth,
            sourceHeight = item.sourceHeight,
            targetWidth = target.width,
            targetHeight = target.height
        )
        return item.copy(
            targetWidth = target.width,
            targetHeight = target.height,
            targetVideoBitrateBps = estimate.targetVideoBitrateBps,
            estimatedOutputBytes = estimate.estimatedBytes,
            actualOutputBytes = null,
            status = QueueStatus.PENDING,
            progressPercent = 0,
            statusMessage = null
        )
    }
}
