package io.xpatch.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "只做原生基线断言，没有可缓存的输出")
abstract class VerifyNativeBaselineTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val arm64So: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val x86So: RegularFileProperty

    @TaskAction
    fun verify() {
        val problems = mutableListOf<String>()

        val cases = listOf(
            "arm64" to Triple(
                arm64So.get().asFile,
                XpNativeGate.NATIVE_BASELINE_ARM64_SIZE,
                XpNativeGate.NATIVE_BASELINE_ARM64_SHA256,
            ),
            "x86_64" to Triple(
                x86So.get().asFile,
                XpNativeGate.NATIVE_BASELINE_X86_SIZE,
                XpNativeGate.NATIVE_BASELINE_X86_SHA256,
            ),
        )

        cases.forEach { (abi, case) ->
            val (file, expectedSize, expectedSha) = case
            if (!file.isFile) {
                problems += "$abi 原生库缺失：${file.absolutePath}"
                return@forEach
            }
            if (file.length() != expectedSize) {
                problems += "$abi 原生库体积不符：实际 ${file.length()} ≠ 期望 $expectedSize（${file.absolutePath}）"
            }
            val actualSha = XpStubDex.sha256(file)
            if (actualSha != expectedSha) {
                problems += "$abi 原生库 SHA256 不符：实际 ${actualSha.take(12)} ≠ 期望 ${expectedSha.take(12)}（${file.absolutePath}）"
            }
            logger.lifecycle("verifyNativeBaseline: $abi ${file.name} 体积=${file.length()} SHA256=${actualSha.take(12)}")
        }

        if (problems.isNotEmpty()) {
            throw GradleException("verifyNativeBaseline 原生基线校验失败：\n" + problems.joinToString("\n"))
        }
        logger.lifecycle("verifyNativeBaseline: 原生基线一致（arm64 / x86_64 体积与 SHA256 均匹配）")
    }
}
