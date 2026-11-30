package io.xpatch.ui.screens

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.xpatch.data.ApkFileCatalog
import io.xpatch.data.PermissionCenter
import io.xpatch.ui.components.BusyRow
import io.xpatch.ui.components.Chip
import io.xpatch.ui.components.EmptyState
import io.xpatch.ui.components.GroupHeader
import io.xpatch.ui.components.RowDivider
import io.xpatch.ui.components.SearchField
import io.xpatch.ui.format.formatDateTime
import io.xpatch.ui.format.readableSize
import io.xpatch.ui.theme.LocalMiuix
import java.io.File

@Composable
internal fun ApkFileBrowserScreen(
    onPick: (File) -> Unit,
) {
    val context = LocalContext.current
    val defaultDir = remember { ApkFileCatalog.startDir(context) }

    var current by remember { mutableStateOf(defaultDir) }
    var bookmarks by remember { mutableStateOf(loadBookmarks(context)) }
    var query by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf(ApkFileCatalog.storageGranted(context)) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        granted = ApkFileCatalog.storageGranted(context)
        reload++
    }
    val requestStorageAccess: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            PermissionCenter.openAllFiles(context)
        } else {
            permissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = ApkFileCatalog.storageGranted(context)
                reload++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val listing by produceState<ApkFileCatalog.Listing?>(initialValue = null, current, reload) {
        value = null
        value = ApkFileCatalog.list(current)
    }

    val snapshot = listing
    val keyword = query.trim()

    Column(Modifier.fillMaxSize()) {
        PathCard(
            path = ApkFileCatalog.displayPath(current),
            canGoUp = current.parentFile != null,
            bookmarked = bookmarks.any { it.absolutePath == current.absolutePath },
            onToggleBookmark = {
                val path = current.absolutePath
                bookmarks = if (bookmarks.any { it.absolutePath == path }) {
                    bookmarks.filterNot { it.absolutePath == path }
                } else {
                    bookmarks + current
                }
                saveBookmarks(context, bookmarks)
            },
            onUp = { current.parentFile?.let { current = it } },
            onRefresh = {
                granted = ApkFileCatalog.storageGranted(context)
                reload++
            },
        )

        if (bookmarks.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                bookmarks.forEach { dir ->
                    Chip(
                        text = bookmarkLabel(dir),
                        selected = current.absolutePath == dir.absolutePath,
                        onClick = { current = dir },
                    )
                }
            }
        }

        SearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = "在当前目录里搜索 APK",
        )

        if (!granted) {
            PermissionHint(
                onRequest = { requestStorageAccess() },
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            val data = snapshot
            if (data == null) {
                item { BusyRow("正在读取目录…") }
                return@LazyColumn
            }

            if (!data.readable) {
                item {
                    EmptyState("无法读取这个目录")
                }
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Chip(
                            text = "去授权",
                            selected = true,
                            onClick = { requestStorageAccess() },
                        )
                        Chip(
                            text = "回到默认目录",
                            selected = false,
                            onClick = { current = defaultDir },
                        )
                    }
                }
                return@LazyColumn
            }

            val dirs = data.dirs.filter {
                keyword.isEmpty() || it.file.name.contains(keyword, ignoreCase = true)
            }
            val apks = data.apks.filter {
                keyword.isEmpty() || it.file.name.contains(keyword, ignoreCase = true)
            }

            if (dirs.isNotEmpty()) {
                item { GroupHeader("文件夹") }
                items(dirs, key = { "d:" + it.file.absolutePath }) { entry ->
                    BrowserRow(
                        title = entry.file.name,
                        subtitle = "文件夹",
                        isDir = true,
                        onClick = { current = entry.file },
                    )
                    RowDivider()
                }
            }

            if (apks.isNotEmpty()) {
                item { GroupHeader("APK 文件") }
                items(apks, key = { "f:" + it.file.absolutePath }) { entry ->
                    BrowserRow(
                        title = entry.file.name,
                        subtitle = readableSize(entry.size),
                        caption = if (entry.modified > 0L) formatDateTime(entry.modified) else null,
                        isDir = false,
                        onClick = { onPick(entry.file) },
                    )
                    RowDivider()
                }
            }

            if (dirs.isEmpty() && apks.isEmpty()) {
                item {
                    EmptyState(
                        if (keyword.isEmpty()) {
                            "这里没有子目录或 APK 文件，可返回上级目录再找找"
                        } else {
                            "没有匹配「$keyword」的目录或 APK"
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PathCard(
    path: String,
    canGoUp: Boolean,
    bookmarked: Boolean,
    onToggleBookmark: () -> Unit,
    onUp: () -> Unit,
    onRefresh: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "当前目录",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                path,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { onToggleBookmark() }
                .padding(8.dp),
        ) {
            Icon(
                if (bookmarked) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = if (bookmarked) "取消书签" else "添加书签",
                tint = if (bookmarked) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
        if (canGoUp) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onUp() }
                    .padding(8.dp),
            ) {
                Icon(
                    Icons.Rounded.ArrowUpward,
                    contentDescription = "上级目录",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { onRefresh() }
                .padding(8.dp),
        ) {
            Icon(
                Icons.Rounded.Refresh,
                contentDescription = "刷新",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun PermissionHint(onRequest: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f))
            .clickable { onRequest() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Key,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    "未授予「所有文件访问」"
                } else {
                    "未授予存储权限"
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "授权后才能浏览内部存储",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun BrowserRow(
    title: String,
    subtitle: String,
    isDir: Boolean,
    caption: String? = null,
    onClick: () -> Unit,
) {
    val miuix = LocalMiuix.current
    val badgeSize = if (miuix) 42 else 46
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(
                start = if (miuix) 16.dp else 20.dp,
                end = if (miuix) 16.dp else 20.dp,
                top = 10.dp,
                bottom = 10.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(badgeSize.dp)
                .clip(RoundedCornerShape(badgeSize.dp * 0.3f))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (isDir) Icons.Rounded.Folder else Icons.Rounded.Android,
                contentDescription = null,
                tint = if (isDir) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.size((badgeSize * 0.52f).dp),
            )
        }
        Spacer(Modifier.width(if (miuix) 14.dp else 16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                if (caption.isNullOrBlank()) subtitle else subtitle + " · " + caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isDir) {
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private const val BOOKMARK_PREFS = "xp_apk_bookmarks"
private const val BOOKMARK_KEY = "paths"

private fun loadBookmarks(context: Context): List<File> =
    context.getSharedPreferences(BOOKMARK_PREFS, Context.MODE_PRIVATE)
        .getString(BOOKMARK_KEY, "")
        .orEmpty()
        .split('\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { File(it) }
        .distinctBy { it.absolutePath }

private fun saveBookmarks(context: Context, bookmarks: List<File>) {
    context.getSharedPreferences(BOOKMARK_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(BOOKMARK_KEY, bookmarks.joinToString("\n") { it.absolutePath })
        .apply()
}

private fun bookmarkLabel(dir: File): String {
    @Suppress("DEPRECATION")
    val root = Environment.getExternalStorageDirectory()
    if (dir.absolutePath == root.absolutePath) return "内部存储"
    return dir.name.ifBlank { ApkFileCatalog.displayPath(dir) }
}
