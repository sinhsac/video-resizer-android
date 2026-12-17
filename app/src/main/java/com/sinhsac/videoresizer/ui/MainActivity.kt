package com.sinhsac.videoresizer.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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
import com.sinhsac.videoresizer.model.VideoQueueItem
import com.sinhsac.videoresizer.service.VideoResizeService
import com.sinhsac.videoresizer.util.CodecCapabilitiesUtil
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

    private lateinit var binding: ActivityMainBinding
    private lateinit var queueAdapter: QueueAdapter
    private lateinit var historyAdapter: HistoryAdapter
    private val dao by lazy { AppDatabase.getInstance(applicationContext).processedVideoDao() }

    private val presetChipIds = mutableMapOf<AspectRatioPreset, Int>()
    private val modeChipIds = mutableMapOf<ResizeMode, Int>()

    private val pickVideosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        importVideoUris(uris)
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        importVideosFromFolder(treeUri)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Proceed with batch even if user declines notifications
        startBatchServiceSafely()
    }

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // OutputStorageUtil handles fallback cleanly if declined
        startBatchServiceSafely()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.topAppBar.subtitle = "v${BuildConfig.VERSION_NAME}"

        setupChips()
        setupLists()
        setupActions()
        setupBottomNav()
        observeState()
    }

    private fun setupChips() {
        binding.chipGroupAspectRatio.removeAllViews()
        presetChipIds.clear()
        AspectRatioPreset.entries.forEach { preset ->
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = preset.displayLabel
                isCheckable = true
                isClickable = true
                tag = preset
            }
            presetChipIds[preset] = chip.id
            binding.chipGroupAspectRatio.addView(chip)
        }

        binding.chipGroupAspectRatio.setOnCheckedStateChangeListener { group, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val chip = group.findViewById<Chip>(checkedId) ?: return@setOnCheckedStateChangeListener
            val preset = chip.tag as? AspectRatioPreset ?: return@setOnCheckedStateChangeListener
            BatchQueueManager.setPreset(preset)
        }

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
            BatchQueueManager.setResizeMode(mode)
        }

        binding.switchSkipDuplicates.setOnCheckedChangeListener { _, isChecked ->
            BatchQueueManager.setSkipDuplicates(isChecked)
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
        binding.btnPickVideos.setOnClickListener {
            try {
                pickVideosLauncher.launch(arrayOf("video/*"))
            } catch (t: Throwable) {
                showMessage("Không thể mở trình chọn video: ${t.message}")
            }
        }

        binding.btnPickFolder.setOnClickListener {
            try {
                pickFolderLauncher.launch(null)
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
            if (BatchQueueManager.pendingOrRetryableCount() <= 0) {
                showMessage("Không còn video nào cần xử lý trong hàng đợi")
                return@setOnClickListener
            }
            requestOptionalPermissionsAndStart()
        }

        binding.btnClearHistory.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Xóa toàn bộ lịch sử Hash?")
                .setMessage("Các video đã resize vẫn được giữ nguyên trong Thư viện, nhưng app sẽ không còn bỏ qua các file cũ khi bạn chọn lại.")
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
                    BatchQueueManager.selectedPreset.collect { preset ->
                        presetChipIds[preset]?.let { chipId ->
                            if (binding.chipGroupAspectRatio.checkedChipId != chipId) {
                                binding.chipGroupAspectRatio.check(chipId)
                            }
                        }
                        binding.tvPresetDescription.text = preset.description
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
                    BatchQueueManager.items.collect { items ->
                        queueAdapter.submitList(items)
                        binding.tvQueueHeader.text = "Hàng đợi (${items.size})"
                        binding.tvEmptyQueue.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                        val running = BatchQueueManager.progress.value.isRunning
                        binding.btnClearQueue.visibility =
                            if (items.isNotEmpty() && !running) View.VISIBLE else View.GONE
                        updateStartButton(items.size, BatchQueueManager.pendingOrRetryableCount(), running)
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

    private fun renderBatchProgress(progress: BatchProgress) {
        val running = progress.isRunning
        queueAdapter.isBatchRunning = running

        setConfigEnabled(!running)
        binding.btnPickVideos.isEnabled = !running
        binding.btnPickFolder.isEnabled = !running

        val itemCount = BatchQueueManager.items.value.size
        binding.btnClearQueue.visibility = if (itemCount > 0 && !running) View.VISIBLE else View.GONE
        updateStartButton(itemCount, BatchQueueManager.pendingOrRetryableCount(), running)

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

    private fun updateStartButton(totalItems: Int, pendingCount: Int, isRunning: Boolean) {
        when {
            isRunning -> {
                binding.btnStartResize.isEnabled = false
                binding.btnStartResize.text = "Đang xử lý hàng loạt..."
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
        for (i in 0 until binding.chipGroupAspectRatio.childCount) {
            binding.chipGroupAspectRatio.getChildAt(i).isEnabled = enabled
        }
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
                val preset = BatchQueueManager.selectedPreset.value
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
                            // Some providers don't support persistable permissions; transient read still works.
                        }

                        val meta = VideoMetadataUtil.extractMetadata(applicationContext, uri)
                        if (!meta.isValidVideo) {
                            skippedInvalid++
                            continue
                        }

                        val target = CodecCapabilitiesUtil.calculateSafeTargetSize(
                            displayWidth = meta.displayWidth,
                            displayHeight = meta.displayHeight,
                            preset = preset,
                            mode = mode
                        )

                        result.add(
                            VideoQueueItem(
                                sourceUri = uri,
                                fileName = meta.fileName,
                                sizeBytes = meta.sizeBytes,
                                sourceWidth = meta.displayWidth,
                                sourceHeight = meta.displayHeight,
                                rotationDegrees = meta.rotationDegrees,
                                durationMs = meta.durationMs,
                                targetWidth = target.width,
                                targetHeight = target.height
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
