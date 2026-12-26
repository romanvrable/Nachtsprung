cmake_minimum_required(VERSION 3.31.6)

project(localskydive-inference LANGUAGES C CXX)

include(FetchContent)

if(ANDROID)
    # Native assertion messages include __FILE__ even in stripped release libraries.
    add_compile_options(
        "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=src"
        "-ffile-prefix-map=${CMAKE_CURRENT_BINARY_DIR}=build"
        "-ffile-prefix-map=${CMAKE_ANDROID_NDK}=ndk"
    )
    set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
endif()

set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)

# Optional Adreno backend: ggml_backend_load_all_from_path() skips it, leaving the
# CPU backend, when the phone has no usable vendor libOpenCL.so.
if(ANDROID AND ANDROID_ABI STREQUAL "arm64-v8a")
    # SOURCE_SUBDIR names no directory, so only the headers are fetched.
    FetchContent_Declare(
        opencl_headers
        GIT_REPOSITORY https://github.com/KhronosGroup/OpenCL-Headers.git
        GIT_TAG 6fe718c31a45fe25151362a72ef041c3a1047cbd # v2026.05.29
        SOURCE_SUBDIR headers-only
    )
    FetchContent_MakeAvailable(opencl_headers)

    # The ICD loader is only a link stub. Gradle keeps it out of the APK.
    set(OPENCL_ICD_LOADER_HEADERS_DIR "${opencl_headers_SOURCE_DIR}" CACHE PATH "" FORCE)
    set(ENABLE_OPENCL_LAYERS OFF CACHE BOOL "" FORCE)
    FetchContent_Declare(
        opencl_icd_loader
        GIT_REPOSITORY https://github.com/KhronosGroup/OpenCL-ICD-Loader.git
        GIT_TAG b7bd2803acc779c03d96588e9ca9e9568a18698a # v2026.05.29
        EXCLUDE_FROM_ALL
    )
    FetchContent_MakeAvailable(opencl_icd_loader)

    set(OpenCL_INCLUDE_DIR "${opencl_headers_SOURCE_DIR}" CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY OpenCL CACHE STRING "" FORCE)
    set(GGML_OPENCL ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
    # Upstream otherwise downloads a proprietary Qualcomm library at configure time.
    set(GGML_OPENCL_USE_ADRENO_BIN_KERNELS OFF CACHE BOOL "" FORCE)
endif()

set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    llama_cpp
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG 26d4e0308aaf6f47f3e44d93fd4086f0692ee86a
    GIT_SHALLOW FALSE
)
FetchContent_MakeAvailable(llama_cpp)

if(TARGET ggml-opencl)
    # Not named like a ggml backend, so it is only loaded when the app turns the GPU on.
    set_target_properties(ggml-opencl PROPERTIES OUTPUT_NAME nacht-opencl)
endif()

add_library(localskydive_inference SHARED inference.cpp)
target_compile_features(localskydive_inference PRIVATE cxx_std_17)
target_include_directories(localskydive_inference PRIVATE
    "${llama_cpp_SOURCE_DIR}/common"
)
target_link_libraries(localskydive_inference PRIVATE llama llama-common mtmd)
if(ANDROID)
    target_link_libraries(localskydive_inference PRIVATE android log)
else()
    find_package(JNI REQUIRED COMPONENTS JVM)
    target_include_directories(localskydive_inference PRIVATE ${JNI_INCLUDE_DIRS})
endif()
