package io.xpatch.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

@CacheableTask
abstract class StageHookCoreAssetsTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val arm64So: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val x86So: RegularFileProperty

    @get:OutputFile
    abstract val arm64Asset: RegularFileProperty

    @get:OutputFile
    abstract val x86Asset: RegularFileProperty

    @TaskAction
    fun stage() {
        val arm64 = arm64So.get().asFile
        val x86 = x86So.get().asFile
        if (!arm64.isFile) throw GradleException("$name: 缺少 arm64 产物：${arm64.absolutePath}")
        if (!x86.isFile) throw GradleException("$name: 缺少 x86_64 产物：${x86.absolutePath}")

        val arm64Target = arm64Asset.get().asFile
        val x86Target = x86Asset.get().asFile
        arm64Target.parentFile.mkdirs()
        x86Target.parentFile.mkdirs()
        arm64.copyTo(arm64Target, overwrite = true)
        x86.copyTo(x86Target, overwrite = true)

        logger.lifecycle("$name: ${arm64Target.absolutePath}（${arm64Target.length()} 字节，sha256=${XpStubDex.sha256(arm64Target)}）")
        logger.lifecycle("$name: ${x86Target.absolutePath}（${x86Target.length()} 字节，sha256=${XpStubDex.sha256(x86Target)}）")
    }
}