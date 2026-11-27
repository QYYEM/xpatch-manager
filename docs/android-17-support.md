# Android 17（API 37）适配记录

本文只记录仓库内能从**代码、提交或随代码入库的资产**核实的内容。凡只有声明、没有可复核证据的，
一律标「未确认」。

证据基线：`main` 分支 `527bde5`（2026-11-29）。该提交只新增 `docs/architecture-notes.md`，
未改动本文引用的代码行。历史提交中 `23c0705` 是仓库首个提交，
`750c8b2` 之后 `*.dex` / `*.so` 不再入库，因此部分结论只能落在「历史资产」或「本地构建产物」上，
文中会分别注明。

## 背景

### 平台与构建基线（当前实际值）

| 项 | 值 | 位置 |
| --- | --- | --- |
| `compileSdk` | 37 | `manager/app/build.gradle.kts:8`（`xpCompileSdk`）、`:13`（赋值） |
| `buildToolsVersion` | `37.0.0` | `manager/app/build.gradle.kts:9`、`:14` |
| `minSdk` | 29 | `manager/app/build.gradle.kts:18` |
| `targetSdk` | 37 | `manager/app/build.gradle.kts:19` |
| Java 版本 | 17 | `manager/app/build.gradle.kts:47-48` |
| AGP / Kotlin | 9.1.0 / 2.4.10 | `manager/build.gradle.kts:2-3` |
| 内核 dex | `d8 --min-api 29` | `manager/buildSrc/src/main/kotlin/io/xpatch/gradle/BuildRuntimeDexTask.kt` |
| 引导桩 dex | `xp.stub.minApi=29` | `manager/gradle.properties:9`、`manager/buildSrc/src/main/kotlin/io/xpatch/gradle/XpTasks.kt:39-41`、`BuildStubDexTask.kt:154` |
| file_provider dex | `--min-api 29` | `manager/buildSrc/src/main/kotlin/io/xpatch/gradle/BuildFileProviderDexTask.kt` |
| 原生内核 | `ANDROID_PLATFORM=android-29` | `manager/buildSrc/src/main/kotlin/io/xpatch/gradle/XpTasks.kt`（`xpAndroidPlatform`）、`CmakeHookCoreTask.kt`（`-DANDROID_PLATFORM`） |
| 16 KB 页对齐 | 链接参数 / zip 额外字段 / zipalign | `native-core/CMakeLists.txt:63-64`、`manager/app/src/main/java/io/xpatch/patch/ApkPatcher.kt:1854`、`manager/buildSrc/src/main/kotlin/io/xpatch/gradle/SignApkTask.kt` |

`manager/app/build.gradle.kts:99` 把 `xpCompileSdk`、`xpBuildToolsVersion` 与 AGP 解析出的 NDK 目录传入 `registerXpTasks`，
也就是说「37」这个平台版本同时决定了 manager 编译、`android.jar` 选择（`XpStubDex.resolveAndroidJar`，
见 `manager/buildSrc/src/main/kotlin/io/xpatch/gradle/XpStubDex.kt`）与引导桩 d8 的 `--lib`。

构建环境侧同样以 37 为准：Gradle 经 `local.properties` 的 `sdk.dir` 从 `platforms/android-37.0/android.jar`
与 `build-tools/37.0.0` 解析依赖。

### 何时开始支持

- 首个提交 `23c0705`（2026-11-05，`chore: 初始化 XPatch 免 Root LSP 框架仓库`）里
  `build.gradle.kts` 已经是 `compileSdk = 37` / `targetSdk = 37` / `buildToolsVersion = "37.0.0"`。
- `git log -S"37" -- manager/app/build.gradle.kts` 只命中 `23c0705`、`dd91df9`
  （把平台版本提取成 `xpCompileSdk` 常量，值不变）和一次等价变更，**没有**「36 → 37」这类升级提交。
- 全部 165 个提交里，提交正文明确提到 `targetSdk 37` 的只有 `3b1bb1b`
  （`build: minSdk 29、stub/runtime 门禁与备份规则`；与 `6d621b7` 同树，是 squash 产生的重复提交）。

因此「开始支持 Android 17」在仓库里不是一个里程碑提交，而是**仓库初始化即按 API 37 建立基线**；
Android 17 相关的适配工作体现在运行时对平台行为的规避上（见「问题与修复」），而不是构建目标的变化。

### 历史文档与现行代码

- 仓库曾有一份专门的 `docs/compat-android17.md`：`23c0705` 起入库，`c3fdc03`
  （`refactor: 清理冗余代码`）连同 `docs/architecture.md`、`docs/module-api.md` 等一起删除。
  它是本文最重要的历史来源，但其中部分条目描述的是并入本仓库之前、或已被后续重构覆盖的实现状态，
  与现行代码有若干处不符，下文逐条指出并以代码为准。
- `docs/architecture.md`（`c2e3e2d` 时的版本）写有「Android 17 之后，模块加载器必须按依赖方向分三层」，
  引用 `compat-android17.md`；该文件现已不存在。
- 现存 `docs/architecture-notes.md`（`527bde5` 入库）只写模块原生库位置与崩溃熔断，没有 API 版本相关内容。
- README 的兼容性口径为 Android 10 ~ 17：`../README.md:9`、`:30`、`:60`；`../README.md:111` 声称
  「稳定 · Android 17 真机验证」。README 在 `373efd9`（`docs: 重写 README`）重写时保留了这些说法。

## 问题与修复

共 9 条。第 1～8 条来自 Android 17 兼容性记录，第 9 条是同期平台要求但**与 API 37 的因果关系未确认**的项。

### 1. `libart` 裁剪符号导致 hook 引擎初始化失败（`JNI_OnLoad` 返回 `JNI_ERR`）

