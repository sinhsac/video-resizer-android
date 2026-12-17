package com.sinhsac.videoresizer.util

import android.content.Context
import android.content.SharedPreferences
import com.sinhsac.videoresizer.model.AspectRatioPreset
import com.sinhsac.videoresizer.model.ResizeMode
import com.sinhsac.videoresizer.model.TargetSpec

object AppPreferences {

    private const val PREF_NAME = "video_resizer_prefs"

    private const val KEY_OUTPUT_TREE_URI = "output_tree_uri"
    private const val KEY_OUTPUT_FOLDER_LABEL = "output_folder_label"

    private const val KEY_TARGET_TYPE = "target_type" // PRESET | SWAP | CUSTOM_PIXELS | CUSTOM_RATIO
    private const val KEY_PRESET_ID = "preset_id"
    private const val KEY_CUSTOM_PX_W = "custom_px_w"
    private const val KEY_CUSTOM_PX_H = "custom_px_h"
    private const val KEY_CUSTOM_RATIO_W = "custom_ratio_w"
    private const val KEY_CUSTOM_RATIO_H = "custom_ratio_h"

    private const val KEY_RESIZE_MODE = "resize_mode"
    private const val KEY_SKIP_DUPLICATES = "skip_duplicates"

    private const val TYPE_PRESET = "PRESET"
    private const val TYPE_SWAP = "SWAP"
    private const val TYPE_CUSTOM_PIXELS = "CUSTOM_PIXELS"
    private const val TYPE_CUSTOM_RATIO = "CUSTOM_RATIO"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun saveOutputFolder(context: Context, treeUri: String?, label: String?) {
        prefs(context).edit().apply {
            if (treeUri.isNullOrBlank()) {
                remove(KEY_OUTPUT_TREE_URI)
                remove(KEY_OUTPUT_FOLDER_LABEL)
            } else {
                putString(KEY_OUTPUT_TREE_URI, treeUri)
                putString(KEY_OUTPUT_FOLDER_LABEL, label ?: "Thư mục đã chọn")
            }
            apply()
        }
    }

    fun getOutputFolderUri(context: Context): String? =
        prefs(context).getString(KEY_OUTPUT_TREE_URI, null)

    fun getOutputFolderLabel(context: Context): String? =
        prefs(context).getString(KEY_OUTPUT_FOLDER_LABEL, null)

    fun saveTargetSpec(context: Context, spec: TargetSpec) {
        prefs(context).edit().apply {
            when (spec) {
                is TargetSpec.Preset -> {
                    putString(KEY_TARGET_TYPE, TYPE_PRESET)
                    putString(KEY_PRESET_ID, spec.preset.id)
                }
                is TargetSpec.SwapDimensions -> {
                    putString(KEY_TARGET_TYPE, TYPE_SWAP)
                }
                is TargetSpec.CustomPixels -> {
                    putString(KEY_TARGET_TYPE, TYPE_CUSTOM_PIXELS)
                    putInt(KEY_CUSTOM_PX_W, spec.width)
                    putInt(KEY_CUSTOM_PX_H, spec.height)
                }
                is TargetSpec.CustomRatio -> {
                    putString(KEY_TARGET_TYPE, TYPE_CUSTOM_RATIO)
                    putInt(KEY_CUSTOM_RATIO_W, spec.widthRatio)
                    putInt(KEY_CUSTOM_RATIO_H, spec.heightRatio)
                }
            }
            apply()
        }
    }

    fun getTargetSpec(context: Context): TargetSpec {
        val p = prefs(context)
        return when (p.getString(KEY_TARGET_TYPE, TYPE_PRESET)) {
            TYPE_SWAP -> TargetSpec.SwapDimensions
            TYPE_CUSTOM_PIXELS -> TargetSpec.CustomPixels(
                width = p.getInt(KEY_CUSTOM_PX_W, 1080).coerceIn(64, 3840),
                height = p.getInt(KEY_CUSTOM_PX_H, 960).coerceIn(64, 3840)
            )
            TYPE_CUSTOM_RATIO -> TargetSpec.CustomRatio(
                widthRatio = p.getInt(KEY_CUSTOM_RATIO_W, 16).coerceIn(1, 100),
                heightRatio = p.getInt(KEY_CUSTOM_RATIO_H, 10).coerceIn(1, 100)
            )
            else -> TargetSpec.Preset(
                AspectRatioPreset.fromId(p.getString(KEY_PRESET_ID, AspectRatioPreset.RATIO_16_9.id))
            )
        }
    }

    fun getLastCustomPixels(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return Pair(
            p.getInt(KEY_CUSTOM_PX_W, 1080).coerceIn(64, 3840),
            p.getInt(KEY_CUSTOM_PX_H, 960).coerceIn(64, 3840)
        )
    }

    fun getLastCustomRatio(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return Pair(
            p.getInt(KEY_CUSTOM_RATIO_W, 16).coerceIn(1, 100),
            p.getInt(KEY_CUSTOM_RATIO_H, 10).coerceIn(1, 100)
        )
    }

    fun saveResizeMode(context: Context, mode: ResizeMode) {
        prefs(context).edit().putString(KEY_RESIZE_MODE, mode.id).apply()
    }

    fun getResizeMode(context: Context): ResizeMode =
        ResizeMode.fromId(prefs(context).getString(KEY_RESIZE_MODE, ResizeMode.STRETCH.id))

    fun saveSkipDuplicates(context: Context, skip: Boolean) {
        prefs(context).edit().putBoolean(KEY_SKIP_DUPLICATES, skip).apply()
    }

    fun getSkipDuplicates(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SKIP_DUPLICATES, true)
}
