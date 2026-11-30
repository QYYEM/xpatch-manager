cmake_minimum_required(VERSION 3.22)
project(xpCore C CXX ASM)

set(CRASH_CORE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/crash_core" CACHE PATH "crash_core crate dir")
if(ANDROID_ABI STREQUAL "arm64-v8a")
  set(CRASH_RUST_TRIPLE "aarch64-linux-android")
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
  set(CRASH_RUST_TRIPLE "armv7-linux-androideabi")
elseif(ANDROID_ABI STREQUAL "x86_64")
  set(CRASH_RUST_TRIPLE "x86_64-linux-android")
else()
  set(CRASH_RUST_TRIPLE "${ANDROID_ABI}")
endif()
set(CRASH_CORE_LIB "${CMAKE_CURRENT_SOURCE_DIR}/crash_core/target/${CRASH_RUST_TRIPLE}/release/libcrash_core.a"
    CACHE FILEPATH "libcrash_core.a path")


set(LSPLANT_BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(DEX_BUILDER_BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(PHMAP_INSTALL OFF CACHE BOOL "" FORCE)
set(PHMAP_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(PHMAP_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(BUILD_EXAMPLE OFF CACHE BOOL "" FORCE)
set(BUILD_TEST OFF CACHE BOOL "" FORCE)
set(DOBBY_GENERATE_SHARED OFF CACHE BOOL "" FORCE)
set(Plugin.SymbolResolver OFF CACHE BOOL "" FORCE)

add_compile_options(
  "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=/xp-native"
  "-fmacro-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=/xp-native"
  "-fdebug-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=/xp-native")

add_subdirectory("${CMAKE_CURRENT_SOURCE_DIR}/third_party/lsplant/src/main/jni" "${CMAKE_CURRENT_BINARY_DIR}/lsplant")
add_subdirectory("${CMAKE_CURRENT_SOURCE_DIR}/third_party/dobby" "${CMAKE_CURRENT_BINARY_DIR}/dobby")

add_library(xpCore SHARED src/glue.cpp src/plt_redirect.cpp)
target_compile_features(xpCore PRIVATE cxx_std_23)

target_compile_options(xpCore PRIVATE
  -Os -fno-exceptions -fno-rtti
  -ffunction-sections -fdata-sections
  -fvisibility=hidden
  -fvisibility-inlines-hidden)

target_include_directories(xpCore PRIVATE
  "${CMAKE_CURRENT_SOURCE_DIR}/third_party/lsplant/src/main/jni/include"
  "${CMAKE_CURRENT_SOURCE_DIR}/third_party/dobby/include"
  "${CRASH_CORE_DIR}/include")

add_library(crash_core_static STATIC IMPORTED GLOBAL)
set_target_properties(crash_core_static PROPERTIES IMPORTED_LOCATION "${CRASH_CORE_LIB}")

target_link_libraries(xpCore PRIVATE
  lsplant_static
  dex_builder_static
  dobby
  crash_core_static
  log z dl)

target_link_options(xpCore PRIVATE
  "-Wl,--undefined=Java_io_xpatch_core_NativeCalls_enable_1io_1redirect"
  "-Wl,--undefined=Java_io_xpatch_core_NativeCalls_enable_1io_1redirect_1plt"
  "-Wl,--undefined=Java_io_xpatch_core_NativeCalls_crash_1init"
  "-Wl,--undefined=Java_io_xpatch_core_NativeCalls_crash_1crumb"
  "-Wl,--undefined=Java_io_xpatch_core_NativeCalls_crash_1registerModule"
  -Wl,--exclude-libs,ALL
  -Wl,--gc-sections
  -Wl,-s
  -Wl,-z,max-page-size=16384
  -Wl,-z,common-page-size=16384)

option(CRASH_TEST_ENTRY "Enable crash probe native entry" OFF)
if(CRASH_TEST_ENTRY)
  target_compile_definitions(xpCore PRIVATE CRASH_TEST_ENTRY=1)
  target_link_options(xpCore PRIVATE
    "-Wl,--undefined=Java_io_xpatch_core_NativeCalls_crash_1test")
endif()

set_target_properties(xpCore PROPERTIES OUTPUT_NAME hook_core)
