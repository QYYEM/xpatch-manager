package io.xpatch.gradle

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject

@DisableCachingByDefault(because = "只读产物做反痕迹体检，没有可缓存的输出")
abstract class VerifyObfuscationTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: RegularFileProperty

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourceApk: RegularFileProperty

    @get:Input
    abstract val withZipfp: Property<Boolean>

    @get:Input
    abstract val auditLegacy: Property<Boolean>

    @get:Internal
    abstract val zipfpScriptPath: Property<String>

    @get:Internal
    abstract val pythonPath: Property<String>

    @get:Inject
    abstract val execOps: ExecOperations

    private data class Entry(
        val index: Int,
        val name: String,
        val dosDate: Int,
        val dosTime: Int,
        val method: Int,
        val flags: Int,
        val crc: Long,
        val size: Long,
        val packed: Long,
    )

    private val latin1: Charset = Charsets.ISO_8859_1
    private val utf8 = Charsets.UTF_8
    private val utf16le: Charset = Charsets.UTF_16LE
    private val layoutRegex = Regex("""^assets/[0-9a-f]{8}/[0-9a-z]{10,14}\.(dat|bin|json|so)$""")
    private val configRegex = Regex("""^assets/[0-9a-f]{8}/[0-9a-z]{10,14}\.(dat|bin|json)$""")
    private val legacyRegex = Regex("""^(xp/|assets/xposed_init)""")

    @TaskAction
    fun verify() {
        val apkFile = apk.get().asFile
        if (!apkFile.isFile) throw GradleException("verifyObfuscation 找不到 APK：${apkFile.absolutePath}")
        val sourceFile = sourceApk.orNull?.asFile?.takeIf { it.isFile }
        if (sourceApk.isPresent && sourceFile == null) {
            throw GradleException("verifyObfuscation 源包不是文件：${sourceApk.get().asFile.absolutePath}")
        }

        val entries = readCentralDirectory(apkFile)
        if (entries.isEmpty()) {
            throw GradleException("verifyObfuscation: APK 里一个条目都没有，无法体检：${apkFile.absolutePath}")
        }

        logger.lifecycle("")
        logger.lifecycle("XPatch 产物反痕迹体检（离线 / 只读）")
        logger.lifecycle("  APK    : ${apkFile.absolutePath}  (${formatSize(apkFile.length())})")
        if (sourceFile != null) logger.lifecycle("  源包   : ${sourceFile.absolutePath}")
        logger.lifecycle("  条目数 : ${entries.size}")

        val entryNames = entries.map { it.name }.toHashSet()
        val isInjected = BooleanArray(entries.size) { false }

        val hasLayoutEntry = entries.any { layoutRegex.matches(it.name) }
        val legacyCount = entries.count { legacyRegex.containsMatchIn(it.name) }
        val legacy = !hasLayoutEntry && legacyCount > 0 && !auditLegacy.get()

        if (legacy) {
            logger.lifecycle("")
            logger.lifecycle("  布局   : 旧命名（xp/* 共 $legacyCount 项）—— 注入路径混淆开关处于关闭状态")
            logger.lifecycle("           反痕迹判据不适用，逐项标 N/A；本任务仅作回归对照用。")
        }

        val failures = mutableListOf<String>()
        val notApplicable = mutableListOf<String>()
        fun writeNote(text: String) = logger.lifecycle("        $text")
        fun writeSection(title: String) {
            logger.lifecycle("")
            logger.lifecycle("[$title]")
        }
        fun writeCheck(name: String, ok: Boolean) {
            if (legacy) {
                logger.lifecycle("  N/A   $name（旧命名布局，本项不适用）")
                notApplicable += name
                return
            }
            if (ok) logger.lifecycle("  PASS  $name") else {
                logger.lifecycle("  FAIL  $name")
                failures += name
            }
        }

        ZipFile(apkFile).use { zip ->
            fun entryBytes(name: String): ByteArray? {
                val entry = zip.getEntry(name) ?: return null
                return zip.getInputStream(entry).use { stream ->
                    val out = ByteArrayOutputStream()
                    stream.copyTo(out)
                    out.toByteArray()
                }
            }
            fun stampOfName(name: String): String? {
                val entry = zip.getEntry(name) ?: return null
                return formatTime(entry.time)
            }

            writeSection("1. 条目表（zip 顺序，共 ${entries.size} 项）")
            entries.forEach { entry ->
                logger.lifecycle(
                    String.format(
                        "  %4d  %-64s  %-19s  %-8s  %12d",
                        entry.index, entry.name, formatDosTime(entry.dosDate, entry.dosTime),
                        methodName(entry.method), entry.size,
                    )
                )
            }

            writeSection("2. 条目名反痕迹（xp/ xpatch npatch lspatch fpa/ assets/xposed_init）")
            val badPatterns = listOf("xp/", "xpatch", "npatch", "lspatch", "fpa/", "assets/xposed_init")
            val badHits = entries.mapNotNull { entry ->
                val hit = badPatterns.firstOrNull { entry.name.contains(it, ignoreCase = true) }
                if (hit == null) null else entry.name to hit
            }
            if (badHits.isEmpty()) {
                writeNote("扫描 ${entries.size} 个条目名，无命中")
            } else {
                badHits.take(25).forEach { (name, pattern) -> writeNote("命中「$pattern」：$name") }
                if (badHits.size > 25) writeNote("... 另有 ${badHits.size - 25} 个条目命中，略")
            }
            writeCheck("条目名不含已知框架前缀", badHits.isEmpty())

            writeSection("3. 清单（AndroidManifest.xml）原始字节")
            val manifestBytes = entryBytes("AndroidManifest.xml")
            if (manifestBytes == null) {
                writeNote("条目表里没有 AndroidManifest.xml")
                writeCheck("清单里不含 io.xpatch / xpatch / io/xpatch", false)
            } else {
                writeNote("AndroidManifest.xml ${formatSize(manifestBytes.size.toLong())}")
                val sourceTokens = mutableListOf<String>()
                if (sourceFile != null) {
                    runCatching {
                        ZipFile(sourceFile).use { srcZip ->
                            val srcEntry = srcZip.getEntry("AndroidManifest.xml")
                            if (srcEntry != null) {
                                val srcBytes = srcZip.getInputStream(srcEntry).use { it.readBytes() }
                                listOf(utf8, utf16le).forEach { enc ->
                                    val decoded = String(srcBytes, enc)
                                    Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")
                                        .findAll(decoded)
                                        .forEach { match ->
                                            if (match.value !in sourceTokens) sourceTokens += match.value
                                        }
                                }
                            }
                        }
                    }
                }
                val filteredTokens = sourceTokens.filter { it.length >= 8 && it.split('.').size >= 3 }
                if (filteredTokens.isNotEmpty()) {
                    writeNote("已从源包清单掩掉 ${filteredTokens.size} 个自身标识：${filteredTokens.joinToString(", ")}")
                }
                val manifestHits = mutableListOf<String>()
                listOf("UTF-8" to utf8, "UTF-16LE" to utf16le).forEach { (encName, enc) ->
                    var masked = String(manifestBytes, enc)
                    filteredTokens.forEach { token -> masked = masked.replace(token, "#".repeat(token.length)) }
                    listOf("io.xpatch", "xpatch", "io/xpatch").forEach { pattern ->
                        val count = Regex(Regex.escape(pattern)).findAll(masked).count()
                        if (count > 0) {
                            manifestHits += "命中「$pattern」 编码=$encName 次数=$count"
                        }
                    }
                }
                manifestHits.forEach { writeNote(it) }
                if (manifestHits.isEmpty()) writeNote("3 个关键词 × 2 种编码均未命中（已排除源包自身标识）")
                writeCheck("清单里不含 io.xpatch / xpatch / io/xpatch", manifestHits.isEmpty())
            }

            writeSection("4. 内容反痕迹（*.dex / *.so / assets/**）")
            val contentNeedles = listOf("io.xpatch.stub.AppEntry", "io/xpatch/stub/AppEntry")
            val contentHits = mutableListOf<String>()
            var scannedCount = 0
            var scannedBytes = 0L
            entries.forEach { entry ->
                val isAsset = entry.name.startsWith("assets/", ignoreCase = true)
                val isDex = Regex("(?i)\\.dex$").containsMatchIn(entry.name)
                val isSo = Regex("(?i)\\.so$").containsMatchIn(entry.name)
                if (!(isAsset || isDex || isSo)) return@forEach
                val bytes = runCatching { entryBytes(entry.name) }.getOrNull() ?: run {
                    writeNote("跳过（解压失败）：${entry.name}")
                    return@forEach
                }
                scannedCount++
                scannedBytes += bytes.size
                val hay = String(bytes, latin1)
                contentNeedles.forEach { needle ->
                    listOf("UTF-8" to utf8, "UTF-16LE" to utf16le).forEach { (encName, enc) ->
                        findText(hay, enc, needle, 2).forEach { offset ->
                            contentHits += "命中「$needle」 条目=${entry.name} 编码=$encName 偏移=0x${offset.toString(16)}"
                        }
                    }
                }
            }
            writeNote("扫描 $scannedCount 个条目 / ${formatSize(scannedBytes)}")
            contentHits.forEach { writeNote(it) }
            if (contentHits.isEmpty()) writeNote("2 个关键词 × 2 种编码均未命中")
            writeCheck("内容里不含 io.xpatch.stub.AppEntry", contentHits.isEmpty())

            writeSection("5. 注入条目元数据（DOS 时间戳 / 在 zip 里的位置）")
            val injectPattern = layoutRegex
            val injected = mutableListOf<Entry>()
            var injectSource = "候选正则"
            entries.forEach { entry ->
                if (injectPattern.matches(entry.name)) {
                    injected += entry
                    isInjected[entry.index] = true
                }
            }
            if (injected.isEmpty()) {
                entries.forEach { entry ->
                    if (legacyRegex.containsMatchIn(entry.name)) {
                        injected += entry
                        isInjected[entry.index] = true
                    }
                }
                if (injected.isNotEmpty()) injectSource = "旧前缀 xp/（说明仍是未混淆产物）"
            }
            val addedNames = mutableListOf<String>()
            if (sourceFile != null) {
                val srcEntries = readCentralDirectory(sourceFile)
                val srcNames = srcEntries.map { it.name }.toHashSet()
                entries.forEach { entry ->
                    if (entry.name in srcNames) return@forEach
                    addedNames += entry.name
                    if (Regex("""^classes[0-9]*\.dex$""").matches(entry.name)) return@forEach
                    if (!isInjected[entry.index]) {
                        injected += entry
                        isInjected[entry.index] = true
                    }
                }
                if (addedNames.isNotEmpty() && injectSource == "候选正则" && injected.isNotEmpty()) {
                    injectSource = "候选正则 + 与源包的差集"
                }
            }

            if (injected.isEmpty()) {
                writeNote("既没有 assets/<hex8>/... 形状的条目，也没有 xp/ 旧前缀条目")
                writeCheck("注入条目 DOS 时间戳等于真实条目众数", false)
                writeCheck("注入条目未形成结束于末尾的连续区间", false)
            } else {
                writeNote("注入条目 ${injected.size} 项（来源：$injectSource）")
                injected.take(20).forEach { entry ->
                    writeNote("  #${entry.index}  ${entry.name}  ${formatDosTime(entry.dosDate, entry.dosTime)}")
                }
                if (injected.size > 20) writeNote("  ... 另有 ${injected.size - 20} 项，略")

                val refStamps = mutableMapOf<String, Int>()
                entries.forEach { entry ->
                    if (isInjected[entry.index]) return@forEach
                    val stamp = stampOfName(entry.name) ?: return@forEach
                    refStamps[stamp] = (refStamps[stamp] ?: 0) + 1
                }
                val modeText = refStamps.maxByOrNull { it.value }?.key
                val modeHits = if (modeText != null) refStamps[modeText] ?: 0 else 0
                val stampMismatch: Int
                if (modeText == null) {
                    writeNote("没有任何非注入条目可作参照，时间戳判据跳过")
                    stampMismatch = 0
                } else {
                    var mismatch = 0
                    var counted = 0
                    injected.forEach { entry ->
                        val stamp = stampOfName(entry.name) ?: return@forEach
                        counted++
                        if (stamp != modeText) mismatch++
                    }
                    writeNote("真实条目众数时间戳 = $modeText（$modeHits / ${refStamps.size} 种取值里最多）")
                    writeNote("注入条目时间戳 $counted 项，与众数不同的 $mismatch 项（各注入条目取值见上表）")
                    stampMismatch = mismatch
                }
                writeCheck("注入条目时间戳等于真实条目众数（.NET LastWriteTime）", stampMismatch == 0)

                val maxInjectedIndex = injected.maxOf { it.index }
                val afterCount = entries.count { it.index > maxInjectedIndex && !isInjected[it.index] }
                val sortedIdx = injected.map { it.index }.sorted()
                var contiguous = true
                for (i in 1 until sortedIdx.size) {
                    if (sortedIdx[i] != sortedIdx[i - 1] + 1) {
                        contiguous = false
                        break
                    }
                }
                val endsAtLast = sortedIdx.isNotEmpty() && sortedIdx.last() == entries.size - 1
                val tailAppend = contiguous && endsAtLast
                writeNote("注入条目序号 ${sortedIdx.joinToString(",")}；连续=$contiguous，结束于末尾=$endsAtLast")
                writeNote("最后一个注入条目是 #$maxInjectedIndex / 共 ${entries.size} 项；其后还有 $afterCount 个非注入条目")
                writeCheck("注入条目未形成结束于末尾的连续区间", !tailAppend)
            }

            writeSection("6. 布局自洽（config 的 res_* 键与条目表）")
            var configEntry: Entry? = null
            var configText: String? = null
            entries.forEach { entry ->
                if (configEntry != null) return@forEach
                if (!configRegex.matches(entry.name)) return@forEach
                val bytes = runCatching { entryBytes(entry.name) }.getOrNull() ?: return@forEach
                if (bytes.size > 1024 * 1024) return@forEach
                val text = String(bytes, latin1)
                if (!text.trimStart().startsWith("{")) return@forEach
                if (!text.contains("res_cfg")) return@forEach
                configEntry = entry
                configText = text
            }

            if (configEntry == null) {
                if ("xp/config.json" in entryNames) {
                    writeNote("没有 assets/<hex8>/... 形状的 config；但存在 xp/config.json（= 未混淆的老产物）")
                } else {
                    writeNote("候选正则扫遍条目表，没有找到以 { 开头且含 res_cfg 的 config")
                }
                writeCheck("config 能解析出 res_cfg / res_core / res_boot_dex / res_factory", false)
                writeCheck("res_cfg 匹配布局发现正则", false)
                writeCheck("res_* 指向的条目都在条目表里", false)
                writeCheck("res_boot_dex 是 classes*.dex", false)
            } else {
                writeNote("config 候选：${configEntry.name}  (${formatSize(configEntry.size)})")
                val configObj = configText?.let { parseFlatJson(it) }
                if (configObj == null) writeNote("JSON 解析失败或不是合法 JSON")

                val requiredKeys = listOf("res_cfg", "res_core", "res_boot_dex", "res_factory")
                val missing = requiredKeys.filter { key ->
                    val value = configObj?.get(key)
                    value == null || value.isBlank()
                }
                if (configObj != null) {
                    requiredKeys.forEach { key ->
                        configObj[key]?.let { writeNote(key.padEnd(14) + "= " + it) }
                    }
                }
                if (missing.isNotEmpty()) writeNote("缺少键：${missing.joinToString(", ")}")
                writeCheck("config 能解析出 res_cfg / res_core / res_boot_dex / res_factory", missing.isEmpty())

                val cfgSelf = configObj?.get("res_cfg").orEmpty()
                val cfgSelfOk = configRegex.matches(cfgSelf)
                if (!cfgSelfOk) writeNote("res_cfg = \"$cfgSelf\"（要求匹配 ^assets/[0-9a-f]{8}/[0-9a-z]{10,14}\\.(dat|bin|json)$）")
                writeCheck("res_cfg 匹配布局发现正则", cfgSelfOk)

                val pathMissing = mutableListOf<String>()
                var pathChecked = 0
                configObj?.forEach { (name, value) ->
                    if (!name.startsWith("res_")) return@forEach
                    if (!value.contains('/')) return@forEach
                    pathChecked++
                    if (name == "res_dir") {
                        val prefix = value.trimEnd('/') + "/"
                        val prefixFound = entryNames.any { it.startsWith(prefix) }
                        if (!prefixFound) {
                            pathMissing += "$name=$value（目录下没有任何条目）"
                            writeNote("目录下没有任何条目：$name=$value")
                        }
                        return@forEach
                    }
                    if (value !in entryNames) {
                        pathMissing += "$name=$value"
                        writeNote("条目表里没有：$name=$value")
                    }
                }
                if (pathChecked == 0) writeNote("config 里没有路径形状的 res_* 值")
                writeCheck("res_* 指向的条目都在条目表里", pathChecked > 0 && pathMissing.isEmpty())

                val boot = configObj?.get("res_boot_dex").orEmpty()
                val bootOk = Regex("""^classes[0-9]*\.dex$""").matches(boot) && boot in entryNames
                if (!bootOk) writeNote("res_boot_dex = \"$boot\"（要求 classes*.dex 且存在于条目表）")
                writeCheck("res_boot_dex 是 classes*.dex", bootOk)
            }

            if (sourceFile != null) {
                writeSection("7. 与源包对比（新增条目 = 注入集合）")
                val srcEntries = readCentralDirectory(sourceFile)
                writeNote("源包条目数 ${srcEntries.size}，产物条目数 ${entries.size}，新增 ${addedNames.size} 项")
                if (addedNames.isEmpty()) {
                    writeNote("产物与源包的条目名完全相同（可能根本没注入）")
                    writeCheck("产物相对源包有新增条目", false)
                } else {
                    addedNames.forEach { name ->
                        val mark = if (Regex("""^classes[0-9]*\.dex$""").matches(name)) {
                            "   （引导桩，必须留在根目录）"
                        } else ""
                        writeNote("+ $name$mark")
                    }
                    writeCheck("产物相对源包有新增条目", true)
                }
            } else {
                writeSection("7. 与源包对比（跳过：未给 -Source）")
                writeNote("给了源包时会打印条目名差集，即注入集合")
            }
        }

        if (withZipfp.get()) {
            val script = zipfpScriptPath.orNull?.takeIf { it.isNotBlank() }?.let(::File)
            val python = pythonPath.orNull?.takeIf { it.isNotBlank() }
            if (script == null || !script.isFile) {
                throw GradleException(
                    "verifyObfuscation 开启了 withZipfp，但找不到 zipfp 脚本：" +
                        "${script?.absolutePath ?: "(未配置 xp.verifyObfuscation.zipfp)"}"
                )
            }
            if (python == null) {
                throw GradleException("verifyObfuscation 开启了 withZipfp，但找不到 python")
            }
            logger.lifecycle("")
            val out = ByteArrayOutputStream()
            val result = execOps.exec { spec ->
                spec.isIgnoreExitValue = true
                spec.commandLine(python, script.absolutePath, apkFile.absolutePath)
                spec.standardOutput = out
                spec.errorOutput = out
            }
            if (result.exitValue == 0) {
                logger.lifecycle("  参考 zipfp : " + out.toString(Charsets.UTF_8.name()).trim())
            } else {
                logger.lifecycle("  参考 zipfp : python 调用失败（跳过）")
            }
        }

        logger.lifecycle("")
        if (legacy) {
            logger.lifecycle("RESULT: N/A (legacy layout)")
            logger.lifecycle("        旧命名条目 $legacyCount 项；反痕迹判据 ${notApplicable.size} 项不适用")
            return
        }
        if (failures.isEmpty()) {
            logger.lifecycle("RESULT: PASS")
            return
        }
        throw GradleException(
            "verifyObfuscation 失败（${failures.size} 项）：\n" + failures.joinToString("\n") { "  - $it" }
        )
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xff) or ((data[offset + 1].toInt() and 0xff) shl 8)

    private fun u32(data: ByteArray, offset: Int): Long =
        (data[offset].toLong() and 0xff) or
            ((data[offset + 1].toLong() and 0xff) shl 8) or
            ((data[offset + 2].toLong() and 0xff) shl 16) or
            ((data[offset + 3].toLong() and 0xff) shl 24)

    private fun readCentralDirectory(file: File): List<Entry> {
        val list = mutableListOf<Entry>()
        val length = file.length()
        if (length < 22) throw GradleException("verifyObfuscation: 文件太小，不是 zip：${file.absolutePath}")
        val tailLen = minOf(66000L, length).toInt()
        RandomAccessFile(file, "r").use { channel ->
            val tail = ByteArray(tailLen)
            channel.seek(length - tailLen)
            channel.readFully(tail)
            var eocd = -1
            for (i in tailLen - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                    tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
                ) {
                    eocd = i
                    break
                }
            }
            if (eocd < 0) throw GradleException("verifyObfuscation: 找不到 EOCD（不是 zip 或被截断）：${file.absolutePath}")
            val count = u16(tail, eocd + 10)
            val cdSize = u32(tail, eocd + 12)
            val cdOffset = u32(tail, eocd + 16)
            if (cdOffset == 0xFFFFFFFFL || count == 65535) {
                throw GradleException("verifyObfuscation: ZIP64 中央目录不受支持，请用 unzip -l 人工核对：${file.absolutePath}")
            }
            val cd = ByteArray(cdSize.toInt())
            channel.seek(cdOffset)
            channel.readFully(cd)
            var pos = 0
            var index = 0
            while (pos + 46 <= cd.size) {
                val sig = u32(cd, pos)
                if (sig != 0x02014B50L) break
                val flags = u16(cd, pos + 8)
                val method = u16(cd, pos + 10)
                val dosTime = u16(cd, pos + 12)
                val dosDate = u16(cd, pos + 14)
                val crc = u32(cd, pos + 16)
                val compSize = u32(cd, pos + 20)
                val uncompSize = u32(cd, pos + 24)
                val nameLen = u16(cd, pos + 28)
                val extraLen = u16(cd, pos + 30)
                val commentLen = u16(cd, pos + 32)
                val name = String(cd, pos + 46, nameLen, utf8)
                list += Entry(index, name, dosDate, dosTime, method, flags, crc, uncompSize, compSize)
                index++
                pos += 46 + nameLen + extraLen + commentLen
            }
        }
        return list
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format("%.2f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun formatDosTime(dosDate: Int, dosTime: Int): String {
        if (dosDate <= 0) return "(无)"
        val year = 1980 + ((dosDate shr 9) and 0x7F)
        val month = (dosDate shr 5) and 0x0F
        val day = dosDate and 0x1F
        val hour = (dosTime shr 11) and 0x1F
        val minute = (dosTime shr 5) and 0x3F
        val second = (dosTime and 0x1F) * 2
        return String.format("%04d-%02d-%02d %02d:%02d:%02d", year, month, day, hour, minute, second)
    }

    private fun formatTime(millis: Long): String =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(millis))

    private fun methodName(method: Int): String = when (method) {
        0 -> "stored"
        8 -> "deflate"
        12 -> "bzip2"
        14 -> "lzma"
        93 -> "zstd"
        else -> "method=$method"
    }

    private fun findText(haystack: String, enc: Charset, text: String, max: Int): List<Int> {
        val result = mutableListOf<Int>()
        if (haystack.isEmpty()) return result
        val needle = String(text.toByteArray(enc), latin1)
        if (needle.isEmpty()) return result
        var idx = haystack.indexOf(needle)
        while (idx >= 0 && result.size < max) {
            result += idx
            val next = idx + 1
            if (next >= haystack.length) break
            idx = haystack.indexOf(needle, next)
        }
        return result
    }

    private val jsonStringPair = Regex("\"([^\"\\\\]+)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")

    private fun parseFlatJson(text: String): Map<String, String>? {
        val trimmed = text.trimStart()
        if (!trimmed.startsWith("{")) return null
        return jsonStringPair.findAll(text).associate { match ->
            match.groupValues[1] to match.groupValues[2]
        }
    }
}
