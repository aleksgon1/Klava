cmake_minimum_required(VERSION 3.22.1)
project(lad_native LANGUAGES C CXX)
if(NOT ENGINE MATCHES "^(whisper|llama)$" OR NOT IS_DIRECTORY "${ENGINE_SOURCE}")
    message(FATAL_ERROR "Set ENGINE and ENGINE_SOURCE. See tools/native.ps1")
endif()
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
# Diagnostics in release builds must not embed the builder's absolute paths.
if(CMAKE_CXX_COMPILER_ID MATCHES "Clang|GNU")
    add_compile_options(
        "-ffile-prefix-map=${ENGINE_SOURCE}=vendor/${ENGINE}"
        "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=app/src/main/cpp"
        "-ffile-prefix-map=${CMAKE_CURRENT_BINARY_DIR}=build/native"
        "-ffile-prefix-map=${CMAKE_ANDROID_NDK}=android-ndk")
endif()
foreach(flag IN ITEMS
        GGML_NATIVE GGML_OPENMP GGML_CCACHE GGML_BACKEND_DL GGML_CPU_KLEIDIAI
        GGML_BUILD_TESTS GGML_BUILD_EXAMPLES GGML_LLAMAFILE
        LLAMA_CURL LLAMA_BUILD_TOOLS LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS
        LLAMA_BUILD_SERVER LLAMA_BUILD_EXAMPLES
        WHISPER_CURL WHISPER_BUILD_TESTS WHISPER_BUILD_SERVER WHISPER_BUILD_EXAMPLES)
    set(${flag} OFF CACHE BOOL "" FORCE)
endforeach()

# Each engine links its matching code statically. Cross-version GGML symbols never
# escape the corresponding .so, even if both libraries are loaded by the IME.
add_subdirectory("${ENGINE_SOURCE}" engine EXCLUDE_FROM_ALL)
set(target lad_${ENGINE})
add_library(${target} SHARED ${ENGINE}_jni.cpp)
target_link_libraries(${target} PRIVATE ${ENGINE} android log)
target_link_options(${target} PRIVATE
    "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections"
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map")
set_property(TARGET ${target} APPEND PROPERTY LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/exports.map")
