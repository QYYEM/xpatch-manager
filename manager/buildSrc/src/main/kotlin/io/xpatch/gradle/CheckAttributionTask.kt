package io.xpatch.gradle

import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "只做署名与归属断言，没有可缓存的输出")
abstract class CheckAttributionTask : DefaultTask() {

    @get:Internal
    abstract val rootDir: DirectoryProperty

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val licenseFile: RegularFileProperty

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val acknowledgementsFile: RegularFileProperty

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val toolsDir: DirectoryProperty

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val signAssetsDir: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val scanSources: ConfigurableFileCollection

    @get:Input
    abstract val strict: Property<Boolean>

    private val requiredAcknowledgements = listOf(
        "FPA", "LSPatch", "NPatch", "LSPosed", "Dobby", "LSPlant",
        "XposedBridge", "libxposed", "AndroidLiquidGlass", "Miuix", "Shizuku",
    )

    private val evasionPattern = Regex("\"xp\"\\s*\\+\\s*\"t/\"")

    @TaskAction
    fun check() {
        val root = rootDir.get().asFile
        val problems = mutableListOf<String>()

        val license = licenseFile.orNull?.asFile
        if (license == null || !license.isFile) problems += "缺失: LICENSE"

        val ack = acknowledgementsFile.orNull?.asFile?.takeIf { it.isFile }
        val ackText = ack?.let { readTextOrEmpty(it) }.orEmpty()
        if (ack == null) problems += "缺失: docs/ACKNOWLEDGEMENTS.md"
        if (ack != null) {
            requiredAcknowledgements.forEach { token ->
                if (!ackText.contains(token, ignoreCase = true)) problems += "致谢清单缺少: $token"
            }
        }

        val tools = toolsDir.orNull?.asFile
        if (tools != null && tools.isDirectory) {
            val scrubbers = tools.listFiles { file ->
                file.isFile && Regex("check-namespace|verify-assets").containsMatchIn(file.name)
            }.orEmpty()
            scrubbers.forEach { problems += "存在清痕脚本（应删除）: tools/${it.name}" }
        }

        scanSources.files.sortedBy { it.path }.forEach { file ->
            if (evasionPattern.containsMatchIn(readTextOrEmpty(file))) {
                val relative = runCatching { file.relativeTo(root).invariantSeparatorsPath }.getOrDefault(file.name)
                problems += "发现规避式拼接: $relative"
            }
        }

        val sign = signAssetsDir.orNull?.asFile
        if (sign != null && sign.isDirectory) {
            val dirs = sign.listFiles { file ->
                file.isDirectory && Regex("fpa|npatch|lspatch|^np$").containsMatchIn(file.name)
            }.orEmpty()
            dirs.forEach { dir ->
                if (ackText.contains(dir.name, ignoreCase = true)) {
                    logger.lifecycle("attribution: 已声明的兼容签名 assets/xp/sign/${dir.name}")
                } else {
                    problems += "未声明出处的签名材料: assets/xp/sign/${dir.name}"
                }
            }
        }

        if (problems.isEmpty()) {
            logger.lifecycle("attribution check passed")
            return
        }
        problems.forEach { logger.warn("attribution: $it") }
        if (strict.get()) {
            throw GradleException("attribution check failed: ${problems.size}")
        }
        logger.lifecycle("attribution check: ${problems.size} 项待处理（advisory 模式）")
    }

    private fun readTextOrEmpty(file: File): String =
        runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
}
