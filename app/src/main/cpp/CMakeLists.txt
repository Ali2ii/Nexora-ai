cmake_minimum_required(VERSION 3.22.1)
project("nexora_native" LANGUAGES C CXX ASM)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ------------------------------------------------------------------------------
# 1. Hardware / Graphics / NNAPI Native Diagnostic Probe (libnexora_gpu_probe.so)
# ------------------------------------------------------------------------------
add_library(nexora_gpu_probe SHARED nexora_gpu_probe.cpp)
target_compile_features(nexora_gpu_probe PRIVATE cxx_std_17)
target_link_libraries(nexora_gpu_probe PRIVATE log dl)

# ------------------------------------------------------------------------------
# 2. Real Native llama.cpp (ARM64 NEON/dotprod/i8mm CPU + Vulkan GPU backend)
# ------------------------------------------------------------------------------
set(LLAMA_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp")
set(VULKAN_HPP_INC "${CMAKE_CURRENT_SOURCE_DIR}/third_party/vulkan-hpp/include")

if(EXISTS "${LLAMA_SRC_DIR}/CMakeLists.txt")
    # Build llama.cpp & ggml statically and link them into libnexora_llama.so
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
    set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
    set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
    set(LLAMA_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
    set(LLAMA_FATAL_WARNINGS OFF CACHE BOOL "" FORCE)

    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
    set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
    set(GGML_CPU ON CACHE BOOL "" FORCE)
    set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
    set(GGML_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
    set(GGML_FATAL_WARNINGS OFF CACHE BOOL "" FORCE)

    # Target POCO X6 Pro (Dimensity 8300 Ultra ARMv9 Cortex-A715/A510: NEON + FP16 + dotprod + i8mm)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16+i8mm" CACHE STRING "" FORCE)
    endif()

    # Configure Vulkan GPU backend (-DGGML_VULKAN=ON) using Android NDK Vulkan loader,
    # NDK bundled glslc shader compiler, NDK bundled SPIRV-Headers, and local Vulkan-Hpp headers.
    set(NEXORA_VULKAN_ENABLED OFF)
    if(ANDROID AND EXISTS "${VULKAN_HPP_INC}/vulkan/vulkan.hpp")
        # Locate NDK host glslc across Linux / macOS / Windows hosts
        find_program(NEXORA_GLSLC
            NAMES glslc glslc.exe
            HINTS
                "${ANDROID_NDK}/shader-tools/linux-x86_64"
                "${ANDROID_NDK}/shader-tools/darwin-x86_64"
                "${ANDROID_NDK}/shader-tools/windows-x86_64"
            NO_CMAKE_FIND_ROOT_PATH
        )
        find_library(NEXORA_VULKAN_LIB_DEFAULT vulkan)
        set(NEXORA_VULKAN_LIB "${NEXORA_VULKAN_LIB_DEFAULT}")
        if(NEXORA_VULKAN_LIB_DEFAULT)
            # NDK API 24 stub only exports Vulkan 1.0; resolve API 29+ stub for Vulkan 1.1+
            # entrypoints (e.g. vkGetPhysicalDeviceFeatures2) while keeping minSdk = 24.
            get_filename_component(_vk_api_dir "${NEXORA_VULKAN_LIB_DEFAULT}" DIRECTORY)
            get_filename_component(_vk_arch_dir "${_vk_api_dir}" DIRECTORY)
            foreach(_vk_api IN ITEMS 29 30 33 34 35)
                if(EXISTS "${_vk_arch_dir}/${_vk_api}/libvulkan.so")
                    set(NEXORA_VULKAN_LIB "${_vk_arch_dir}/${_vk_api}/libvulkan.so")
                    break()
                endif()
            endforeach()
        endif()
        set(_ndk_spirv_inc "${ANDROID_NDK}/sources/third_party/shaderc/third_party/spirv-tools/external/spirv-headers/include")
        if(NEXORA_GLSLC AND NEXORA_VULKAN_LIB AND EXISTS "${_ndk_spirv_inc}/spirv/unified1/spirv.hpp")
            set(Vulkan_GLSLC_EXECUTABLE "${NEXORA_GLSLC}" CACHE FILEPATH "" FORCE)
            set(Vulkan_INCLUDE_DIR "${VULKAN_HPP_INC}" CACHE PATH "" FORCE)
            set(Vulkan_LIBRARY "${NEXORA_VULKAN_LIB}" CACHE FILEPATH "" FORCE)
            set(SPIRV-Headers_DIR "${CMAKE_CURRENT_SOURCE_DIR}/cmake" CACHE PATH "" FORCE)
            set(GGML_VULKAN_SPIRV_INCLUDE_DIR "${_ndk_spirv_inc}" CACHE PATH "" FORCE)

            # Generate host toolchain for vulkan-shaders-gen that explicitly forwards CMAKE_MAKE_PROGRAM (Android SDK Ninja)
            find_program(NEXORA_HOST_CC NAMES gcc clang cc NO_CMAKE_FIND_ROOT_PATH)
            find_program(NEXORA_HOST_CXX NAMES g++ clang++ c++ NO_CMAKE_FIND_ROOT_PATH)
            if(NEXORA_HOST_CC AND NEXORA_HOST_CXX)
                set(_nexora_host_tc "${CMAKE_CURRENT_BINARY_DIR}/nexora-host-toolchain.cmake")
                file(WRITE "${_nexora_host_tc}"
                    "set(CMAKE_SYSTEM_NAME \"${CMAKE_HOST_SYSTEM_NAME}\")\n"
                    "set(CMAKE_C_COMPILER \"${NEXORA_HOST_CC}\")\n"
                    "set(CMAKE_CXX_COMPILER \"${NEXORA_HOST_CXX}\")\n"
                    "set(CMAKE_MAKE_PROGRAM \"${CMAKE_MAKE_PROGRAM}\" CACHE FILEPATH \"\" FORCE)\n"
                )
                set(GGML_VULKAN_SHADERS_GEN_TOOLCHAIN "${_nexora_host_tc}" CACHE FILEPATH "" FORCE)
            endif()

            set(GGML_VULKAN ON CACHE BOOL "" FORCE)
            set(NEXORA_VULKAN_ENABLED ON)
            include_directories(SYSTEM "${VULKAN_HPP_INC}")
            message(STATUS "Nexora AI: Enabling ggml-vulkan (-DGGML_VULKAN=ON) with glslc=${NEXORA_GLSLC}, lib=${NEXORA_VULKAN_LIB}")
        else()
            set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
            message(WARNING "Nexora AI: NDK glslc, libvulkan.so, or SPIRV-Headers not found; building llama.cpp CPU-only")
        endif()
    else()
        set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    endif()

    add_subdirectory("${LLAMA_SRC_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama_build" EXCLUDE_FROM_ALL)

    add_library(nexora_llama SHARED nexora_llama_jni.cpp)
    target_compile_features(nexora_llama PRIVATE cxx_std_17)
    target_include_directories(nexora_llama PRIVATE
        "${LLAMA_SRC_DIR}/include"
        "${LLAMA_SRC_DIR}/ggml/include"
    )
    if(NEXORA_VULKAN_ENABLED)
        target_compile_definitions(nexora_llama PRIVATE NEXORA_HAS_VULKAN=1)
    else()
        target_compile_definitions(nexora_llama PRIVATE NEXORA_HAS_VULKAN=0)
    endif()

    target_link_libraries(nexora_llama PRIVATE
        llama
        ggml
        log
        android
        dl
    )
endif()
