cmake_minimum_required(VERSION 3.18.0)

project(yuyan_tinyasr VERSION 1.0.0)

set(CMAKE_CXX_STANDARD 17)

# ---- TinyASR (Rust staticlib, GPL-3.0-or-later) ----
# 唯一内置的离线语音后端，静态库自带特征提取，无需 onnxruntime / knf。
set(TINYASR_DIR "${CMAKE_CURRENT_SOURCE_DIR}/tinyasr")

add_library(tinyasr_static STATIC IMPORTED)
set_target_properties(tinyasr_static PROPERTIES
    IMPORTED_LOCATION "${TINYASR_DIR}/lib/${ANDROID_ABI}/libtinyasr.a"
    INTERFACE_INCLUDE_DIRECTORIES "${TINYASR_DIR}/include"
)

add_library(tinyasr_jni SHARED
    ${TINYASR_DIR}/tinyasr_jni.cc
)

target_include_directories(tinyasr_jni PRIVATE
    ${TINYASR_DIR}/include
)

target_link_libraries(tinyasr_jni
    tinyasr_static
    log
    dl
    m
)

target_link_options(tinyasr_jni PRIVATE
    "-Wl,--allow-shlib-undefined"
    "-Wl,-z,max-page-size=16384"
)
