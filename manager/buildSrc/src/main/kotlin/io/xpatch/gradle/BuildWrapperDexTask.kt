package io.xpatch.gradle

import java.io.ByteArrayOutputStream
import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

@CacheableTask
abstract class BuildWrapperDexTask : DefaultTask() {

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val stubSourceDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val wrapperSourceDir: DirectoryProperty

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compileOnlyStubSourceDir: DirectoryProperty

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val extraSourceDirs: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val extraClasspath: ConfigurableFileCollection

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
        val label = dexFile.get().asFile.name.removeSuffix(".dex")
        val javac = javacPath.orNull?.let(::File)
            ?: throw GradleException("buildWrapperDex($label): 找不到 javac，检查 JAVA_HOME 或 JDK 安装")
        val d8 = d8Path.orNull?.let(::File)
            ?: throw GradleException("buildWrapperDex($label): 找不到 d8，检查 local.properties 的 sdk.dir 与 build-tools")
        val jar = androidJar.asFile.get()
        if (!jar.isFile) {
            throw GradleException("buildWrapperDex($label): android.jar 不存在：${jar.absolutePath}")
        }
        val stubRoot = stubSourceDir.get().asFile
        val wrapperRoot = wrapperSourceDir.get().asFile
        val hiddenStubRoot = compileOnlyStubSourceDir.orNull?.asFile
        val stubSources = javaSources(stubRoot)
        val wrapperSources = javaSources(wrapperRoot)
        val hiddenStubSources = hiddenStubRoot?.let { javaSources(it) } ?: emptyList()
        val extraSources = extraSourceDirs.files
            .filter { it.isDirectory }
            .flatMap { javaSources(it) }
        if (stubSources.isEmpty()) {
            throw GradleException("buildWrapperDex($label): ${stubRoot.absolutePath} 下没有 .java")
        }
        if (wrapperSources.isEmpty()) {
            throw GradleException("buildWrapperDex($label): ${wrapperRoot.absolutePath} 下没有 .java")
        }

        val work = workDir.get().asFile
        val stubClasses = File(work, "stub-classes")
        val hiddenStubClasses = File(work, "hidden-stub-classes")
        val extraClasses = File(work, "extra-classes")
        val wrapperClasses = File(work, "classes")
        val dexOut = File(work, "dex")
        stubClasses.deleteRecursively()
        hiddenStubClasses.deleteRecursively()
        extraClasses.deleteRecursively()
        wrapperClasses.deleteRecursively()
        dexOut.deleteRecursively()
        stubClasses.mkdirs()
        hiddenStubClasses.mkdirs()
        extraClasses.mkdirs()
        wrapperClasses.mkdirs()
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
            env, work, "javac(stub)", label,
        )

        if (hiddenStubSources.isNotEmpty()) {
            runTool(
                listOf(
                    javac.absolutePath,
                    "-encoding", "UTF-8",
                    "-nowarn",
                    "-source", javaVersion.get(),
                    "-target", javaVersion.get(),
                    "-classpath", jar.absolutePath,
                    "-d", hiddenStubClasses.absolutePath,
                ) + hiddenStubSources.map { it.absolutePath },
                env, work, "javac(compile-only-stub)", label,
            )
        }

        if (extraSources.isNotEmpty()) {
            val extraCompileClasspath = buildList {
                if (hiddenStubSources.isNotEmpty()) add(hiddenStubClasses.absolutePath)
                add(jar.absolutePath)
            }.joinToString(File.pathSeparator)
            runTool(
                listOf(
                    javac.absolutePath,
                    "-encoding", "UTF-8",
                    "-nowarn",
                    "-source", javaVersion.get(),
                    "-target", javaVersion.get(),
                    "-classpath", extraCompileClasspath,
                    "-d", extraClasses.absolutePath,
                ) + extraSources.map { it.absolutePath },
                env, work, "javac(extra)", label,
            )
        }

        val compileClasspath = buildList {
            add(stubClasses.absolutePath)
            if (extraSources.isNotEmpty()) add(extraClasses.absolutePath)
            extraClasspath.files.filter { it.exists() }.forEach { add(it.absolutePath) }
            add(jar.absolutePath)
        }.joinToString(File.pathSeparator)

        runTool(
            listOf(
                javac.absolutePath,
                "-encoding", "UTF-8",
                "-nowarn",
                "-g:lines",
                "-source", javaVersion.get(),
                "-target", javaVersion.get(),
                "-classpath", compileClasspath,
                "-d", wrapperClasses.absolutePath,
            ) + wrapperSources.map { it.absolutePath },
            env, work, "javac(wrapper)", label,
        )

        val classFiles = wrapperClasses.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".class") }
            .sortedBy { it.path }
            .toList()
        if (classFiles.isEmpty()) {
            throw GradleException("buildWrapperDex($label): javac 退出码 0 但没有产出任何 .class（$wrapperClasses）")
        }

        runTool(
            listOf(
                d8.absolutePath,
                "--release",
                "--min-api", minApi.get().toString(),
                "--lib", jar.absolutePath,
                "--output", dexOut.absolutePath,
            ) + classFiles.map { it.absolutePath },
            env, work, "d8", label,
        )

        val produced = File(dexOut, "classes.dex")
        if (!produced.isFile || produced.length() == 0L) {
            throw GradleException("buildWrapperDex($label): d8 退出码 0 但没有产出 classes.dex（$dexOut）")
        }

        val target = dexFile.get().asFile
        target.parentFile.mkdirs()
        produced.copyTo(target, overwrite = true)
        logger.lifecycle(
            "buildWrapperDex($label): 已生成 ${target.absolutePath}（${target.length()} 字节，" +
                "${wrapperSources.size} 个源文件，javac ${javaVersion.get()} / min-api ${minApi.get()}）"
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
            throw GradleException("buildWrapperDex($label): $step 退出码 ${result.exitValue}\n$text")
        }
    }
}
