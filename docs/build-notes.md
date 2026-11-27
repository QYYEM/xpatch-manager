# 构建备注（沙箱 / CI）

面向「没有图形界面、没有网络、只有部分目录可写」的沙箱环境跑 `assembleRelease` 的场景。
常规构建流程见 [`build.md`](build.md)，这里只记沙箱里额外要处理的事。

## 环境变量

| 变量 | 作用 |
| --- | --- |
| `GRADLE_USER_HOME` | Gradle 的依赖缓存、wrapper 发行版、守护进程日志都放这里。统一用共享目录 `D:\dev\gradle-home`，沙箱里默认的 `%USERPROFILE%\.gradle` 往往不可写 |
| `GRADLE_RO_DEP_CACHE` | 只读依赖缓存，可选。共享 `D:\dev\gradle-home` 已含全部依赖 jar，无需再配 |
| `JAVA_HOME` | Gradle 9 需要 JDK 17+；`d8.bat` 也靠它找 `java`（PATH 里没有 java 时尤其要设） |

```powershell
$env:GRADLE_USER_HOME     = 'D:\dev\gradle-home'
$env:JAVA_HOME            = 'D:\dev\jdk-21\jdk-21.0.12.1+1'
```

`GRADLE_USER_HOME` 统一指向共享目录 `D:\dev\gradle-home`（内含 `wrapper/dists/gradle-9.7.1-bin`
与完整的 `caches/modules-2`），全项目复用，不再往工作区 `work/` 里放 Gradle 缓存。

## Kotlin 编译进程

沙箱里 Kotlin 守护进程经常起不来（端口被拦、子进程被限制），表现为构建卡在
`Waiting for the Kotlin daemon` 或直接超时。改成在 Gradle 守护进程内编译：

```powershell
./gradlew.bat :app:assembleRelease -Dkotlin.compiler.execution.strategy=in-process
```

代价是内存占用上升（配合 `org.gradle.jvmargs=-Xmx3072m`），换来的是不会因为守护进程
握手失败而中断。该参数由 Kotlin Gradle 插件读取；AGP 9 的内置 Kotlin 编译（产物在
`intermediates/built_in_kotlinc/` 下）即使不识别它也不会报错，最坏情况是没有效果而不是构建失败。
仓库自带 wrapper，Gradle 版本固定为 9.7.1：Windows 用 `manager\gradlew.bat`，
bash / MSYS 用 `manager/gradlew`。发行版已预置在 `GRADLE_USER_HOME/wrapper/dists/` 时无需联网；
干净 checkout 首次运行会自动下载。

## `problems-report.html` 的 AccessDenied：BUILD FAILED 但编译成功

**现象**

```
FAILURE: Build failed with an exception.

* What went wrong:
java.nio.file.AccessDeniedException: ...\build\reports\problems\problems-report.html
```

**判读**

Gradle 在构建结束时会写 HTML 问题报告。报告写不进去（目录只读、文件被杀毒软件或编辑器占用、
上一轮构建留下的只读属性）会让整次构建以 `BUILD FAILED` 收尾，但**编译和打包通常已经完成**。
这时不要回滚、也不要重跑，先确认产物是不是新的：

```powershell
# 1) Kotlin 编译产物（AGP 9 的内置 Kotlin 编译落在 built_in_kotlinc 下）
Get-ChildItem manager\app\build\intermediates\built_in_kotlinc\release\compileReleaseKotlin\classes -Recurse |
    Sort-Object LastWriteTime -Descending | Select-Object -First 5 LastWriteTime, FullName

# 2) 最终 APK
Get-ChildItem manager\app\build\outputs\apk\release\*.apk |
    Select-Object LastWriteTime, Length, Name

# 3) 报告文件本身（若存在且时间戳是旧的，说明本次根本没写成功）
Get-Item manager\build\reports\problems\problems-report.html -ErrorAction SilentlyContinue
```

判定规则：

