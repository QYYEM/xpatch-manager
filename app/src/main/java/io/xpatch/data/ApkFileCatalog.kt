package io.xpatch.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object ApkFileCatalog {

    data class Entry(
        val file: File,
        val isDir: Boolean,
        val size: Long,
        val modified: Long,
    )

    data class Listing(
        val dir: File,
        val dirs: List<Entry>,
        val apks: List<Entry>,
        val readable: Boolean,
    )

    fun storageGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }

    fun startDir(context: Context): File {
        @Suppress("DEPRECATION")
        val storage = Environment.getExternalStorageDirectory()
        if (storage.isDirectory) return storage
        @Suppress("DEPRECATION")
        val download = Environment.getExternalStoragePublicDirectory("Download")
        if (download.isDirectory) return download
        context.getExternalFilesDir(null)?.takeIf { it.isDirectory }?.let { return it }
        return context.filesDir
    }

    fun isApk(file: File): Boolean = file.isFile && file.name.endsWith(".apk", ignoreCase = true)

    fun displayPath(file: File): String {
        val path = file.absolutePath
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory().absolutePath
        return if (path.startsWith(root)) "内部存储" + path.removePrefix(root) else path
    }

    suspend fun list(dir: File): Listing = withContext(Dispatchers.IO) {
        val children = runCatching { dir.listFiles() }.getOrNull()
            ?: return@withContext Listing(dir, emptyList(), emptyList(), false)
        val dirs = mutableListOf<Entry>()
        val apks = mutableListOf<Entry>()
        children.forEach { file ->
            if (file.name.startsWith(".")) return@forEach
            if (runCatching { file.isDirectory }.getOrDefault(false)) {
                dirs += Entry(file, true, 0L, runCatching { file.lastModified() }.getOrDefault(0L))
            } else if (isApk(file)) {
                apks += Entry(
                    file = file,
                    isDir = false,
                    size = runCatching { file.length() }.getOrDefault(0L),
                    modified = runCatching { file.lastModified() }.getOrDefault(0L),
                )
            }
        }
        Listing(
            dir = dir,
            dirs = dirs.sortedBy { it.file.name.lowercase() },
            apks = apks.sortedByDescending { it.modified },
            readable = true,
        )
    }
}
