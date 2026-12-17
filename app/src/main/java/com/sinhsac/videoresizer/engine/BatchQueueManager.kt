package com.sinhsac.videoresizer.engine

import android.net.Uri
import com.sinhsac.videoresizer.model.AspectRatioPreset
import com.sinhsac.videoresizer.model.QueueStatus
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.model.VideoQueueItem
import com.sinhsac.videoresizer.util.CodecCapabilitiesUtil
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

    private val _items = MutableStateFlow<List<VideoQueueItem>>(emptyList())
    val items: StateFlow<List<VideoQueueItem>> = _items.asStateFlow()

    private val _selectedPreset = MutableStateFlow(AspectRatioPreset.RATIO_16_9)
    val selectedPreset: StateFlow<AspectRatioPreset> = _selectedPreset.asStateFlow()

    private val _selectedMode = MutableStateFlow(ResizeMode.STRETCH)
    val selectedMode: StateFlow<ResizeMode> = _selectedMode.asStateFlow()

    private val _skipDuplicates = MutableStateFlow(true)
    val skipDuplicates: StateFlow<Boolean> = _skipDuplicates.asStateFlow()

    private val _progress = MutableStateFlow(BatchProgress())
    val progress: StateFlow<BatchProgress> = _progress.asStateFlow()

    fun setPreset(preset: AspectRatioPreset) {
        if (_progress.value.isRunning) return
        _selectedPreset.value = preset
        recalculateAllTargets()
    }

    fun setResizeMode(mode: ResizeMode) {
        if (_progress.value.isRunning) return
        _selectedMode.value = mode
        recalculateAllTargets()
    }

    fun setSkipDuplicates(enabled: Boolean) {
        if (_progress.value.isRunning) return
        _skipDuplicates.value = enabled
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

    fun clearFinished() {
        if (_progress.value.isRunning) return
        _items.update { list ->
            list.filter {
                it.status == QueueStatus.PENDING ||
                    it.status == QueueStatus.FAILED ||
                    it.status == QueueStatus.CANCELLED
            }
        }
    }

    fun resetRetryableToPending() {
        val preset = _selectedPreset.value
        val mode = _selectedMode.value
        _items.update { list ->
            list.map { item ->
                if (item.status == QueueStatus.FAILED || item.status == QueueStatus.CANCELLED) {
                    val target = CodecCapabilitiesUtil.calculateSafeTargetSize(
                        item.sourceWidth,
                        item.sourceHeight,
                        preset,
                        mode
                    )
                    item.copy(
                        targetWidth = target.width,
                        targetHeight = target.height,
                        status = QueueStatus.PENDING,
                        progressPercent = 0,
                        statusMessage = null
                    )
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
        val preset = _selectedPreset.value
        val mode = _selectedMode.value
        _items.update { list ->
            list.map { item ->
                if (item.status == QueueStatus.PENDING ||
                    item.status == QueueStatus.FAILED ||
                    item.status == QueueStatus.CANCELLED ||
                    item.status == QueueStatus.SKIPPED
                ) {
                    val target = CodecCapabilitiesUtil.calculateSafeTargetSize(
                        item.sourceWidth,
                        item.sourceHeight,
                        preset,
                        mode
                    )
                    item.copy(
                        targetWidth = target.width,
                        targetHeight = target.height,
                        status = QueueStatus.PENDING,
                        progressPercent = 0,
                        statusMessage = null
                    )
                } else {
                    item
                }
            }
        }
    }
}
