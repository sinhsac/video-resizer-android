package com.sinhsac.videoresizer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sinhsac.videoresizer.data.ProcessedVideoEntity
import com.sinhsac.videoresizer.databinding.ItemHistoryRecordBinding
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.util.FormatUtil

class HistoryAdapter(
    private val onPlayClick: (ProcessedVideoEntity) -> Unit,
    private val onDeleteClick: (ProcessedVideoEntity) -> Unit
) : ListAdapter<ProcessedVideoEntity, HistoryAdapter.HistoryViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HistoryViewHolder {
        val binding = ItemHistoryRecordBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return HistoryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: HistoryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class HistoryViewHolder(
        private val binding: ItemHistoryRecordBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(record: ProcessedVideoEntity) {
            val modeLabel = ResizeMode.fromId(record.resizeMode).label
            val targetLabel = FormatUtil.formatTargetStorageIdForDisplay(record.targetAspectRatioId)
            binding.tvHistoryFileName.text = record.sourceFileName
            binding.tvHistoryResolution.text =
                "${record.sourceWidth}×${record.sourceHeight} → ${record.targetWidth}×${record.targetHeight} ($targetLabel • $modeLabel)"
            binding.tvHistoryHash.text = "SHA-256: ${record.sourceHash.take(24)}..."

            val sizeText = if (record.outputSizeBytes > 0L) {
                "${FormatUtil.formatFileSize(record.sourceSizeBytes)} → ${FormatUtil.formatFileSize(record.outputSizeBytes)}"
            } else {
                FormatUtil.formatFileSize(record.sourceSizeBytes)
            }
            binding.tvHistoryMeta.text =
                "$sizeText • ${record.outputFileName} • ${FormatUtil.formatTimestamp(record.processedAt)}"

            binding.btnHistoryPlay.setOnClickListener { onPlayClick(record) }
            binding.btnHistoryDelete.setOnClickListener { onDeleteClick(record) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<ProcessedVideoEntity>() {
        override fun areItemsTheSame(
            oldItem: ProcessedVideoEntity,
            newItem: ProcessedVideoEntity
        ): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: ProcessedVideoEntity,
            newItem: ProcessedVideoEntity
        ): Boolean = oldItem == newItem
    }
}
