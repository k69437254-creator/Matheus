cmake_minimum_required(VERSION 3.22.1)
project(matheus_native LANGUAGES CXX)

add_library(matheus_native SHARED native_gadget_bridge.cpp)
target_compile_features(matheus_native PRIVATE cxx_std_17)
target_compile_options(matheus_native PRIVATE -Wall -Wextra -Werror)
target_link_libraries(matheus_native PRIVATE dl log)

# 16 KiB-page devices: align our own bridge library's LOAD segments too,
# not just Gadget's (NDK r27 does not do this by default).
if(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a" OR CMAKE_ANDROID_ARCH_ABI STREQUAL "x86_64")
    target_link_options(matheus_native PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384")
endif()
