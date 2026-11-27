# 构建

> 沙箱 / CI 环境下的额外说明（`GRADLE_USER_HOME`、Kotlin 编译进程、
> `problems-report.html` 报错但编译成功）见 [`build-notes.md`](build-notes.md)。

## 依赖

所有工具链统一安装在共享根 `D:\dev`，全项目复用，不放进仓库、也不放进 `work/`。

- JDK 17 或更高（构建脚本需要 `java`）：`D:\dev\jdk-21`
- Gradle：仓库自带 wrapper（`manager/gradlew` / `manager/gradlew.bat`，固定 9.7.1），无需预装。
  `GRADLE_USER_HOME` 直接用共享缓存 `D:\dev\gradle-home`（内含 9.7.1 发行包与全部依赖 jar），
  离线构建可直接复用，不需要额外配 `GRADLE_RO_DEP_CACHE`。
- Android SDK：`manager/local.properties` 的 `sdk.dir` 指向 `D:\dev\android-sdk`，Gradle 从中解析
  `build-tools`（提供 `d8`、`zipalign`、`apksigner`）、`platforms` 里的 `android.jar`、
  NDK（`app/build.gradle.kts` 的 `ndkVersion`）与 `cmake/<版本>/bin` 下的 `cmake`、`ninja`
- Rust 工具链：`D:\dev\rust`（`cargo`、`rustc`、`cargo-ndk` 与 `rustup/toolchains`），
  以及 `aarch64-linux-android`、`x86_64-linux-android` 两个 target。构建时由
  `XpNativeTools.resolveCargo` 优先解析该路径，无需导出 `CARGO_HOME` / `RUSTUP_HOME`；
  离线时加 `-Pxp.cargoOffline=true`
- Python 3.10+（重打包脚本）

## 1. 构建原生内核

`hook_core.so` 由 Gradle 从源码构建，仓库里没有构建脚本：

```powershell
cd manager
./gradlew.bat :app:stageHookCoreAssets
```

bash / MSYS 环境把 `./gradlew.bat` 换成 `./gradlew`。

任务链是 `cargoCrashCoreArm64` / `cargoCrashCoreX86_64`（`cargo-ndk` 构建 `crash_core`）→
`cmakeHookCoreArm64` / `cmakeHookCoreX86_64`（CMake + Ninja 构建 `xpCore`，内置产物门禁）→
`stageHookCoreAssets`（改名暂存到 `manager/build-app/generated/xp-assets/xp/`）。`assembleRelease`
会自动带上这条链，不需要单独构建。两个 ABI 的构建目录分别是 `manager/build-app/native/arm64-v8a`
与 `.../x86_64`，互不复用。

门禁在 CMake 任务内生效：`llvm-nm -D --defined-only` 必须恰好 12 个导出且与白名单一致，
`llvm-readelf -S` 中不得出现 `.symtab` / `.strtab`，体积必须小于 1 MB；任一项不满足即任务失败，
不会把不合格的 `.so` 放进资产目录。基线哈希与工具链解析见 [`native-core-README.md`](native-core-README.md)。

## 2. 构建内核 dex

内核 dex 由 Gradle 生成，无需单独跑脚本：`:app:buildRuntimeDex` 与 `:app:buildFileProviderDex` 会在 `:app:assembleRelease` 时执行，产物是 `manager/build-app/generated/xp-assets/xp/runtime.dex` 与 `manager/build-app/generated/xp-assets/xp/file_provider.dex`。

任务流程：`javac` 编译 `runtime/stub/` 里的隐藏 API 存根 → `javac` 编译 `runtime/java/`（`-bootclasspath` 里存根目录排在 `android.jar` 之前，隐藏签名对桥接类可见；`runtime/java/stubs/` 与 `runtime/stub/` 只作编译期符号，不进 dex）→ `d8` 生成 `classes.dex`。

## 3. 校验 dex

安装前强烈建议先跑一次 ART 校验探针（`tools/dex-verify/`），
它会在真机上用系统 ART 真实加载并校验所有关键类：

```powershell
adb push manager/build-app/generated/xp-assets/xp/runtime.dex /data/local/tmp/xpatch.dex
adb shell "CLASSPATH=/data/local/tmp/verify.dex app_process /data/local/tmp DexVerify /data/local/tmp/xpatch.dex"
# 期望输出：ALL OK
```

## 4. 写回目标 APK

`repack.py` 采用**原位替换**：只替换目标 APK 中目标条目的压缩数据与头部 CRC/长度，
不重建整个 zip。这样能保住原包的存储布局与体积，避免重打包导致包体翻倍。

```powershell
python ./tools/repack.py app-base.apk manager/build-app/generated/xp-assets/xp/runtime.dex --entry classes.dex
# 产物：build/app-base-repacked.apk
```

> 说明：部分应用的 APK 内部存在共享数据区（多个条目指向同一段数据），
> 用通用 zip 库重建会把这段数据复制多份，导致包体膨胀。原位替换可以避免该问题。

## 5. 对齐与签名

`signApk` 负责 16 KB 对齐（`zipalign -P 16`）、v2/v3 签名与签名后回归校验，
默认产出 `manager/build-app/outputs/apk/signed/app-signed.apk`：

```powershell
./manager/gradlew.bat -p manager :app:signApk `
    -Pxp.sign.input=build/app-base-repacked.apk `
    -Pxp.sign.output=build/app-signed.apk `
    -Pxp.sign.keystore=./release.p12 -Pxp.sign.alias=release -Pxp.sign.storePass=<口令>
```

口令用 `-Pxp.sign.storePass=`（可选 `-Pxp.sign.keyPass=`，缺省与 storePass 相同）传入，不写进仓库。

覆盖安装要求签名与目标应用当前签名一致；首次使用请先在设备上确认签名指纹：

```powershell
adb shell dumpsys package <package> | Select-String signatures
```

## 6. 安装

```powershell
adb install -r build/app-signed.apk
```

部分厂商 ROM 会拦截 `adb install` 的同版本覆盖，此时把 APK 推到 `/sdcard/Download/`
用安装器界面更新即可。
