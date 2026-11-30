# XPatch native core

XPatch 注入运行时的原生内核，位于 XPatch 仓库的 `hook/native-core/` 子目录。源码原为独立本地仓库，经
`git subtree` 合并迁入，保留原提交历史。

## 内容

- `src/glue.cpp` JNI 入口、隐藏 API 豁免、签名绕过 glue
- `src/plt_redirect.cpp` PLT 重定向与 IO 重定向
- `crash_core/` Rust 崩溃捕获静态库（`cargo-ndk` 构建为 `libcrash_core.a`，链接进 `hook_core.so`）
- `CMakeLists.txt` CMake target 名 xpCore，产物 `hook_core`
- `third_party/` LSPlant 与 Dobby 源码

## 构建

原生内核由 manager 的 Gradle 任务构建，仓库里没有任何 PowerShell 脚本参与：

```bash
cd manager
./gradlew :app:assembleRelease
```

`assembleRelease`（以及任何触发 `preBuild` / `merge*Assets` 的构建）会自动跑完下面这条任务链，
也可以只跑最后一步验证原生资产：

```bash
cd manager
./gradlew :app:stageHookCoreAssets
```

| 任务 | 作用 | 产物 |
| --- | --- | --- |
| `cargoCrashCoreArm64` | `cargo ndk -t aarch64-linux-android` 构建 crash_core | `hook/native-core/crash_core/target/aarch64-linux-android/release/libcrash_core.a` |
| `cargoCrashCoreX86_64` | `cargo ndk -t x86_64-linux-android` 构建 crash_core | `hook/native-core/crash_core/target/x86_64-linux-android/release/libcrash_core.a` |
| `cmakeHookCoreArm64` | configure + 构建 arm64 `xpCore`，并执行产物门禁 | `build-app/native/arm64-v8a/libhook_core.so` |
| `cmakeHookCoreX86_64` | configure + 构建 x86_64 `xpCore`，并执行产物门禁 | `build-app/native/x86_64/libhook_core.so` |
| `stageHookCoreAssets` | 改名暂存到 APK 资产目录 | `build-app/generated/xp-assets/xp/hook_core.so`、`hook_core_x86_64.so` |

两个 ABI 用彼此独立的构建目录，从不复用；`cargo` / `cmake` 任务可缓存，输入分别是 Cargo
清单与 `crash_core/src`、以及 `CMakeLists.txt` + `src/**` + `third_party/**` + `libcrash_core.a`。

### 工具链解析

- NDK：`app/build.gradle.kts` 用 `android.ndkVersion` 固定版本，经 AGP 的
  `androidComponents.sdkComponents.ndkDirectory` 解析；可用 `-Pxp.ndk=<NDK 目录>` 覆盖。
- CMake / Ninja：SDK 的 `cmake/<版本>/bin`，默认 3.30.3，缺失时取已安装的最高版本；
  可用 `-Pxp.cmake=<cmake bin 目录>` 覆盖。
- cargo：优先共享根 `D:\dev\rust\cargo\bin`，再退回 PATH → `CARGO_HOME/bin` → `~/.cargo/bin`；
  可用 `-Pxp.cargo=<cargo 可执行文件>` 覆盖。`CARGO_HOME` / `RUSTUP_HOME` 未设时推断到
  `D:\dev\rust\cargo`、`D:\dev\rust\rustup`。
- 离线：`-Pxp.cargoOffline=true` 给 cargo 设 `CARGO_NET_OFFLINE=true`，默认关闭。

### 产物门禁

`cmakeHookCoreArm64` / `cmakeHookCoreX86_64` 内置验收，任一项不满足即让任务失败，不会继续暂存：

- `llvm-nm -D --defined-only` 恰好 12 个动态导出，且与白名单完全一致（`JNI_OnLoad` 与 11 个 JNI 方法）；
- `llvm-readelf -S` 中无 `.symtab`、无 `.strtab`（链接已带 `-Wl,-s`）；
- 体积 < 1 MB。

## 第三方依赖

第三方源码以子目录形式内置于 `third_party/`，消费模块的 CMake 通过 `add_subdirectory` 从源码构建，
不再链接仓库外的预编译 `.a`：

- `third_party/lsplant`：LSPlant（含其内置的 `src/main/jni/external/dex_builder` 与 `parallel_hashmap`）
- `third_party/dobby`：Dobby

