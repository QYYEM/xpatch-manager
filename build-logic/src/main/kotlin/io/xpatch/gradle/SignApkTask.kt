package io.xpatch.gradle

import java.io.ByteArrayOutputStream
import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject

@DisableCachingByDefault(because = "签名产物依赖密钥材料，不做构建缓存")
abstract class SignApkTask : DefaultTask() {

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputApk: RegularFileProperty

    @get:OutputFile
    abstract val outputApk: RegularFileProperty

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val keystore: RegularFileProperty

    @get:Input
    abstract val alias: Property<String>

    @get:Input
    @get:Optional
    abstract val storePass: Property<String>

    @get:Input
    @get:Optional
    abstract val keyPass: Property<String>

    @get:Input
    abstract val minSdk: Property<Int>

    @get:Internal
    abstract val zipAlignPath: Property<String>

    @get:Internal
    abstract val apkSignerPath: Property<String>

    @get:Inject
    abstract val execOps: ExecOperations

    @TaskAction
    fun sign() {
        val input = inputApk.orNull?.asFile
            ?: throw GradleException(
                "signApk 缺少输入 APK：用 -Pxp.sign.input=<对齐前的 APK 路径> 指定"
            )
        if (!input.isFile) {
            throw GradleException("signApk 输入 APK 不存在：${input.absolutePath}")
        }
        val keyFile = keystore.orNull?.asFile
            ?: throw GradleException(
                "signApk 缺少 keystore：用 -Pxp.sign.keystore=<keystore 路径> 指定"
            )
        if (!keyFile.isFile) {
            throw GradleException("signApk keystore 不存在：${keyFile.absolutePath}")
        }
        val keyAlias = alias.orNull?.trim().orEmpty()
        if (keyAlias.isEmpty()) {
            throw GradleException("signApk 缺少别名：用 -Pxp.sign.alias=<keystore 别名> 指定")
        }
        val storePassword = storePass.orNull?.takeIf { it.isNotEmpty() }
            ?: throw GradleException(
                "signApk 缺少 keystore 口令：用 -Pxp.sign.storePass=<口令> 指定"
            )
        val keyPassword = keyPass.orNull?.takeIf { it.isNotEmpty() } ?: storePassword
        val zipAlign = zipAlignPath.orNull?.takeIf { it.isNotBlank() }?.let(::File)
            ?: throw GradleException(
                "signApk 找不到 zipalign：在 local.properties 配置 sdk.dir 或设置 ANDROID_SDK_ROOT" +
                    "（build-tools 里需有 zipalign）"
            )
        if (!zipAlign.isFile) throw GradleException("signApk 找不到 zipalign：${zipAlign.absolutePath}")
        val apkSigner = apkSignerPath.orNull?.takeIf { it.isNotBlank() }?.let(::File)
            ?: throw GradleException(
                "signApk 找不到 apksigner：在 local.properties 配置 sdk.dir 或设置 ANDROID_SDK_ROOT" +
                    "（build-tools 里需有 apksigner）"
            )
        if (!apkSigner.isFile) throw GradleException("signApk 找不到 apksigner：${apkSigner.absolutePath}")

        val target = outputApk.get().asFile
        target.parentFile.mkdirs()
        val aligned = File(target.parentFile, target.name.removeSuffix(".apk") + ".aligned.apk")
        if (aligned.exists()) aligned.delete()
        if (target.exists()) target.delete()

        run(
            listOf(zipAlign.absolutePath, "-P", "16", "-f", "4", input.absolutePath, aligned.absolutePath),
            "zipalign",
        )
        run(
            listOf(
                apkSigner.absolutePath, "sign",
                "--ks", keyFile.absolutePath,
                "--ks-pass", "pass:$storePassword",
                "--key-pass", "pass:$keyPassword",
                "--ks-key-alias", keyAlias,
                "--min-sdk-version", minSdk.get().toString(),
                "--v1-signing-enabled", "false",
                "--v2-signing-enabled", "true",
                "--v3-signing-enabled", "true",
                "--out", target.absolutePath,
                aligned.absolutePath,
            ),
            "apksigner sign",
        )
        val verify = run(
            listOf(
                apkSigner.absolutePath, "verify",
                "--min-sdk-version", minSdk.get().toString(),
                "--print-certs", target.absolutePath,
            ),
            "apksigner verify",
        )
        verify.lineSequence().filter { it.isNotBlank() }.take(3)
            .forEach { logger.lifecycle("signApk: $it") }
        run(
            listOf(zipAlign.absolutePath, "-c", "-P", "16", "4", target.absolutePath),
            "zipalign -c",
        )
        aligned.delete()
        logger.lifecycle("signApk: 已签名 ${target.absolutePath}（${target.length()} 字节）")
    }

    private fun run(command: List<String>, label: String): String {
        val output = ByteArrayOutputStream()
        val result = execOps.exec { spec ->
            spec.isIgnoreExitValue = true
            spec.commandLine(*command.toTypedArray())
            spec.standardOutput = output
            spec.errorOutput = output
        }
        if (result.exitValue != 0) {
            throw GradleException(
                "signApk: $label 失败（exit=${result.exitValue}）\n" +
                    XpStubDex.tail(output.toString(Charsets.UTF_8.name()))
            )
        }
        return output.toString(Charsets.UTF_8.name())
    }
}
