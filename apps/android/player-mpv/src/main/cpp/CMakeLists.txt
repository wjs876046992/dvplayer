cmake_minimum_required(VERSION 3.22)
project(dvplayer_mpv CXX)

# libmpv 的 .so 由 scripts/android/build-mpv.sh 产出，不在仓库里；头文件随仓库走
# （include/mpv 是 mpv 0.42.0 的 client/render/render_gl，LGPL-2.1+）。
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(MPV_ARCH arm64)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(MPV_ARCH armeabi-v7a)
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(MPV_ARCH x86_64)
else()
    message(FATAL_ERROR "不支持的 ABI：${ANDROID_ABI}")
endif()

set(MPV_PREFIX "${MPV_ROOT}/${MPV_ARCH}/prefix")
if(NOT EXISTS "${MPV_PREFIX}/lib/libmpv.so")
    message(FATAL_ERROR "找不到 ${MPV_PREFIX}/lib/libmpv.so，先跑 scripts/android/build-mpv.sh")
endif()

add_library(mpv SHARED IMPORTED)
set_target_properties(mpv PROPERTIES IMPORTED_LOCATION "${MPV_PREFIX}/lib/libmpv.so")

add_library(dvplayer_mpv SHARED mpv_gl.cpp)

target_include_directories(dvplayer_mpv PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/include ${MPV_PREFIX}/include)
target_compile_options(dvplayer_mpv PRIVATE -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(dvplayer_mpv mpv EGL GLESv2 android log)

# PGS 纯内存解码 JNI（FFmpeg pgssub）：直接复用 libmpv.so 导出的 FFmpeg 解码符号，
# 不额外编译第三方库；仅链接到随 APK 打包的 libmpv.so。
# -O2 保证解码性能，-g0 控制 debug 包体，-fvisibility=hidden 只导出 JNI_OnLoad。
add_library(ass_overlay SHARED ass_overlay_jni.cpp)
target_include_directories(ass_overlay PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/include/ffmpeg)
target_compile_options(ass_overlay PRIVATE -O2 -g0 -fvisibility=hidden -fvisibility-inlines-hidden -Wall -Wextra -Wno-unused-parameter -std=c++17)
target_link_options(ass_overlay PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-s" "-Wl,--exclude-libs,ALL")
target_link_libraries(ass_overlay mpv android log)
