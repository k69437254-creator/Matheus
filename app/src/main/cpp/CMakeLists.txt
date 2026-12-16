cmake_minimum_required(VERSION 3.22.1)
project(matheus_native LANGUAGES CXX)

add_library(matheus_native SHARED native_gadget_bridge.cpp)
target_compile_features(matheus_native PRIVATE cxx_std_17)
target_compile_options(matheus_native PRIVATE -Wall -Wextra -Werror)
target_link_libraries(matheus_native PRIVATE dl log)
