package io.xpatch.gradle

import java.io.File
import org.gradle.api.Project

object XpNativeTools {

    const val DEFAULT_CMAKE_VERSION = "3.30.3"
    const val SHARED_DEV_ROOT = "D:/dev"

    fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("windows")

    fun executableName(name: String): String = if (isWindows()) "$name.exe" else name

    fun llvmBinDir(ndkDir: File): File =
        File(ndkDir, if (isWindows()) "toolchains/llvm/prebuilt/windows-x86_64/bin" else "toolchains/llvm/prebuilt/linux-x86_64/bin")

    fun llvmTool(ndkDir: File, name: String): File = File(llvmBinDir(ndkDir), executableName(name))

    fun toolchainFile(ndkDir: File): File = File(ndkDir, "build/cmake/android.toolchain.cmake")

    fun property(project: Project, name: String): String? =
        project.providers.gradleProperty(name).orNull?.trim()?.takeIf { it.isNotEmpty() }

    fun propertyBoolean(project: Project, name: String): Boolean =
        property(project, name)?.lowercase()?.let { it == "true" || it == "on" || it == "1" || it == "yes" } ?: false

    fun highestVersionDir(root: File?): File? {
        if (root == null || !root.isDirectory) return null
        return root.listFiles { file -> file.isDirectory }
            ?.sortedWith(Comparator { a, b -> XpStubDex.compareVersion(b.name, a.name) })
            ?.firstOrNull()
    }

    fun resolveNdk(project: Project, agpNdkDir: File?, sdkDir: File?): File? {
        property(project, "xp.ndk")?.let { configured ->
            val dir = File(configured)
            if (dir.isDirectory) return dir
        }
        if (agpNdkDir != null && toolchainFile(agpNdkDir).isFile) return agpNdkDir
        highestVersionDir(sdkDir?.let { File(it, "ndk") })?.let { if (toolchainFile(it).isFile) return it }
        return null
    }

    fun resolveCmakeDir(project: Project, sdkDir: File?): File? {
        property(project, "xp.cmake")?.let { configured ->
            val dir = File(configured)
            if (File(dir, executableName("cmake")).isFile) return dir
        }
        val root = sdkDir?.let { File(it, "cmake") }
        File(File(root, DEFAULT_CMAKE_VERSION), "bin").let { preferred ->
            if (File(preferred, executableName("ninja")).isFile && File(preferred, executableName("cmake")).isFile) {
                return preferred
            }
        }
        return highestVersionDir(root)?.let { File(it, "bin") }?.takeIf {
            File(it, executableName("ninja")).isFile && File(it, executableName("cmake")).isFile
        }
    }

    fun resolveCargo(project: Project): File? {
        val name = executableName("cargo")
        property(project, "xp.cargo")?.let {
            val file = File(it)
            return if (file.isFile) file else null
        }
        val sharedCargo = File(SHARED_DEV_ROOT, "rust/cargo/bin/$name")
        if (sharedCargo.isFile) return sharedCargo
        System.getenv("PATH").orEmpty()
            .split(File.pathSeparatorChar)
            .asSequence()
            .filter { it.isNotBlank() }
            .map { File(it, name) }
            .firstOrNull { it.isFile }
            ?.let { return it }
        val candidates = listOfNotNull(
            property(project, "xp.cargoHome")?.let { File(it, "bin/$name") },
            System.getenv("CARGO_HOME")?.takeIf { it.isNotBlank() }?.let { File(it, "bin/$name") },
            File(System.getProperty("user.home"), ".cargo/bin/$name"),
        )
        return candidates.firstOrNull { it.isFile }
    }

    fun resolveCargoHome(project: Project, cargo: File?): File? {
        property(project, "xp.cargoHome")?.let { if (File(it).isDirectory) return File(it) }
        System.getenv("CARGO_HOME")?.takeIf { it.isNotBlank() }?.let { if (File(it).isDirectory) return File(it) }
        File(SHARED_DEV_ROOT, "rust/cargo").takeIf { File(it, "registry").isDirectory }?.let { return it }
        cargo?.parentFile?.parentFile?.takeIf { File(it, "registry").isDirectory }?.let { return it }
        return File(System.getProperty("user.home"), ".cargo").takeIf { it.isDirectory }
    }

    fun resolveRustupHome(project: Project, cargoHome: File?): File? {
        property(project, "xp.rustupHome")?.let { if (File(it).isDirectory) return File(it) }
        System.getenv("RUSTUP_HOME")?.takeIf { it.isNotBlank() }?.let { if (File(it).isDirectory) return File(it) }
        File(SHARED_DEV_ROOT, "rust/rustup").takeIf { File(it, "toolchains").isDirectory }?.let { return it }
        cargoHome?.parentFile?.let { File(it, "rustup") }?.takeIf { File(it, "toolchains").isDirectory }?.let { return it }
        return File(System.getProperty("user.home"), ".rustup").takeIf { it.isDirectory }
    }

    fun rustTripleOf(abi: String): String = when (abi) {
        "arm64-v8a" -> "aarch64-linux-android"
        "armeabi-v7a" -> "armv7-linux-androideabi"
        "x86_64" -> "x86_64-linux-android"
        else -> abi
    }
}