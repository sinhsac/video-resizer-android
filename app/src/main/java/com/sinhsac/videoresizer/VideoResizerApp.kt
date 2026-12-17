package com.sinhsac.videoresizer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import com.sinhsac.videoresizer.engine.BatchQueueManager
import com.sinhsac.videoresizer.util.OutputStorageUtil

class VideoResizerApp : Application() {

    companion object {
        const val CHANNEL_PROGRESS = "video_resize_progress"
        const val CHANNEL_DONE = "video_resize_done"
    }

    override fun onCreate() {
        super.onCreate()
        // Force crisp Light theme regardless of device system Dark Mode setting
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        BatchQueueManager.initFromPreferences(this)
        createNotificationChannels()
        OutputStorageUtil.cleanupStaleTempFiles(this)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS,
                "Tiến trình Resize Video",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hiển thị tiến trình resize video hàng loạt"
                setShowBadge(false)
            }

            val doneChannel = NotificationChannel(
                CHANNEL_DONE,
                "Hoàn tất Resize Video",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Thông báo khi quá trình resize hàng loạt hoàn tất"
            }

            nm.createNotificationChannel(progressChannel)
            nm.createNotificationChannel(doneChannel)
        }
    }
}
