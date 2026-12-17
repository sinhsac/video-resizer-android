package com.sinhsac.videoresizer.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.sinhsac.videoresizer.BuildConfig
import com.sinhsac.videoresizer.R
import com.sinhsac.videoresizer.data.AppDatabase
import com.sinhsac.videoresizer.data.ProcessedVideoEntity
import com.sinhsac.videoresizer.databinding.ActivityMainBinding
import com.sinhsac.videoresizer.engine.BatchProgress
import com.sinhsac.videoresizer.engine.BatchQueueManager
import com.sinhsac.videoresizer.model.AspectRatioPreset
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.model.TargetSpec
import com.sinhsac.videoresizer.model.VideoQueueItem
import com.sinhsac.videoresizer.service.VideoResizeService
import com.sinhsac.videoresizer.util.AppPreferences
import com.sinhsac.videoresizer.util.CodecCapabilitiesUtil
import com.sinhsac.videoresizer.util.FileSizeEstimator
import com.sinhsac.videoresizer.util.FormatUtil
import com.sinhsac.videoresizer.util.OutputStorageUtil
import com.sinhsac.videoresizer.util.VideoMetadataUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    companion object {
        private const val MAX_FOLDER_IMPORT = 300
        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v", "ts", "flv", "wmv"
        )
    }

    private enum class SizeOptionKind {
        PRESET,
        SWAP_DIMENSIONS,
        CUSTOM_PIXELS,
        CUSTOM_RATIO
    }

    private data class SizeDropdownOption(
        val label: String,
        val kind: SizeOptionKind,
        val preset: AspectRatioPreset? = null
    )

    private lateinit var binding: ActivityMainBinding
    private lateinit var queueAdapter: QueueAdapter
    private lateinit var historyAdapter: HistoryAdapter
    private val dao by lazy { AppDatabase.getInstance(applicationContext).processedVideoDao() }

    private val modeChipIds = mutableMapOf<ResizeMode, Int>()
    private val sizeOptions: List<SizeDropdownOption> by lazy {
        buildList {
            AspectRatioPreset.entries.forEach { preset ->
                add(
                    SizeDropdownOption(
                        label = "${preset.displayLabel} — ${preset.description}",
                        kind = SizeOptionKind.PRESET,
                        preset = preset
                    )
                )
            }
            add(
                SizeDropdownOption(
                    label = "Đảo chiều Rộng ↔ Cao (VD: 960×1080 → 1080×960)",
                    kind = SizeOptionKind.SWAP_DIMENSIONS
                )
            )
            add(
                SizeDropdownOption(
                    label = "Tự nhập kích thước (Rộng × Cao px)",
                    kind = SizeOptionKind.CUSTOM_PIXELS
                )
            )
            add(
                SizeDropdownOption(
                    label = "Tự nhập tỷ lệ (VD: 16 : 10)",
                    kind = SizeOptionKind.CUSTOM_RATIO
                )
            )
        }
    }

    private var activeOptionKind: SizeOptionKind = SizeOptionKind.PRESET
    private var isUpdatingCustomFields = false
    private var isCustomInputValid = true

    private val pickVideosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        importVideoUris(uris)
    }

    private val pickSourceFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        importVideosFromFolder(treeUri)
    }

    private val pickOutputFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        saveSelectedOutputFolder(treeUri)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        startBatchServiceSafely()
    }

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        startBatchServiceSafely()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BatchQueueManager.initFromPreferences(applicationContext)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.topAppBar.subtitle = "v${BuildConfig.VERSION_NAME}"

        setupTargetSizeSelectBox()
        setupModeChips()
        setupLists()
        setupActions()
        setupBottomNav()
        observeState()
    }

    private fun setupTargetSizeSelectBox() {
        val labels = sizeOptions.map { it.label }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        binding.actvTargetSize.setAdapter(adapter)

        binding.actvTargetSize.setOnItemClickListener { _, _, position, _ ->
            val selected = sizeOptions.getOrNull(position) ?: return@setOnItemClickListener
            applyDropdownSelection(selected)
        }

        val textWatcher = {
            if (!isUpdatingCustomFields) {
                validateAndApplyCustomInput()
            }
        }
        binding.etCustomWidth.doAfterTextChanged { textWatcher() }
        binding.etCustomHeight.doAfterTextChanged { textWatcher() }

        binding.btnSwapCustomInputs.setOnClickListener {
            val wText = binding.etCustomWidth.text?.toString().orEmpty()
            val hText = binding.etCustomHeight.text?.toString().orEmpty()
            isUpdatingCustomFields = true
            binding.etCustomWidth.setText(hText)
            binding.etCustomHeight.setText(wText)
            isUpdatingCustomFields = false
            validateAndApplyCustomInput()
        }

        // Restore initial persisted TargetSpec into dropdown & custom fields
        syncUiFromTargetSpec(BatchQueueManager.targetSpec.value)
    }

    private fun applyDropdownSelection(option: SizeDropdownOption) {
        activeOptionKind = option.kind
        when (option.kind) {
            SizeOptionKind.PRESET -> {
                val preset = option.preset ?: AspectRatioPreset.RATIO_16_9
                binding.customSizeContainer.visibility = View.GONE
                binding.tvCustomSizeError.visibility = View.GONE
                isCustomInputValid = true
                BatchQueueManager.setTargetSpec(applicationContext, TargetSpec.Preset(preset))
            }
            SizeOptionKind.SWAP_DIMENSIONS -> {
                binding.customSizeContainer.visibility = View.GONE
                binding.tvCustomSizeError.visibility = View.GONE
                isCustomInputValid = true
                BatchQueueManager.setTargetSpec(applicationContext, TargetSpec.SwapDimensions)
            }
            SizeOptionKind.CUSTOM_PIXELS -> {
                val (savedW, savedH) = AppPreferences.getLastCustomPixels(applicationContext)
                showCustomInputs(
                    widthHint = "Chiều rộng (px)",
                    heightHint = "Chiều cao (px)",
                    initialW = savedW,
                    initialH = savedH
                )
                isCustomInputValid = true
                BatchQueueManager.setTargetSpec(
                    applicationContext,
                    TargetSpec.CustomPixels(savedW, savedH)
                )
            }
            SizeOptionKind.CUSTOM_RATIO -> {
                val (savedW, savedH) = AppPreferences.getLastCustomRatio(applicationContext)
                showCustomInputs(
                    widthHint = "Tỷ lệ ngang",
                    heightHint = "Tỷ lệ dọc",
                    initialW = savedW,
                    initialH = savedH
                )
                isCustomInputValid = true
                BatchQueueManager.setTargetSpec(
                    applicationContext,
                    TargetSpec.CustomRatio(savedW, savedH)
                )
            }
        }
        refreshStartButton()
    }

    private fun showCustomInputs(
        widthHint: String,
        heightHint: String,
        initialW: Int,
        initialH: Int
    ) {
        binding.customSizeContainer.visibility = View.VISIBLE
        binding.tilCustomWidth.hint = widthHint
        binding.tilCustomHeight.hint = heightHint
        binding.tvCustomSizeError.visibility = View.GONE

        isUpdatingCustomFields = true
        binding.etCustomWidth.setText(initialW.toString())
        binding.etCustomHeight.setText(initialH.toString())
        isUpdatingCustomFields = false
    }

    private fun syncUiFromTargetSpec(spec: TargetSpec) {
        val option = when (spec) {
            is TargetSpec.Preset -> {
                activeOptionKind = SizeOptionKind.PRESET
                binding.customSizeContainer.visibility = View.GONE
                binding.tvCustomSizeError.visibility = View.GONE
                isCustomInputValid = true
                sizeOptions.firstOrNull { it.preset == spec.preset } ?: sizeOptions.first()
            }
            is TargetSpec.SwapDimensions -> {
                activeOptionKind = SizeOptionKind.SWAP_DIMENSIONS
                binding.customSizeContainer.visibility = View.GONE
                binding.tvCustomSizeError.visibility = View.GONE
                isCustomInputValid = true
                sizeOptions.first { it.kind == SizeOptionKind.SWAP_DIMENSIONS }
            }
            is TargetSpec.CustomPixels -> {
                activeOptionKind = SizeOptionKind.CUSTOM_PIXELS
                showCustomInputs(
                    widthHint = "Chiều rộng (px)",
                    heightHint = "Chiều cao (px)",
                    initialW = spec.width,
                    initialH = spec.height
                )
                isCustomInputValid = true
                sizeOptions.first { it.kind == SizeOptionKind.CUSTOM_PIXELS }
            }
            is TargetSpec.CustomRatio -> {
                activeOptionKind = SizeOptionKind.CUSTOM_RATIO
                showCustomInputs(
                    widthHint = "Tỷ lệ ngang",
                    heightHint = "Tỷ lệ dọc",
                    initialW = spec.widthRatio,
                    initialH = spec.heightRatio
                )
                isCustomInputValid = true
                sizeOptions.first { it.kind == SizeOptionKind.CUSTOM_RATIO }
            }
        }

        if (binding.actvTargetSize.text.toString() != option.label) {
            binding.actvTargetSize.setText(option.label, false)
        }
        binding.tvPresetDescription.text = spec.description
    }

    private fun validateAndApplyCustomInput() {
        val w = binding.etCustomWidth.text?.toString()?.trim()?.toIntOrNull()
        val h = binding.etCustomHeight.text?.toString()?.trim()?.toIntOrNull()

        when (activeOptionKind) {
            SizeOptionKind.CUSTOM_PIXELS -> {
                if (w == null || h == null || w !in 64..3840 || h !in 64..3840) {
                    isCustomInputValid = false
                    binding.tvCustomSizeError.text = "Vui lòng nhập kích thước hợp lệ từ 64 đến 3840 px"
                    binding.tvCustomSizeError.visibility = View.VISIBLE
                } else {
                    isCustomInputValid = true
                    binding.tvCustomSizeError.visibility = View.GONE
                    BatchQueueManager.setTargetSpec(applicationContext, TargetSpec.CustomPixels(w, h))
                }
            }
            SizeOptionKind.CUSTOM_RATIO -> {
                if (w == null || h == null || w !in 1..100 || h !in 1..100) {
                    isCustomInputValid = false
                    binding.tvCustomSizeError.text = "Vui lòng nhập tỷ lệ hợp lệ từ 1 đến 100 (VD: 16 : 10)"
                    binding.tvCustomSizeError.visibility = View.VISIBLE
                } else {
                    isCustomInputValid = true
                    binding.tvCustomSizeError.visibility = View.GONE
                    BatchQueueManager.setTargetSpec(applicationContext, TargetSpec.CustomRatio(w, h))
                }
            }
            SizeOptionKind.PRESET, SizeOptionKind.SWAP_DIMENSIONS -> {
                isCustomInputValid = true
                binding.tvCustomSizeError.visibility = View.GONE
            }
        }
        refreshStartButton()
    }

    private fun setupModeChips() {
        binding.chipGroupResizeMode.removeAllViews()
        modeChipIds.clear()
        ResizeMode.entries.forEach { mode ->
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = mode.label
                isCheckable = true
                isClickable = true
                tag = mode
            }
            modeChipIds[mode] = chip.id
            binding.chipGroupResizeMode.addView(chip)
        }

        binding.chipGroupResizeMode.setOnCheckedStateChangeListener { group, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val chip = group.findViewById<Chip>(checkedId) ?: return@setOnCheckedStateChangeListener
            val mode = chip.tag as? ResizeMode ?: return@setOnCheckedStateChangeListener
            BatchQueueManager.setResizeMode(applicationContext, mode)
        }

        binding.switchSkipDuplicates.setOnCheckedChangeListener { _, isChecked ->
            BatchQueueManager.setSkipDuplicates(applicationContext, isChecked)
        }
    }

    private fun setupLists() {
        queueAdapter = QueueAdapter(
            onRemoveClick = { item -> BatchQueueManager.removeItem(item.id) },
            onPlayClick = { uriStr -> openVideoSafely(uriStr) }
        )
        binding.rvQueue.layoutManager = LinearLayoutManager(this)
        binding.rvQueue.adapter = queueAdapter
        binding.rvQueue.itemAnimator = null

        historyAdapter = HistoryAdapter(
            onPlayClick = { record -> openVideoSafely(record.outputUri) },
            onDeleteClick = { record -> confirmDeleteHistoryItem(record) }
        )
        binding.rvHistory.layoutManager = LinearLayoutManager(this)
        binding.rvHistory.adapter = historyAdapter
    }

    private fun setupActions() {
        binding.btnChooseOutputFolder.setOnClickListener {
            try {
                pickOutputFolderLauncher.launch(null)
            } catch (t: Throwable) {
                showMessage("Không thể mở trình chọn thư mục đích: ${t.message}")
            }
        }

        binding.btnResetOutputFolder.setOnClickListener {
            BatchQueueManager.setOutputFolder(applicationContext, null, null)
            showMessage("Đã đặt lại thư mục mặc định (${OutputStorageUtil.DEFAULT_FOLDER_LABEL})")
        }

        binding.btnPickVideos.setOnClickListener {
            try {
                pickVideosLauncher.launch(arrayOf("video/*"))
            } catch (t: Throwable) {
                showMessage("Không thể mở trình chọn video: ${t.message}")
            }
        }

        binding.btnPickFolder.setOnClickListener {
            try {
                pickSourceFolderLauncher.launch(null)
            } catch (t: Throwable) {
                showMessage("Không thể mở trình chọn thư mục: ${t.message}")
            }
        }

        binding.btnClearQueue.setOnClickListener {
            BatchQueueManager.clearAll()
        }

        binding.btnCancelBatch.setOnClickListener {
            VideoResizeService.cancelBatch(this)
        }

        binding.btnStartResize.setOnClickListener {
            if (!isCustomInputValid) {
                showMessage("Vui lòng kiểm tra lại kích thước/tỷ lệ tự nhập")
                return@setOnClickListener
            }
            if (BatchQueueManager.pendingOrRetryableCount() <= 0) {
                showMessage("Không còn video nào cần xử lý trong hàng đợi")
                return@setOnClickListener
            }
            requestOptionalPermissionsAndStart()
        }

        binding.btnClearHistory.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Xóa toàn bộ lịch sử Hash?")
                .setMessage("Các video đã resize vẫn được giữ nguyên trong máy, nhưng app sẽ không còn bỏ qua các file cũ khi bạn chọn lại.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Xóa hết") { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        dao.deleteAll()
                    }
                }
                .show()
        }
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { menuItem ->
            when (menuItem.itemId) {
                R.id.nav_batch -> {
                    binding.batchContainer.visibility = View.VISIBLE
                    binding.historyContainer.visibility = View.GONE
                    true
                }
                R.id.nav_history -> {
                    binding.batchContainer.visibility = View.GONE
                    binding.historyContainer.visibility = View.VISIBLE
                    true
                }
                else -> false
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    BatchQueueManager.targetSpec.collect { spec ->
                        binding.tvPresetDescription.text = spec.description
                    }
                }

                launch {
                    BatchQueueManager.selectedMode.collect { mode ->
                        modeChipIds[mode]?.let { chipId ->
                            if (binding.chipGroupResizeMode.checkedChipId != chipId) {
                                binding.chipGroupResizeMode.check(chipId)
                            }
                        }
                        binding.tvModeDescription.text = mode.description
                    }
                }

                launch {
                    BatchQueueManager.skipDuplicates.collect { enabled ->
                        if (binding.switchSkipDuplicates.isChecked != enabled) {
                            binding.switchSkipDuplicates.isChecked = enabled
                        }
                    }
                }

                launch {
                    BatchQueueManager.outputFolderLabel.collect { label ->
                        renderOutputFolder(label, BatchQueueManager.outputFolderUri.value)
                    }
                }

                launch {
                    BatchQueueManager.outputFolderUri.collect { uri ->
                        renderOutputFolder(BatchQueueManager.outputFolderLabel.value, uri)
                    }
                }

                launch {
                    BatchQueueManager.items.collect { items ->
                        queueAdapter.submitList(items)
                        binding.tvQueueHeader.text = buildQueueHeaderText(items)
                        binding.tvEmptyQueue.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                        val running = BatchQueueManager.progress.value.isRunning
                        binding.btnClearQueue.visibility =
                            if (items.isNotEmpty() && !running) View.VISIBLE else View.GONE
                        refreshStartButton()
                    }
                }

                launch {
                    BatchQueueManager.progress.collect { progress ->
                        renderBatchProgress(progress)
                    }
                }

                launch {
                    dao.observeAll().collect { records ->
                        historyAdapter.submitList(records)
                        binding.tvHistoryCount.text = "Đã lưu ${records.size} bản ghi Hash"
                        binding.tvEmptyHistory.visibility =
                            if (records.isEmpty()) View.VISIBLE else View.GONE
                        binding.btnClearHistory.visibility =
                            if (records.isNotEmpty()) View.VISIBLE else View.GONE
                    }
                }
            }
        }
    }

    private fun buildQueueHeaderText(items: List<VideoQueueItem>): String {
        if (items.isEmpty()) return "Hàng đợi (0)"
        val allHaveActual = items.all { it.actualOutputBytes != null && it.actualOutputBytes > 0L }
        val totalOutputBytes = items.sumOf { item ->
            item.actualOutputBytes?.takeIf { it > 0L } ?: item.estimatedOutputBytes
        }
        return if (totalOutputBytes > 0L) {
            val prefix = if (allHaveActual) "Đầu ra" else "Dự kiến"
            val tilde = if (allHaveActual) "" else "~"
            "Hàng đợi (${items.size}) • $prefix $tilde${FormatUtil.formatFileSize(totalOutputBytes)}"
        } else {
            "Hàng đợi (${items.size})"
        }
    }

    private fun renderOutputFolder(label: String?, uri: String?) {
        val hasCustom = !uri.isNullOrBlank()
        binding.tvOutputFolderPath.text = if (hasCustom) {
            label?.takeIf { it.isNotBlank() } ?: "Thư mục đã chọn"
        } else {
            "Mặc định: ${OutputStorageUtil.DEFAULT_FOLDER_LABEL}"
        }
        val running = BatchQueueManager.progress.value.isRunning
        binding.btnResetOutputFolder.visibility = if (hasCustom && !running) View.VISIBLE else View.GONE
    }

    private fun saveSelectedOutputFolder(treeUri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(treeUri, flags)
        } catch (_: Throwable) {
        }

        if (!OutputStorageUtil.isTreeWritable(applicationContext, treeUri.toString())) {
            showMessage("Thư mục này không có quyền ghi. Vui lòng chọn thư mục khác.")
            return
        }

        val label = OutputStorageUtil.resolveTreeFolderLabel(applicationContext, treeUri)
        BatchQueueManager.setOutputFolder(applicationContext, treeUri.toString(), label)
        showMessage("Đã chọn & lưu thư mục đích: $label")
    }

    private fun renderBatchProgress(progress: BatchProgress) {
        val running = progress.isRunning
        queueAdapter.isBatchRunning = running

        setConfigEnabled(!running)
        binding.btnPickVideos.isEnabled = !running
        binding.btnPickFolder.isEnabled = !running

        val itemCount = BatchQueueManager.items.value.size
        binding.btnClearQueue.visibility = if (itemCount > 0 && !running) View.VISIBLE else View.GONE
        renderOutputFolder(BatchQueueManager.outputFolderLabel.value, BatchQueueManager.outputFolderUri.value)
        refreshStartButton()

        val showBanner = running || progress.totalCount > 0
        binding.cardBatchProgress.visibility = if (showBanner) View.VISIBLE else View.GONE
        binding.btnCancelBatch.visibility = if (running) View.VISIBLE else View.GONE

        if (showBanner) {
            val processed = progress.completedCount + progress.skippedCount + progress.failedCount
            val total = progress.totalCount.coerceAtLeast(1)
            val overallPct = if (running) {
                (((processed * 100.0) + progress.currentPercent) / total).toInt().coerceIn(0, 100)
            } else {
                100
            }

            binding.progressBatchOverall.progress = overallPct
            binding.tvBatchProgressTitle.text = if (running) {
                "Đang xử lý ${(processed + 1).coerceAtMost(total)}/$total • ${progress.currentFileName}"
            } else {
                "Hoàn tất đợt xử lý ($processed/$total)"
            }
            binding.tvBatchProgressStats.text =
                "Thành công: ${progress.completedCount} • Bỏ qua (Hash): ${progress.skippedCount} • Lỗi: ${progress.failedCount}"
        }
    }

    private fun refreshStartButton() {
        val totalItems = BatchQueueManager.items.value.size
        val pendingCount = BatchQueueManager.pendingOrRetryableCount()
        val isRunning = BatchQueueManager.progress.value.isRunning
        when {
            isRunning -> {
                binding.btnStartResize.isEnabled = false
                binding.btnStartResize.text = "Đang xử lý hàng loạt..."
            }
            !isCustomInputValid -> {
                binding.btnStartResize.isEnabled = false
                binding.btnStartResize.text = "Nhập kích thước hợp lệ để tiếp tục"
            }
            pendingCount > 0 -> {
                binding.btnStartResize.isEnabled = true
                binding.btnStartResize.text = "Bắt đầu Resize ($pendingCount video)"
            }
            totalItems > 0 -> {
                binding.btnStartResize.isEnabled = false
                binding.btnStartResize.text = "Tất cả video đã xử lý xong"
            }
            else -> {
                binding.btnStartResize.isEnabled = false
                binding.btnStartResize.text = getString(R.string.btn_start_resize)
            }
        }
    }

    private fun setConfigEnabled(enabled: Boolean) {
        binding.tilTargetSize.isEnabled = enabled
        binding.actvTargetSize.isEnabled = enabled
        binding.tilCustomWidth.isEnabled = enabled
        binding.tilCustomHeight.isEnabled = enabled
        binding.etCustomWidth.isEnabled = enabled
        binding.etCustomHeight.isEnabled = enabled
        binding.btnSwapCustomInputs.isEnabled = enabled
        binding.btnChooseOutputFolder.isEnabled = enabled
        binding.btnResetOutputFolder.isEnabled = enabled
        for (i in 0 until binding.chipGroupResizeMode.childCount) {
            binding.chipGroupResizeMode.getChildAt(i).isEnabled = enabled
        }
        binding.switchSkipDuplicates.isEnabled = enabled
    }

    private fun importVideoUris(uris: List<Uri>) {
        binding.progressImporting.visibility = View.VISIBLE
        lifecycleScope.launch {
            var added = 0
            var skippedInvalid = 0
            try {
                val targetSpec = BatchQueueManager.targetSpec.value
                val mode = BatchQueueManager.selectedMode.value

                val builtItems = withContext(Dispatchers.IO) {
                    val result = mutableListOf<VideoQueueItem>()
                    for (uri in uris) {
                        try {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        } catch (_: Throwable) {
                        }

                        val meta = VideoMetadataUtil.extractMetadata(applicationContext, uri)
                        if (!meta.isValidVideo) {
                            skippedInvalid++
                            continue
                        }

                        val target = CodecCapabilitiesUtil.calculateSafeTargetSize(
                            displayWidth = meta.displayWidth,
                            displayHeight = meta.displayHeight,
                            targetSpec = targetSpec,
                            mode = mode
                        )
                        val estimate = FileSizeEstimator.estimate(
                            sourceSizeBytes = meta.sizeBytes,
                            sourceBitrateBps = meta.bitrateBps,
                            durationMs = meta.durationMs,
                            sourceWidth = meta.displayWidth,
                            sourceHeight = meta.displayHeight,
                            targetWidth = target.width,
                            targetHeight = target.height
                        )

                        result.add(
                            VideoQueueItem(
                                sourceUri = uri,
                                fileName = meta.fileName,
                                sizeBytes = meta.sizeBytes,
                                sourceBitrateBps = meta.bitrateBps,
                                sourceWidth = meta.displayWidth,
                                sourceHeight = meta.displayHeight,
                                rotationDegrees = meta.rotationDegrees,
                                durationMs = meta.durationMs,
                                targetWidth = target.width,
                                targetHeight = target.height,
                                targetVideoBitrateBps = estimate.targetVideoBitrateBps,
                                estimatedOutputBytes = estimate.estimatedBytes
                            )
                        )
                    }
                    result
                }

                added = BatchQueueManager.addItems(builtItems)
            } catch (t: Throwable) {
                showMessage("Lỗi khi đọc danh sách video: ${t.message}")
            } finally {
                binding.progressImporting.visibility = View.GONE
            }

            val msg = buildString {
                append("Đã thêm $added video vào hàng đợi")
                if (skippedInvalid > 0) append(" ($skippedInvalid file không phải video hợp lệ)")
            }
            showMessage(msg)
        }
    }

    private fun importVideosFromFolder(treeUri: Uri) {
        binding.progressImporting.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Throwable) {
                }

                val uris = withContext(Dispatchers.IO) {
                    val root = DocumentFile.fromTreeUri(applicationContext, treeUri)
                        ?: return@withContext emptyList<Uri>()
                    val collected = mutableListOf<Uri>()
                    collectVideoFiles(root, collected, MAX_FOLDER_IMPORT)
                    collected
                }

                if (uris.isEmpty()) {
                    binding.progressImporting.visibility = View.GONE
                    showMessage("Không tìm thấy file video nào trong thư mục này")
                } else {
                    importVideoUris(uris)
                }
            } catch (t: Throwable) {
                binding.progressImporting.visibility = View.GONE
                showMessage("Không thể quét thư mục: ${t.message}")
            }
        }
    }

    private fun collectVideoFiles(dir: DocumentFile, out: MutableList<Uri>, limit: Int) {
        if (out.size >= limit) return
        val children = try {
            dir.listFiles()
        } catch (_: Throwable) {
            return
        }
        for (child in children) {
            if (out.size >= limit) break
            if (child.isDirectory) {
                collectVideoFiles(child, out, limit)
            } else if (child.isFile && isVideoDocument(child)) {
                out.add(child.uri)
            }
        }
    }

    private fun isVideoDocument(doc: DocumentFile): Boolean {
        val mime = doc.type.orEmpty()
        if (mime.startsWith("video/", ignoreCase = true)) return true
        val ext = doc.name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return ext in VIDEO_EXTENSIONS
    }

    private fun requestOptionalPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        startBatchServiceSafely()
    }

    private fun startBatchServiceSafely() {
        try {
            VideoResizeService.startBatch(this)
        } catch (t: Throwable) {
            showMessage("Không thể khởi động tiến trình resize: ${t.message}")
        }
    }

    private fun openVideoSafely(uriString: String) {
        lifecycleScope.launch {
            val exists = VideoMetadataUtil.uriExists(applicationContext, uriString)
            if (!exists) {
                showMessage("File video đầu ra không còn tồn tại trên máy")
                return@launch
            }
            try {
                val uri = Uri.parse(uriString)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "video/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Mở video bằng"))
            } catch (_: Throwable) {
                Toast.makeText(this@MainActivity, "Không tìm thấy ứng dụng phát video", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun confirmDeleteHistoryItem(record: ProcessedVideoEntity) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Xóa bản ghi Hash?")
            .setMessage("Xóa \"${record.sourceFileName}\" khỏi cơ sở dữ liệu lịch sử? Bạn sẽ có thể resize lại file này.")
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Xóa") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    dao.deleteById(record.id)
                }
            }
            .show()
    }

    private fun showMessage(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
    }
}
