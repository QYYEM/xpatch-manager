package io.xpatch.gradle

import java.io.File

object XpBuildTools {

    fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("windows")

    private fun candidates(dir: File, tool: String): Sequence<File> =
        if (isWindows()) {
            sequenceOf("$tool.exe", "$tool.bat", "$tool.cmd", tool).map { File(dir, it) }
        } else {
            sequenceOf(File(dir, tool))
        }

    private fun pick(dir: File, tool: String): File? =
        candidates(dir, tool).firstOrNull { it.isFile }

    fun resolveBuildTool(sdkDir: File?, buildToolsVersion: String, tool: String): File? {
        if (sdkDir == null) return null
        val root = File(sdkDir, "build-tools")
        if (!root.isDirectory) return null
        pick(File(root, buildToolsVersion), tool)?.let { return it }
        return root.listFiles { file -> file.isDirectory }
            ?.sortedWith(Comparator { a, b -> XpStubDex.compareVersion(b.name, a.name) })
            ?.asSequence()
            ?.mapNotNull { pick(it, tool) }
            ?.firstOrNull()
    }

    fun resolvePython(): String? {
        val dirs = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .map { File(it) }
        val names = if (isWindows()) listOf("python.exe", "python3.exe") else listOf("python3", "python")
        return names.asSequence()
            .flatMap { name -> dirs.asSequence().map { dir -> File(dir, name) } }
            .firstOrNull { it.isFile }
            ?.absolutePath
    }
}
