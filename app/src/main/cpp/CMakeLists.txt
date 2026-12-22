cmake_minimum_required(VERSION 3.22.1)
project("voiceinput")

# Debug builds add no optimisation of their own, and the third-party C code needs it too.
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3")
set(CMAKE_CXX_FLAGS "-O3 -Wall -Wextra -g3")

add_library(${CMAKE_PROJECT_NAME} SHARED
        voiceinput.cpp
        ggml/whisper.cpp
        ggml/ggml.c
        ggml/ggml-alloc.c
        ggml/ggml-backend.c
        ggml/ggml-quants.c)

target_link_libraries(${CMAKE_PROJECT_NAME}
    android
    log)

# S1-mini by Superwhisper: pinned llama.cpp with Android CPU variants and Adreno OpenCL.
set(S1_THIRD_PARTY "${CMAKE_CURRENT_SOURCE_DIR}/third_party")
set(S1_OPENCL_HEADERS_DIR "${S1_THIRD_PARTY}/OpenCL-Headers" CACHE PATH "" FORCE)
list(PREPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_SOURCE_DIR}/cmake")

set(OPENCL_ICD_LOADER_HEADERS_DIR "${S1_OPENCL_HEADERS_DIR}" CACHE PATH "" FORCE)
set(OPENCL_ICD_LOADER_BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(ENABLE_OPENCL_LAYERS OFF CACHE BOOL "" FORCE)
set(ENABLE_OPENCL_LAYERINFO OFF CACHE BOOL "" FORCE)
add_subdirectory("${S1_THIRD_PARTY}/OpenCL-ICD-Loader" "${CMAKE_CURRENT_BINARY_DIR}/opencl-loader")

set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_OPENCL ON CACHE BOOL "" FORCE)
set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
add_subdirectory("${S1_THIRD_PARTY}/llama.cpp" "${CMAKE_CURRENT_BINARY_DIR}/llama.cpp")

add_library(s1mini SHARED s1mini_jni.cpp)
target_include_directories(s1mini PRIVATE
    "${S1_THIRD_PARTY}/llama.cpp/include"
    "${S1_THIRD_PARTY}/llama.cpp/ggml/include")
target_link_libraries(s1mini PRIVATE llama ggml android log dl)

# Redux has a separate static ggml build to avoid ABI/symbol collisions with S1.
include(ExternalProject)
set(REDUX_BINARY_DIR "${CMAKE_CURRENT_BINARY_DIR}/redux")
ExternalProject_Add(redux_native
    SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/redux"
    BINARY_DIR "${REDUX_BINARY_DIR}"
    CMAKE_ARGS
        "-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}"
        "-DANDROID_ABI=${ANDROID_ABI}"
        "-DANDROID_PLATFORM=${ANDROID_PLATFORM}"
        "-DCMAKE_BUILD_TYPE=Release"
        "-DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}"
    INSTALL_COMMAND ""
    BUILD_ALWAYS ON
    BUILD_BYPRODUCTS "${REDUX_BINARY_DIR}/libparakeet_redux.so")
add_library(parakeet_redux SHARED IMPORTED)
set_target_properties(parakeet_redux PROPERTIES
    IMPORTED_LOCATION "${REDUX_BINARY_DIR}/libparakeet_redux.so")
add_dependencies(parakeet_redux redux_native)
target_link_libraries(voiceinput parakeet_redux)
add_subdirectory(phonon)
