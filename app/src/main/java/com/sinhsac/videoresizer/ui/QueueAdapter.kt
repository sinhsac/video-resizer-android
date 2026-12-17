package com.sinhsac.videoresizer.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sinhsac.videoresizer.R
import com.sinhsac.videoresizer.databinding.ItemVideoQueueBinding
import com.sinhsac.videoresizer.model.QueueStatus
import com.sinhsac.videoresizer.model.VideoQueueItem
import com.sinhsac.videoresizer.util.FormatUtil

class QueueAdapter(
    private val onRemoveClick: (VideoQueueItem) -> Unit,
    private val onPlayClick: (String) -> Unit
) : ListAdapter<VideoQueueItem, QueueAdapter.QueueViewHolder>(DiffCallback) {

    var isBatchRunning: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QueueViewHolder {
        val binding = ItemVideoQueueBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return QueueViewHolder(binding)
    }

    override fun onBindViewHolder(holder: QueueViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class QueueViewHolder(
        private val binding: ItemVideoQueueBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: VideoQueueItem) {
            val ctx = binding.root.context
            binding.tvFileName.text = item.fileName
            binding.tvResolutionInfo.text =
                "${item.sourceWidth}×${item.sourceHeight}  →  ${item.targetWidth}×${item.targetHeight} px"

            val srcSizeStr = FormatUtil.formatFileSize(item.sizeBytes)
            val sizeSummary = when {
                item.actualOutputBytes != null && item.actualOutputBytes > 0L ->
                    "$srcSizeStr → ${FormatUtil.formatFileSize(item.actualOutputBytes)}"
                item.estimatedOutputBytes > 0L ->
                    "$srcSizeStr → ~${FormatUtil.formatFileSize(item.estimatedOutputBytes)}"
                else -> srcSizeStr
            }

            val metaParts = buildList {
                add(sizeSummary)
                if (item.durationMs > 0L) add(FormatUtil.formatDuration(item.durationMs))
                if (!item.sourceHash.isNullOrBlank()) {
                    add("SHA-256: ${FormatUtil.shortHash(item.sourceHash)}")
                }
            }
            binding.tvMetaInfo.text = metaParts.joinToString(" • ")

            when (item.status) {
                QueueStatus.PENDING -> {
                    binding.tvStatus.text = item.statusMessage ?: "Chờ xử lý"
                    binding.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_pending))
                    binding.progressItem.visibility = View.GONE
                }
                QueueStatus.HASHING -> {
                    binding.tvStatus.text = item.statusMessage ?: "Đang tính SHA-256..."
                    binding.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_processing))
                    binding.progressItem.visibility = View.VISIBLE
                    binding.progressItem.isIndeterminate = true
                }
                QueueStatus.PROCESSING -> {
                    binding.tvStatus.text = item.statusMessage ?: "Đang resize (${item.progressPercent}%)..."
                    binding.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_processing))
                    binding.progressItem.visibility = View.VISIBLE
                    binding.progressItem.isIndeterminate = false
                    binding.progressItem.progress = item.progressPercent
                }
                QueueStatus.DONE -> {
                    binding.tvStatus.text = item.statusMessage ?: "Hoàn tất"
                    binding.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_done))
                    binding.progressItem.visibility = View.GONE
                }
                QueueStatus.SKIPPED -> {
                    binding.tvStatus.text = item.statusMessage ?: "Đã xử lý trước đó — Bỏ qua"
                    binding.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_skipped))
                    binding.progressItem.visibility = View.GONE
                }
                QueueStatus.FAILED -> {
                    binding.tvStatus.text = item.statusMessage ?: "Xử lý thất bại"
                    binding.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_failed))
                    binding.progressItem.visibility = View.GONE
                }
                QueueStatus.CANCELLED -> {
                    binding.tvStatus.text = item.statusMessage ?: "Đã hủy"
                    binding.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_pending))
                    binding.progressItem.visibility = View.GONE
                }
            }

            val outputUri = item.outputUri
            val canPlay = !outputUri.isNullOrBlank() &&
                (item.status == QueueStatus.DONE || item.status == QueueStatus.SKIPPED)
            binding.btnPlayOutput.visibility = if (canPlay) View.VISIBLE else View.GONE
            binding.btnPlayOutput.setOnClickListener {
                outputUri?.let { uri -> onPlayClick(uri) }
            }

            binding.btnRemoveItem.visibility = if (isBatchRunning) View.GONE else View.VISIBLE
            binding.btnRemoveItem.setOnClickListener {
                onRemoveClick(item)
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<VideoQueueItem>() {
        override fun areItemsTheSame(oldItem: VideoQueueItem, newItem: VideoQueueItem): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: VideoQueueItem, newItem: VideoQueueItem): Boolean =
            oldItem == newItem
    }
}