- **现象**：`UnsatisfiedLinkError: JNI_ERR returned from JNI_OnLoad in ".../lsplant.so"`；
  历史文档 `docs/compat-android17.md` 第 1 条（`c3fdc03^`）。
- **根本原因**：Android 17 的 `libart` 删除了 hook 引擎初始化阶段需要解析的一组内部符号
  （入口点切换、静态 trampoline 修复、解释器入口判定）。初始化判定失败后返回 `JNI_ERR`。
  **具体符号名未确认**——历史文档与源码注释都只写「上面这些待挂钩的符号」，没有列名。
- **修复措施**（两条并存，互为补充）：
  1. XPatch 自有 glue 代码给 LSPlant 注入**自定义 ART 符号解析器**，不再依赖 `dlopen`/`dlsym` 的
     导出符号：解析 `libart` 的 `.dynsym`（遍历 GNU hash / SYSV hash 得到符号表，
     `native-core/src/glue.cpp:127-217`）；`.dynsym` 不可用时 `mmap` 读取
     `/apex/com.android.art/lib64/libart.so` 的 `.symtab` 作回退（`glue.cpp:275-350`）；
     解析器按精确名与前缀查找（`glue.cpp:267-273`、`:352-370`），通过 LSPlant 的
     `InitInfo.art_symbol_resolver` / `art_symbol_prefix_resolver` 注入（`glue.cpp:490-498`）。
     LSPlant 侧要求这两个回调非空（`native-core/third_party/lsplant/src/main/jni/include/lsplant.hpp:60-63`）。
  2. LSPlant 本地补丁在 API ≥ 37 时让类链接器初始化**直接返回成功**，只解析反优化所需解释器桥：
     `native-core/third_party/lsplant/src/main/jni/art/runtime/class_linker.cxx:306-318`
     （`sdk_int >= kSdkCinnamonBun` → `handler(art_quick_to_interpreter_bridge_)` → `return true`）。
     `kSdkCinnamonBun = 37` 定义在 `.../common.cxx:57`；
     改动前版本留在 `.../art/runtime/class_linker.cxx.bak-before-a17`。
- **代码位置**：见上。
- **对应提交**：`23c0705` 的 `CHANGELOG.md` 0.1.0 段记载了这条修复（后于 `c1a652c`
  精简措辞、于 `be08663` 删除整个 CHANGELOG）；native 源码随 `e71da9e`
  （`chore: 并入 native-core 原生内核源码`）进入仓库。
- **未确认**：历史文档称「补丁只有 8 个字节」，当前实现是源码级条件分支；两者是否同一实现、
  8 字节具体落在哪条指令，无法从仓库确认。

### 2. Android 17 上安装 ART 内部 hook 会破坏 ART 状态（SIGSEGV）

- **现象**：类链接/GC 阶段进程 `SIGSEGV`（LSPlant 本地补丁注释：「在类链接阶段破坏 ART 自身状态
  （`ClassLinker::SetupClass` 里 `pthread_mutex_lock` 踩到已销毁的互斥量，进程直接 SIGSEGV）」）。
- **根本原因**：这些内部符号在 A17 **仍可解析**，但签名与行为已改变；装上 inline hook 后会改坏
  类状态机、JIT 代码缓存与解释器入口。
- **修复措施**：按 `sdk_int >= 37` 跳过全部 ART 内部 hook，保留方法 hook 路径：
  - `.../lsplant.cc:295-304`：`a17 = GetAndroidApiLevel() >= kSdkCinnamonBun`，
    `hook_art_internal = !a17`，据此跳过 `JitCodeCache::Init` / `Jit::Init` /
    `Instrumentation::Init`（`:325-337`）；`Class::Init` 保持启用（只解析只读访问器）。
  - `.../art/mirror/class.cxx:113-119`：跳过 `SetStatus` / `SetClassStatus` hook，返回成功。
  - `.../art/runtime/jit/jit.cxx:49-63`：A17 直接把 `kOptimized` 置 3，不 hook
    `EnqueueBaselineCompilation`。
- **能力影响**：Java / Native 方法 hook 通过 ArtMethod 入口替换完成，不依赖被跳过的内部 hook；
  受影响的只是 ART 内部 hook 层面的辅助能力（静态 trampoline 修复、JIT/Instrumentation 内部观察等）。
  历史文档称「Java 与 Native hook 实测正常」——该结论本身**没有设备记录**（见「验证方式」）。
- **产物证据**：本地构建产物 `manager/build-app/generated/xp-assets/xp/hook_core.so`（`*.so` 被 `.gitignore` 忽略，由 Gradle 从源码构建）
  中可扫描到字符串
  `android %d: skip class linker hooks, bridge=%d` 与 `android %d: skip class status hooks`，
  说明该补丁确实编进了二进制。
- **对应提交**：源码位于 `native-core/third_party/`（vendored），**目前仍未提交入库**
  （`git ls-files native-core/third_party` 为空）；`native-core-README.md` 的「第三方依赖」一节说明
  源码内置于 `third_party/`、由 `add_subdirectory` 从源码构建。二进制资产最初随 `23c0705` 入库，
  `750c8b2` 起移出版本库。
- **未确认**：跳过后 deopt 相关行为在 A17 上的完整边界；补丁源码无提交可追溯。

### 3. `BaseDexClassLoader` 的内存 dex 构造函数被移除

- **现象**：`NoSuchMethodError: No method <init>([Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V in Ldalvik/system/BaseDexClassLoader;`
  （历史文档第 3 条）。同一文档称 `InMemoryDexClassLoader` 在 A17 上被声明为 `final`，
  无法通过继承获得同等能力（**该平台事实未在代码中体现，未确认**）。
