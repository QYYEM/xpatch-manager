package io.xpatch.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashCatalog {

    private const val ROOT_DIR = "crash"
    private const val OWN_DIR = "own"
    private const val HOST_DIR = "host"
    private const val XPCR_SUFFIX = ".xpcr"
    private const val STAMP_PATTERN = "yyyyMMdd-HHmmss-SSS"
    private const val TIME_PATTERN = "MM-dd HH:mm:ss.SSS"

    private val MILLIS_PREFIX = Regex("^(\\d{13})-")
    private val STAMP_PREFIX = Regex("^(\\d{8}-\\d{6}-\\d{3})-")

    data class Usage(
        val ownCount: Int,
        val ownBytes: Long,
        val hostCount: Int,
        val hostBytes: Long,
    ) {
        val count: Int get() = ownCount + hostCount
        val bytes: Long get() = ownBytes + hostBytes
        val empty: Boolean get() = count == 0
    }

    fun root(context: Context): File = File(context.noBackupFilesDir, ROOT_DIR)

    fun ownRoot(context: Context): File = File(root(context), OWN_DIR)

    fun hostRoot(context: Context): File = File(root(context), HOST_DIR)

    fun load(context: Context): List<CrashReport> {
        val autoRemoved = CrashStore.autoRemovedNames(context)
        return CrashStore.crashFiles(context)
            .map { file -> marked(read(file), file.name, autoRemoved) }
            .sortedByDescending { timeOf(it) }
    }

    private fun marked(report: CrashReport, name: String, autoRemoved: Set<String>): CrashReport =
        if (report is CrashReport.Parsed && autoRemoved.contains(name)) {
            report.copy(autoRemoved = true)
        } else {
            report
        }

    fun read(file: File): CrashReport {
        val path = file.path
        val bytes = runCatching { file.readBytes() }.getOrElse { error ->
            return CrashReport.Unreadable(path, "读取失败：" + (error.message ?: "未知错误"))
        }
        if (!file.name.endsWith(XPCR_SUFFIX)) {
            return CrashReport.OwnText(path, timeOfPath(path), String(bytes, Charsets.UTF_8))
        }
        return XpcrParser.parse(bytes, path)
    }

    fun timeOf(report: CrashReport): Long =
        if (report.timeMillis > 0L) report.timeMillis else timeOfPath(report.path)

    fun timeOfPath(path: String): Long {
        val name = path.replace('\\', '/').substringAfterLast('/')
        MILLIS_PREFIX.find(name)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
        STAMP_PREFIX.find(name)?.groupValues?.getOrNull(1)?.let { stamp ->
            runCatching { SimpleDateFormat(STAMP_PATTERN, Locale.US).parse(stamp)?.time }
                .getOrNull()?.let { return it }
        }
        return runCatching { File(path).lastModified() }.getOrDefault(0L)
    }

    fun timeText(millis: Long): String = if (millis <= 0L) {
        "时间未知"
    } else {
        SimpleDateFormat(TIME_PATTERN, Locale.US).format(Date(millis))
    }

    fun hostPackageOf(path: String): String? {
        val marker = "/" + ROOT_DIR + "/" + HOST_DIR + "/"
        val normalized = path.replace('\\', '/')
        val index = normalized.indexOf(marker)
        if (index < 0) return null
        return normalized.substring(index + marker.length).substringBefore('/').takeIf { it.isNotBlank() }
    }

    fun isOwn(path: String): Boolean = hostPackageOf(path) == null

    fun usage(context: Context): Usage {
        var ownCount = 0
        var ownBytes = 0L
        var hostCount = 0
        var hostBytes = 0L
        CrashStore.crashFiles(context).forEach { file ->
            val size = runCatching { file.length() }.getOrDefault(0L)
            if (isOwn(file.path)) {
                ownCount++
                ownBytes += size
            } else {
                hostCount++
                hostBytes += size
            }
        }
        return Usage(ownCount, ownBytes, hostCount, hostBytes)
    }

    fun signalName(signal: Long): String = when (signal) {
        4L -> "SIGILL"
        5L -> "SIGTRAP"
        6L -> "SIGABRT"
        7L -> "SIGBUS"
        8L -> "SIGFPE"
        11L -> "SIGSEGV"
        16L -> "SIGSTKFLT"
        31L -> "SIGSYS"
        else -> "SIG" + signal
    }

    fun abiName(abi: Int): String = when (abi) {
        1 -> "arm64"
        2 -> "armv7"
        3 -> "x86_64"
        else -> "未知 ABI"
    }

    fun moduleKindName(kind: Int): String = when (kind) {
        1 -> "hook_core"
        2 -> "模块"
        3 -> "系统"
        else -> "其它"
    }

    fun crumbText(crumb: XpcrCrumb, crashMillis: Long): String = crumbMark(crumb, crashMillis) +
        " · kind " + crumb.kind + " · code " + crumb.code + crumbPayload(crumb)

    private fun crumbMark(crumb: XpcrCrumb, crashMillis: Long): String {
        val delta = crumb.timeMillis - crashMillis
        return when {
            crashMillis <= 0L -> timeText(crumb.timeMillis)
            delta <= 0L -> "-" + seconds(-delta) + "s"
            else -> "+" + seconds(delta) + "s"
        }
    }

    private fun crumbPayload(crumb: XpcrCrumb): String =
        if (crumb.payload != 0L) " · payload " + hex(crumb.payload) else ""

    fun hex(value: Long): String = "0x" + java.lang.Long.toHexString(value)

    fun frameText(frame: ResolvedFrame): String {
        val module = frame.packageName.ifBlank {
            if (frame.mapped) moduleKindName(frame.kind) else "未映射"
        }
        val offset = if (frame.mapped) " + " + hex(frame.offset) else ""
        return module + offset + " · pc " + hex(frame.pc)
    }

    private fun seconds(deltaMillis: Long): String =
        String.format(Locale.US, "%.1f", deltaMillis / 1000.0)
}
