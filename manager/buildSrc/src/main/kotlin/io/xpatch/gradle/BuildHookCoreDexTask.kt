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
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

@CacheableTask
abstract class BuildHookCoreDexTask : DefaultTask() {

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val stubSourceDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val hookCoreSourceDir: DirectoryProperty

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
            ?: throw GradleException("buildHookCoreDex: 找不到 javac，检查 JAVA_HOME 或 JDK 安装")
        val d8 = d8Path.orNull?.let(::File)
            ?: throw GradleException("buildHookCoreDex: 找不到 d8，检查 local.properties 的 sdk.dir 与 build-tools")
        val jar = androidJar.asFile.get()
        if (!jar.isFile) {
            throw GradleException("buildHookCoreDex: android.jar 不存在：${jar.absolutePath}")
        }
        val stubRoot = stubSourceDir.get().asFile
        val hookRoot = hookCoreSourceDir.get().asFile
        val stubSources = javaSources(stubRoot)
        val hookSources = javaSources(hookRoot)
        if (stubSources.isEmpty()) {
            throw GradleException("buildHookCoreDex: ${stubRoot.absolutePath} 下没有 .java")
        }
        if (hookSources.isEmpty()) {
            throw GradleException("buildHookCoreDex: ${hookRoot.absolutePath} 下没有 .java")
        }

        val work = workDir.get().asFile
        val stubClasses = File(work, "stub-classes")
        val hookClasses = File(work, "classes")
        val dexOut = File(work, "dex")
        stubClasses.deleteRecursively()
        hookClasses.deleteRecursively()
        dexOut.deleteRecursively()
        stubClasses.mkdirs()
        hookClasses.mkdirs()
        dexOut.mkdirs()

        val env = buildMap {
            javaHome.orNull?.takeIf { it.isNotBlank() }?.let { put("JAVA_HOME", it) }
        }

        runTool(
            listOf(
                javac.absolutePath,
                "-encoding", "UTF-8",
                "-nowarn",
                "-g:lines",
                "-source", javaVersion.get(),
                "-target", javaVersion.get(),
                "-classpath", jar.absolutePath,
                "-d", stubClasses.absolutePath,
            ) + stubSources.map { it.absolutePath },
            env, work, "javac(stub)",
        )

        val compileClasspath = stubClasses.absolutePath + File.pathSeparator + jar.absolutePath
        runTool(
            listOf(
                javac.absolutePath,
                "-encoding", "UTF-8",
                "-nowarn",
                "-g:lines",
                "-source", javaVersion.get(),
                "-target", javaVersion.get(),
                "-classpath", compileClasspath,
                "-d", hookClasses.absolutePath,
            ) + hookSources.map { it.absolutePath },
            env, work, "javac(hook-core)",
        )

        val classFiles = hookClasses.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".class") }
            .sortedBy { it.path }
            .toList()
        if (classFiles.isEmpty()) {
            throw GradleException("buildHookCoreDex: javac 退出码 0 但没有产出任何 .class（$hookClasses）")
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
            throw GradleException("buildHookCoreDex: d8 退出码 0 但没有产出 classes.dex（$dexOut）")
        }

        val target = dexFile.get().asFile
        target.parentFile.mkdirs()
        produced.copyTo(target, overwrite = true)
        logger.lifecycle(
            "buildHookCoreDex: 已生成 ${target.absolutePath}（${target.length()} 字节，" +
                "${hookSources.size} 个源文件，javac ${javaVersion.get()} / min-api ${minApi.get()}）"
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
        label: String,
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
            throw GradleException("buildHookCoreDex: $label 退出码 ${result.exitValue}\n$text")
        }
    }
}