- **根本原因**：模块加载器原本继承 `BaseDexClassLoader` 并调用其接收 `ByteBuffer[]` 的隐藏构造；
  A17 上该两参签名不存在。
- **修复措施**：不再继承框架隐藏类，改用系统公开 API
  `InMemoryDexClassLoader(ByteBuffer[], String, ClassLoader)`：
  - `runtime/java/io/xpatch/core/SimpleClassLoader.java:8`（加载 `hook_core.dex`）；
  - `runtime/java/io/xpatch/core/module/ModuleLoader.java:231-239`（wrapper dex + 模块原生库目录）；
  - `manager/stub/io/xpatch/stub/AppEntry.java:104-105`（引导桩加载 `runtime.dex`）。
- **残留**：`ModuleLoader.newInMemoryDexFile()`（`ModuleLoader.java:194-216`）仍按
  「3 参且首参 `ByteBuffer[]`」反射探测 `DexFile` 构造，但**当前无调用点**（`injectWrapperDex` 为空实现，
  `:172-179`）；`XpInit.injectFileProviderDexFile()`（`XpInit.java:549-609`）同样探测构造，
  仅用于 `file_provider` dex 注入，失败由 `runStep` 捕获并降级（`XpInit.java:181-189`）。
- **对应提交**：`23c0705` 的 CHANGELOG 记载了这条修复。仓库首个提交时已是现状
  （`git log -S"extends BaseDexClassLoader"` 为空，删除过程不在本仓库历史中）。
- **未确认**：`DexFile(ByteBuffer[], ClassLoader, ...)` 在 A17 是否仍存在（代码只做存在性探测，无断言）。

### 4. 模块 ClassLoader 必须同时满足四类依赖

- **现象**（历史文档第 4 条）：类找不到 / `NoClassDefFoundError` / Kotlin 协程
  `Main dispatcher is missing` / `UnsatisfiedLinkError: couldn't find libXXX.so`。
- **根本原因**：模块运行同时需要模块自身的类、Xposed API 垫片、模块 APK 的资源
  （`META-INF/services` 等）与模块自带原生库；单一加载器无法同时满足。
- **修复措施**：按依赖方向串三层加载器（父加载器优先，wrapper 加载器不能包含模块 dex，
  否则会抢先定义模块类）：

  ```
  PathClassLoader(模块APK, 模块APK!/lib/<abi>/)
     └─ InMemoryDexClassLoader(wrapper dex, nativeLibDir, 框架 ClassLoader)
          └─ 框架 ClassLoader
  ```

  实现：`ModuleLoader.java:231-239`（构造），`:255-322` 解析模块原生库目录，
  入口方法为 `io.xpatch.wrapper.WrapperBase.loadModule(String, ClassLoader)`
  （`ModuleLoader.java:38-39`、`:154-156`）。
- **对应提交**：`23c0705`（初始即三层）、`fd47c3e`（`fix: 模块按选择注入对应 wrapper 而非固定 xp89`）。

### 5. 隐藏 API 豁免入口失效 → 不再反射追加 `dexElements`

- **现象**：`NoSuchMethodException: dalvik.system.VMRuntime.setHiddenApiExemptions`
  （历史文档第 5 条）。原方案依赖豁免后反射 `DexFile(ByteBuffer[], ClassLoader, Element[])`
  并改写 `pathList.dexElements` 来追加 wrapper dex。
- **修复措施**：wrapper dex 不再运行时注入，而是在**构造加载器时**作为参数传入
  （`ModuleLoader.java:231-239`）；模块 dex 由公开的 `PathClassLoader` 承担。
  模块加载主路径上不再有 `DexPathList` 改写。
- **与现行代码的冲突（以代码为准）**：仓库现在**仍在用隐藏 API**，只是用途不同——
  - native：`VMRuntime_setHiddenApiExemptions` 通过前缀解析调用，符号缺失只打日志、不致命
    （`glue.cpp:372-411`、`:494-495`）；
  - Java：`HiddenApiBypass` 用 `Unsafe` 在运行时探测 ART 对象布局并改写方法指针
    （`runtime/java/org/lsposed/hidden/HiddenApiBypass.java:32-86`），用于取
    `ActivityThread` / `LoadedApk` / `ContextImpl` 内部字段
    （`XpInit.java:471-473`、`:644-646`、`:730-741`、`:809-822`、`:840-850`）。
  历史文档「彻底不再使用隐藏 API」只对 wrapper dex 注入路径成立。
- **未确认**：`HiddenApiBypass` 在 API 37 上是否仍必要、是否仍有效。代码里没有 SDK 分支；
  其静态初始化失败会抛 `ExceptionInInitializerError`（`HiddenApiBypass.java:82-85`），
  依赖它的 `XpInit` 步骤会整步失败并降级，而不是换路径重试。

### 6. 原生 IO 重定向层在 Android 17 上无法初始化

- **现象**（历史文档第 6 条）：加载负责「把对补丁包的读取重定向到原始 APK」的原生库时，
  进程在 `dlopen` 阶段挂死或崩溃（启动超时被杀 / 非法指令）。
- **根本原因**：该库基于 PLT/GOT 重定向，ELF 解析与重定位假设在 A17 的链接器行为下不成立。
- **历史策略**：引导流程跳过该库加载，框架以 hook 引擎完成 Java/Native hook，功能主体可用。
- **现行代码**：重定向已并入 `hook_core.so`，由过签档位在安装签名 hook 时按需启用，
  **失败即降级、不阻断**，且没有 API ≥ 37 的跳过分支：
  - 启用入口 `XpInit.installSignBypass()` 中 `SignBypass.enable()` 的失败日志与降级
    （`XpInit.java:361-376`）；
  - Java 侧档位实现：`LevelPltSignBypass.java:33-55`、`MixSignBypass.java:38-40`、
    `LevelOneSignBypass.java:38-40`；
  - 原生实现：`native-core/src/plt_redirect.cpp`（GOT 槽扫描/改写）、
    `native-core/src/glue.cpp:502-` 起的 `io_redirect` 命名空间。