上游许可文件随源码保留：`third_party/dobby/LICENSE`、`third_party/lsplant/src/main/jni/external/dex_builder/LICENSE`、
`.../external/parallel_hashmap/LICENSE`。

## 平台与基线

arm64 与 x86_64 都显式按 `ANDROID_PLATFORM=android-29` 构建（Gradle 任务的固定参数，与 manager 的
`minSdk 29`、`targetSdk 37` 的顶层平台一致），`third_party/` 里的源码随同一平台一起编译；
不要给第三方库改用更低平台单独预编译，否则 libc 依赖会分叉（例如 TLS 走 pthread 而不是 native TLS）。

当前基线（vendored 源码 + `android-29` + 虚拟根 `/xp-native` 重建）：

| ABI | 构建目录 | 体积 | SHA256 |
| --- | --- | --- | --- |
| arm64-v8a | `build-app/native/arm64-v8a/` | 452,176 B | `AA07E2BC76EACD43F8DF7DA253E1663422E361F23206001174E887AA62A956A4` |
| x86_64 | `build-app/native/x86_64/` | 487,368 B | `B744A36993373D6B5E60A0C735D2ACD87E86BC33FFFADC5F895D9FC755828B4A` |

上表为 LSPlant 升级至上游 HEAD（`43fbc87`，去掉标准库模块转换）并保留自有 A17 补丁、
Dobby 同步上游 `c1da031` 日志头修复后的基线。

两个 ABI 都连续两次清空 `crash_core/target` 与构建目录后重建，两次产物字节一致，因此现表是可跨机器
复现的基线。做法是编译期路径重映射：C/C++ 侧由 `CMakeLists.txt` 的目录级 `add_compile_options` 把
源码根映射到 `/xp-native`（`-ffile-prefix-map` / `-fmacro-prefix-map` / `-fdebug-prefix-map`，
覆盖 `dobby`、`lsplant`、`dex_builder`、`xpCore` 全部 target）；Rust 侧由 `cargoCrashCore*` 任务
向 `RUSTFLAGS` 追加重映射，把 `crash_core/` 与 cargo registry 分别映射到 `/xp-native/crash_core`、
`/xp-native/cargo-registry`。字符串扫描确认两个 `.so` 与 `libcrash_core.a` 内只剩 `/xp-native/...`，
不再出现 `D:/ovo/wrok`、`D:\ovo\wrok`、`xpatch-work` 等机器路径。

LSPlant 升级前的 arm64 `447,992 B` / `0C28ADE6…`、x86_64 `483,832 B` / `A68AECF9…` 以及更早的
arm64 `447,992 B` / `5F192693…`、x86_64 `483,848 B` / `7C9D39B9…` **均已废弃**。其中
`5F192693…` / `7C9D39B9…` 把
`third_party/dobby` 的 `__FILE__` 硬编码映射到另一台机器的 `D:/ovo/wrok/fpa/dobby-lsposed`，
其余 target 与 Rust 侧仍带本机绝对路径，换机器哈希必变。更早的 arm64 基线 `448,152 B` /
`B0F14E76…` 也已失效：它链接的第三方静态库按 `android-28` 编译，与顶层的 `android-29` 混用；
统一从源码按 29 构建后依赖改用 native TLS，另有 dobby 头 `__FILE__` 中的 `./` 被新版 clang
规范化（2 字节）。逐字节复现旧值没有意义，以现表为准。

## 沙箱注意

CMake 的编译器探测走 `try_compile`（内部再调 ninja→cmd.exe），在受限沙箱里会挂住。Gradle 任务
固定传入 `-DCMAKE_C_COMPILER_WORKS=1`、`-DCMAKE_CXX_COMPILER_WORKS=1`、`-DCMAKE_ASM_COMPILER_WORKS=1`、
`-DCMAKE_C_ABI_COMPILED=1`、`-DCMAKE_CXX_ABI_COMPILED=1`、`-DCMAKE_ASM_ABI_COMPILED=1`，跳过这段探测，
configure 在沙箱里约 2 秒完成；这些开关只关掉探测，不改任何编译/链接参数，产物哈希与基线一致。

任务用 Gradle 的 `ExecOperations` 直接调用 `cargo.exe` 与 `cmake.exe`（不经 PowerShell 包装）。
Gradle 本身的沙箱注意事项见 [`build-notes.md`](build-notes.md)。