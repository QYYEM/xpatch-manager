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
abstract class BuildRuntimeDexTask : DefaultTask() {

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val hiddenStubSourceDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val stubSourceDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mainSourceDir: DirectoryProperty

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
            ?: throw GradleException("buildRuntimeDex: 找不到 javac，检查 JAVA_HOME 或 JDK 安装")
        val d8 = d8Path.orNull?.let(::File)
            ?: throw GradleException("buildRuntimeDex: 找不到 d8，检查 local.properties 的 sdk.dir 与 build-tools")
        val jar = androidJar.asFile.get()
        if (!jar.isFile) {
            throw GradleException("buildRuntimeDex: android.jar 不存在：${jar.absolutePath}")
        }
        val hiddenRoot = hiddenStubSourceDir.get().asFile
        val stubRoot = stubSourceDir.get().asFile
        val mainRoot = mainSourceDir.get().asFile
        val hiddenSources = javaSources(hiddenRoot)
        val stubSources = javaSources(stubRoot)
        val stubRootPath = stubRoot.canonicalFile.path
        val mainSources = javaSources(mainRoot)
            .filter { !it.canonicalFile.path.startsWith(stubRootPath + File.separator) }
        if (hiddenSources.isEmpty()) {
            throw GradleException("buildRuntimeDex: ${hiddenRoot.absolutePath} 下没有 .java")
        }
        if (stubSources.isEmpty()) {
            throw GradleException("buildRuntimeDex: ${stubRoot.absolutePath} 下没有 .java")
        }
        if (mainSources.isEmpty()) {
            throw GradleException("buildRuntimeDex: ${mainRoot.absolutePath} 下没有 .java")
        }

        val work = workDir.get().asFile
        val hiddenClasses = File(work, "hidden-classes")
        val stubClasses = File(work, "stub-classes")
        val mainClasses = File(work, "main-classes")
        val dexOut = File(work, "dex")
        hiddenClasses.deleteRecursively()
        stubClasses.deleteRecursively()
        mainClasses.deleteRecursively()
        dexOut.deleteRecursively()
        hiddenClasses.mkdirs()
        stubClasses.mkdirs()
        mainClasses.mkdirs()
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
                "-d", hiddenClasses.absolutePath,
            ) + hiddenSources.map { it.absolutePath },
            env, work, "javac(hidden-stub)",
        )

        runTool(
            listOf(
                javac.absolutePath,
                "-encoding", "UTF-8",
                "-nowarn",
                "-source", javaVersion.get(),
                "-target", javaVersion.get(),
                "-bootclasspath", jar.absolutePath,
                "-d", stubClasses.absolutePath,
            ) + stubSources.map { it.absolutePath },
            env, work, "javac(stub)",
        )

        val mainBootClasspath = hiddenClasses.absolutePath + File.pathSeparator + jar.absolutePath
        runTool(
            listOf(
                javac.absolutePath,
                "-encoding", "UTF-8",
                "-nowarn",
                "-source", javaVersion.get(),
                "-target", javaVersion.get(),
                "-bootclasspath", mainBootClasspath,
                "-classpath", stubClasses.absolutePath,
                "-d", mainClasses.absolutePath,
            ) + mainSources.map { it.absolutePath },
            env, work, "javac(main)",
        )

        val classFiles = mainClasses.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".class") }
            .sortedBy { it.path }
            .toList()
        if (classFiles.isEmpty()) {
            throw GradleException("buildRuntimeDex: javac 退出码 0 但没有产出任何 .class（$mainClasses）")
        }

        val classList = File(work, "main-classes.txt")
        classList.writeText(classFiles.joinToString("\n") { it.absolutePath }, Charsets.UTF_8)
        runTool(
            listOf(
                d8.absolutePath,
                "--release",
                "--min-api", minApi.get().toString(),
                "--lib", jar.absolutePath,
                "--output", dexOut.absolutePath,
                "@" + classList.absolutePath,
            ),
            env, work, "d8",
        )

        val produced = File(dexOut, "classes.dex")
        if (!produced.isFile || produced.length() == 0L) {
            throw GradleException("buildRuntimeDex: d8 退出码 0 但没有产出 classes.dex（$dexOut）")
        }

        val target = dexFile.get().asFile
        target.parentFile.mkdirs()
        produced.copyTo(target, overwrite = true)
        logger.lifecycle(
            "buildRuntimeDex: 已生成 ${target.absolutePath}（${target.length()} 字节，" +
                "${mainSources.size} 个源文件，javac ${javaVersion.get()} / min-api ${minApi.get()}）"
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
            throw GradleException("buildRuntimeDex: $step 退出码 ${result.exitValue}\n$text")
        }
    }
}