- **对应提交**：历史文档随 `23c0705` 入库；native 源码随 `e71da9e` 入库；
  `be08663`（`优化native层过签方案`）与 `b2eff5c` 改过这部分实现。
- **未确认**：A17 上 IO 重定向当前实际是否可用。代码无版本判定、无真机记录，
  「跳过加载」的历史说法与现行「尝试 + 降级」行为不一致。

### 7. 引导桩配置键不匹配 → 闪退且无日志

- **现象**（历史文档第 7 条）：打完包的应用点开即闪退，`bootstrap.log` 也没有；
  logcat 可见 `ClassNotFoundException: <应用自己的 Application 类>`。
- **根本原因**：注入后的清单把 `android:appComponentFactory` 指向引导桩，原厂工厂类名写在
  APK 配置里。旧引导桩只认 `factory` 键，新打包器写 `app_component_name`，键名对不上 →
  读不到原厂工厂 → `super.instantiateApplication` 在 `makeApplication` 阶段失败；
  此时内核 ClassLoader 还没建立，框架一条日志都写不出。
- **修复措施**：
  - 引导桩按顺序尝试旧键 `app_component_name`、`factory`
    （`manager/stub/io/xpatch/stub/AppEntry.java:482-507`），新配置键为 `res_factory`
    （`:43-45`、`:91-95`）；
  - 配置指向自身时拒绝委派，避免无限递归（`isSelf`，`:170-174`）；
  - 引导阶段崩溃独立落盘 `bootstrap.log`，不依赖内核类（`:289-320`）。
- **与现行代码的冲突（以代码为准）**：历史文档称配置缺失时「不落到 `super` 那条必崩路径」，
  但当前 `instantiateApplication` 在没有委派对象时**仍会调用 `super.instantiateApplication`**
  （`AppEntry.java:430-435`），只是失败时写 `bootstrap.log`。该「不落 super」说法未确认/已过时。
- **对应提交**：`23c0705`（历史文档与旧 stub）；引导桩此后随 `dd91df9`
  （`feat: 引导桩 dex 纳入构建流程并修复工厂委托`）等提交演进。

### 8. 多进程并发解包同一原生库导致崩溃

- **现象**（历史文档第 2 条）：冷启动随机崩溃，二选一——`SIGILL / ILL_ILLOPC`（崩溃点是静态构造函数
  第一条合法指令）或 `SIGSEGV / SEGV_MAPERR`（地址落在 `.text` 之后、`.plt` 起始处）。
- **根本原因**：多进程把同一个原生库解包到**固定路径**再 `System.load`；先完成 `mmap` 的进程读到
  别人写到一半的文件：全 0 页 → 执行 `udf #0` → SIGILL；文件被截短 → 访问末尾段 → SEGV_MAPERR。
- **修复措施**：解包落点按进程唯一化并清理残留：
  - 文件名为 `hook_core-<abi>-<pid>.so`（`runtime/java/io/xpatch/core/NativeLoader.java:92`）；
  - 加载成功后立即删除（`:114-115`）；
  - 启动时清扫 60 秒前的残留（`STALE_MILLIS`、`sweepStale`，`:24`、`:265-290`）。
- **与历史文档的差异**：文档说「追加单调时间戳」，代码用 pid。仓库内 `e0c8e3e`
  之前的 `XpHelper.extractSo` 用 `System.currentTimeMillis()` 命名
  （`e0c8e3e^:runtime/java/io/xpatch/hook/XpHelper.java:15`），之后改成 `NativeLoader` 的 pid 命名。
  历史文档所述的「固定路径 `cache/android_id/<hash>`」在本仓库历史中未出现（可能来自并入前的实现），
  该细节**未确认**；以现行 pid 实现为准。pid 会被复用，重名由 `sweepStale` 兜底。
- **对应提交**：`e0c8e3e`（`fix: 按 ABI 加载 hook_core 并修复 x86_64 启动`，新增 `NativeLoader`，
  提交正文写明「提取 xp/hook_core_abi.so 后 System.load」）。

### 9. 16 KB page size 对齐（与 A17 的关系未确认）

- **要求**：Android 15 起 16 KB page size 设备要求 `.so` 按 16 KB 对齐；相关代码在仓库中一直存在。
- **实现**：
  - 原生链接参数 `-Wl,-z,max-page-size=16384`、`-Wl,-z,common-page-size=16384`
    （`native-core/CMakeLists.txt:63-64`）；
  - 打包器对 `STORED` 的 `.so` 条目使用 16 KB 对齐
    （`ApkPatcher.kt:1227-1230`、`:1854`），内嵌 `source.apk` 也强制 16 KB（`:1023`、
    `alignedExtra` `:1206-1227`）；
  - 签名任务 `zipalign -P 16` 并在签名后 `zipalign -c -P 16` 回归校验（`manager/buildSrc/src/main/kotlin/io/xpatch/gradle/SignApkTask.kt`）。
- **对应提交**：`23c0705`（`PAGE_ALIGNMENT` 与 `.so` 对齐，blame 指向初始提交）、
  `b2eff5c`（签名任务由 `-p` 改为 `-P 16` 并新增校验，见该提交 diff）、
  `be08663`（内嵌 `source.apk` 的 `STORED` 条目也按 16 KB 对齐）。
- **未确认**：这些改动是否为 Android 17 而做。代码里没有 SDK 条件，提交信息也未说明动机；
  更可能对应 Android 15 起的 16 KB page size 要求。

