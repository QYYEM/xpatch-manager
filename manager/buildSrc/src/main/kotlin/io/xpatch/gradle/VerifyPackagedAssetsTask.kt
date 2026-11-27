package io.xpatch.gradle

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "只做打包资产断言，没有可缓存的输出")
abstract class VerifyPackagedAssetsTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val generatedAssetsDir: DirectoryProperty

    @get:Input
    abstract val assetNames: ListProperty<String>

    @TaskAction
    fun verify() {
        val apkFile = apk.get().asFile
        if (!apkFile.isFile) throw GradleException("verifyPackagedAssets 找不到 APK：${apkFile.absolutePath}")

        val genDir = generatedAssetsDir.get().asFile
        if (!genDir.isDirectory) {
            throw GradleException("verifyPackagedAssets 生成资产目录不存在：${genDir.absolutePath}")
        }

        val problems = mutableListOf<String>()
        val names = assetNames.get()

        ZipFile(apkFile).use { zip ->
            names.forEach { name ->
                val entryPath = "assets/xp/" + name
                val entry = zip.getEntry(entryPath)
                if (entry == null) {
                    problems += "APK 里缺少 $entryPath"
                    return@forEach
                }
                val entrySha = sha256Bytes(zip.getInputStream(entry).use { it.readBytes() })
                val genFile = File(genDir, name)
                if (!genFile.isFile) {
                    problems += "生成目录里缺少 $name：${genFile.absolutePath}"
                    return@forEach
                }
                val genSha = XpStubDex.sha256(genFile)
                if (entrySha != genSha) {
                    problems += "$entryPath SHA256 ${entrySha.take(12)} ≠ 生成目录 ${genSha.take(12)}"
                }
            }
        }

        logger.lifecycle("verifyPackagedAssets: 已校验 APK 内 assets/xp 的 ${names.size} 个生成资产")
        if (problems.isNotEmpty()) {
            throw GradleException("verifyPackagedAssets 打包资产校验失败：\n" + problems.joinToString("\n"))
        }
        logger.lifecycle("verifyPackagedAssets: APK 内 assets/xp 的 ${names.size} 个生成资产与生成目录逐字节一致")
    }

    private fun sha256Bytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
