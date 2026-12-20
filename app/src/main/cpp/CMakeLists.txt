cmake_minimum_required(VERSION 3.22.1)
project(owf_ort_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(NOT DEFINED ORT_HEADERS_DIR)
    set(ORT_HEADERS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../build/ort-headers")
endif()

add_library(owf_ort_jni SHARED owf_ort_jni.cpp)

target_include_directories(owf_ort_jni PRIVATE "${ORT_HEADERS_DIR}")

target_compile_options(owf_ort_jni PRIVATE
    -Os
    -Wall
    -Wextra
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
    -fno-exceptions
    -fno-rtti
    -fno-unwind-tables
    -fno-asynchronous-unwind-tables
)

target_link_options(owf_ort_jni PRIVATE
    -Wl,--gc-sections
    -Wl,--exclude-libs,ALL
    -Wl,-z,max-page-size=16384
)

find_library(LOG_LIB log REQUIRED)
target_link_libraries(owf_ort_jni PRIVATE ${LOG_LIB} dl)
