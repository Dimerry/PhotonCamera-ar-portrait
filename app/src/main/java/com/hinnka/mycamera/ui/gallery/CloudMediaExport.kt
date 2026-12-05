package com.hinnka.mycamera.ui.gallery

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 把云端相册缓存里的照片/视频发布到系统相册（MediaStore）。 */
internal object CloudMediaExport {

    fun save(
        context: Context,
        source: File,
        displayName: String,
        video: Boolean
    ): Boolean {
        if (!source.exists() || source.length() <= 0) return false
        val resolver = context.contentResolver
        val ext = source.extension
            .takeIf { it.isNotBlank() }
            ?: if (video) "mp4" else "jpg"
        val fallback = "云端作品_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val base = displayName
            .trim()
            .ifBlank { fallback }
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_")
            .take(60)
        val name = if (base.lowercase(Locale.US).endsWith("." + ext.lowercase(Locale.US))) {
            base
        } else {
            "$base.$ext"
        }
        val collection = if (video) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val relativePath = if (video) {
            "${android.os.Environment.DIRECTORY_MOVIES}/PhotonCamera"
        } else {
            "${android.os.Environment.DIRECTORY_PICTURES}/PhotonCamera"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(
                MediaStore.MediaColumns.MIME_TYPE,
                if (video) "video/mp4" else "image/jpeg"
            )
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { input -> input.copyTo(out) }
            } ?: return false
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } catch (_: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }
}
