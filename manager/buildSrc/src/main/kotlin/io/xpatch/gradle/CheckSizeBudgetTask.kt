package io.xpatch.gradle

import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "只做体积断言，没有可缓存的输出")
abstract class CheckSizeBudgetTask : DefaultTask() {

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: RegularFileProperty

    @get:Input
    abstract val cleanBytes: Property<Long>

    @get:Input
    abstract val embedded: Property<Boolean>

    @get:Input
    abstract val managerBytes: Property<Long>

    @get:Input
    abstract val applyManagerBudget: Property<Boolean>

    @TaskAction
    fun check() {
        val file = apk.orNull?.asFile
            ?: throw GradleException(
                "checkSizeBudget 缺少 APK：先运行 :app:assembleRelease，或用 -Pxp.sizeBudget.apk=<路径> 指定"
            )
        if (!file.isFile) {
            throw GradleException(
                "checkSizeBudget 找不到 APK：${file.absolutePath}（先运行 :app:assembleRelease 或用 " +
                    "-Pxp.sizeBudget.apk=<路径> 指定）"
            )
        }
        val size = file.length()
        logger.lifecycle("checkSizeBudget: apk=${file.absolutePath} size=$size")

        val clean = cleanBytes.get()
        if (clean > 0L) {
            val limit = if (embedded.get()) (clean * 1.15).toLong() else clean + 1048576L
            logger.lifecycle("checkSizeBudget: budget=$limit")
            if (size > limit) {
                throw GradleException("checkSizeBudget: apk size $size exceeds budget $limit")
            }
            logger.lifecycle("checkSizeBudget: size budget passed")
        }

        if (applyManagerBudget.get()) {
            val managerLimit = managerBytes.get()
            if (size > managerLimit) {
                throw GradleException(
                    "checkSizeBudget: manager apk exceeds budget $managerLimit ($size)"
                )
            }
            logger.lifecycle("checkSizeBudget: manager size within target ($managerLimit)")
        }
    }
}
