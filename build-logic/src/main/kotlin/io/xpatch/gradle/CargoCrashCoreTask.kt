package io.xpatch.gradle

import java.io.ByteArrayOutputStream
import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

@CacheableTask
abstract class CargoCrashCoreTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val crateManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val crateLock: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val crateSources: DirectoryProperty

    @get:Input
    abstract val rustTriple: Property<String>

    @get:Input
    abstract val remapFlags: Property<String>

    @get:Input
    abstract val offline: Property<Boolean>

    @get:Internal
    abstract val crateDir: DirectoryProperty

    @get:Internal
    abstract val cargoExe: RegularFileProperty

    @get:Internal
    abstract val ndkDir: DirectoryProperty

    @get:Internal
    abstract val cargoHome: DirectoryProperty

    @get:Internal
    abstract val rustupHome: DirectoryProperty

    @get:Internal
    abstract val tempDir: DirectoryProperty
    @get:OutputFile
    abstract val staticLib: RegularFileProperty

    @get:Input
    @get:Optional
    abstract val extraLibs: ListProperty<String>

    @get:Inject
    abstract val execOps: ExecOperations

    @TaskAction
    fun buildCrashCore() {
        val crate = crateDir.get().asFile
        val cargo = cargoExe.orNull?.asFile
            ?: throw GradleException("$name: 找不到 cargo，设置 -Pxp.cargo=<cargo 可执行文件> 或把 cargo 放进 PATH")
        if (!cargo.isFile) throw GradleException("$name: cargo 不存在：${cargo.absolutePath}")
        val ndk = ndkDir.orNull?.asFile
            ?: throw GradleException("$name: 找不到 Android NDK，设置 local.properties 的 sdk.dir 或 -Pxp.ndk=<NDK 目录>")
        if (!XpNativeTools.toolchainFile(ndk).isFile) {
            throw GradleException("$name: NDK 缺少 toolchain：${XpNativeTools.toolchainFile(ndk).absolutePath}")
        }
        if (!crate.isDirectory) throw GradleException("$name: 缺少 crate 目录：${crate.absolutePath}")

        val triple = rustTriple.get()
        val environment = LinkedHashMap<String, String>()
        environment["ANDROID_NDK_HOME"] = ndk.absolutePath
        val previousRustFlags = System.getenv("RUSTFLAGS").orEmpty().trim()
        val remaps = remapFlags.get().trim()
        environment["RUSTFLAGS"] = if (previousRustFlags.isEmpty()) remaps else "$previousRustFlags $remaps"
        cargoHome.orNull?.asFile?.let { environment["CARGO_HOME"] = it.absolutePath }
        rustupHome.orNull?.asFile?.let { environment["RUSTUP_HOME"] = it.absolutePath }
        val temp = tempDir.get().asFile
        temp.mkdirs()
        environment["TMP"] = temp.absolutePath
        environment["TEMP"] = temp.absolutePath
        environment["TMPDIR"] = temp.absolutePath
        if (offline.get()) environment["CARGO_NET_OFFLINE"] = "true"

        val output = ByteArrayOutputStream()
        logger.lifecycle("$name: ${cargo.absolutePath} ndk -t $triple build --release --locked（cwd=${crate.absolutePath}）")
        logger.info("$name: RUSTFLAGS=${environment["RUSTFLAGS"]}")
        val startedAt = System.nanoTime()
        val result = execOps.exec { spec ->
            spec.isIgnoreExitValue = true
            spec.commandLine(
                cargo.absolutePath,
                "ndk",
                "-t", triple,
                "build",
                "--release",
                "--locked",
                "--manifest-path", File(crate, "Cargo.toml").absolutePath,
            )
            spec.workingDir = crate
            spec.environment(environment)
            spec.standardOutput = output
            spec.errorOutput = output
        }
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000_000.0
        if (result.exitValue != 0) {
            throw GradleException("$name: cargo ndk 构建失败（exit=${result.exitValue}）\n${XpStubDex.tail(output.toString(Charsets.UTF_8.name()))}")
        }
        logger.lifecycle("$name: cargo-ndk 完成，用时 %.1fs".format(elapsed))

        val lib = staticLib.get().asFile
        if (!lib.isFile || lib.length() == 0L) {
            throw GradleException("$name: cargo 退出码 0 但没有产出 ${lib.absolutePath}")
        }
        logger.lifecycle(
            "$name: ${lib.name} ${lib.length()} 字节 sha256=${XpStubDex.sha256(lib)}（$triple）"
        )
    }
}