## 分 API 适配机制

### 先给结论

1. 仓库**没有**「按 Android API 级别分发不同运行时产物」的机制。`runtime.dex` 只有一份、
   `hook_core.so` 每个 ABI 一份、`stub.dex` 一份；没有 `values-v37`、`dex-v37` 之类目录，
   也没有按 `Build.VERSION.SDK_INT` 选择 dex/so 的代码。
   在 `runtime/java`、`native-core/src`、`manager/app/src/main/java`、`manager/stub` 中检索字面量
   `37` 无任何命中（`build.gradle.kts` 除外）；`36` 只命中与 API 级别无关的字节/布局常量
   （如 `AxmlEditor.kt`、`CrashPeek.java`），没有 `SDK_INT` 语义。
2. 真正按「API 级别」分发的是 **libxposed 模块 API 适配层** `xp89` / `xp100` / `xp101` / `xp102`。
   这里的 89/100/101/102 是**模块 API 版本**，与 Android API 级别无关；`ACKNOWLEDGEMENTS.md:22-23`
   把它们分别标注为「Legacy Xposed API（`xp89` 封装）」与「Modern API（`xp100`~`xp102` 封装）」。
3. Android API 级别的差异全部靠**运行时判定 + 降级**处理（下表）。这带来的是单产物、多分支，
   而不是多产物。

### 运行时平台分支清单（单一产物内的 `SDK_INT` 分发）

| 位置 | 条件 | 行为 |
| --- | --- | --- |
| `runtime/java/io/xpatch/core/signbypass/PMSignBypass.java:203-205` | `< 28` | 跳过 `hasSigningCertificate` hook |
| `PMSignBypass.java:431-441` | `< 28` | 只替换 `PackageInfo.signatures`，不重建 `signingInfo` |
| `PMSignBypass.java:457-469` | `>= 35` 走公开构造；否则反射 → 元素级替换 → 只换 `signatures` | `SigningInfo` 重建策略 |
| `PMSignBypass.java:472-484` | `>= 35` | 用 `getSchemeVersion()` 取原 scheme |
| `PMSignBypass.java:562-571` | `>= 35` | 回退使用旧 `SigningInfo.getPublicKeys()` |
| `PMSignBypass.java:620-625` | `>= 33` | 额外 hook `getPackageArchiveInfo(String, PackageInfoFlags)` 重载 |
| `runtime/java/io/xpatch/core/signbypass/ApkCertReader.java:161-166` | `>= 33` | 优先解析 v3.1 签名块 |
| `runtime/java/io/xpatch/core/signbypass/DeferredSignHooks.java:29-61` | 无版本分支 | 挂在 `Instrumentation.callApplicationOnCreate` 上延后安装，失败回退立即安装 |
| `runtime/java/io/xpatch/core/CoreEntry.java:24-29`、`:59-83` | 无版本分支 | isolated 进程跳过初始化（`Process.isIsolated()` + uid 区间 + 进程名兜底） |
| `manager/app/src/main/java/io/xpatch/MainActivity.kt:106-113` | `>= 33` | 申请 `POST_NOTIFICATIONS` |
| `MainActivity.kt:123` | `< 30` 或已授权 | 外部存储管理判定 |
| `manager/app/src/main/java/io/xpatch/data/ExitInfoCollector.kt:18-21` | `>= 30` | 采集 `ApplicationExitInfo` |
| `manager/app/src/main/java/io/xpatch/notify/ModuleCrashReceiver.kt:92-101` | `>= 34` | 用 `getSentFromUid()` + 同签名校验广播来源 |
| `manager/app/src/main/java/io/xpatch/patch/ApkPatcher.kt:1564`、`:1590` | `>= 28` | `longVersionCode` 与 versionCode 兜底 |

这些分支都止于 API 35/34/33，没有 36/37 专属判定；A17 相关行为被吸收在「跳过 ART 内部 hook」
（第 2 条）与「符号解析器」（第 1 条）里，属于 native 侧而非 `SDK_INT` 分支。

### 模块 API 适配层（`xp89` / `xp100` / `xp101` / `xp102`）

**识别（管理器侧）**

模块类型由 APK 内元数据判定（`manager/app/src/main/java/io/xpatch/data/ModuleApiInspector.kt:175-183`）：

- Modern：`META-INF/xposed/module.prop`（`minApiVersion` / `targetApiVersion`），
  或 `META-INF/xposed/java_init.list`、`META-INF/xposed/scope.list`；
- Legacy：`assets/xposed_init`，版本取 `AndroidManifest` 的 `meta-data xposedminversion`。

可用级别由 `buildLevels()` 计算（`ModuleApiInspector.kt:95-130`），自动级别取
`levels.filter { it in WRAPPER_LEVELS }.lastOrNull() ?: API_100`（`:66`）；
级别到产物名的映射在 `wrapperOf()`（`:194-199`）：`<100 → xp89`、`100 → xp100`、
`101 → xp101`、`else → xp102`。等级常量与回退值：`:165-173`。

**选择（用户可覆盖）**

- 管理器持久化每个「应用 × 模块」的覆盖值，`AUTO = 0` 表示自动
  （`manager/app/src/main/java/io/xpatch/data/ModuleApiStore.kt:40-60`）；
- 写作用域文件时解析最终级别并写入 `useApiLevel`
  （`manager/app/src/main/java/io/xpatch/data/ScopeFileWriter.kt:141-161`，字段在 `:158`）；
- 运行时的模块清单读取该字段（`runtime/java/io/xpatch/core/module/RemoteModuleProvider.java:54`、`:69`），
  存进 `RemoteModule.useApiLevel`（`RemoteModule.java:6`）。

**触发（运行时侧）**

`ModuleLoader.loadModule(path, pkg, apiLevel)`（`ModuleLoader.java:123-170`）：

