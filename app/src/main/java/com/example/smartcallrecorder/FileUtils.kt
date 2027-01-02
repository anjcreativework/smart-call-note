package com.example.smartcallrecorder

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.*

object FileUtils {

    // Main app internal storage folder (Studio HD recordings)
    fun getRecordingsDir(context: Context): File {
        val dir = File(context.getExternalFilesDir(null), "Recordings")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    // Shared folder where Smart Call Helper APK saves call recordings
    fun getHelperRecordingsDir(): File {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "SmartCallNote"
        )
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    // Loads & merges recordings from BOTH Main App and Helper APK
    fun getRecordings(context: Context, categoryFilter: String = "All"): List<File> {
        val mainFiles = getRecordingsDir(context).listFiles()?.toList() ?: emptyList()
        val helperFiles = try {
            getHelperRecordingsDir().listFiles()?.toList() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        val allFiles = (mainFiles + helperFiles)
            .filter { it.isFile && (it.name.endsWith(".m4a") || it.name.endsWith(".wav")) }
            .distinctBy { it.absolutePath }
            .sortedByDescending { it.lastModified() }

        return if (categoryFilter == "All") {
            allFiles
        } else {
            allFiles.filter { it.name.startsWith("${categoryFilter}_") }
        }
    }

    // Delete app-owned recordings directly, then try MediaStore for shared audio files.
    @Suppress("DEPRECATION")
    fun deleteRecording(context: Context, file: File): Boolean {
        if (file.exists() && file.delete()) return true

        return try {
            val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val selection = "${MediaStore.Audio.Media.DATA}=?"
            val selectionArgs = arrayOf(file.absolutePath)
            val rows = context.contentResolver.delete(collection, selection, selectionArgs)
            rows > 0
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
        return DecimalFormat("#,##0.#").format(bytes / Math.pow(1024.0, digitGroups.toDouble())) + " " + units[digitGroups]
    }

    fun formatDate(timestamp: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return sdf.format(Date(timestamp))
    }

    fun shareRecording(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val mimeType = if (file.name.endsWith(".wav")) "audio/wav" else "audio/mp4"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share Recording"))
    }
}


/**
 * Screen-recording helpers for videos saved by ScreenRecordService.
 * Uses MediaStore on Android 10+ and the public Movies folder on older versions.
 */
object VideoUtils {
    @Suppress("DEPRECATION")
    fun getScreenRecordings(context: Context): List<File> {
        val videos = mutableListOf<File>()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(
                MediaStore.Video.Media.DATA,
                MediaStore.Video.Media.DISPLAY_NAME
            )
            val selection = "${MediaStore.Video.Media.RELATIVE_PATH}=? AND ${MediaStore.Video.Media.MIME_TYPE}=?"
            val selectionArgs = arrayOf(
                Environment.DIRECTORY_MOVIES + "/SmartCallNote/",
                "video/mp4"
            )
            try {
                context.contentResolver.query(
                    collection, projection, selection, selectionArgs,
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val dataIndex = cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                    val nameIndex = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        val path = if (dataIndex >= 0) cursor.getString(dataIndex) else null
                        val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
                        val file = when {
                            !path.isNullOrBlank() -> File(path)
                            !name.isNullOrBlank() -> File(
                                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                                "SmartCallNote/$name"
                            )
                            else -> null
                        }
                        if (file != null) videos.add(file)
                    }
                }
            } catch (_: Exception) {
                // Fall back to the public folder scan below.
            }
        }

        if (videos.isEmpty()) {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "SmartCallNote"
            )
            dir.listFiles { file -> file.isFile && file.extension.equals("mp4", ignoreCase = true) }
                ?.let { videos.addAll(it) }
        }
        return videos.distinctBy { it.absolutePath }.sortedByDescending { it.lastModified() }
    }

    @Suppress("DEPRECATION")
    fun deleteVideo(context: Context, file: File): Boolean {
        if (file.exists() && file.delete()) return true
        return try {
            val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val selection = "${MediaStore.Video.Media.DATA}=?"
            val selectionArgs = arrayOf(file.absolutePath)
            context.contentResolver.delete(collection, selection, selectionArgs) > 0
        } catch (_: Exception) {
            false
        }
    }
}
