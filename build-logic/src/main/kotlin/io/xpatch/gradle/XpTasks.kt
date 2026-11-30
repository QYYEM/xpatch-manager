package io.xpatch.gradle

import java.io.File
import org.gradle.api.Project
import org.gradle.api.provider.Provider

fun Project.registerXpTasks(compileSdk: Int, buildToolsVersion: String, ndkDirectory: Provider<File>? = null) {
    val xpRepoRoot: File = rootProject.projectDir
    val xpStubSdkDir: File? = run {
        val candidates = listOfNotNull(
            providers.gradleProperty("xp.stub.sdkDir").orNull,
            XpStubDex.localProperty(rootProject.file("local.properties"), "sdk.dir"),
            System.getenv("ANDROID_SDK_ROOT"),
            System.getenv("ANDROID_HOME"),
        )
        candidates.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { File(it) }
            .firstOrNull { it.isDirectory }
    }

    val xpStubAndroidJar: File? = XpStubDex.resolveAndroidJar(xpStubSdkDir, compileSdk)
    val xpStubD8: File? = XpStubDex.resolveD8(xpStubSdkDir, buildToolsVersion)
    val xpStubJavac: File? = XpStubDex.resolveJdkTool("javac")

    val xpStubVerifyStrict: Boolean = providers.gradleProperty("xp.stub.verifyStrict").orNull
        ?.trim()?.lowercase()
        ?.let { it == "true" || it == "on" || it == "1" || it == "yes" }
        ?: true

    val xpStubJavaVersion: String = providers.gradleProperty("xp.stub.javaVersion").orNull
        ?.trim()?.takeIf { it.isNotEmpty() }
        ?: "11"

    val xpStubMinApi: Int = providers.gradleProperty("xp.stub.minApi").orNull
        ?.trim()?.toIntOrNull()
        ?: 29

    val xpStubSourceDir: File = File(xpRepoRoot, "stub")
    val xpStubDexFile = layout.buildDirectory.file("generated/xp-assets/xp/stub.dex")

    val buildStubDexTask = tasks.register("buildStubDex", BuildStubDexTask::class.java) { task ->
        task.group = "xp"
        task.description = "编译 manager/stub 的引导桩源码并用 d8 生成 build/generated/xp-assets/xp/stub.dex"
        if (xpStubSourceDir.isDirectory) task.sourceDir.fileValue(xpStubSourceDir)
        task.dexFile.set(xpStubDexFile)
        task.workDir.set(layout.buildDirectory.dir("stub-dex"))
        task.javaVersion.set(xpStubJavaVersion)
        task.minApi.set(xpStubMinApi)
        task.javaHome.set(System.getProperty("java.home") ?: "")
        xpStubJavac?.let { task.javacPath.set(it.absolutePath) }
        xpStubD8?.let { task.d8Path.set(it.absolutePath) }
        xpStubAndroidJar?.let { task.androidJar.set(it) }
    }

    val verifyStubDexTask = tasks.register("verifyStubDex", VerifyStubDexTask::class.java) { task ->
        task.group = "xp"
        task.description = "校验生成的 stub.dex 与 manager/stub 当前源码一致（默认严格，挂 check 与 assembleRelease）"
        if (xpStubSourceDir.isDirectory) task.sourceDir.fileValue(xpStubSourceDir)
        task.dexFile.set(xpStubDexFile)
        task.strict.set(xpStubVerifyStrict)
        task.dependsOn(buildStubDexTask)
    }

    tasks.matching { it.name == "preBuild" }.configureEach { task ->
        task.dependsOn(buildStubDexTask)
    }
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { task ->
        task.dependsOn(buildStubDexTask)
    }
    tasks.matching { it.name == "check" || it.name == "assembleRelease" || it.name == "bundleRelease" }
        .configureEach { task ->
            task.dependsOn(verifyStubDexTask)
        }


    val xpHookCoreStubDir: File = File(xpRepoRoot, "wrapper/stub/src/main/java")
    val xpHookCoreSourceDir: File = File(xpRepoRoot, "wrapper/hook-core/src/main/java")
    val xpHookCoreDexFile: File = layout.buildDirectory.file("generated/xp-assets/xp/hook_core.dex").get().asFile

    val buildHookCoreDexTask = tasks.register("buildHookCoreDex", BuildHookCoreDexTask::class.java) { task ->
        task.group = "xp"
        task.description = "编译 wrapper/hook-core 源码并用 d8 生成 build/generated/xp-assets/xp/hook_core.dex"
        task.stubSourceDir.set(xpHookCoreStubDir)
        task.hookCoreSourceDir.set(xpHookCoreSourceDir)
        task.androidJar.set(xpStubAndroidJar ?: rootProject.file("missing-android.jar"))
        task.dexFile.set(xpHookCoreDexFile)
        task.workDir.set(layout.buildDirectory.dir("hook-core-dex"))
        task.javaVersion.set("17")
        task.minApi.set(xpStubMinApi)
        task.javaHome.set(System.getProperty("java.home") ?: "")
        xpStubJavac?.let { task.javacPath.set(it.absolutePath) }
        xpStubD8?.let { task.d8Path.set(it.absolutePath) }
    }

    tasks.matching { it.name == "preBuild" }.configureEach { task ->
        task.dependsOn(buildHookCoreDexTask)
    }
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { task ->
        task.dependsOn(buildHookCoreDexTask)
    }

    val xpWrapperStubDir: File = File(xpRepoRoot, "wrapper/stub/src/main/java")
    val xpWrapperBuildTools: String = providers.gradleProperty("xp.wrapper.buildTools").orNull
        ?.trim()?.takeIf { it.isNotEmpty() }
        ?: buildToolsVersion
    val xpWrapperD8: File? = XpStubDex.resolveD8(xpStubSdkDir, xpWrapperBuildTools) ?: xpStubD8

    val buildXp89DexTask = tasks.register("buildXp89Dex", BuildWrapperDexTask::class.java) { task ->
        task.group = "xp"
        task.description = "编译 wrapper/xp89 源码并用 d8 生成 build/generated/xp-assets/xp/xp89.dex"
        task.stubSourceDir.set(xpWrapperStubDir)
        task.wrapperSourceDir.set(File(xpRepoRoot, "wrapper/xp89/src/main/java"))
        task.compileOnlyStubSourceDir.set(File(xpRepoRoot, "core/runtime/stub"))
        task.extraSourceDirs.from(File(xpRepoRoot, "core/runtime/java/io/xpatch/bridge"))
        task.androidJar.set(xpStubAndroidJar ?: rootProject.file("missing-android.jar"))
        task.dexFile.set(layout.buildDirectory.file("generated/xp-assets/xp/xp89.dex"))
        task.workDir.set(layout.buildDirectory.dir("wrapper-dex/xp89"))
        task.javaVersion.set("17")
        task.minApi.set(xpStubMinApi)
        task.javaHome.set(System.getProperty("java.home") ?: "")
        xpStubJavac?.let { task.javacPath.set(it.absolutePath) }
        xpWrapperD8?.let { task.d8Path.set(it.absolutePath) }
    }

    tasks.matching { it.name == "preBuild" }.configureEach { task ->
        task.dependsOn(buildXp89DexTask)
    }
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { task ->
        task.dependsOn(buildXp89DexTask)
    }

    for (xpWrapperModule in listOf("xp100", "xp101", "xp102")) {
        val xpWrapperVersion = xpWrapperModule.removePrefix("xp")
        val buildXpWrapperDexTask = tasks.register("buildXp${xpWrapperVersion}Dex", BuildWrapperDexTask::class.java) { task ->
            task.group = "xp"
            task.description = "编译 wrapper/$xpWrapperModule 源码并用 d8 生成 build/generated/xp-assets/xp/$xpWrapperModule.dex"
            task.stubSourceDir.set(xpWrapperStubDir)
            task.wrapperSourceDir.set(File(xpRepoRoot, "wrapper/$xpWrapperModule/src/main/java"))
            task.compileOnlyStubSourceDir.set(File(xpRepoRoot, "core/runtime/stub"))
            task.androidJar.set(xpStubAndroidJar ?: rootProject.file("missing-android.jar"))
            task.dexFile.set(layout.buildDirectory.file("generated/xp-assets/xp/$xpWrapperModule.dex"))
            task.workDir.set(layout.buildDirectory.dir("wrapper-dex/$xpWrapperModule"))
            task.javaVersion.set("17")
            task.minApi.set(xpStubMinApi)
            task.javaHome.set(System.getProperty("java.home") ?: "")
            xpStubJavac?.let { task.javacPath.set(it.absolutePath) }
            xpWrapperD8?.let { task.d8Path.set(it.absolutePath) }
        }
        tasks.matching { it.name == "preBuild" }.configureEach { task ->
            task.dependsOn(buildXpWrapperDexTask)
        }
        tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { task ->
            task.dependsOn(buildXpWrapperDexTask)
        }
    }

    val xpRuntimeDexFile = layout.buildDirectory.file("generated/xp-assets/xp/runtime.dex")

    val buildRuntimeDexTask = tasks.register("buildRuntimeDex", BuildRuntimeDexTask::class.java) { task ->
        task.group = "xp"
        task.description = "编译 runtime 源码并用 d8 生成 build/generated/xp-assets/xp/runtime.dex"
        task.hiddenStubSourceDir.set(File(xpRepoRoot, "core/runtime/stub"))
        task.stubSourceDir.set(File(xpRepoRoot, "core/runtime/java/stubs"))
        task.mainSourceDir.set(File(xpRepoRoot, "core/runtime/java"))
        task.androidJar.set(xpStubAndroidJar ?: rootProject.file("missing-android.jar"))
        task.dexFile.set(xpRuntimeDexFile)
        task.workDir.set(layout.buildDirectory.dir("runtime-dex"))
        task.javaVersion.set("8")
        task.minApi.set(xpStubMinApi)
        task.javaHome.set(System.getProperty("java.home") ?: "")
        xpStubJavac?.let { task.javacPath.set(it.absolutePath) }
        xpStubD8?.let { task.d8Path.set(it.absolutePath) }
    }

    tasks.matching { it.name == "preBuild" }.configureEach { task ->
        task.dependsOn(buildRuntimeDexTask)
    }
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { task ->
        task.dependsOn(buildRuntimeDexTask)
    }

    val xpFileProviderDexFile = layout.buildDirectory.file("generated/xp-assets/xp/file_provider.dex")

    val buildFileProviderDexTask = tasks.register("buildFileProviderDex", BuildFileProviderDexTask::class.java) { task ->
        task.group = "xp"
        task.description = "编译 manager/file_provider 源码并用 d8 生成 build/generated/xp-assets/xp/file_provider.dex"
        task.sourceDir.set(File(xpRepoRoot, "core/file_provider/bin"))
        task.androidJar.set(xpStubAndroidJar ?: rootProject.file("missing-android.jar"))
        task.dexFile.set(xpFileProviderDexFile)
        task.workDir.set(layout.buildDirectory.dir("file-provider-dex"))
        task.javaVersion.set("8")
        task.minApi.set(xpStubMinApi)
        task.javaHome.set(System.getProperty("java.home") ?: "")
        xpStubJavac?.let { task.javacPath.set(it.absolutePath) }
        xpStubD8?.let { task.d8Path.set(it.absolutePath) }
    }

    tasks.matching { it.name == "preBuild" }.configureEach { task ->
        task.dependsOn(buildFileProviderDexTask)
    }
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { task ->
        task.dependsOn(buildFileProviderDexTask)
    }

    val checkRuntimeVersionTask = tasks.register("checkRuntimeVersion", CheckRuntimeVersionTask::class.java) { task ->
        task.group = "xp"
        task.description = "校验 ApkPatcher.RUNTIME_VERSION 与内核 CoreEntry.RUNTIME_VERSION 一致"
        task.patcherFile.set(file("src/main/java/io/xpatch/patch/ApkPatcher.kt"))
        task.coreEntryFile.set(File(xpRepoRoot, "core/runtime/java/io/xpatch/core/CoreEntry.java"))
        task.latestLabelFile.set(file("src/main/java/io/xpatch/ui/screens/ScopeScreens.kt"))
    }

    val xpAssetsDir: File = file("src/main/assets/xp")
    val xpDebugAssetsDir: File = file("src/debug/assets/xp")
    val xpRuntimeSourceDir: File = File(xpRepoRoot, "core/runtime/java")
    val xpNativeCoreDir: File = File(xpRepoRoot, "hook/native-core")
    val xpCrashCoreDir: File = File(xpNativeCoreDir, "crash_core")
    val xpRustWorkspaceDir: File = File(xpNativeCoreDir, "rust")
    val xpGeneratedAssetsDir = layout.buildDirectory.dir("generated/xp-assets/xp")
    val xpNativeBuildRoot = layout.buildDirectory.dir("native")
    val xpNativeTempDir = layout.buildDirectory.dir("native/tmp")
    val xpAndroidPlatform: String = "android-29"
    val xpHookCoreMaxSize: Long = 2048L * 1024L

    val xpNdkDir: File? = XpNativeTools.resolveNdk(
        this,
        runCatching { ndkDirectory?.orNull }.getOrNull(),
        xpStubSdkDir,
    )
    val xpCmakeDir: File? = XpNativeTools.resolveCmakeDir(this, xpStubSdkDir)
    val xpCargo: File? = XpNativeTools.resolveCargo(this)
    val xpCargoHome: File? = XpNativeTools.resolveCargoHome(this, xpCargo)
    val xpRustupHome: File? = XpNativeTools.resolveRustupHome(this, xpCargoHome)
    val xpCargoOffline: Boolean = XpNativeTools.propertyBoolean(this, "xp.cargoOffline")

    val xpCargoRegistryDir: File = File(xpCargoHome ?: File(System.getProperty("user.home"), ".cargo"), "registry")
    val xpRustRemapFlags: String =
        "--remap-path-prefix=${xpCrashCoreDir.absolutePath}=/xp-native/crash_core " +
            "--remap-path-prefix=${xpRustWorkspaceDir.absolutePath}=/xp-native/rust " +
            "--remap-path-prefix=${xpCargoRegistryDir.absolutePath}=/xp-native/cargo-registry"

    val xpArm64Triple: String = XpNativeTools.rustTripleOf("arm64-v8a")
    val xpX86Triple: String = XpNativeTools.rustTripleOf("x86_64")
    val xpExpectedExports: String = XpNativeGate.EXPECTED_HOOK_CORE_EXPORTS.sorted().joinToString("\n")

    val xpCargoArm64Task = tasks.register("cargoCrashCoreArm64", CargoCrashCoreTask::class.java) { task ->
        task.group = "xp"
        task.description = "用 cargo-ndk 构建 arm64-v8a 的 crash_core 静态库"
        task.crateManifest.set(File(xpCrashCoreDir, "Cargo.toml"))
        task.crateLock.set(File(xpCrashCoreDir, "Cargo.lock"))
        task.crateSources.set(File(xpCrashCoreDir, "src"))
        task.rustTriple.set(xpArm64Triple)
        task.remapFlags.set(xpRustRemapFlags)
        task.offline.set(xpCargoOffline)
        task.crateDir.set(xpCrashCoreDir)
        xpCargo?.let { task.cargoExe.set(it) }
        xpNdkDir?.let { task.ndkDir.set(it) }
        xpCargoHome?.let { task.cargoHome.set(it) }
        xpRustupHome?.let { task.rustupHome.set(it) }
        task.tempDir.set(xpNativeTempDir)
        task.staticLib.set(File(xpCrashCoreDir, "target/$xpArm64Triple/release/libcrash_core.a"))
    }

    val xpCargoX86Task = tasks.register("cargoCrashCoreX86_64", CargoCrashCoreTask::class.java) { task ->
        task.group = "xp"
        task.description = "用 cargo-ndk 构建 x86_64 的 crash_core 静态库"
        task.crateManifest.set(File(xpCrashCoreDir, "Cargo.toml"))
        task.crateLock.set(File(xpCrashCoreDir, "Cargo.lock"))
        task.crateSources.set(File(xpCrashCoreDir, "src"))
        task.rustTriple.set(xpX86Triple)
        task.remapFlags.set(xpRustRemapFlags)
        task.offline.set(xpCargoOffline)
        task.crateDir.set(xpCrashCoreDir)
        xpCargo?.let { task.cargoExe.set(it) }
        xpNdkDir?.let { task.ndkDir.set(it) }
        xpCargoHome?.let { task.cargoHome.set(it) }
        xpRustupHome?.let { task.rustupHome.set(it) }
        task.tempDir.set(xpNativeTempDir)
        task.staticLib.set(File(xpCrashCoreDir, "target/$xpX86Triple/release/libcrash_core.a"))
    }

    val xpRustLock: File = File(xpRustWorkspaceDir, "Cargo.lock")

    val xpCmakeArm64Task = tasks.register("cmakeHookCoreArm64", CmakeHookCoreTask::class.java) { task ->
        task.group = "xp"
        task.description = "配置并构建 arm64-v8a 的 hook_core.so，并执行导出/段表/体积门禁"
        task.cmakeLists.set(File(xpNativeCoreDir, "CMakeLists.txt"))
        task.sourceDir.set(File(xpNativeCoreDir, "src"))
        task.thirdPartyDir.set(File(xpNativeCoreDir, "third_party"))
        task.crashLib.set(xpCargoArm64Task.flatMap { it.staticLib })
        task.androidAbi.set("arm64-v8a")
        task.androidPlatform.set(xpAndroidPlatform)
        task.ndkLabel.set(xpNdkDir?.name ?: "missing")
        task.cmakeLabel.set(xpCmakeDir?.name ?: "missing")
        task.expectedExports.set(xpExpectedExports)
        task.maxSizeBytes.set(xpHookCoreMaxSize)
        task.nativeCoreDir.set(xpNativeCoreDir)
        task.workDir.set(xpNativeBuildRoot.map { it.dir("arm64-v8a") })
        task.tempDir.set(xpNativeTempDir)
        xpCmakeDir?.let { dir ->
            task.cmakeExe.set(File(dir, XpNativeTools.executableName("cmake")))
            task.ninjaExe.set(File(dir, XpNativeTools.executableName("ninja")))
        }
        xpNdkDir?.let { ndk ->
            task.ndkDir.set(ndk)
            task.nmExe.set(XpNativeTools.llvmTool(ndk, "llvm-nm"))
            task.readelfExe.set(XpNativeTools.llvmTool(ndk, "llvm-readelf"))
        }
        task.libHookCore.set(task.workDir.file("libhook_core.so"))
    }

    val xpCmakeX86Task = tasks.register("cmakeHookCoreX86_64", CmakeHookCoreTask::class.java) { task ->
        task.group = "xp"
        task.description = "配置并构建 x86_64 的 hook_core.so，并执行导出/段表/体积门禁"
        task.cmakeLists.set(File(xpNativeCoreDir, "CMakeLists.txt"))
        task.sourceDir.set(File(xpNativeCoreDir, "src"))
        task.thirdPartyDir.set(File(xpNativeCoreDir, "third_party"))
        task.crashLib.set(xpCargoX86Task.flatMap { it.staticLib })
        task.androidAbi.set("x86_64")
        task.androidPlatform.set(xpAndroidPlatform)
        task.ndkLabel.set(xpNdkDir?.name ?: "missing")
        task.cmakeLabel.set(xpCmakeDir?.name ?: "missing")
        task.expectedExports.set(xpExpectedExports)
        task.maxSizeBytes.set(xpHookCoreMaxSize)
        task.nativeCoreDir.set(xpNativeCoreDir)
        task.workDir.set(xpNativeBuildRoot.map { it.dir("x86_64") })
        task.tempDir.set(xpNativeTempDir)
        xpCmakeDir?.let { dir ->
            task.cmakeExe.set(File(dir, XpNativeTools.executableName("cmake")))
            task.ninjaExe.set(File(dir, XpNativeTools.executableName("ninja")))
        }
        xpNdkDir?.let { ndk ->
            task.ndkDir.set(ndk)
            task.nmExe.set(XpNativeTools.llvmTool(ndk, "llvm-nm"))
            task.readelfExe.set(XpNativeTools.llvmTool(ndk, "llvm-readelf"))
        }
        task.libHookCore.set(task.workDir.file("libhook_core.so"))
    }

    val xpStageHookCoreTask = tasks.register("stageHookCoreAssets", StageHookCoreAssetsTask::class.java) { task ->
        task.group = "xp"
        task.description = "把两个 ABI 的 hook_core.so 暂存到 build/generated/xp-assets/xp"
        task.arm64So.set(xpCmakeArm64Task.flatMap { it.libHookCore })
        task.x86So.set(xpCmakeX86Task.flatMap { it.libHookCore })
        task.arm64Asset.set(xpGeneratedAssetsDir.map { it.file("hook_core.so") })
        task.x86Asset.set(xpGeneratedAssetsDir.map { it.file("hook_core_x86_64.so") })
    }

    tasks.matching { it.name == "preBuild" }.configureEach { task ->
        task.dependsOn(xpStageHookCoreTask)
    }
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { task ->
        task.dependsOn(xpStageHookCoreTask)
    }

    val checkReleaseAssetsTask = tasks.register("checkReleaseAssets", CheckReleaseAssetsTask::class.java) { task ->
        task.group = "xp"
        task.description = "校验发布资产（hook_core*.so 导出符号、runtime.dex 类集合、来源产物）与当前源码一致"
        task.assetsDir.set(xpAssetsDir)
        task.runtimeSourceDir.set(xpRuntimeSourceDir)
        task.debugAssetsDir.set(xpDebugAssetsDir)
        task.hookCoreSo.set(xpStageHookCoreTask.flatMap { it.arm64Asset })
        task.hookCoreX86So.set(xpStageHookCoreTask.flatMap { it.x86Asset })
        task.hookCoreBuildProduct.set(xpCmakeArm64Task.flatMap { it.libHookCore })
        task.hookCoreX86BuildProduct.set(xpCmakeX86Task.flatMap { it.libHookCore })
        task.runtimeDex.set(xpRuntimeDexFile)
        task.stubDex.set(xpStubDexFile)
        task.stubSourceDir.set(File(xpRepoRoot, "stub"))
        task.androidSdkDir.set(providers.provider { xpStubSdkDir })
        task.nmPath.set(providers.provider { XpNativeGate.resolveNm(xpStubSdkDir)?.absolutePath ?: "" })
        task.dependsOn(buildRuntimeDexTask)
        task.dependsOn(xpStageHookCoreTask)
        task.dependsOn(buildStubDexTask)
    }

    tasks.matching { it.name == "check" || it.name == "assembleRelease" || it.name == "bundleRelease" }
        .configureEach { task ->
            task.dependsOn(checkRuntimeVersionTask)
        }

    tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }
        .configureEach { task ->
            task.dependsOn(checkReleaseAssetsTask)
        }

    tasks.matching { it.name == "mergeReleaseAssets" }.configureEach { task ->
        task.dependsOn(checkReleaseAssetsTask)
    }

    val verifyNativeBaselineTask = tasks.register("verifyNativeBaseline", VerifyNativeBaselineTask::class.java) { task ->
        task.group = "xp"
        task.description = "校验两个 ABI 的 hook_core.so 体积与 SHA256 等于原生基线"
        task.arm64So.set(xpCmakeArm64Task.flatMap { it.libHookCore })
        task.x86So.set(xpCmakeX86Task.flatMap { it.libHookCore })
    }
    verifyNativeBaselineTask.configure { it.dependsOn(xpCmakeArm64Task, xpCmakeX86Task) }
    tasks.matching { it.name == "check" || it.name == "assembleRelease" || it.name == "bundleRelease" }
        .configureEach { task ->
            task.dependsOn(verifyNativeBaselineTask)
        }

    val xpZipAlign: File? = XpBuildTools.resolveBuildTool(xpStubSdkDir, buildToolsVersion, "zipalign")
    val xpApkSigner: File? = XpBuildTools.resolveBuildTool(xpStubSdkDir, buildToolsVersion, "apksigner")
    val xpPython: String? = XpBuildTools.resolvePython()

    fun xpBool(name: String, default: Boolean): Boolean =
        XpNativeTools.property(this, name)?.lowercase()
            ?.let { it == "true" || it == "on" || it == "1" || it == "yes" }
            ?: default

    fun xpFile(value: String): File {
        val file = File(value)
        return if (file.isAbsolute) file else File(xpRepoRoot, value)
    }

    val verifyPackagedAssetsTask = tasks.register("verifyPackagedAssets", VerifyPackagedAssetsTask::class.java) { task ->
        task.group = "xp"
        task.description = "解包 release APK，断言 assets/xp 的生成资产与生成目录逐字节一致"
        task.apk.set(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
        XpNativeTools.property(this, "xp.verifyPackagedAssets.apk")?.let { task.apk.set(xpFile(it)) }
        task.generatedAssetsDir.set(xpGeneratedAssetsDir)
        task.assetNames.set(
            listOf(
                "hook_core.so",
                "hook_core_x86_64.so",
                "runtime.dex",
                "file_provider.dex",
                "stub.dex",
                "hook_core.dex",
                "xp89.dex",
                "xp100.dex",
                "xp101.dex",
                "xp102.dex",
            )
        )
    }
    verifyPackagedAssetsTask.configure { it.mustRunAfter("assembleRelease") }

    val xpSignTask = tasks.register("signApk", SignApkTask::class.java) { task ->
        task.group = "xp"
        task.description = "对 APK 做 16 KB 对齐并用 keystore 签名，产出固定路径的已签名 APK"
        task.outputApk.set(layout.buildDirectory.file("outputs/apk/signed/app-signed.apk"))
        XpNativeTools.property(this, "xp.sign.input")?.let { task.inputApk.set(xpFile(it)) }
        XpNativeTools.property(this, "xp.sign.output")?.let { task.outputApk.set(xpFile(it)) }
        XpNativeTools.property(this, "xp.sign.keystore")?.let { task.keystore.set(xpFile(it)) }
        task.alias.set(XpNativeTools.property(this, "xp.sign.alias") ?: "release")
        XpNativeTools.property(this, "xp.sign.storePass")?.let { task.storePass.set(it) }
        XpNativeTools.property(this, "xp.sign.keyPass")?.let { task.keyPass.set(it) }
        task.minSdk.set(XpNativeTools.property(this, "xp.sign.minSdk")?.toIntOrNull() ?: 28)
        xpZipAlign?.let { task.zipAlignPath.set(it.absolutePath) }
        xpApkSigner?.let { task.apkSignerPath.set(it.absolutePath) }
    }

    val checkSizeBudgetTask = tasks.register("checkSizeBudget", CheckSizeBudgetTask::class.java) { task ->
        task.group = "xp"
        task.description = "硬性校验 APK 体积预算（超预算即失败，可用 -Pxp.sizeBudget.* 覆盖）"
        task.apk.set(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
        XpNativeTools.property(this, "xp.sizeBudget.apk")?.let { task.apk.set(xpFile(it)) }
        task.cleanBytes.set(XpNativeTools.property(this, "xp.sizeBudget.cleanBytes")?.toLongOrNull() ?: 0L)
        task.embedded.set(xpBool("xp.sizeBudget.embedded", false))
        task.managerBytes.set(XpNativeTools.property(this, "xp.sizeBudget.managerBytes")?.toLongOrNull() ?: 9437184L)
        val applyManager = XpNativeTools.property(this, "xp.sizeBudget.applyManager")
        if (applyManager != null) {
            task.applyManagerBudget.set(
                applyManager.lowercase().let { it == "true" || it == "on" || it == "1" || it == "yes" }
            )
        } else {
            task.applyManagerBudget.set(task.apk.map { it.asFile.absolutePath.contains("build-app") })
        }
    }
    checkSizeBudgetTask.configure { it.mustRunAfter("assembleRelease") }

    val checkAttributionTask = tasks.register("checkAttribution", CheckAttributionTask::class.java) { task ->
        task.group = "xp"
        task.description = "校验 LICENSE / ACKNOWLEDGEMENTS / 兼容签名材料的归属与署名"
        task.rootDir.set(xpRepoRoot)
        task.licenseFile.set(File(xpRepoRoot, "LICENSE"))
        task.acknowledgementsFile.set(File(xpRepoRoot, "docs/ACKNOWLEDGEMENTS.md"))
        task.toolsDir.set(File(xpRepoRoot, "tools"))
        task.signAssetsDir.set(File(xpRepoRoot, "app/src/main/assets/xp/sign"))
        task.scanSources.from(
            fileTree(xpRepoRoot).apply {
                include("**/*.kt", "**/*.java")
                exclude("**/build/**", "**/build-*/**", "**/.git/**", "**/third_party/**", "**/node_modules/**", "**/__pycache__/**")
            }
        )
        task.strict.set(
            XpNativeTools.property(this, "xp.attribution.mode")?.lowercase() != "advisory"
        )
    }
    tasks.matching { it.name == "check" }.configureEach { task ->
        task.dependsOn(checkAttributionTask)
    }

    val verifyObfuscationTask = tasks.register("verifyObfuscation", VerifyObfuscationTask::class.java) { task ->
        task.group = "xp"
        task.description = "对注入产物做反痕迹体检（条目名 / 清单 / 内容 / 注入元数据 / 布局自洽）"
        task.apk.set(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
        XpNativeTools.property(this, "xp.verifyObfuscation.apk")?.let { task.apk.set(xpFile(it)) }
        XpNativeTools.property(this, "xp.verifyObfuscation.source")?.let { task.sourceApk.set(xpFile(it)) }
        task.withZipfp.set(xpBool("xp.verifyObfuscation.withZipfp", false))
        task.auditLegacy.set(xpBool("xp.verifyObfuscation.auditLegacy", false))
        task.zipfpScriptPath.set(
            XpNativeTools.property(this, "xp.verifyObfuscation.zipfp") ?: ""
        )
        xpPython?.let { task.pythonPath.set(it) }
    }

    verifyObfuscationTask.configure { it.mustRunAfter("assembleRelease") }

    tasks.register("releaseVerify") { task ->
        task.group = "xp"
        task.description = "发布校验链：assembleRelease → checkSizeBudget → checkAttribution → verifyNativeBaseline → verifyPackagedAssets"
        task.dependsOn(
            "assembleRelease",
            checkSizeBudgetTask,
            checkAttributionTask,
            verifyNativeBaselineTask,
            verifyPackagedAssetsTask,
        )
    }
}