- `built_in_kotlinc\release\` 下的 `.class` 时间戳是本次构建时间 → 编译确实成功，
  `BUILD FAILED` 只来自报告写盘；
- APK 的时间戳与体积都更新了 → 打包也成功，可以直接装机验证；
- 两者都没更新 → 才是真的编译失败，回到完整输出里找第一条 `e: ` / `error:`。

彻底绕开报告：加 `--no-problems-report`（等价于 `-Dorg.gradle.problems.report=false`），
或者构建前删掉 `manager/build/reports/problems` 并确认该目录可写。

## 与引导桩构建链相关的两个行为

四个 dex 侧 `xp` 门禁任务（`buildStubDex` / `verifyStubDex` / `checkReleaseAssets` / `checkRuntimeVersion`）
的任务类与工具对象在 `manager/buildSrc/src/main/kotlin/io/xpatch/gradle/` 下，
由 `app/build.gradle.kts` 末尾的 `registerXpTasks` 注册并挂到构建生命周期；改门禁逻辑改 buildSrc，
改资产路径与挂载点改 `XpTasks.kt`。

- `:app:buildStubDex` 把 `manager/stub` 的 `.java` 源码用 `javac` 编译、再用 `d8` 转成
  `manager/build-app/generated/xp-assets/xp/stub.dex`。该生成目录作为 assets 源目录参与打包，
  `stub.dex` 只存在于构建产物里，仓库中没有副本。找不到 `javac` / `d8` / `android.jar`、
  `manager/stub` 下没有源码、任一工具退出码非零或没有产出 dex，任务都直接失败并中断
  `assembleRelease`。`javac` 默认按 Java 11，`d8` 默认 `--min-api 29`，分别用
  `-Pxp.stub.javaVersion=`、`-Pxp.stub.minApi=` 覆盖。
- `:app:verifyStubDex` 依赖 `buildStubDex`，挂在 `check` / `assembleRelease` / `bundleRelease` 上。
  它校验 `stub.dex` 里有两个引导桩类 `AppEntry`、`XpProvider`，有 `manager/stub` 源码里的
  全部类，并逐条比对 `EXPECTED_STUB_METHODS` 的公开方法签名（构造器与 `instantiate*`、
  provider 的 `onCreate` / `query` / `getType` 等）。默认严格，缺类或缺方法直接失败；
  `-Pxp.stub.verifyStrict=false` 降为警告。

## 原生内核（hook_core.so）

`cargoCrashCoreArm64` / `cargoCrashCoreX86_64` / `cmakeHookCoreArm64` / `cmakeHookCoreX86_64` /
`stageHookCoreAssets` 五个任务由 buildSrc 里的 `XpNativeTools`、`CargoCrashCoreTask`、`CmakeHookCoreTask`、`StageHookCoreAssetsTask` 实现，挂在 `preBuild` 与
`merge*Assets` 上，`assembleRelease` 不额外传参即可完成两个 ABI 的原生构建。

- **不再依赖任何 PowerShell 脚本**：任务用 Gradle 的 `ExecOperations` 直接调用 `cargo.exe` / `cmake.exe`，
  没有 PowerShell 包装，也不经过 `Start-Process`。
- **configure 不会挂住**：任务固定传 `-DCMAKE_C_COMPILER_WORKS=1`、`-DCMAKE_CXX_COMPILER_WORKS=1`、
  `-DCMAKE_ASM_COMPILER_WORKS=1`、`-DCMAKE_ABI_COMPILED=1` 的六个开关，跳过 `try_compile` 探测；
  沙箱里 configure 约 2 秒即可完成。
- **工具链**：NDK 走 AGP（`android.ndkVersion` + `androidComponents.sdkComponents.ndkDirectory`），
  CMake/Ninja 走 SDK 的 `cmake/3.30.3/bin`，cargo 优先走共享根 `D:\dev\rust\cargo\bin`，
  再退回 PATH → `CARGO_HOME/bin` → `~/.cargo/bin`。`CARGO_HOME` / `RUSTUP_HOME` 未设时按同一线索
  推断（`D:\dev\rust\cargo`、`D:\dev\rust\rustup`），因此不需要额外导出 Rust 环境变量；
  要显式覆盖用 `-Pxp.cargo=`、`-Pxp.cargoHome=`、`-Pxp.rustupHome=`。
- **离线**：Gradle 的 `--offline` 只管 Maven 依赖；cargo 需要离线时加 `-Pxp.cargoOffline=true`。
- **缓存**：两个 cargo 任务与两个 cmake 任务是 `@CacheableTask`，输入分别是 `Cargo.toml`/`Cargo.lock`/
  `crash_core/src` 与 `CMakeLists.txt`/`src`/`third_party`/`libcrash_core.a`；改 `third_party/` 会触发
  重新构建，改 `README` 不会。
- **门禁**：导出数量与白名单、`.symtab`/`.strtab` 剥离、体积 < 1 MB 都在 CMake 任务里判失败，
  不会只打警告。
