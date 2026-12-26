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