- `apiLevel > 0` 时直接用（来源=请求）；否则 `resolveApiLevel()` 自动探测
  （`ModuleLoader.java:529-535`）：可取级别为空时，Modern 模块按 100、Legacy 按 89；
  否则取可用级别的最大值；
- `createWrapperLoadPlan()`（`:537-550`）把级别映射成**恰好一个** wrapper：
  `<100 → xp89`、`==100 → xp100`、`==101 → xp101`、`>101 → xp102`；
- 用该 wrapper dex + 模块原生库目录构造 `InMemoryDexClassLoader`，再包一层
  `PathClassLoader(模块 APK, ...)`（`:231-239`），最后反射调用
  `io.xpatch.wrapper.WrapperBase.loadModule(String, ClassLoader)`（`:154-156`）。

**为什么只注入一个 wrapper**：四个 wrapper dex 都声明同名入口类
`io.xpatch.wrapper.WrapperBase`，同一个 ClassLoader 内只能存在一个，因此必须按选择精确注入单个。
`fd47c3e` 的提交正文/历史代码注释写明了这个约束（该提交同时把「xp100/xp101 附带 xp89」的旧计划
改为单 wrapper）。

**产物差别（对历史 dex 资产作字符串扫描）**

四个 dex 的入口类相同（`Lio/xpatch/wrapper/WrapperBase;`），但内含的 API 垫片不同。
以下结论来自对 `750c8b2^` 入库 blob 的 ASCII 字符串扫描；这些 blob 与当前本地资产
`git hash-object` 相同（`xp89.dex` 1165e5…、`xp100.dex` 385db7…、`xp101.dex` 709007…、
`xp102.dex` 68edb1…），因此结论同样适用于本地构建产物：

| 产物 | 内含的 API 类（抽样） | 特征 |
| --- | --- | --- |
| `xp89.dex` | `de.robv.android.xposed.*`（`XposedBridge`、`XposedHelpers`、`XC_MethodHook`、`XC_MethodReplacement`、`LegacyXposedModuleLoader` 等）＋`assets/xposed_init` | Legacy Xposed API 垫片，体量最大（约 82 KB） |
| `xp100.dex` | `io.github.libxposed.api.*`（`XposedInterfaceImpl`、`LSPModernModuleLoader`、`DexParser`、`XposedModuleInterface`）＋`META-INF/xposed/java_init.list` | libxposed API 100 垫片，含 dex 解析工具 |
| `xp101.dex` | `io.github.libxposed.api.*` + `L101BImpl`、`CInvokerImpl`、`MInvokerImpl`、`XposedInterface$Chain`/`Invoker`/`HookBuilder`；模块接口含 `PackageReadyParam`、`SystemServerStartingParam` | 101 的 invoker/chain 形态 |
| `xp102.dex` | `io.github.libxposed.api.*` + `cc.hicore.xp102.XposedInterfaceImpl`；模块接口含 `HotReloadingParam` / `HotReloadedParam` | 102 的热重载形态，实现类换到 `cc.hicore.xp102` |

**注入与布局**

- 打包器无条件注入四个 dex：`ApkPatcher.kt:959-962`（资产名 `xp/xp89.dex`…`xp/xp102.dex`）；
- 运行时按逻辑名取路径，兼容混淆档的重命名键：`XpLayout.java:41-55`（`dex89`→`xp/xp89.dex`/`res_dex89`，
  依次到 `dex102`）；
- 运行时名称表：`ModuleLoader.java:40-51`（`WRAPPER_NAMES` / `WRAPPER_LOGICAL` / `wrapperEntry()`）。

**预载**

`ModuleLoader.preloadWrapperDexes()` 一次性打开自身 APK，把四个 wrapper 全部读进内存缓存
（`ModuleLoader.java:68-110`）；启动阶段调用两次（`XpInit.startInit` 的
`preloadWrapperAssets` 与 `preloadWrapperDexes` 步骤，`XpInit.java:151-157`、`:218-223`）。
目的：在 native IO 重定向生效后 `open(selfApk)` 会读到内嵌原包，届时再取 wrapper 会失败，
所以必须提前预载。

### ABI 维度的分发（仓库里真正的产物分发）

`hook_core.so` 按 ABI 分为两份资产：

- 打包注入：`ApkPatcher.kt:949-958`（`hook_core.so` 必有，`hook_core_x86_64.so` 存在时注入）；
- 运行时选择：`NativeLoader.assetEntryFor(abi)`（`NativeLoader.java:35-52`）按
  `Process.is64Bit()` 与 `Build.SUPPORTED_*_ABIS` 选资产（`:91-108`、`:304-333`），
  缺失时回退通用资产并打日志（`:99-103`、`:208-224`）；
- 构建期校验导出符号白名单与同批资产：`manager/buildSrc/src/main/kotlin/io/xpatch/gradle/XpNativeGate.kt:10-23`、
  `CheckReleaseAssetsTask.kt:79-152`。

`XpHelper.extractSo()` 里也保留了按 ABI 选资产的分支（`runtime/java/io/xpatch/hook/XpHelper.java:11-45`），
但该方法在 `runtime/` 内已无调用点（只剩声明），主加载路径是 `NativeLoader`。

## 验证方式

### 构建期门禁（随构建自动执行）

四个 Gradle 任务，任务类与工具对象在
`manager/buildSrc/src/main/kotlin/io/xpatch/gradle/`，由
`manager/app/build.gradle.kts:96` 调用 `registerXpTasks` 注册并挂到构建生命周期
（注册逻辑在 `XpTasks.kt:6-129`）：

