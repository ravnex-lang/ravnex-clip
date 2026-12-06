cmake_minimum_required(VERSION 3.18)
project(ravnex_whisper LANGUAGES C CXX ASM)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)

set(WHISPER_VENDOR_DIR "${CMAKE_CURRENT_SOURCE_DIR}/whisper_vendor")
set(WHISPER_VERSION "1.9.6")

# Strictly CPU-only static GGML build for deterministic Android NDK packaging
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_STATIC ON CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_CPU ON CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_AMX_TILE OFF CACHE BOOL "" FORCE)
set(GGML_AMX_INT8 OFF CACHE BOOL "" FORCE)
set(GGML_AMX_BF16 OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(GGML_CPU_AARCH64 ON CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)

add_subdirectory("${WHISPER_VENDOR_DIR}/ggml" "${CMAKE_CURRENT_BINARY_DIR}/ggml_build" EXCLUDE_FROM_ALL)

add_library(ravnex_whisper SHARED
    "${WHISPER_VENDOR_DIR}/src/whisper.cpp"
    "${WHISPER_VENDOR_DIR}/src/aneforge/whisper-aneforge.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/ravnex_whisper_jni.cpp"
)

target_include_directories(ravnex_whisper PRIVATE
    "${WHISPER_VENDOR_DIR}"
    "${WHISPER_VENDOR_DIR}/include"
    "${WHISPER_VENDOR_DIR}/src"
    "${WHISPER_VENDOR_DIR}/ggml/include"
    "${WHISPER_VENDOR_DIR}/ggml/src"
    "${WHISPER_VENDOR_DIR}/ggml/src/ggml-cpu"
)

target_compile_definitions(ravnex_whisper PRIVATE
    GGML_USE_CPU
    WHISPER_VERSION="${WHISPER_VERSION}"
)

target_compile_options(ravnex_whisper PRIVATE -O3 -ffunction-sections -fdata-sections)
target_compile_options(ggml-cpu PRIVATE -O3 -ffunction-sections -fdata-sections)
target_link_options(ravnex_whisper PRIVATE -Wl,--gc-sections)

find_library(LOG_LIB log)
target_link_libraries(ravnex_whisper PRIVATE ggml ${LOG_LIB} android)
