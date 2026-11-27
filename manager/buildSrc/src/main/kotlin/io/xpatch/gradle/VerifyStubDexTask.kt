package io.xpatch.gradle

import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "只做一致性校验，没有可缓存的输出")
abstract class VerifyStubDexTask : DefaultTask() {

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDir: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val dexFile: RegularFileProperty

    @get:Input
    abstract val strict: Property<Boolean>

    @TaskAction
    fun verify() {
        val dex = dexFile.get().asFile
        if (!dex.isFile) {
            report(listOf("找不到生成的 stub.dex：${dex.absolutePath}"))
            return
        }

        val classes = XpNativeGate.readDexClassDescriptors(dex)
        val methods = XpNativeGate.readDexMethodDescriptors(dex)
        val problems = mutableListOf<String>()

        val missingRequired = XpNativeGate.REQUIRED_STUB_DESCRIPTORS.filter { it !in classes }
        if (missingRequired.isNotEmpty()) {
            problems += "stub.dex 缺少引导桩类：${missingRequired.joinToString("、")}"
        }

        val sourcesRoot = sourceDir.orNull?.asFile
        if (sourcesRoot == null || !sourcesRoot.isDirectory) {
            problems += "找不到引导桩源码目录 manager/stub"
        } else {
            val missingSources = XpStubDex.missingDescriptors(dex, sourcesRoot)
            if (missingSources.isNotEmpty()) {
                problems += "stub.dex 里缺少 manager/stub 源码类：${missingSources.joinToString("、")}"
            }
        }

        val missingMethods = XpNativeGate.EXPECTED_STUB_METHODS.filter { it !in methods }
        if (missingMethods.isNotEmpty()) {
            problems += "stub.dex 缺少桩类公开方法签名：${missingMethods.joinToString("、")}"
        }

        if (problems.isEmpty()) {
            logger.lifecycle(
                "verifyStubDex: stub.dex 与源码一致（${classes.size} 个 class_defs，" +
                    "sha256 ${XpStubDex.sha256(dex)}）"
            )
            return
        }
        report(problems)
    }

    private fun report(problems: List<String>) {
        val message = problems.joinToString("\n")
        if (strict.get()) {
            throw GradleException("verifyStubDex 校验失败：\n$message")
        }
        logger.warn("verifyStubDex 校验失败（仅提示，不阻塞构建）：\n$message")
    }
}