| 任务 | 作用 | 挂载点 |
| --- | --- | --- |
| `buildStubDex` | javac + d8 把 `manager/stub` 源码生成为 `manager/build-app/generated/xp-assets/xp/stub.dex`；工具链缺失或编译失败直接失败 | `preBuild`、`merge*Assets`（`XpTasks.kt:65-70`）；任务实现 `BuildStubDexTask.kt` |
| `verifyStubDex` | 校验 `stub.dex` 确由当前 `manager/stub` 源码生成（默认严格） | `check` / `assembleRelease` / `bundleRelease`（`XpTasks.kt:80-83`、`:64-72`）；任务实现 `VerifyStubDexTask.kt` |
| `checkRuntimeVersion` | 管理器 `ApkPatcher.RUNTIME_VERSION` 与内核 `CoreEntry.RUNTIME_VERSION` 必须一致（当前均为 43：`ApkPatcher.kt:1709`、`CoreEntry.java:10`） | `check` / release（`XpTasks.kt:116-124`、`CheckRuntimeVersionTask.kt:27-64`） |
| `checkReleaseAssets` | `hook_core*.so` 导出符号白名单、`runtime.dex` 类集合与 `runtime/java` 源码一致、`stub.dex` 桩类齐全 | `assembleRelease` / `bundleRelease`（`XpTasks.kt:121-124`）、`mergeReleaseAssets`（`:126-128`）；任务实现 `CheckReleaseAssetsTask.kt:62-205` |

这些门禁都**不校验 Android API 级别**：没有 `min-api` 断言，也没有「targetSdk 37 才允许」之类检查
（`XpVersionGate.kt`、`XpNativeGate.kt` 全文无 API 级别逻辑）。它们保证的是资产与源码同批、版本号一致。

### 单元测试

- 管理器：`manager/app/src/test/java/io/xpatch/data/XpcrParserTest.kt`，11 个 `@Test`，
  覆盖崩溃记录 `.xpcr` 的解析、CRC、越界、截断、全零、超大 payload 等。
- 原生：`native-core/crash_core/src/layout.rs:191-320`，7 个 `#[test]`，
  校验崩溃记录各段大小、头部/帧/映射/模块/面包屑的往返编码。
- 没有与 API 级别相关的单测。

### ART 离线校验探针（需要真机/模拟器执行）

`tools/dex-verify/`，在设备上用系统 ART 真实加载 dex：

- `DexVerify.java:8-35`：用 `InMemoryDexClassLoader`（三参构造）加载内核 dex，逐个
  `Class.forName(..., true, loader)` 初始化 8 个关键类（`CoreEntry`、`XpLayout`、`XpHelper`、
  `XpInit`、`ModuleLoader`、`SimpleClassLoader`、`XpHook`、`XpHookDispatcher`），末尾打印 `ALL OK`；
- `CoreProbe.java:7-29`：加载 `hook_core.so`，用 `NativeHookBridge.hookMethod` 真实 hook 一个方法，
  断言返回值被改写（`4242`）后才输出 `ALL OK`；
- `NativeProbe.java`：只验证 `hookMethod` 可调用。
- 使用方式与期望输出见 `docs/build.md:30-37`；提交前要求跑通见 `CONTRIBUTING.md:19`。

### 真机验证（只有声明，没有记录）

- `../README.md:111`：「内核（Kernel）| 稳定 · Android 17 真机验证」。
- `23c0705` 的 CHANGELOG 0.1.0：「运行时框架在 Android 10 到 Android 17 完成初始化链路，
  Android 17 真机验证」「Java 与 Native hook 实测正常」。
- 已删除的 `docs/roadmap.md`（`c3fdc03^`）：「Android 17 支持 | 内核在 Android 17 完成适配并通过真机验证 | 已完成」。
- **仓库没有任何机型、ROM、系统 build 号、测试日期或测试脚本的记录**（全仓库检索
  `BUILD.MODEL`、`ro.product`、机型名均无命中）。因此「真机验证」的**具体设备与系统版本未确认**，
  只能确认存在上述声明。

### 工具脚本

`tools/` 下的脚本与 API 级别无关，但与产物可信度相关：

- `check_no_comments.py`（`-Staged` / `-All`）：零注释门禁；
- `:app:checkAttribution`、`:app:checkSizeBudget`、`:app:verifyObfuscation`、`:app:checkReleaseAssets`：
  署名、体积预算、混淆校验、资产一致性（均由 Gradle 任务实现）；
- `embed-audit.py`：审计注入产物中的内嵌原包与 `xp/*` 条目（`:625-631` 列出逻辑名到条目名的映射）；
- `repack.py`、`:app:signApk`：原位替换与 16 KB 对齐 + v2/v3 签名。

## 遗留风险

1. **Android 17 的 hook 引擎补丁已随 vendored 源码入库。** A17 的关键分支
   （跳过类链接器/类状态/JIT 内部 hook、`kSdkCinnamonBun = 37`）随 LSPlant 源码内置于
   `native-core/third_party/lsplant`，Dobby 同置于 `native-core/third_party/dobby`；
   `native-core/CMakeLists.txt` 用 `add_subdirectory` 从源码构建，不再依赖仓库外的
   `lsplant-build*` / `dobby-lsp-build*` 预编译静态库。实测两个 ABI 均已能从 vendored 源码
   完整重建，且连续构建两次产物哈希一致（可复现）：
   arm64 `447,992 B` / `0C28ADE6…`、x86_64 `483,832 B` / `A68AECF9…`（均 `ANDROID_PLATFORM=android-29`）。
   构建已通过 `-ffile-prefix-map` / `--remap-path-prefix` 把本机路径改写为虚拟根 `/xp-native`，
   产物内不再含机器相关路径。更早的 arm64 `448,152 B` / `B0F14E76…` 与
   `447,992 B` / `5F192693…`、x86_64 `483,848 B` / `7C9D39B9…` 三组基线均已废弃
   （分别源于按 `android-28` 编译的第三方库、以及后续的路径重映射改动）。
