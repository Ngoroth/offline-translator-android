cmake_minimum_required(VERSION 3.22.1)
project(speech LANGUAGES C CXX)

if(BUILD_WHISPER_COMPARISON)
    add_library(listening_whisper SHARED listening_whisper.cpp)
    target_compile_features(listening_whisper PRIVATE cxx_std_17)
    target_compile_options(listening_whisper PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
    target_link_libraries(listening_whisper PRIVATE dl)
endif()

# Compile the pinned dependency-free crate directly. No registry or network during builds.
set(TINY_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.native-cache/tinyasr")
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(RUST_TARGET aarch64-linux-android)
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(RUST_TARGET x86_64-linux-android)
else()
    message(FATAL_ERROR "Unsupported TinyASR ABI: ${ANDROID_ABI}")
endif()
find_program(RUSTC rustc REQUIRED NO_CMAKE_FIND_ROOT_PATH)
execute_process(COMMAND "${RUSTC}" --version OUTPUT_VARIABLE RUST_VERSION)
if(NOT RUST_VERSION MATCHES "^rustc 1[.]92[.]0 ")
    message(FATAL_ERROR "TinyASR requires Rust 1.92.0. See CONTRIBUTING.md.")
endif()
set(TINY_LIB "${CMAKE_CURRENT_BINARY_DIR}/libtinyasr_core.a")
file(GLOB_RECURSE TINY_SOURCES CONFIGURE_DEPENDS "${TINY_ROOT}/src/*.rs")
add_custom_command(OUTPUT "${TINY_LIB}"
    COMMAND "${RUSTC}" --edition=2024 --target "${RUST_TARGET}" --crate-name tinyasr --crate-type staticlib
            --cfg "feature=\"std\"" --cfg "feature=\"c-api\"" -C opt-level=3 -C panic=abort -C codegen-units=1
            --remap-path-prefix "${TINY_ROOT}=tinyasr" src/lib.rs -o "${TINY_LIB}"
    WORKING_DIRECTORY "${TINY_ROOT}" DEPENDS ${TINY_SOURCES} VERBATIM)
add_library(tinyasr SHARED tinyasr_jni.c "${TINY_LIB}")
target_include_directories(tinyasr PRIVATE "${TINY_ROOT}/include")
target_compile_options(tinyasr PRIVATE -Wall -Werror -fvisibility=hidden)
target_link_options(tinyasr PRIVATE -Wl,--exclude-libs,ALL,-z,relro,-z,now,-z,max-page-size=16384)
target_link_libraries(tinyasr PRIVATE "${TINY_LIB}" log m dl)
