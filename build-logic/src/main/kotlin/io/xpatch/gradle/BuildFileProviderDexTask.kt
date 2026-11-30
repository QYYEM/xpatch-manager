package io.xpatch.gradle

import java.io.ByteArrayOutputStream
import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

@CacheableTask
abstract class BuildFileProviderDexTask : DefaultTask() {

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDir: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val androidJar: RegularFileProperty

    @get:OutputFile
    abstract val dexFile: RegularFileProperty

    @get:Internal
    abstract val workDir: DirectoryProperty

    @get:Input
    abstract val javaVersion: Property<String>

    @get:Input
    abstract val minApi: Property<Int>

    @get:Internal
    abstract val javacPath: Property<String>

    @get:Internal
    abstract val d8Path: Property<String>

    @get:Internal
    abstract val javaHome: Property<String>

    @get:Inject
    abstract val execOps: ExecOperations

    @TaskAction
    fun build() {
        val javac = javacPath.orNull?.let(::File)
            ?: throw GradleException("buildFileProviderDex: 找不到 javac，检查 JAVA_HOME 或 JDK 安装")
        val d8 = d8Path.orNull?.let(::File)
            ?: throw GradleException("buildFileProviderDex: 找不到 d8，检查 local.properties 的 sdk.dir 与 build-tools")
        val jar = androidJar.asFile.get()
        if (!jar.isFile) {
            throw GradleException("buildFileProviderDex: android.jar 不存在：${jar.absolutePath}")
        }
        val root = sourceDir.get().asFile
        val sources = javaSources(root)
        if (sources.isEmpty()) {
            throw GradleException("buildFileProviderDex: ${root.absolutePath} 下没有 .java")
        }

        val work = workDir.get().asFile
        val classes = File(work, "classes")
        val dexOut = File(work, "dex")
        classes.deleteRecursively()
        dexOut.deleteRecursively()
        classes.mkdirs()
        dexOut.mkdirs()

        val env = buildMap {
            javaHome.orNull?.takeIf { it.isNotBlank() }?.let { put("JAVA_HOME", it) }
        }

        runTool(
            listOf(
                javac.absolutePath,
                "-encoding", "UTF-8",
                "-nowarn",
                "-source", javaVersion.get(),
                "-target", javaVersion.get(),
                "-bootclasspath", jar.absolutePath,
                "-d", classes.absolutePath,
            ) + sources.map { it.absolutePath },
            env, work, "javac",
        )

        val classFiles = classes.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".class") }
            .sortedBy { it.path }
            .toList()
        if (classFiles.isEmpty()) {
            throw GradleException("buildFileProviderDex: javac 退出码 0 但没有产出任何 .class（$classes）")
        }

        runTool(
            listOf(
                d8.absolutePath,
                "--release",
                "--min-api", minApi.get().toString(),
                "--lib", jar.absolutePath,
                "--output", dexOut.absolutePath,
            ) + classFiles.map { it.absolutePath },
            env, work, "d8",
        )

        val produced = File(dexOut, "classes.dex")
        if (!produced.isFile || produced.length() == 0L) {
            throw GradleException("buildFileProviderDex: d8 退出码 0 但没有产出 classes.dex（$dexOut）")
        }

        val target = dexFile.get().asFile
        target.parentFile.mkdirs()
        produced.copyTo(target, overwrite = true)
        logger.lifecycle(
            "buildFileProviderDex: 已生成 ${target.absolutePath}（${target.length()} 字节，" +
                "${sources.size} 个源文件，javac ${javaVersion.get()} / min-api ${minApi.get()}）"
        )
    }

    private fun javaSources(root: File): List<File> {
        if (!root.isDirectory) return emptyList()
        return root.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".java") }
            .sortedBy { it.path }
            .toList()
    }

    private fun runTool(
        command: List<String>,
        environment: Map<String, String>,
        workingDirectory: File,
        step: String,
    ) {
        val output = ByteArrayOutputStream()
        val result = execOps.exec { spec ->
            spec.isIgnoreExitValue = true
            spec.commandLine(*command.toTypedArray())
            spec.workingDir = workingDirectory
            if (environment.isNotEmpty()) spec.environment(environment)
            spec.standardOutput = output
            spec.errorOutput = output
        }
        if (result.exitValue != 0) {
            val text = XpStubDex.tail(output.toString(Charsets.UTF_8.name()))
            throw GradleException("buildFileProviderDex: $step 退出码 ${result.exitValue}\n$text")
        }
    }
}