2. **wrapper dex 与 `hook_core.dex` 已改为源码构建。** 二者原先以预编译二进制存在于
   `manager/app/src/main/assets/xp/`，现由 `wrapper/{hook-core,xp89,xp100,xp101,xp102}`
   下的 Java 源码经 `BuildHookCoreDexTask` / `BuildWrapperDexTask` 生成到
   `manager/build-app/generated/xp-assets/xp/`，仓库内不再有对应 `.dex`
   （`git ls-files "*.dex"` 为空）。`class_defs` 与迁移前逐条一致（6 / 69 / 44 / 33 / 40）。
3. **能力边界是平台级降级。** A17 上跳过 ART 内部 hook 后，依赖 JIT/Instrumentation/类状态 hook 的
   辅助能力不可用；方法 hook 仍走 ArtMethod 入口替换。历史文档称这是「平台级降级」，
   但没有任何 A17 设备上的对比数据可以量化影响面（未确认）。
4. **native IO 重定向没有版本守卫。** 它在 A17 上是否可用取决于运行结果：
   `XpInit.java:361-376` 只会在失败时降级并打日志，过签会退回 Java 层；
   是否在某些 ROM 上引发 `dlopen` 挂死（历史文档第 6 条的现象）无法从代码判断（未确认）。
5. **隐藏 API 豁免依赖 ART 对象布局。** `HiddenApiBypass` 的静态块用 `Unsafe` 探测
   `artMethod`/`artFieldOrMethod`/`fields`/`methods` 的偏移（`HiddenApiBypass.java:32-86`），
   任何一次 ART 布局变化都会让它抛 `ExceptionInInitializerError`（`:82-85`）。
   使用它的 `XpInit` 步骤没有「换路径」兜底，只会整步失败并记录（`runStep`，`XpInit.java:247-254`）。
   在 A17 及之后的版本上这是长期不确定性（A17 是否已改布局：未确认）。
6. **符号表回退只覆盖 64 位。** `load_symtab_mapped()` 只尝试
   `/apex/com.android.art/lib64/libart.so` 与 `/system/lib64/libart.so`（`glue.cpp:279-282`）。
   32 位进程上 `.symtab` 回退不可用，只剩 `.dynsym`；如果某版本 `libart` 把所需符号从 `.dynsym`
   裁掉，32 位设备会先失败（是否实际发生：未确认）。
7. **「Android 17 真机验证」不可复核。** README/CHANGELOG/roadmap 的声明没有机型、ROM、
   系统版本或测试记录；`tools/dex-verify` 只能证明「ART 能加载并初始化」，不能证明 hook 在 A17
   上的行为等价。
8. **历史文档与现行实现有 3 处不一致**（第 5、7、8 条）：隐藏 API 并未「完全不用」、
   引导桩无委派时仍会 `super`、解包文件用 pid 而非时间戳。若把 `compat-android17.md` 当规范引用，
   会得到错误结论；本文以现行代码为准。
9. **targetSdk 37 的行为变更没有专门适配。** 代码里找得到的最新平台适配是
   API 34（广播来源校验）与 API 35（`SigningInfo` 构造），没有 36/37 的新行为分支；
   manager 侧只有 `enableEdgeToEdge()`（`MainActivity.kt:55`）这类与 targetSdk 35+ 相关、
   但自初始化起就存在的写法。A17 上 targetSdk 37 是否引入新的限制（后台、通知、权限、隐式 Intent 等）
   在本仓库没有对应改动，属于**未确认**区域。
10. **构建期门禁不含 API 级别断言。** 若有人误改 `--min-api`、`minSdk`、`targetSdk`，
   现有门禁不会拦截；只能靠 `build.gradle.kts` 的常量与 `gradle.properties` 的 `xp.stub.minApi=29` 人工保持一致。

## 附：调查范围

- `git log --oneline --all` 全量 165 条标题逐条过；
- 关键词过滤（`17`、`37`、`a17`、`api37`、`target`、`sdk`、`art`、`hidden`、`binder`、`runtime`）：
  提交标题命中仅 2 条（`6d621b7` / `3b1bb1b`，同树重复）；提交正文命中 1 条（`3b1bb1b`，含 `targetSdk 37`）；
- `git log -S` 定向检索：`compileSdk` 常量、`SDK_INT >= 35`、`BaseDexClassLoader`、`InMemoryDexClassLoader`、
  `createWrapperLoadPlan`、`resolveApiLevel`、`xp89`、`extends BaseDexClassLoader`、`max-page-size=16384`、
  `-P 16`、`enableEdgeToEdge`、`类链接器`；
- 对 18 个提交做了 `--stat`、diff 或指定文件内容核对：
  `23c0705`、`dd91df9`、`6d621b7`、`3b1bb1b`、`0a4fa3e`、`b2eff5c`、`be08663`、`c1a652c`、
  `c3fdc03`、`c2e3e2d`、`e0c8e3e`、`e71da9e`、`fd47c3e`、`281826c`、`869b9bb`、`750c8b2`、
  `699977f`、`373efd9`；
- 逐行核对：manager 构建脚本、buildSrc 四个门禁任务、runtime 全部 `SDK_INT` 分支、
  native `glue.cpp` / `plt_redirect.cpp` / CMakeLists、manager 打包与签名脚本、`tools/dex-verify`；
- 资产核对：对 `xp89/xp100/xp101/xp102.dex` 做 ASCII 字符串扫描并确认其 blob 与 `750c8b2^`
  入库版本一致；对 `hook_core.so` 扫描确认 A17 跳过 hook 的日志字符串存在。