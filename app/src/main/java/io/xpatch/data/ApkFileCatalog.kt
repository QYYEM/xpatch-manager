package io.xpatch.data

import android.content.Context
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 内置 APK 选择器的目录解析与列表逻辑。
 *
 * 打开时默认停在「内部存储」根目录；根目录读不到时依次退回系统下载目录、
 * 本应用外部目录、本应用私有目录，保证任何情况下都能打开。
 */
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

    /** 是否已授予「所有文件访问」；Android 11 以下走运行时权限，这里一律视为可用。 */
    fun allFilesGranted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /** 打开选择器时的默认目录：内部存储 → 下载 → 本应用外部目录 → 私有目录。 */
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

    /** 把 /storage/emulated/0 前缀换成「内部存储」，路径短一点更好读。 */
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
