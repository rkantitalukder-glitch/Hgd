cmake_minimum_required(VERSION 3.22.1)
project("meta_native_guard" LANGUAGES CXX)

add_library(
    meta_native_guard
    SHARED
    native-guard.cpp
)

find_library(
    log-lib
    log
)

target_link_libraries(
    meta_native_guard
    ${log-lib}
)
