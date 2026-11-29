package io.xpatch.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ExitInfoCollector {

    private const val PREFIX = "exit-"
    private const val MAX_PER_QUERY = 32
    private val USAGE_STATS_PERMISSION = "android.permission.PACKAGE_USAGE_STATS"

    fun hasUsageAccess(context: Context): Boolean =
        runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager
                ?: return false
            val mode = appOps.unsafeCheckOpNoThrow(
                android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
            mode == android.app.AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)

    fun collect(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val formatter = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
        val seen = HashSet<String>()
        val sources = collectablePackages(appContext) + listOf(null)
        sources.forEach { pkg ->
            val infos = runCatching {
                manager.getHistoricalProcessExitReasons(pkg, 0, MAX_PER_QUERY)
            }.getOrNull() ?: return@forEach
            infos.forEach { info ->
                harvest(appContext, info, pkg, formatter, seen)
            }
        }
    }

    private fun collectablePackages(context: Context): List<String> {
        if (!hasUsageAccess(context)) return emptyList()
        val patched = runCatching {
            PatchHistoryStore(context).list().map { it.packageName }
        }.getOrDefault(emptyList())
        return patched.distinct().filter { it.isNotBlank() }
    }

    private fun harvest(
        context: Context,
        info: ApplicationExitInfo,
        pkg: String?,
        formatter: SimpleDateFormat,
        seen: MutableSet<String>,
    ) {
        val reason = when (info.reason) {
            ApplicationExitInfo.REASON_CRASH -> "crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
            ApplicationExitInfo.REASON_ANR -> "anr"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
            else -> return
        }
        val key = listOf(pkg ?: "", info.timestamp, info.pid).joinToString(":")
        if (!seen.add(key)) return
        val name = buildString {
            append(formatter.format(Date(info.timestamp)))
            append('-')
            append(PREFIX)
            append(reason)
            append('-')
            append(info.pid)
            if (!pkg.isNullOrBlank()) {
                append('-')
                append(pkg.replace('/', '_'))
            }
            append(".txt")
        }
        val body = readTrace(info, pkg) ?: return
        CrashStore.writeExitRecord(context, name, body)
    }

    private fun readTrace(info: ApplicationExitInfo, pkg: String?): String? = runCatching {
        val header = buildString {
            append("package=")
            append(pkg ?: "self")
            append('\n')
            append("pid=")
            append(info.pid)
            append('\n')
            append("reason=")
            append(info.reason)
            append('\n')
            append("description=")
            append(info.description ?: "")
            append('\n')
            append("importance=")
            append(info.importance)
            append('\n')
            append("timestamp=")
            append(info.timestamp)
            append('\n')
        }
        val stream = info.traceInputStream ?: return@runCatching header
        stream.use { input ->
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).useLines { lines ->
                header + lines.joinToString("\n")
            }
        }
    }.getOrNull()
}
